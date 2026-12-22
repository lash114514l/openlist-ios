import Foundation

actor AsyncSemaphore {
    private final class WaiterBox: @unchecked Sendable {
        let id = UUID()
        private let lock = NSLock()
        private var cancelled = false
        private var done = false

        func markCancelled() -> Bool {
            lock.lock()
            cancelled = true
            let shouldNotify = !done
            lock.unlock()
            return shouldNotify
        }

        func tryMarkDoneIfNotCancelled() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            if cancelled {
                done = true
                return false
            }
            done = true
            return true
        }

        func isCancelledOrMarkDoneIfCancelled() -> Bool {
            lock.lock()
            defer { lock.unlock() }
            if cancelled {
                done = true
                return true
            }
            return false
        }

        func markDone() {
            lock.lock()
            done = true
            lock.unlock()
        }
    }

    private struct Waiter {
        let id: UUID
        let box: WaiterBox?
        let continuation: CheckedContinuation<Bool, Never>
    }

    private var permits: Int
    private var waiters: [Waiter] = []

    init(value: Int) {
        self.permits = max(1, value)
    }

    func acquire() async {
        if permits > 0 {
            permits -= 1
            return
        }
        let id = UUID()
        _ = await withCheckedContinuation { continuation in
            waiters.append(Waiter(id: id, box: nil, continuation: continuation))
        }
    }

    /// Acquires a permit unless the calling task is cancelled before receiving one.
    /// Returns `true` only when a permit was acquired and must later be balanced by `release()`.
    nonisolated func acquireCancellable() async -> Bool {
        if Task.isCancelled { return false }
        let box = WaiterBox()
        return await withTaskCancellationHandler {
            await self.acquireOrEnqueue(box: box)
        } onCancel: {
            if box.markCancelled() {
                Task { await self.cancelWaiter(id: box.id) }
            }
        }
    }

    private func acquireOrEnqueue(box: WaiterBox) async -> Bool {
        if Task.isCancelled {
            box.markDone()
            return false
        }
        if permits > 0 {
            if box.tryMarkDoneIfNotCancelled() {
                permits -= 1
                return true
            }
            return false
        }
        return await withCheckedContinuation { continuation in
            if box.isCancelledOrMarkDoneIfCancelled() || Task.isCancelled {
                box.markDone()
                continuation.resume(returning: false)
            } else {
                waiters.append(Waiter(id: box.id, box: box, continuation: continuation))
            }
        }
    }

    private func cancelWaiter(id: UUID) {
        guard let idx = waiters.firstIndex(where: { $0.id == id }) else { return }
        let entry = waiters.remove(at: idx)
        entry.box?.markDone()
        entry.continuation.resume(returning: false)
    }

    func release() {
        if !waiters.isEmpty {
            let next = waiters.removeFirst()
            next.box?.markDone()
            next.continuation.resume(returning: true)
        } else {
            permits += 1
        }
    }

    nonisolated func withPermit<T>(_ operation: () async throws -> T) async rethrows -> T {
        await acquire()
        do {
            let result = try await operation()
            await release()
            return result
        } catch {
            await release()
            throw error
        }
    }

    nonisolated func withPermitIfActive<T>(_ operation: () async -> T?) async -> T? {
        guard await acquireCancellable() else { return nil }
        if Task.isCancelled {
            await release()
            return nil
        }
        let result = await operation()
        await release()
        return result
    }
}
