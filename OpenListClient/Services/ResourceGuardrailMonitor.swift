import Combine
import Foundation
import Network
import SwiftUI

struct ResourcePolicySnapshot: Sendable, Equatable {
    private static let prefetchDiskFloorBytes: Int64 = 256 * 1024 * 1024
    private static let lowDiskThresholdBytes: Int64 = 512 * 1024 * 1024
    private static let moderateDiskThresholdBytes: Int64 = 2 * 1024 * 1024 * 1024

    private static let unknownDiskCacheCapBytes: Int64 = 512 * 1024 * 1024
    private static let lowDiskCacheCapBytes: Int64 = 128 * 1024 * 1024
    private static let moderateDiskCacheCapBytes: Int64 = 256 * 1024 * 1024
    private static let nominalDiskCacheCapBytes: Int64 = 1024 * 1024 * 1024

    let isLowPowerMode: Bool
    let thermalState: ProcessInfo.ThermalState
    let isConstrainedNetwork: Bool
    let isExpensiveNetwork: Bool
    let isOffline: Bool
    let availableOpportunisticBytes: Int64?
    let availableImportantBytes: Int64?

    var isThermallyThrottled: Bool {
        thermalState == .serious || thermalState == .critical
    }

    var allowOpportunisticPrefetch: Bool {
        let isCriticallyLowDisk: Bool = {
            guard let freeBytes = availableOpportunisticBytes else { return false }
            return freeBytes < Self.prefetchDiskFloorBytes
        }()
        return !(isLowPowerMode
            || isThermallyThrottled
            || isConstrainedNetwork
            || isOffline
            || isCriticallyLowDisk)
    }

    var allowAggressiveGalleryPeeking: Bool {
        !(isLowPowerMode || isThermallyThrottled || isConstrainedNetwork || isOffline)
    }

    var recommendedReadAheadBlocks: UInt64 {
        if isLowPowerMode || isThermallyThrottled || isConstrainedNetwork {
            return 4
        }
        if isExpensiveNetwork {
            return 16
        }
        return 32
    }

    var recommendedPeekConcurrency: Int {
        if isLowPowerMode || isThermallyThrottled || isConstrainedNetwork {
            return 1
        }
        if isExpensiveNetwork {
            return 2
        }
        return 3
    }

    var recommendedEphemeralCacheCapBytes: Int64 {
        guard let freeBytes = availableOpportunisticBytes else {
            return Self.unknownDiskCacheCapBytes
        }
        if freeBytes < Self.lowDiskThresholdBytes {
            return Self.lowDiskCacheCapBytes
        }
        if freeBytes < Self.moderateDiskThresholdBytes {
            return Self.moderateDiskCacheCapBytes
        }
        return Self.nominalDiskCacheCapBytes
    }

    var statusSummary: String {
        let isDiskTight: Bool = {
            guard let freeBytes = availableOpportunisticBytes else { return false }
            return freeBytes < Self.moderateDiskThresholdBytes
        }()

        var constraints: [String] = []
        if isOffline {
            constraints.append("离线模式")
        }
        if isLowPowerMode {
            constraints.append("低电量模式")
        }
        if isThermallyThrottled {
            constraints.append("设备过热")
        }
        if isConstrainedNetwork {
            constraints.append("省流量网络")
        }
        if isDiskTight {
            constraints.append("磁盘空间偏紧")
        }

        if constraints.isEmpty {
            if isExpensiveNetwork {
                return "蜂窝网络（适度预读）"
            }
            return "正常（高速预读）"
        }

        if constraints == ["离线模式"] {
            return "离线模式"
        }

        if constraints == ["磁盘空间偏紧"] {
            if !allowOpportunisticPrefetch {
                return "磁盘空间偏紧（已暂停预取 · 缩减缓存上限）"
            }
            return "磁盘空间偏紧（缩减缓存上限）"
        }

        let joined = constraints.joined(separator: " · ")
        if isThermallyThrottled {
            return "\(joined)（已暂停预取）"
        }
        if isLowPowerMode || isConstrainedNetwork {
            return "\(joined)（已降速节能）"
        }
        if !allowOpportunisticPrefetch {
            return "\(joined)（已暂停预取）"
        }
        return "\(joined)（缩减缓存上限）"
    }
}

private final class LockedPolicyBox: @unchecked Sendable {
    static let shared = LockedPolicyBox()

    typealias SnapshotChangeHandler = @Sendable (ResourcePolicySnapshot) -> Void

    private struct DiskHeadroom {
        let opportunisticBytes: Int64?
        let importantBytes: Int64?
    }

    private struct ReadResult {
        let snapshot: ResourcePolicySnapshot
        let shouldTriggerDiskRefresh: Bool
    }

    private struct PendingNotification {
        let handler: SnapshotChangeHandler?
        let snapshot: ResourcePolicySnapshot
    }

    private static let diskRefreshThrottleInterval: TimeInterval = 15.0

    private let lock = NSLock()
    private let monitorQueue = DispatchQueue(
        label: "com.openlistclient.resource.net",
        qos: .utility
    )
    private let observerQueue: OperationQueue
    private let pathMonitor = NWPathMonitor()
    private var notificationObservers: [NSObjectProtocol] = []

    private var isLowPowerMode: Bool
    private var thermalState: ProcessInfo.ThermalState
    private var isConstrainedNetwork: Bool = false
    private var isExpensiveNetwork: Bool = false
    private var isOffline: Bool = false
    private var hasReceivedPathUpdate: Bool = false
    private var availableOpportunisticBytes: Int64?
    private var availableImportantBytes: Int64?
    private var lastDiskCheckUptime: TimeInterval
    private var isDiskRefreshInFlight: Bool = false
    private var current: ResourcePolicySnapshot
    private var onChange: SnapshotChangeHandler?

    private init() {
        let queue = OperationQueue()
        queue.name = "com.openlistclient.resource.notifications"
        queue.maxConcurrentOperationCount = 1
        queue.underlyingQueue = monitorQueue
        self.observerQueue = queue

        let processInfo = ProcessInfo.processInfo
        let initialLowPower = processInfo.isLowPowerModeEnabled
        let initialThermal = processInfo.thermalState
        let initialDisk = Self.queryDiskHeadroom()

        self.isLowPowerMode = initialLowPower
        self.thermalState = initialThermal
        self.availableOpportunisticBytes = initialDisk.opportunisticBytes
        self.availableImportantBytes = initialDisk.importantBytes
        self.lastDiskCheckUptime = processInfo.systemUptime
        self.current = ResourcePolicySnapshot(
            isLowPowerMode: initialLowPower,
            thermalState: initialThermal,
            isConstrainedNetwork: false,
            isExpensiveNetwork: false,
            isOffline: false,
            availableOpportunisticBytes: initialDisk.opportunisticBytes,
            availableImportantBytes: initialDisk.importantBytes
        )

        startMonitoring()
    }

    deinit {
        pathMonitor.cancel()
        let center = NotificationCenter.default
        for observer in notificationObservers {
            center.removeObserver(observer)
        }
    }

    func read() -> ResourcePolicySnapshot {
        let now = ProcessInfo.processInfo.systemUptime
        let result: ReadResult = lock.withLock {
            let needsDiskRefresh = !isDiskRefreshInFlight
                && (now - lastDiskCheckUptime >= Self.diskRefreshThrottleInterval)
            if needsDiskRefresh {
                isDiskRefreshInFlight = true
            }
            return ReadResult(
                snapshot: current,
                shouldTriggerDiskRefresh: needsDiskRefresh
            )
        }

        if result.shouldTriggerDiskRefresh {
            monitorQueue.async { [weak self] in
                self?.performBackgroundRefresh()
            }
        }
        return result.snapshot
    }

    func setOnChange(_ handler: @escaping SnapshotChangeHandler) {
        lock.withLock {
            onChange = handler
        }
    }

    func refreshNow() -> ResourcePolicySnapshot {
        let processInfo = ProcessInfo.processInfo
        let lowPower = processInfo.isLowPowerModeEnabled
        let thermal = processInfo.thermalState
        let disk = Self.queryDiskHeadroom()
        let now = processInfo.systemUptime
        let hasPath = lock.withLock { hasReceivedPathUpdate }
        let livePath: NWPath? = hasPath ? pathMonitor.currentPath : nil

        return lock.withLock {
            isLowPowerMode = lowPower
            thermalState = thermal
            if let path = livePath {
                isConstrainedNetwork = path.isConstrained
                isExpensiveNetwork = path.isExpensive
                isOffline = (path.status != .satisfied)
            }
            availableOpportunisticBytes = disk.opportunisticBytes
            availableImportantBytes = disk.importantBytes
            lastDiskCheckUptime = now
            isDiskRefreshInFlight = false
            let updated = makeSnapshotLocked()
            current = updated
            return updated
        }
    }

    private func startMonitoring() {
        pathMonitor.pathUpdateHandler = { [weak self] path in
            self?.handlePathUpdate(path)
        }
        pathMonitor.start(queue: monitorQueue)

        let center = NotificationCenter.default
        let powerObserver = center.addObserver(
            forName: .NSProcessInfoPowerStateDidChange,
            object: nil,
            queue: observerQueue
        ) { [weak self] _ in
            self?.handleSystemStateNotification()
        }
        let thermalObserver = center.addObserver(
            forName: ProcessInfo.thermalStateDidChangeNotification,
            object: nil,
            queue: observerQueue
        ) { [weak self] _ in
            self?.handleSystemStateNotification()
        }
        notificationObservers = [powerObserver, thermalObserver]
    }

    private func handlePathUpdate(_ path: NWPath) {
        let now = ProcessInfo.processInfo.systemUptime
        let shouldCheckDisk = lock.withLock {
            now - lastDiskCheckUptime >= Self.diskRefreshThrottleInterval
        }
        let diskUpdate = shouldCheckDisk ? Self.queryDiskHeadroom() : nil

        let pending: PendingNotification = lock.withLock {
            hasReceivedPathUpdate = true
            isConstrainedNetwork = path.isConstrained
            isExpensiveNetwork = path.isExpensive
            isOffline = (path.status != .satisfied)
            if let disk = diskUpdate {
                availableOpportunisticBytes = disk.opportunisticBytes
                availableImportantBytes = disk.importantBytes
                lastDiskCheckUptime = now
                isDiskRefreshInFlight = false
            }
            let updated = makeSnapshotLocked()
            if updated != current {
                current = updated
                return PendingNotification(handler: onChange, snapshot: updated)
            }
            return PendingNotification(handler: nil, snapshot: current)
        }

        pending.handler?(pending.snapshot)
    }

    private func handleSystemStateNotification() {
        let processInfo = ProcessInfo.processInfo
        let lowPower = processInfo.isLowPowerModeEnabled
        let thermal = processInfo.thermalState
        let now = processInfo.systemUptime
        let shouldCheckDisk = lock.withLock {
            now - lastDiskCheckUptime >= Self.diskRefreshThrottleInterval
        }
        let diskUpdate = shouldCheckDisk ? Self.queryDiskHeadroom() : nil

        let pending: PendingNotification = lock.withLock {
            isLowPowerMode = lowPower
            thermalState = thermal
            if let disk = diskUpdate {
                availableOpportunisticBytes = disk.opportunisticBytes
                availableImportantBytes = disk.importantBytes
                lastDiskCheckUptime = now
                isDiskRefreshInFlight = false
            }
            let updated = makeSnapshotLocked()
            if updated != current {
                current = updated
                return PendingNotification(handler: onChange, snapshot: updated)
            }
            return PendingNotification(handler: nil, snapshot: current)
        }

        pending.handler?(pending.snapshot)
    }

    private func performBackgroundRefresh() {
        let processInfo = ProcessInfo.processInfo
        let lowPower = processInfo.isLowPowerModeEnabled
        let thermal = processInfo.thermalState
        let disk = Self.queryDiskHeadroom()
        let now = processInfo.systemUptime

        let pending: PendingNotification = lock.withLock {
            isLowPowerMode = lowPower
            thermalState = thermal
            availableOpportunisticBytes = disk.opportunisticBytes
            availableImportantBytes = disk.importantBytes
            lastDiskCheckUptime = now
            isDiskRefreshInFlight = false
            let updated = makeSnapshotLocked()
            if updated != current {
                current = updated
                return PendingNotification(handler: onChange, snapshot: updated)
            }
            return PendingNotification(handler: nil, snapshot: current)
        }

        pending.handler?(pending.snapshot)
    }

    private func makeSnapshotLocked() -> ResourcePolicySnapshot {
        ResourcePolicySnapshot(
            isLowPowerMode: isLowPowerMode,
            thermalState: thermalState,
            isConstrainedNetwork: isConstrainedNetwork,
            isExpensiveNetwork: isExpensiveNetwork,
            isOffline: isOffline,
            availableOpportunisticBytes: availableOpportunisticBytes,
            availableImportantBytes: availableImportantBytes
        )
    }

    private static func queryDiskHeadroom() -> DiskHeadroom {
        let keys: Set<URLResourceKey> = [
            .volumeAvailableCapacityForOpportunisticUsageKey,
            .volumeAvailableCapacityForImportantUsageKey
        ]

        var candidateURLs: [URL] = []
        if let cachesURL = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            candidateURLs.append(cachesURL)
        }
        candidateURLs.append(URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true))
        candidateURLs.append(URL(fileURLWithPath: NSHomeDirectory(), isDirectory: true))

        for url in candidateURLs {
            if let values = try? url.resourceValues(forKeys: keys) {
                let opportunistic = values.volumeAvailableCapacityForOpportunisticUsage
                let important = values.volumeAvailableCapacityForImportantUsage
                if opportunistic != nil || important != nil {
                    return DiskHeadroom(
                        opportunisticBytes: opportunistic.map { max(0, $0) },
                        importantBytes: important.map { max(0, $0) }
                    )
                }
            }
        }

        return DiskHeadroom(opportunisticBytes: nil, importantBytes: nil)
    }
}

@MainActor
final class ResourceGuardrailMonitor: ObservableObject {
    static let shared = ResourceGuardrailMonitor()

    @Published private(set) var currentSnapshot: ResourcePolicySnapshot

    private let box: LockedPolicyBox

    private init() {
        let box = LockedPolicyBox.shared
        self.box = box
        self.currentSnapshot = box.read()
        box.setOnChange { [weak self] newSnapshot in
            guard let monitor = self else { return }
            Task { @MainActor in
                monitor.applySnapshot(newSnapshot)
            }
        }
        let latest = box.read()
        if self.currentSnapshot != latest {
            self.currentSnapshot = latest
        }
    }

    nonisolated static func currentPolicy() -> ResourcePolicySnapshot {
        LockedPolicyBox.shared.read()
    }

    nonisolated func snapshot() -> ResourcePolicySnapshot {
        box.read()
    }

    func refreshNow() {
        let updated = box.refreshNow()
        applySnapshot(updated)
    }

    private func applySnapshot(_ snapshot: ResourcePolicySnapshot) {
        if currentSnapshot != snapshot {
            currentSnapshot = snapshot
        }
    }
}
