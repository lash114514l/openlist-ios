import Foundation
import XCTest

/// Unit and integration tests covering `BlockBitmask`, `CiphertextBlockStore`,
/// `EncryptedVaultIndex`, and `ResourcePolicySnapshot` guardrails.
final class VaultCacheAndGuardrailTests: XCTestCase {
    func testBlockBitmaskBoundariesAndMissingRanges() {
        // 0 blocks
        let empty = BlockBitmask(totalBlocks: 0)
        XCTAssertTrue(empty.isComplete)
        XCTAssertEqual(empty.presentCount, 0)
        XCTAssertTrue(empty.missingBlockRanges().isEmpty)

        // Non-byte-aligned count (11 blocks -> 2 bytes, top 5 bits masked)
        var mask = BlockBitmask(totalBlocks: 11, bytes: Data([0x00, 0xFF]))
        XCTAssertEqual(mask.presentCount, 3, "Trailing unused bits above totalBlocks must be masked out")
        XCTAssertTrue(mask.contains(8))
        XCTAssertTrue(mask.contains(9))
        XCTAssertTrue(mask.contains(10))
        XCTAssertFalse(mask.contains(11))

        // Sparse pattern: mark 0, 1, 5 present -> missing [2..4], [6..7]
        mask.markPresent(0)
        mask.markPresent(1)
        mask.markPresent(5)
        let missing = mask.missingBlockRanges()
        XCTAssertEqual(missing.count, 2)
        XCTAssertEqual(missing[0].0, 2)
        XCTAssertEqual(missing[0].1, 4)
        XCTAssertEqual(missing[1].0, 6)
        XCTAssertEqual(missing[1].1, 7)

        // Fill remaining blocks
        for b in [UInt64(2), 3, 4, 6, 7] {
            mask.markPresent(b)
        }
        XCTAssertTrue(mask.isComplete)
        XCTAssertEqual(mask.presentCount, 11)
        XCTAssertTrue(mask.missingBlockRanges().isEmpty)
    }

    func testCiphertextBlockStoreWriteReadAndHeaderReset() async {
        let baseURL = URL(string: "https://example.test")!
        let remotePath = "/crypt/test-\(UUID().uuidString).bin"
        let key = CiphertextBlockStore.fileKey(serverBase: baseURL, remoteEncryptedPath: remotePath)
        let store = CiphertextBlockStore.shared
        defer {
            Task { await store.purgeFile(fileKey: key) }
        }

        var headerA = Data("RCLONE\0\0".utf8)
        headerA.append(Data(repeating: 0x11, count: 24))
        let block0 = Data(repeating: 0x22, count: RcloneCryptEngine.blockSize)
        let block1 = Data(repeating: 0x33, count: 1024 + RcloneCryptEngine.blockHeaderSize)
        let encSize = Int64(RcloneCryptEngine.fileHeaderSize + block0.count + block1.count)
        let ptSize = Int64(RcloneCryptEngine.blockDataSize + 1024)

        await store.saveHeader(fileKey: key, header32: headerA, encryptedSize: encSize, plaintextSize: ptSize)
        await store.writeCiphertextBlocks(
            fileKey: key,
            blocks: [0: block0, 1: block1],
            encryptedSize: encSize,
            header32: headerA,
            plaintextSize: ptSize
        )

        let readBack = await store.readCiphertextBlocks(fileKey: key, indices: [0, 1])
        XCTAssertEqual(readBack[0], block0)
        XCTAssertEqual(readBack[1], block1)

        let meta = await store.loadMeta(for: key)
        XCTAssertEqual(meta?.isComplete, true)

        // Changing header32 must invalidate prior cached blocks safely
        var headerB = Data("RCLONE\0\0".utf8)
        headerB.append(Data(repeating: 0x99, count: 24))
        await store.saveHeader(fileKey: key, header32: headerB, encryptedSize: encSize, plaintextSize: ptSize)
        let metaAfterReset = await store.loadMeta(for: key)
        XCTAssertEqual(metaAfterReset?.bitmask.presentCount, 0)
        let emptyRead = await store.readCiphertextBlocks(fileKey: key, indices: [0, 1])
        XCTAssertTrue(emptyRead.isEmpty)

        await store.purgeFile(fileKey: key)
        let purgedMeta = await store.loadMeta(for: key)
        XCTAssertNil(purgedMeta)
    }

    func testEncryptedVaultIndexSearchSubtreeAndLockReload() async {
        let serverID = UUID()
        let profile = CryptProfile(
            id: UUID(),
            serverID: serverID,
            mountPath: "/vault",
            remotePath: "/remote/enc",
            isEnabled: true
        )
        let cred = VaultProfileCredential(password: "vault-pass-\(UUID().uuidString)", salt: "vault-salt")
        let index = EncryptedVaultIndex.shared
        defer {
            Task { await index.clearProfile(profileID: profile.id) }
        }

        let dirA = "/remote/enc/subA"
        let dirB = "/remote/enc/subB"
        let now = Date()

        await index.indexDirectory(
            serverID: serverID,
            profile: profile,
            password: cred.password,
            salt: cred.salt,
            directoryPath: dirA,
            objects: [
                OpenListObject(name: "旅行纪录片 2026.mkv", size: 1024 * 1024, isDir: false, modified: now, type: 2),
                OpenListObject(name: "封面.jpg", size: 20480, isDir: false, modified: now, type: 5),
            ]
        )
        await index.indexDirectory(
            serverID: serverID,
            profile: profile,
            password: cred.password,
            salt: cred.salt,
            directoryPath: dirB,
            objects: [
                OpenListObject(name: "旅行照片 2026.png", size: 40960, isDir: false, modified: now, type: 5),
            ]
        )

        // Multi-token Chinese search across both directories
        let allHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: cred],
            keyword: "旅行 2026",
            filter: .all,
            subtreePrefix: nil
        )
        XCTAssertEqual(allHits.count, 2)

        // Subtree-scoped search isolates dirA
        let subHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: cred],
            keyword: "旅行",
            filter: .video,
            subtreePrefix: dirA
        )
        XCTAssertEqual(subHits.count, 1)
        XCTAssertEqual(subHits.first?.name, "旅行纪录片 2026.mkv")

        // Flush + scrub RAM cache, then verify transparent encrypted reload from disk
        await index.lockMemoryCache()

        // Wrong password must fail decryption and return empty
        let wrongCred = VaultProfileCredential(password: "wrong-password", salt: cred.salt)
        let wrongHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: wrongCred],
            keyword: "旅行",
            filter: .all,
            subtreePrefix: nil
        )
        XCTAssertTrue(wrongHits.isEmpty)

        // Correct password reloads encrypted index transparently
        let reloadedHits = await index.search(
            serverID: serverID,
            profiles: [profile],
            credentials: [profile.id: cred],
            keyword: "旅行",
            filter: .all,
            subtreePrefix: nil
        )
        XCTAssertEqual(reloadedHits.count, 2)

        await index.clearProfile(profileID: profile.id)
    }

    func testResourcePolicySnapshotMatrix() {
        let nominal = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: Int64(10) * 1024 * 1024 * 1024,
            availableImportantBytes: Int64(10) * 1024 * 1024 * 1024
        )
        XCTAssertTrue(nominal.allowOpportunisticPrefetch)
        XCTAssertEqual(nominal.recommendedReadAheadBlocks, 32)
        XCTAssertEqual(nominal.recommendedPeekConcurrency, 3)

        let cellular = ResourcePolicySnapshot(
            isLowPowerMode: false,
            thermalState: .nominal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: true,
            isOffline: false,
            availableOpportunisticBytes: Int64(10) * 1024 * 1024 * 1024,
            availableImportantBytes: Int64(10) * 1024 * 1024 * 1024
        )
        XCTAssertTrue(cellular.allowOpportunisticPrefetch)
        XCTAssertEqual(cellular.recommendedReadAheadBlocks, 16)
        XCTAssertEqual(cellular.recommendedPeekConcurrency, 2)

        let throttled = ResourcePolicySnapshot(
            isLowPowerMode: true,
            thermalState: .serious,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: Int64(100) * 1024 * 1024,
            availableImportantBytes: Int64(100) * 1024 * 1024
        )
        XCTAssertFalse(throttled.allowOpportunisticPrefetch)
        XCTAssertFalse(throttled.allowAggressiveGalleryPeeking)
        XCTAssertEqual(throttled.recommendedReadAheadBlocks, 4)
        XCTAssertEqual(throttled.recommendedPeekConcurrency, 1)
        XCTAssertEqual(throttled.recommendedEphemeralCacheCapBytes, 128 * 1024 * 1024)
    }
}
