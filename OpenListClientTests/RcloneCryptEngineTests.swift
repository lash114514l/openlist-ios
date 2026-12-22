import Foundation
import XCTest

/// Unit tests covering `RcloneCryptEngine` and the underlying `RcloneCryptCore.c` C implementation:
/// key derivation, EME filename encryption/decryption (base32/base64/off), path mapping precedence,
/// decrypted size boundaries, header magic validation, and block authentication rejection.
final class RcloneCryptEngineTests: XCTestCase {
    override func tearDown() {
        RcloneCryptEngine.clearCache()
        super.tearDown()
    }

    private func makeProfile(
        mountPath: String = "/vault",
        remotePath: String = "/gdrive/encrypted",
        filenameEncryption: String = "standard",
        directoryNameEncryption: Bool = true,
        filenameEncoding: String = "base32",
        encryptedSuffix: String = ".bin"
    ) -> CryptProfile {
        CryptProfile(
            id: UUID(),
            serverID: UUID(),
            mountPath: mountPath,
            remotePath: remotePath,
            filenameEncryption: filenameEncryption,
            directoryNameEncryption: directoryNameEncryption,
            filenameEncoding: filenameEncoding,
            encryptedSuffix: encryptedSuffix,
            isEnabled: true
        )
    }

    func testStandardFilenameRoundTripBase32AndBase64() throws {
        let samples = [
            "a",
            "hello.txt",
            "我的加密视频 2026 [4K HDR].mkv",
            "日本語_한국어_emoji_🎬.mp4",
            String(repeating: "x", count: 160) + ".jpg",
        ]

        for encoding in ["base32", "base64"] {
            let profile = makeProfile(filenameEncoding: encoding)
            let engine = try XCTUnwrap(
                RcloneCryptEngine.engine(for: profile, password: "test-password-123", salt: "test-salt-456")
            )
            for sample in samples {
                let encrypted = try XCTUnwrap(engine.encryptSegment(sample), "Failed to encrypt \(sample) in \(encoding)")
                XCTAssertNotEqual(encrypted, sample)
                let decrypted = try XCTUnwrap(engine.decryptSegment(encrypted), "Failed to decrypt \(sample) in \(encoding)")
                XCTAssertEqual(decrypted, sample)
            }
        }
    }

    func testDecryptedObjectNameModesAndDirectoryToggle() throws {
        // Standard mode with directory encryption OFF leaves directory names untouched
        let noDirEnc = makeProfile(filenameEncryption: "standard", directoryNameEncryption: false)
        let engNoDir = try XCTUnwrap(RcloneCryptEngine.engine(for: noDirEnc, password: "pw", salt: "salt"))
        let encFile = try XCTUnwrap(engNoDir.encryptSegment("secret.pdf"))
        XCTAssertEqual(engNoDir.decryptedObjectName(for: encFile, isDir: false), "secret.pdf")
        XCTAssertEqual(engNoDir.decryptedObjectName(for: "PlainFolder", isDir: true), "PlainFolder")
        // Non-crypt filename falls back gracefully without crashing
        XCTAssertEqual(engNoDir.decryptedObjectName(for: "not-valid-base32!!!", isDir: false), "not-valid-base32!!!")

        // Off mode with .bin suffix and "none" suffix
        let offBin = makeProfile(filenameEncryption: "off", encryptedSuffix: ".bin")
        let engOffBin = try XCTUnwrap(RcloneCryptEngine.engine(for: offBin, password: "pw", salt: "salt"))
        XCTAssertEqual(engOffBin.decryptedObjectName(for: "movie.mp4.bin", isDir: false), "movie.mp4")
        XCTAssertEqual(engOffBin.decryptedObjectName(for: "folder.bin", isDir: true), "folder.bin")
        XCTAssertEqual(engOffBin.decryptedObjectName(for: ".bin", isDir: false), ".bin")

        let offNone = makeProfile(filenameEncryption: "off", encryptedSuffix: "none")
        let engOffNone = try XCTUnwrap(RcloneCryptEngine.engine(for: offNone, password: "pw", salt: "salt"))
        XCTAssertEqual(engOffNone.effectiveEncryptedSuffix, "")
        XCTAssertEqual(engOffNone.decryptedObjectName(for: "photo.jpg", isDir: false), "photo.jpg")
    }

    func testResolveEncryptedRemotePathMappingAndPrecedence() throws {
        let profile = makeProfile(mountPath: "/vault", remotePath: "/gdrive/encrypted")
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: "pw", salt: "salt"))

        let mapped = try XCTUnwrap(engine.resolveEncryptedRemotePath(forPath: "/vault/子目录/测试.mp4"))
        XCTAssertTrue(mapped.hasPrefix("/gdrive/encrypted/"))
        let rel = try XCTUnwrap(profile.remoteRelativePath(for: mapped))
        let parts = rel.split(separator: "/").map(String.init)
        XCTAssertEqual(parts.count, 2)
        XCTAssertEqual(engine.decryptSegment(parts[0]), "子目录")
        XCTAssertEqual(engine.decryptSegment(parts[1]), "测试.mp4")

        // Raw remote path passes through normalized untouched
        XCTAssertEqual(engine.resolveEncryptedRemotePath(forPath: mapped), mapped)
        // Unrelated path returns nil
        XCTAssertNil(engine.resolveEncryptedRemotePath(forPath: "/other/file.mp4"))

        // Overlapping prefix: mountPath more specific than remotePath "/"
        let overlap = makeProfile(mountPath: "/crypt", remotePath: "/")
        let overlapEng = try XCTUnwrap(RcloneCryptEngine.engine(for: overlap, password: "pw", salt: "salt"))
        let mappedOverlap = try XCTUnwrap(overlapEng.resolveEncryptedRemotePath(forPath: "/crypt/a.txt"))
        XCTAssertNotEqual(mappedOverlap, "/crypt/a.txt")
    }

    func testDecryptedSizeBoundaryConditions() throws {
        let profile = makeProfile()
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: "pw", salt: "salt"))

        // Too small (< 32-byte header)
        XCTAssertNil(engine.decryptedSize(encryptedSize: -1))
        XCTAssertNil(engine.decryptedSize(encryptedSize: 0))
        XCTAssertNil(engine.decryptedSize(encryptedSize: 31))

        // Empty plaintext file (exact 32-byte header)
        XCTAssertEqual(engine.decryptedSize(encryptedSize: 32), 0)

        // Incomplete first block (only tag, 0 payload bytes -> invalid per rclone spec)
        XCTAssertNil(engine.decryptedSize(encryptedSize: 33))
        XCTAssertNil(engine.decryptedSize(encryptedSize: 32 + 16))

        // 1-byte plaintext file (32 header + 16 tag + 1 byte)
        XCTAssertEqual(engine.decryptedSize(encryptedSize: 32 + 17), 1)

        // Exact 1 full 64 KiB block
        XCTAssertEqual(engine.decryptedSize(encryptedSize: Int64(32 + RcloneCryptEngine.blockSize)), Int64(RcloneCryptEngine.blockDataSize))

        // 1 full block + invalid 16-byte partial block
        XCTAssertNil(engine.decryptedSize(encryptedSize: Int64(32 + RcloneCryptEngine.blockSize + 16)))

        // 1 full block + 1 byte in block #1
        XCTAssertEqual(
            engine.decryptedSize(encryptedSize: Int64(32 + RcloneCryptEngine.blockSize + 17)),
            Int64(RcloneCryptEngine.blockDataSize + 1)
        )
    }

    func testCheckMagicAndDecryptBlockRejectInvalidInputs() throws {
        let profile = makeProfile()
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: "pw", salt: "salt"))

        var validHeader = Data("RCLONE\0\0".utf8)
        validHeader.append(Data(repeating: 0x11, count: 24))
        XCTAssertTrue(engine.checkMagic(validHeader))
        XCTAssertFalse(engine.checkMagic(Data("RCLONE\0\u{01}".utf8)))
        XCTAssertFalse(engine.checkMagic(Data("SHORT".utf8)))

        let nonce = Data(repeating: 0x22, count: 24)
        // Bad nonce length
        XCTAssertNil(engine.decryptBlock(headerNonce: Data(repeating: 0, count: 12), blockIndex: 0, ciphertext: Data(repeating: 0, count: 64)))
        // Too short ciphertext (<= 16-byte tag)
        XCTAssertNil(engine.decryptBlock(headerNonce: nonce, blockIndex: 0, ciphertext: Data(repeating: 0, count: 16)))
        // Too large ciphertext (> 65552)
        XCTAssertNil(engine.decryptBlock(headerNonce: nonce, blockIndex: 0, ciphertext: Data(repeating: 0, count: RcloneCryptEngine.blockSize + 1)))
        // Corrupted Poly1305 tag fails authentication
        XCTAssertNil(engine.decryptBlock(headerNonce: nonce, blockIndex: 0, ciphertext: Data(repeating: 0xAA, count: 128)))
    }

    func testDecryptFileRejectsBadHeaderAndCleansUpOutput() throws {
        let profile = makeProfile()
        let engine = try XCTUnwrap(RcloneCryptEngine.engine(for: profile, password: "pw", salt: "salt"))

        let tmp = FileManager.default.temporaryDirectory
        let badIn = tmp.appendingPathComponent("bad-crypt-\(UUID().uuidString).bin")
        let outURL = tmp.appendingPathComponent("bad-out-\(UUID().uuidString).dat")
        defer {
            try? FileManager.default.removeItem(at: badIn)
            try? FileManager.default.removeItem(at: outURL)
        }

        try Data(repeating: 0xFF, count: 128).write(to: badIn)
        XCTAssertThrowsError(try engine.decryptFile(from: badIn, to: outURL))
        XCTAssertFalse(FileManager.default.fileExists(atPath: outURL.path))
    }
}
