import CoreGraphics
import Darwin
import Foundation
import UIKit
import XCTest

/// Deterministic Wave A/B security & safety regression tests covering:
/// - IOS-CORE-01: `EncryptedVaultIndex` v2 (`OLVIDX\0\u{02}` magic, scrypt+HKDF key material, wrong-password disk preservation)
/// - IOS-CORE-04: `rclone_crypt_secure_zero`, `DiskImageCache.clearMemoryCache()`, `AppState.clearInMemoryCredentialCaches()`,
///                `CryptLocalProxyServer.scrubForAppLock()`, and `AppLockManager.performLockScrub()`
/// - IOS-CORE-05 & C4: `PathUtils` host classification, public custom-port HTTPS default, cleartext detection, and archive `?pass=` sanitization
/// - IOS-CORE-06: `ResourcePolicySnapshot` `nil` (probe unavailable) vs `0` (critically low disk)
/// - IOS-CORE-14 & IOS-CORE-22: `DiskImageCache.storeMemoryOnly` zero-disk persistence and memory scrub
/// - IOS-CORE-15: `RcloneCryptEngine` `isDir` handling in `decryptedLastComponent` and `encryptedRemotePath`
/// - IOS-CORE-23: `CryptLocalProxyServer` loopback `Host` header validation and `Cache-Control: no-store`
/// - IOS-UI-01: `PreviewFileCache.sanitizeFilename` and ephemeral `cryptTempDirectory` lifecycle
///
/// Note: `OpenListClientTests` compiles `OpenListClient/{Crypt,Models,Utilities,Services}` directly
/// into the test module (without `@testable import OpenListClient` and without `OpenListClient/Views`).
final class WaveABSecurityRegressionTests: XCTestCase {

    override func tearDown() {
        RcloneCryptEngine.clearCache()
        super.tearDown()
    }

    // MARK: - Helpers

    private static func makeSyntheticImage(width: Int = 32, height: Int = 32) throws -> UIImage {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.noneSkipLast.rawValue
        guard let ctx = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            throw XCTSkip("Unable to create CGContext for synthetic image")
        }
        ctx.setFillColor(CGColor(red: 0.15, green: 0.45, blue: 0.80, alpha: 1.0))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let cgImage = try XCTUnwrap(ctx.makeImage())
        return UIImage(cgImage: cgImage)
    }

    private static func sendRawLoopbackHTTP(port: UInt16, rawRequest: String) throws -> String {
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }
        defer {
            Darwin.shutdown(fd, SHUT_RDWR)
            Darwin.close(fd)
        }

        var yes: Int32 = 1
        _ = setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &yes, socklen_t(MemoryLayout<Int32>.size))
        var tv = timeval(tv_sec: 5, tv_usec: 0)
        _ = setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        _ = setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))

        let connectRC = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.connect(fd, saPtr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard connectRC == 0 else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        let requestData = Data(rawRequest.utf8)
        let writeOK = requestData.withUnsafeBytes { raw -> Bool in
            guard let base = raw.baseAddress else { return true }
            var sent = 0
            while sent < raw.count {
                let n = Darwin.send(fd, base.advanced(by: sent), raw.count - sent, 0)
                if n <= 0 {
                    if n < 0 && errno == EINTR { continue }
                    return false
                }
                sent += n
            }
            return true
        }
        guard writeOK else {
            throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
        }

        var responseData = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        while responseData.count < 65536 {
            let n = Darwin.recv(fd, &buf, buf.count, 0)
            if n < 0 {
                if errno == EINTR { continue }
                break
            }
            if n == 0 { break }
            responseData.append(contentsOf: buf[0..<n])
        }
        return String(decoding: responseData, as: UTF8.self)
    }

    // MARK: - IOS-CORE-01: EncryptedVaultIndex v2 Magic, Scrypt KDF & Disk Preservation

    func testEncryptedVaultIndexV2MagicPlaintextHiddenAndWrongPasswordPreservesDisk() async throws {
        let defaults = UserDefaults.standard
        let previousEnabled = defaults.object(forKey: AppStorageKeys.enableEncryptedVaultIndex)
        defaults.set(true, forKey: AppStorageKeys.enableEncryptedVaultIndex)
        defer {
            if let previousEnabled {
                defaults.set(previousEnabled, forKey: AppStorageKeys.enableEncryptedVaultIndex)
            } else {
                defaults.removeObject(forKey: AppStorageKeys.enableEncryptedVaultIndex)
            }
        }

        let serverID = UUID()
        let profile = CryptProfile(
            id: UUID(),
            serverID: serverID,
            mountPath: "/vault",
            remotePath: "/remote/enc",
            isEnabled: true
        )
        let password = "v2-vault-pass-\(UUID().uuidString)"
        let salt = "v2-vault-salt-\(UUID().uuidString)"
        let cred = VaultProfileCredential(password: password, salt: salt)
        let index = EncryptedVaultIndex.shared

        // Verify scrypt-backed 80-byte key material derivation consistency & zeroization.
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: password, salt: salt))
        var fromEngine = engine.vaultIndexKeyMaterial()
        var fromStatic = try RcloneCryptEngine.deriveVaultIndexKeyMaterial(password: password, salt: salt)
        XCTAssertEqual(fromEngine.count, 80)
        XCTAssertEqual(fromEngine, fromStatic)
        RcloneCryptEngine.zeroData(&fromEngine)
        RcloneCryptEngine.zeroData(&fromStatic)
        XCTAssertTrue(fromEngine.allSatisfy { $0 == 0 })
        XCTAssertTrue(fromStatic.allSatisfy { $0 == 0 })

        let secretFilename = "BoardroomMergerPlan2026.pdf"
        let secretDir = "/remote/enc/executive-vault"

        await index.indexDirectory(
            serverID: serverID,
            profile: profile,
            password: cred.password,
            salt: cred.salt,
            directoryPath: secretDir,
            objects: [
                OpenListObject(name: secretFilename, size: 8192, isDir: false, modified: Date(), type: 0),
            ]
        )
        // Flush pending dirty state to disk and scrub RAM.
        await index.lockMemoryCache()

        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let vidxURL = appSupport
            .appendingPathComponent("OpenListVaultIndex", isDirectory: true)
            .appendingPathComponent("\(profile.id.uuidString).vidx")

        XCTAssertTrue(FileManager.default.fileExists(atPath: vidxURL.path), "Expected persisted v2 .vidx file on disk")
        let persistedBytes = try Data(contentsOf: vidxURL)
        let expectedMagic = Data("OLVIDX\0\u{02}".utf8)
        XCTAssertEqual(expectedMagic.count, 8)
        XCTAssertTrue(
            persistedBytes.starts(with: expectedMagic),
            "Persisted .vidx file must begin with 8-byte v2 magic OLVIDX\\0\\x02"
        )
        XCTAssertNil(
            persistedBytes.range(of: Data(secretFilename.utf8)),
            "Persisted .vidx ciphertext must not leak plaintext filename"
        )
        XCTAssertNil(
            persistedBytes.range(of: Data(secretDir.utf8)),
            "Persisted .vidx ciphertext must not leak plaintext directory path"
        )

        // Wrong password must return zero hits AND leave the v2 file intact on disk.
        let wrongCred = VaultProfileCredential(password: "incorrect-password", salt: salt)
        let wrongHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: wrongCred],
            keyword: "BoardroomMergerPlan2026",
            filter: .all,
            subtreePrefix: nil
        )
        XCTAssertTrue(wrongHits.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: vidxURL.path), "Wrong password must NOT delete v2 .vidx file")
        let bytesAfterWrongPW = try Data(contentsOf: vidxURL)
        XCTAssertEqual(bytesAfterWrongPW, persistedBytes, "Wrong password must preserve v2 .vidx bytes untouched")

        // Correct password reloads and finds the indexed document.
        let reloadedHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: cred],
            keyword: "BoardroomMergerPlan2026",
            filter: .all,
            subtreePrefix: nil
        )
        XCTAssertEqual(reloadedHits.count, 1)
        XCTAssertEqual(reloadedHits.first?.name, secretFilename)

        await index.clearProfile(profileID: profile.id)
        XCTAssertFalse(FileManager.default.fileExists(atPath: vidxURL.path))
    }

    // MARK: - IOS-CORE-04: Secure Zero & AppLock Memory/Ephemeral Scrub

    func testSecureZeroAndProxyCacheScrub() async throws {
        // Direct C11 rclone_crypt_secure_zero check.
        var rawBuffer: [UInt8] = Array(1...64)
        rawBuffer.withUnsafeMutableBytes { buf in
            rclone_crypt_secure_zero(buf.baseAddress, buf.count)
        }
        XCTAssertTrue(rawBuffer.allSatisfy { $0 == 0 })

        // Swift wrapper zeroBytes / zeroData checks.
        var keyBytes = [UInt8](repeating: 0xA5, count: 32)
        RcloneCryptEngine.zeroBytes(&keyBytes)
        XCTAssertTrue(keyBytes.allSatisfy { $0 == 0 })

        var keyData = Data(repeating: 0x5A, count: 48)
        RcloneCryptEngine.zeroData(&keyData)
        XCTAssertTrue(keyData.allSatisfy { $0 == 0 })

        // DirectLinkCache cleared via CryptLocalProxyServer.invalidateAllSessions() & scrubForAppLock().
        let directLink = try JSONDecoder().decode(
            DirectLinkResponse.self,
            from: Data(#"{"url":"https://cdn.example.test/obj.bin","header":{}}"#.utf8)
        )
        let cacheKey = "scrub-test-\(UUID().uuidString)"
        await DirectLinkCache.shared.set(directLink, forKey: cacheKey)
        let beforeScrub = await DirectLinkCache.shared.get(key: cacheKey)
        XCTAssertNotNil(beforeScrub)

        await CryptLocalProxyServer.shared.invalidateAllSessions()
        let afterInvalidate = await DirectLinkCache.shared.get(key: cacheKey)
        XCTAssertNil(afterInvalidate)

        // Synchronous scrubForAppLock executes cleanly without crashing.
        CryptLocalProxyServer.shared.scrubForAppLock()
    }

    @MainActor
    func testAppStateClearInMemoryCredentialCachesAndAppLockPerformLockScrub() throws {
        let appState = AppState()
        let serverID = UUID()

        appState.setFolderPassword("folder-pass-alpha", serverID: serverID, path: "/vault/docs")
        XCTAssertEqual(appState.folderPassword(serverID: serverID, path: "/vault/docs"), "folder-pass-alpha")
        XCTAssertEqual(appState.folderPassword(serverID: serverID, path: "/vault/docs/nested"), "folder-pass-alpha")

        appState.clearInMemoryCredentialCaches()
        XCTAssertEqual(appState.folderPassword(serverID: serverID, path: "/vault/docs"), "")
        XCTAssertEqual(appState.folderPassword(serverID: serverID, path: "/vault/docs/nested"), "")

        // Populate folder password, memory-only thumbnail, and ephemeral Crypt temp file, then trigger full lock scrub.
        appState.setFolderPassword("folder-pass-beta", serverID: serverID, path: "/vault/private")
        let thumbKey = "lock-scrub-thumb-\(UUID().uuidString)"
        let img = try Self.makeSyntheticImage()
        DiskImageCache.shared.storeMemoryOnly(img, forKey: thumbKey)
        XCTAssertNotNil(DiskImageCache.shared.memoryImage(forKey: thumbKey))

        let ephemeralURL = try PreviewFileCache.shared.makeEphemeralCryptURL(fileName: "locked-secret.pdf")
        try Data("decrypted-payload".utf8).write(to: ephemeralURL)
        XCTAssertTrue(FileManager.default.fileExists(atPath: ephemeralURL.path))

        AppLockManager.shared.performLockScrub()

        XCTAssertEqual(appState.folderPassword(serverID: serverID, path: "/vault/private"), "")
        XCTAssertNil(DiskImageCache.shared.memoryImage(forKey: thumbKey))
        XCTAssertFalse(FileManager.default.fileExists(atPath: ephemeralURL.path))
    }

    // MARK: - IOS-CORE-05 & C4: PathUtils HTTPS Default, Cleartext Gate & Archive Password Sanitization

    func testPathUtilsHostClassificationHTTPSDefaultAndCleartextGate() {
        // Local & private hosts
        let localHosts = [
            "localhost",
            "LOCALHOST",
            "api.localhost",
            "openlist.local",
            "nas",
            "127.0.0.1",
            "127.10.20.30",
            "10.0.0.5",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.10",
            "192.168.1.10:5244",
            "169.254.10.20",
            "100.64.0.1",
            "100.127.255.254",
            "::1",
            "[::1]",
            "[::1]:5244",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "fe80::1%en0",
            "::ffff:127.0.0.1",
            "::ffff:192.168.1.10",
        ]
        for host in localHosts {
            XCTAssertTrue(PathUtils.isLocalOrPrivateHost(host), "Expected local/private host: \(host)")
        }

        // Public hosts
        let publicHosts = [
            "files.example.com",
            "files.example.com:5244",
            "8.8.8.8",
            "1.1.1.1",
            "172.15.255.255",
            "172.32.0.1",
            "100.63.255.255",
            "100.128.0.1",
            "2001:4860:4860::8888",
            "",
        ]
        for host in publicHosts {
            XCTAssertFalse(PathUtils.isLocalOrPrivateHost(host), "Expected public/non-local host: \(host)")
        }

        // Scheme normalization: public custom-port hosts MUST default to https://
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("files.example.com:5244")?.absoluteString, "https://files.example.com:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("files.example.com:5244/")?.absoluteString, "https://files.example.com:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("8.8.8.8:5244")?.absoluteString, "https://8.8.8.8:5244")

        // Local/private hosts preserve http:// default
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("192.168.1.10:5244")?.absoluteString, "http://192.168.1.10:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("10.0.0.8:5244")?.absoluteString, "http://10.0.0.8:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("127.0.0.1:5244")?.absoluteString, "http://127.0.0.1:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("localhost:5244")?.absoluteString, "http://localhost:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("nas.local:5244")?.absoluteString, "http://nas.local:5244")
        XCTAssertEqual(PathUtils.normalizeServerBaseURL("[::1]:5244")?.absoluteString, "http://[::1]:5244")

        // Cleartext public URL gate
        XCTAssertTrue(PathUtils.isCleartextPublicURL("http://files.example.com:5244"))
        XCTAssertTrue(PathUtils.isCleartextPublicURL(URL(string: "http://8.8.8.8:5244/d/test.bin")!))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("https://files.example.com:5244"))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("files.example.com:5244"))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("http://192.168.1.10:5244"))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("http://localhost:5244"))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("http://[::1]:5244"))
        XCTAssertFalse(PathUtils.isCleartextPublicURL("http://nas.local:5244"))
    }

    func testPathUtilsArchivePasswordDetectionAndSanitizedShareURL() throws {
        // Strips `pass` and `archive_pass` while preserving `sign` (with percent-encoding) and `#fragment`.
        let mixedURL = try XCTUnwrap(
            URL(string: "https://files.example.com/d/archive.zip?sign=abc%2Bdef%2F123%3D&pass=topsecret&archive_pass=alsosecret#page=2")
        )
        XCTAssertTrue(PathUtils.containsArchivePassword(mixedURL))
        let sanitized = PathUtils.sanitizedShareURL(mixedURL)
        XCTAssertFalse(PathUtils.containsArchivePassword(sanitized))
        XCTAssertEqual(sanitized.absoluteString, "https://files.example.com/d/archive.zip?sign=abc%2Bdef%2F123%3D#page=2")

        // Mixed-case & percent-encoded parameter names
        let obfuscatedURL = try XCTUnwrap(
            URL(string: "https://files.example.com/d/a.zip?PASS=123&Archive_Pass=456&%70ass=789&archive%5Fpass=000&sign=keepme#top")
        )
        XCTAssertTrue(PathUtils.containsArchivePassword(obfuscatedURL))
        let sanitizedObf = PathUtils.sanitizedShareURL(obfuscatedURL)
        XCTAssertFalse(PathUtils.containsArchivePassword(sanitizedObf))
        XCTAssertEqual(sanitizedObf.absoluteString, "https://files.example.com/d/a.zip?sign=keepme#top")

        // When archive password is the only query parameter, drop query cleanly without trailing `?`.
        let onlyPassURL = try XCTUnwrap(URL(string: "https://files.example.com/d/a.zip?pass=secret#sec"))
        XCTAssertTrue(PathUtils.containsArchivePassword(onlyPassURL))
        XCTAssertEqual(PathUtils.sanitizedShareURL(onlyPassURL).absoluteString, "https://files.example.com/d/a.zip#sec")

        // Safe URL remains untouched.
        let cleanURL = try XCTUnwrap(URL(string: "https://files.example.com/d/a.zip?sign=tok_123#frag"))
        XCTAssertFalse(PathUtils.containsArchivePassword(cleanURL))
        XCTAssertEqual(PathUtils.sanitizedShareURL(cleanURL), cleanURL)
    }

    // MARK: - IOS-CORE-06: ResourcePolicySnapshot nil vs 0 Disk Sentinel

    func testResourcePolicySnapshotNilVsZeroDiskHeadroom() {
        let unavailable = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: nil,
            availableImportantBytes: nil
        )
        XCTAssertTrue(unavailable.allowOpportunisticPrefetch, "Unavailable disk probe (nil) must not falsely block prefetch")
        XCTAssertEqual(unavailable.recommendedEphemeralCacheCapBytes, Int64(512) * 1024 * 1024)
        XCTAssertEqual(unavailable.statusSummary, "正常（高速预读）")

        let zeroBytes = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: 0,
            availableImportantBytes: 0
        )
        XCTAssertFalse(zeroBytes.allowOpportunisticPrefetch, "0 free bytes must disable opportunistic prefetch")
        XCTAssertEqual(zeroBytes.recommendedEphemeralCacheCapBytes, Int64(128) * 1024 * 1024)
        XCTAssertTrue(zeroBytes.statusSummary.contains("磁盘空间偏紧"))

        let tightBelow512M = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: Int64(300) * 1024 * 1024,
            availableImportantBytes: Int64(300) * 1024 * 1024
        )
        XCTAssertTrue(tightBelow512M.allowOpportunisticPrefetch)
        XCTAssertEqual(tightBelow512M.recommendedEphemeralCacheCapBytes, Int64(128) * 1024 * 1024)

        let moderate1G = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: Int64(1024) * 1024 * 1024,
            availableImportantBytes: Int64(1024) * 1024 * 1024
        )
        XCTAssertTrue(moderate1G.allowOpportunisticPrefetch)
        XCTAssertEqual(moderate1G.recommendedEphemeralCacheCapBytes, Int64(256) * 1024 * 1024)

        let roomy3G = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: Int64(3) * 1024 * 1024 * 1024,
            availableImportantBytes: Int64(3) * 1024 * 1024 * 1024
        )
        XCTAssertTrue(roomy3G.allowOpportunisticPrefetch)
        XCTAssertEqual(roomy3G.recommendedEphemeralCacheCapBytes, Int64(1024) * 1024 * 1024)
    }

    // MARK: - IOS-CORE-14 & IOS-CORE-22: DiskImageCache Memory-Only Isolation

    func testDiskImageCacheMemoryOnlyWritesZeroFilesAndClearsOnScrub() throws {
        let cache = DiskImageCache.shared
        let key = "crypt-mem-only-\(UUID().uuidString)"
        let hashed = cache.keyHash(key)
        let image = try Self.makeSyntheticImage()

        cache.storeMemoryOnly(image, forKey: key)
        XCTAssertNotNil(cache.memoryImage(forKey: key))
        XCTAssertNotNil(cache.image(forKey: key))

        // Drain ioQueue via synchronous diskUsageBytes barrier to ensure no async write was scheduled.
        _ = cache.diskUsageBytes()

        let cachesDir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
        let thumbDir = cachesDir.appendingPathComponent("OpenListThumbCache", isDirectory: true)
        let heicURL = thumbDir.appendingPathComponent("\(hashed).heic")
        let jpgURL = thumbDir.appendingPathComponent("\(hashed).jpg")
        XCTAssertFalse(FileManager.default.fileExists(atPath: heicURL.path), "Memory-only Crypt thumbnail must not write .heic to disk")
        XCTAssertFalse(FileManager.default.fileExists(atPath: jpgURL.path), "Memory-only Crypt thumbnail must not write .jpg to disk")

        cache.clearMemoryCache()
        XCTAssertNil(cache.memoryImage(forKey: key))
        XCTAssertNil(cache.image(forKey: key), "Cleared memory-only thumbnail must not resurrect from disk")
    }

    // MARK: - IOS-CORE-15: RcloneCryptEngine isDir Handling & Path Mapping Modes

    func testRcloneCryptEngineIsDirHandlingInOffAndStandardNoDirEncModes() throws {
        // 1. filename_encryption = "off" with ".bin" suffix
        let offProfile = CryptProfile(
            id: UUID(),
            serverID: UUID(),
            mountPath: "/vault",
            remotePath: "/remote/enc",
            filenameEncryption: "off",
            directoryNameEncryption: true,
            filenameEncoding: "base32",
            encryptedSuffix: ".bin",
            isEnabled: true
        )
        let offEngine = try XCTUnwrap(RcloneCryptEngine.engine(for: offProfile, password: "pw", salt: "salt"))

        // encryptedRemotePath appends `.bin` ONLY to the leaf file segment, never parent directories.
        XCTAssertEqual(
            offEngine.encryptedRemotePath(forVirtualPath: "/vault/photos/vacation.jpg"),
            "/remote/enc/photos/vacation.jpg.bin"
        )
        // decryptedLastComponent strips `.bin` when isDir == false, preserves it when isDir == true (and default).
        XCTAssertEqual(
            offEngine.decryptedLastComponent(forRemotePath: "/remote/enc/photos/vacation.jpg.bin", isDir: false),
            "vacation.jpg"
        )
        XCTAssertEqual(
            offEngine.decryptedLastComponent(forRemotePath: "/remote/enc/folder.bin", isDir: true),
            "folder.bin"
        )
        XCTAssertEqual(
            offEngine.decryptedLastComponent(forRemotePath: "/remote/enc/folder.bin"),
            "folder.bin"
        )

        // 2. filename_encryption = "standard" with directoryNameEncryption = false
        let stdNoDirProfile = CryptProfile(
            id: UUID(),
            serverID: UUID(),
            mountPath: "/vault",
            remotePath: "/remote/enc",
            filenameEncryption: "standard",
            directoryNameEncryption: false,
            filenameEncoding: "base32",
            encryptedSuffix: ".bin",
            isEnabled: true
        )
        let stdNoDirEngine = try XCTUnwrap(RcloneCryptEngine.engine(for: stdNoDirProfile, password: "pw", salt: "salt"))
        let encFile = try XCTUnwrap(stdNoDirEngine.encryptSegment("confidential.mp4"))

        // Parent directory remains plaintext; leaf file segment is encrypted.
        XCTAssertEqual(
            stdNoDirEngine.encryptedRemotePath(forVirtualPath: "/vault/PlainFolder/confidential.mp4"),
            "/remote/enc/PlainFolder/\(encFile)"
        )
        // File leaf decrypts when isDir == false.
        XCTAssertEqual(
            stdNoDirEngine.decryptedLastComponent(forRemotePath: "/remote/enc/PlainFolder/\(encFile)", isDir: false),
            "confidential.mp4"
        )
        // Directory leaf MUST NOT be decrypted when directoryNameEncryption == false, even if it matches valid ciphertext!
        XCTAssertEqual(
            stdNoDirEngine.decryptedLastComponent(forRemotePath: "/remote/enc/\(encFile)", isDir: true),
            encFile
        )
        XCTAssertEqual(
            stdNoDirEngine.decryptedLastComponent(forRemotePath: "/remote/enc/\(encFile)", isDir: false),
            "confidential.mp4"
        )
    }

    // MARK: - IOS-CORE-23: CryptLocalProxyServer Loopback Host Validation & Cache-Control: no-store

    func testCryptLocalProxyServerLoopbackHostValidationAndNoStoreHeader() async throws {
        // 1. Direct unit checks on Host header allowlist (IOS-CORE-23)
        let samplePort: UInt16 = 49373
        XCTAssertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:\(samplePort)", expectedPort: samplePort))
        XCTAssertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("localhost:\(samplePort)", expectedPort: samplePort))
        XCTAssertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("LOCALHOST:\(samplePort)", expectedPort: samplePort))
        XCTAssertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1", expectedPort: samplePort))
        XCTAssertTrue(CryptLocalProxyServer.isAllowedLoopbackHost("localhost", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("evil.example.com", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("evil.example.com:\(samplePort)", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("192.168.1.5:\(samplePort)", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:\(samplePort + 1)", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1:0", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("127.0.0.1@evil.com", expectedPort: samplePort))
        XCTAssertFalse(CryptLocalProxyServer.isAllowedLoopbackHost("", expectedPort: samplePort))

        // 2. Direct unit checks on HTTP/1.1 request head parser & rejection statuses
        let path = "/crypt/test-session/empty.txt"
        XCTAssertEqual(
            CryptLocalProxyServer.parseAndValidateRequestHead(
                "GET \(path) HTTP/1.1\r\nHost: 127.0.0.1:\(samplePort)\r\nRange: bytes=0-63\r\nConnection: close",
                expectedPort: samplePort
            ),
            .valid(method: "GET", target: path, rangeHeader: "bytes=0-63")
        )
        XCTAssertEqual(
            CryptLocalProxyServer.parseAndValidateRequestHead(
                "HEAD \(path) HTTP/1.1\r\nHost: localhost:\(samplePort)\r\nConnection: close",
                expectedPort: samplePort
            ),
            .valid(method: "HEAD", target: path, rangeHeader: nil)
        )
        if case .rejected(let status, _) = CryptLocalProxyServer.parseAndValidateRequestHead(
            "GET \(path) HTTP/1.1\r\nHost: evil.example.com\r\nConnection: close",
            expectedPort: samplePort
        ) {
            XCTAssertEqual(status, "403 Forbidden")
        } else {
            XCTFail("Expected 403 Forbidden for foreign Host header")
        }
        if case .rejected(let status, _) = CryptLocalProxyServer.parseAndValidateRequestHead(
            "GET \(path) HTTP/1.1\r\nHost: 127.0.0.1:\(samplePort + 1)\r\nConnection: close",
            expectedPort: samplePort
        ) {
            XCTAssertEqual(status, "403 Forbidden")
        } else {
            XCTFail("Expected 403 Forbidden for mismatched port")
        }
        if case .rejected(let status, _) = CryptLocalProxyServer.parseAndValidateRequestHead(
            "GET \(path) HTTP/1.1\r\nHost: 127.0.0.1@evil.com\r\nConnection: close",
            expectedPort: samplePort
        ) {
            XCTAssertEqual(status, "403 Forbidden")
        } else {
            XCTFail("Expected 403 Forbidden for @-spoofed Host")
        }
        if case .rejected(let status, _) = CryptLocalProxyServer.parseAndValidateRequestHead(
            "GET \(path) HTTP/1.1\r\nHost: 127.0.0.1:\(samplePort)\r\nHost: evil.example.com\r\nConnection: close",
            expectedPort: samplePort
        ) {
            XCTAssertEqual(status, "403 Forbidden")
        } else {
            XCTFail("Expected 403 Forbidden for duplicate Host headers")
        }
        if case .rejected(let status, _) = CryptLocalProxyServer.parseAndValidateRequestHead(
            "POST \(path) HTTP/1.1\r\nHost: 127.0.0.1:\(samplePort)\r\nConnection: close",
            expectedPort: samplePort
        ) {
            XCTAssertEqual(status, "405 Method Not Allowed")
        } else {
            XCTFail("Expected 405 Method Not Allowed for POST")
        }

        // 3. Verify simple error responses always carry Cache-Control: no-store
        for code in ["403 Forbidden", "404 Not Found", "405 Method Not Allowed", "502 Bad Gateway"] {
            let resp = CryptLocalProxyServer.makeSimpleHTTPResponse(status: code)
            XCTAssertTrue(resp.hasPrefix("HTTP/1.1 \(code)\r\n"))
            XCTAssertTrue(resp.lowercased().contains("cache-control: no-store"))
            XCTAssertTrue(resp.lowercased().contains("connection: close"))
        }

        // 4. Verify loopback URL preparation and session invalidation on offline seeded file
        let server = ServerConfig(
            id: UUID(),
            name: "LocalTest",
            baseURLString: "https://example.test",
            authMode: .guest
        )
        let profile = CryptProfile(
            id: UUID(),
            serverID: server.id,
            mountPath: "/vault",
            remotePath: "/remote/enc",
            filenameEncryption: "off",
            directoryNameEncryption: false,
            filenameEncoding: "base32",
            encryptedSuffix: ".bin",
            isEnabled: true
        )
        let password = "proxy-test-pw"
        let salt = "proxy-test-salt"
        let virtualPath = "/vault/empty-\(UUID().uuidString).txt"
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: password, salt: salt))
        let remoteEncPath = try XCTUnwrap(engine.resolveEncryptedRemotePath(forPath: virtualPath))
        let baseURL = try XCTUnwrap(server.baseURL)
        let fileKey = CiphertextBlockStore.fileKey(serverBase: baseURL, remoteEncryptedPath: remoteEncPath)

        var header32 = Data("RCLONE\0\0".utf8)
        header32.append(Data(repeating: 0x42, count: 24))
        await CiphertextBlockStore.shared.saveHeader(
            fileKey: fileKey,
            header32: header32,
            encryptedSize: Int64(RcloneCryptEngine.fileHeaderSize),
            plaintextSize: 0
        )

        if let prepared = try? await CryptLocalProxyServer.shared.preparePlaybackURL(
            server: server,
            adminToken: nil,
            virtualPath: virtualPath,
            filename: "empty.txt",
            profile: profile,
            password: password,
            salt: salt
        ) {
            XCTAssertEqual(prepared.localURL.scheme, "http")
            XCTAssertEqual(prepared.localURL.host, "127.0.0.1")
            XCTAssertGreaterThan(prepared.localURL.port ?? 0, 0)
            XCTAssertTrue(prepared.localURL.path.hasPrefix("/crypt/\(prepared.sessionID)/"))
        }

        await CryptLocalProxyServer.shared.invalidateAllSessions()
        await CiphertextBlockStore.shared.purgeFile(fileKey: fileKey)
    }

    // MARK: - IOS-UI-01: PreviewFileCache Filename Sanitization & Ephemeral Crypt Temp Lifecycle

    func testPreviewFileCacheSanitizeFilenameAndEphemeralLifecycle() throws {
        // Path traversal, separators, NUL/control characters, and dot-only names
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("../../etc/passwd"), "passwd")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("..\\..\\Windows\\win.ini"), "win.ini")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("nested/dir/report.pdf"), "report.pdf")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("doc\0name.txt"), "docname.txt")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("line\nbreak\tfile.md"), "linebreakfile.md")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("."), "file")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename(".."), "file")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("..."), "file")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("/"), "file")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("   "), "file")
        XCTAssertEqual(PreviewFileCache.sanitizeFilename("..secret..doc.pdf"), "secretdoc.pdf")

        // Oversized UTF-8 filename (> 200 bytes) gets safely truncated while preserving extension
        let longName = String(repeating: "a", count: 240) + ".pdf"
        let sanitizedLong = PreviewFileCache.sanitizeFilename(longName)
        XCTAssertLessThanOrEqual(sanitizedLong.utf8.count, 200)
        XCTAssertTrue(sanitizedLong.hasSuffix(".pdf"))

        let cache = PreviewFileCache.shared
        let rootPath = cache.cryptTempDirectory.standardizedFileURL.path

        // Single ephemeral file creation & removal (removes both file and its unique UUID parent directory)
        let eph1 = try cache.makeEphemeralCryptURL(fileName: "../../evil/briefing.pdf")
        XCTAssertTrue(eph1.standardizedFileURL.path.hasPrefix(rootPath + "/"))
        XCTAssertEqual(eph1.lastPathComponent, "briefing.pdf")
        try Data("ephemeral-1".utf8).write(to: eph1)
        XCTAssertTrue(FileManager.default.fileExists(atPath: eph1.path))

        let parentDir1 = eph1.deletingLastPathComponent()
        cache.removeEphemeralFile(at: eph1)
        XCTAssertFalse(FileManager.default.fileExists(atPath: eph1.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: parentDir1.path))

        // removeEphemeralFile must NOT delete files outside cryptTempDirectory
        let outsideFile = FileManager.default.temporaryDirectory.appendingPathComponent("outside-\(UUID().uuidString).txt")
        try Data("keep-me".utf8).write(to: outsideFile)
        defer { try? FileManager.default.removeItem(at: outsideFile) }
        cache.removeEphemeralFile(outsideFile)
        XCTAssertTrue(FileManager.default.fileExists(atPath: outsideFile.path))

        // purgeCryptTempFiles clears all ephemeral files under cryptTempDirectory
        let eph2 = try cache.makeEphemeralCryptTempFile(sanitizedName: "alpha.txt")
        let eph3 = try cache.makeEphemeralCryptTempFile(sanitizedName: "beta.txt")
        try Data("two".utf8).write(to: eph2)
        try Data("three".utf8).write(to: eph3)
        XCTAssertTrue(FileManager.default.fileExists(atPath: eph2.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: eph3.path))

        cache.purgeCryptTempFiles()
        XCTAssertFalse(FileManager.default.fileExists(atPath: eph2.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: eph3.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: rootPath))
    }
}
