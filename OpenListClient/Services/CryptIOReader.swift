import Foundation
import AetherEngine

/// Direct `AetherEngine` `IOReader` over `CryptFileSession` (zero `127.0.0.1` HTTP loopback overhead).
///
/// Shares the underlying `CryptFileSession` actor across primary and independent readers
/// (`makeIndependentReader()`), unlocking embedded subtitle extraction and scrub previews on
/// encrypted Google Drive files while keeping a single 16 MB decrypted block cache and automatic
/// ephemeral Bearer token refresh.
final class CryptIOReader: IOReader, @unchecked Sendable {
    private static let avSeekSize: Int32 = 0x10000 // AVSEEK_SIZE (65536)

    private let session: CryptFileSession
    private let totalSize: Int64
    private let lock = NSLock()
    private var cursor: Int64 = 0
    private var activeTask: Task<Void, Never>?
    private var activeReadCancelled: Bool = false
    private var isClosed: Bool = false
    private var readGeneration: Int = 0

    init(session: CryptFileSession, plaintextSize: Int64) {
        self.session = session
        self.totalSize = max(0, plaintextSize)
    }

    var discImageProbeEnabled: Bool { false }

    func read(_ buffer: UnsafeMutablePointer<UInt8>?, size: Int32) -> Int32 {
        guard let buffer, size > 0 else { return -1 }

        lock.lock()
        if isClosed {
            lock.unlock()
            return -1
        }
        let start = cursor
        readGeneration += 1
        let gen = readGeneration
        activeReadCancelled = false
        lock.unlock()

        guard start < totalSize else { return 0 } // EOF
        let endInclusive = min(totalSize - 1, start + Int64(size) - 1)

        final class ResultBox: @unchecked Sendable {
            var data: Data?
            var error: Error?
        }
        let box = ResultBox()
        let sem = DispatchSemaphore(value: 0)

        let task = Task.detached(priority: .userInitiated) { [session] in
            defer { sem.signal() }
            do {
                let chunk = try await session.readDecryptedRange(start: start, endInclusive: endInclusive)
                box.data = chunk
            } catch {
                box.error = error
            }
        }

        var cancelledBeforeStart = false
        lock.lock()
        if isClosed || activeReadCancelled || readGeneration != gen {
            cancelledBeforeStart = true
        } else {
            activeTask = task
        }
        lock.unlock()
        if cancelledBeforeStart {
            task.cancel()
            _ = sem.wait(timeout: .now() + 2)
            return -1
        }

        let waitResult = sem.wait(timeout: .now() + 45)
        if waitResult == .timedOut {
            task.cancel()
            // Wait briefly for the cancelled task to finish signaling before releasing state.
            _ = sem.wait(timeout: .now() + 2)
        }

        lock.lock()
        let wasCancelled = isClosed || activeReadCancelled || readGeneration != gen
        if readGeneration == gen { activeTask = nil }
        lock.unlock()

        if wasCancelled || waitResult == .timedOut {
            return -1
        }
        if let error = box.error {
            if !(error is CancellationError) {
                AppLogger.shared.error("CryptIO", "read(\(start)..\(endInclusive)) failed: \(error.localizedDescription)")
            }
            return -1
        }
        guard let data = box.data else { return -1 }
        if data.isEmpty { return 0 }

        let copyCount = min(Int(size), data.count)
        data.withUnsafeBytes { raw in
            guard let src = raw.baseAddress else { return }
            memcpy(buffer, src, copyCount)
        }

        lock.lock()
        cursor = start + Int64(copyCount)
        lock.unlock()
        return Int32(copyCount)
    }

    func seek(offset: Int64, whence: Int32) -> Int64 {
        if whence == Self.avSeekSize {
            return totalSize
        }

        lock.lock()
        defer { lock.unlock() }

        let target: Int64
        switch whence {
        case SEEK_SET:
            target = offset
        case SEEK_CUR:
            target = cursor + offset
        case SEEK_END:
            target = totalSize + offset
        default:
            return -1
        }
        guard target >= 0 else { return -1 }
        cursor = min(target, totalSize)
        return cursor
    }

    func cancel() {
        lock.lock()
        readGeneration += 1
        activeReadCancelled = true
        let task = activeTask
        activeTask = nil
        lock.unlock()
        task?.cancel()
    }

    func close() {
        // Intentionally do NOT invalidate `session`: AetherEngine reuses the reader on in-place
        // rebuilds and calls `close()` per independent cursor. `AetherPlayerController` owns
        // `session.invalidate()` on teardown / item switch.
        lock.lock()
        isClosed = true
        readGeneration += 1
        activeReadCancelled = true
        let task = activeTask
        activeTask = nil
        lock.unlock()
        task?.cancel()
    }

    func makeIndependentReader() -> IOReader? {
        CryptIOReader(session: session, plaintextSize: totalSize)
    }
}
