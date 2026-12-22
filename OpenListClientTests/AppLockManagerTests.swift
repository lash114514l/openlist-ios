import Combine
import Foundation
import XCTest

/// Regression suite verifying `AppLockManager` encrypted-directory presence tracking:
/// 1. Pushing/popping nested encrypted subdirectories must NEVER emit `objectWillChange`
///    (preventing root `ContentView` / `NavigationStack` mid-transition invalidation).
/// 2. Parent `.onDisappear` after child `.onAppear` must NEVER clobber `isViewingEncryptedContent`
///    to `false` while inside an encrypted subdirectory.
@MainActor
final class AppLockManagerTests: XCTestCase {
    private var tokensToClean: [UUID] = []

    override func tearDown() {
        for token in tokensToClean {
            AppLockManager.shared.setEncryptedContentActive(false, token: token)
        }
        tokensToClean.removeAll()
        super.tearDown()
    }

    func testNestedEncryptedSubdirectoryPushPopEmitsZeroObjectWillChangeAndPreservesState() {
        let manager = AppLockManager.shared
        let rootCryptToken = UUID()
        let subDirToken1 = UUID()
        let subDirToken2 = UUID()
        tokensToClean = [rootCryptToken, subDirToken1, subDirToken2]

        var publishCount = 0
        let cancellable = manager.objectWillChange.sink { _ in
            publishCount += 1
        }
        defer { cancellable.cancel() }

        XCTAssertFalse(manager.isViewingEncryptedContent)

        // 1. Enter encrypted root directory A
        manager.setEncryptedContentActive(true, token: rootCryptToken)
        XCTAssertTrue(manager.isViewingEncryptedContent)
        XCTAssertEqual(publishCount, 0)

        // 2. Push encrypted subdirectory B: child B onAppear runs before parent A onDisappear
        manager.setEncryptedContentActive(true, token: subDirToken1)
        XCTAssertTrue(manager.isViewingEncryptedContent)
        manager.setEncryptedContentActive(false, token: rootCryptToken)
        XCTAssertTrue(manager.isViewingEncryptedContent, "Parent onDisappear must not clear privacy flag while child B is active")
        XCTAssertEqual(publishCount, 0)

        // 3. Push deeper encrypted subdirectory C
        manager.setEncryptedContentActive(true, token: subDirToken2)
        manager.setEncryptedContentActive(false, token: subDirToken1)
        XCTAssertTrue(manager.isViewingEncryptedContent)
        XCTAssertEqual(publishCount, 0)

        // 4. Pop C -> B -> A -> plaintext root
        manager.setEncryptedContentActive(true, token: subDirToken1)
        manager.setEncryptedContentActive(false, token: subDirToken2)
        XCTAssertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(true, token: rootCryptToken)
        manager.setEncryptedContentActive(false, token: subDirToken1)
        XCTAssertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, token: rootCryptToken)
        XCTAssertFalse(manager.isViewingEncryptedContent)
        XCTAssertEqual(publishCount, 0, "Tracking encrypted view presence must never broadcast objectWillChange to root ContentView")
    }

    func testIdempotentTokenInsertionAndRemoval() {
        let manager = AppLockManager.shared
        let token = UUID()
        tokensToClean = [token]

        manager.setEncryptedContentActive(false, token: token)
        XCTAssertFalse(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(true, token: token)
        manager.setEncryptedContentActive(true, token: token)
        XCTAssertTrue(manager.isViewingEncryptedContent)

        manager.setEncryptedContentActive(false, token: token)
        XCTAssertFalse(manager.isViewingEncryptedContent)
    }
}
