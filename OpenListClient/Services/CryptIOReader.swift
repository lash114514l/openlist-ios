import Foundation
import AetherEngine

/// Direct `AetherEngine` `IOReader` over `CryptFileSession` (zero `127.0.0.1` HTTP loopback overhead).
///
/// Primary playback readers (`isPrimary == true`) read synchronously from `ProgressiveCryptStream`
/// on FFmpeg's dedicated I/O thread with zero `Task.detached` / Swift actor hops, while independent
/// side readers (`makeIndependentReader()`, `isPrimary == false`) peek shared RAM first and isolate
/// misses to bounded <= 256 KiB fetches so embedded subtitles never disrupt the primary TCP stream.
final class CryptIOReader: IOReader, @unchecked Sendable {
    private static let avSeekSize: Int32 = 0x10000  // AVSEEK_SIZE (65536)
    private static let avSeekForce: Int32 = 0x20000 // AVSEEK_FORCE (131072)

    private final class OnceSemaphore: @unchecked Sendable {
        private let lock = NSLock()
        private let sem = DispatchSemaphore(value: 0)
        private var signaled = false

        func signalOnce() {
            lock.lock()
            let shouldSignal = !signaled
            signaled = true
            lock.unlock()
            if shouldSignal {
                sem.signal()
            }
        }

        func wait(timeout: DispatchTime) -> DispatchTimeoutResult {
            sem.wait(timeout: timeout)
        }
    }

    private let session: CryptFileSession
    private let primaryStream: ProgressiveCryptStream?
    private let isPrimary: Bool
    private let totalSize: Int64
    private let lock = NSLock()
    private var cursor: Int64 = 0
    private var activeTask: Task<Void, Never>?
    private var activeWaiter: OnceSemaphore?
    private var activeReadCancelled: Bool = false
    private var isClosed: Bool = false
    private var readGeneration: Int = 0

    init(
        session: CryptFileSession,
        plaintextSize: Int64,
        primaryStream: ProgressiveCryptStream? = nil,
        isPrimary: Bool = true
    ) {
        self.session = session
        self.primaryStream = isPrimary ? primaryStream : nil
        self.isPrimary = isPrimary
        self.totalSize = max(0, plaintextSize)
    }

    var discImageProbeEnabled: Bool { false }

    func read(_ buffer: UnsafeMutablePointer<UInt8>?, size: Int32) -> Int32 {
        guard let buffer, size > 0 else { return -1 }

        // Capture interrupt epoch BEFORE taking `lock` so a concurrent `cancel()`/`close()`
        // calling `primaryStream?.interruptWaiters()` cannot suffer a lost wakeup.
        let capturedInterruptEpoch = primaryStream?.currentInterruptEpoch()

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

        // Zero-actor-hop fast path for primary sequential streaming playback.
        if isPrimary, let stream = primaryStream {
            do {
                let data = try stream.readSync(
                    offset: start,
                    maxLength: Int(size),
                    allowPartial: true,
                    timeout: 45,
                    interruptEpoch: capturedInterruptEpoch,
                    shouldCancel: { [weak self] in
                        guard let self else { return true }
                        self.lock.lock()
                        let cancelled = self.isClosed || self.activeReadCancelled || self.readGeneration != gen
                        self.lock.unlock()
                        return cancelled
                    }
                )
                if data.isEmpty { return 0 }

                let copyCount = min(Int(size), data.count)
                data.withUnsafeBytes { raw in
                    guard let src = raw.baseAddress else { return }
                    memcpy(buffer, src, copyCount)
                }

                lock.lock()
                let stillValid = !isClosed && !activeReadCancelled && readGeneration == gen
                if stillValid {
                    cursor = start + Int64(copyCount)
                }
                lock.unlock()
                return stillValid ? Int32(copyCount) : -1
            } catch is CancellationError {
                return -1
            } catch {
                lock.lock()
                let wasCancelled = isClosed || activeReadCancelled || readGeneration != gen
                lock.unlock()
                if !wasCancelled {
                    AppLogger.shared.error("CryptIO", "primary read(\(start)..\(endInclusive)) failed: \(error.localizedDescription)")
                }
                return -1
            }
        }

        // Fallback path for independent side readers (`isPrimary == false`) or 100% disk-cached offline files.
        final class ResultBox: @unchecked Sendable {
            var data: Data?
            var error: Error?
        }
        let box = ResultBox()
        let waiter = OnceSemaphore()
        let primaryFlag = isPrimary

        let task = Task.detached(priority: .userInitiated) { [session] in
            defer { waiter.signalOnce() }
            do {
                let chunk = try await session.readDecryptedRange(
                    start: start,
                    endInclusive: endInclusive,
                    isPrimary: primaryFlag
                )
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
            activeWaiter = waiter
        }
        lock.unlock()
        if cancelledBeforeStart {
            task.cancel()
            return -1
        }

        let waitResult = waiter.wait(timeout: .now() + 45)
        if waitResult == .timedOut {
            task.cancel()
        }

        lock.lock()
        let wasCancelled = isClosed || activeReadCancelled || readGeneration != gen
        if readGeneration == gen {
            activeTask = nil
            activeWaiter = nil
        }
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
        let stillValid = !isClosed && !activeReadCancelled && readGeneration == gen
        if stillValid {
            cursor = start + Int64(copyCount)
        }
        lock.unlock()
        return stillValid ? Int32(copyCount) : -1
    }

    func seek(offset: Int64, whence: Int32) -> Int64 {
        if (whence & Self.avSeekSize) != 0 {
            return totalSize
        }
        let baseWhence = whence & ~Self.avSeekForce

        lock.lock()
        defer { lock.unlock() }

        let target: Int64
        switch baseWhence {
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
        readGeneration += 1
        cursor = min(target, totalSize)
        return cursor
    }

    func cancel() {
        lock.lock()
        readGeneration += 1
        activeReadCancelled = true
        let task = activeTask
        let waiter = activeWaiter
        activeTask = nil
        activeWaiter = nil
        lock.unlock()
        primaryStream?.interruptWaiters()
        task?.cancel()
        waiter?.signalOnce()
    }

    func close() {
        // Intentionally do NOT invalidate `session` or close `primaryStream`: AetherEngine reuses
        // the reader on in-place rebuilds and calls `close()` per independent cursor.
        // `AetherPlayerController` owns `session.invalidate()` on teardown / item switch.
        lock.lock()
        isClosed = true
        readGeneration += 1
        activeReadCancelled = true
        let task = activeTask
        let waiter = activeWaiter
        activeTask = nil
        activeWaiter = nil
        lock.unlock()
        primaryStream?.interruptWaiters()
        task?.cancel()
        waiter?.signalOnce()
    }

    func makeIndependentReader() -> IOReader? {
        CryptIOReader(
            session: session,
            plaintextSize: totalSize,
            primaryStream: nil,
            isPrimary: false
        )
    }
}
