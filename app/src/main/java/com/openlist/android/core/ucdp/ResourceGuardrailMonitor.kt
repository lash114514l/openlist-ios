package com.openlist.android.core.ucdp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import com.openlist.android.core.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable snapshot of device power, thermal, network, and disk-headroom guardrails
 * governing UCDP prefetching, gallery peeking, and ephemeral cache sizing.
 */
data class ResourcePolicySnapshot(
    val isLowPowerMode: Boolean = false,
    val isThermallyThrottled: Boolean = false,
    val isConstrainedNetwork: Boolean = false,
    val isExpensiveNetwork: Boolean = false,
    val isOffline: Boolean = false,
    val availableOpportunisticBytes: Long = DEFAULT_OPPORTUNISTIC_BYTES,
) {
    val isThrottled: Boolean
        get() = isLowPowerMode || isThermallyThrottled || isConstrainedNetwork

    val allowOpportunisticPrefetch: Boolean
        get() = !isOffline &&
            !isThrottled &&
            (availableOpportunisticBytes < 0L || availableOpportunisticBytes >= MIN_PREFETCH_HEADROOM_BYTES)

    val allowAggressiveGalleryPeeking: Boolean
        get() = !isOffline && !isThrottled

    val recommendedReadAheadBlocks: Int
        get() = when {
            isThrottled -> 4
            isExpensiveNetwork -> 16
            else -> 32
        }

    val recommendedPeekConcurrency: Int
        get() = when {
            isThrottled -> 1
            isExpensiveNetwork -> 2
            else -> 3
        }

    val recommendedEphemeralCacheCapBytes: Long
        get() = when {
            availableOpportunisticBytes < 0L -> 512L * 1024L * 1024L
            availableOpportunisticBytes < 512L * 1024L * 1024L -> 128L * 1024L * 1024L
            availableOpportunisticBytes < 2L * 1024L * 1024L * 1024L -> 256L * 1024L * 1024L
            else -> 1024L * 1024L * 1024L
        }

    val summaryLabel: String
        get() = when {
            isOffline -> "离线模式"
            isThrottled -> "省电/温控限流（预读 256 KiB）"
            isExpensiveNetwork -> "流量计费模式（预读 1 MiB）"
            else -> "正常（预读 2 MiB · 3 并发）"
        }

    companion object {
        const val UNAVAILABLE_BYTES: Long = -1L
        const val DEFAULT_OPPORTUNISTIC_BYTES: Long = 2L * 1024L * 1024L * 1024L
        const val MIN_PREFETCH_HEADROOM_BYTES: Long = 256L * 1024L * 1024L
    }
}

/**
 * Observes Android power, thermal, connectivity, and free-disk guardrails without ever blocking
 * the caller thread on `StatFs`. Fully usable on plain JVM when [context] is `null`.
 */
class ResourceGuardrailMonitor(
    private val context: Context? = null,
    private val diskProbeDir: File? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _policy = MutableStateFlow(ResourcePolicySnapshot())
    val policy: StateFlow<ResourcePolicySnapshot> = _policy.asStateFlow()

    private val cachedAvailableBytes = AtomicLong(ResourcePolicySnapshot.DEFAULT_OPPORTUNISTIC_BYTES)
    private val lastDiskProbeMs = AtomicLong(0L)
    private val diskProbeInFlight = AtomicBoolean(false)
    private val testOverrideActive = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var thermalListener: Any? = null

    init {
        if (context != null || diskProbeDir != null) {
            refreshNow()
        }
        if (context != null) {
            registerSystemCallbacks(context.applicationContext ?: context)
        }
    }

    /**
     * Returns the latest [ResourcePolicySnapshot] immediately without blocking on disk I/O.
     * Triggers an asynchronous off-main-thread disk-space refresh when cached disk data is
     * older than 15 seconds.
     */
    fun currentPolicy(): ResourcePolicySnapshot {
        if (!testOverrideActive.get() && !closed.get()) {
            maybeScheduleAsyncDiskProbe(force = false)
        }
        return _policy.value
    }

    /**
     * Refreshes power, thermal, and network states immediately and triggers an asynchronous
     * `StatFs` probe off the main thread.
     */
    fun refreshNow() {
        if (closed.get()) return
        testOverrideActive.set(false)
        val appContext = context?.applicationContext ?: context

        var isLowPower = false
        var isThermal = false
        var isConstrained = false
        var isExpensive = false
        var isOffline = false

        if (appContext != null) {
            runCatching {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    isLowPower = pm.isPowerSaveMode
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        isThermal = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
                    }
                }
            }.onFailure { ex ->
                AppLogger.d("Guardrail", "PowerManager probe unavailable: ${ex.message}")
            }

            runCatching {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    val activeNetwork = cm.activeNetwork
                    val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
                    isOffline = activeNetwork == null ||
                        caps == null ||
                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

                    val bgRestricted =
                        cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
                    val congested = !isOffline &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        caps != null &&
                        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED)
                    isConstrained = bgRestricted || congested

                    val metered = cm.isActiveNetworkMetered ||
                        (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                    isExpensive = !isOffline && metered
                }
            }.onFailure { ex ->
                AppLogger.d("Guardrail", "ConnectivityManager probe unavailable: ${ex.message}")
            }
        }

        _policy.value = ResourcePolicySnapshot(
            isLowPowerMode = isLowPower,
            isThermallyThrottled = isThermal,
            isConstrainedNetwork = isConstrained,
            isExpensiveNetwork = isExpensive,
            isOffline = isOffline,
            availableOpportunisticBytes = cachedAvailableBytes.get(),
        )

        maybeScheduleAsyncDiskProbe(force = true)
    }

    /**
     * Injects a deterministic [ResourcePolicySnapshot] for unit tests and suppresses
     * background disk-probe overwrites until [refreshNow] is called.
     */
    fun updateSnapshotForTest(snapshot: ResourcePolicySnapshot) {
        testOverrideActive.set(true)
        cachedAvailableBytes.set(snapshot.availableOpportunisticBytes)
        lastDiskProbeMs.set(System.currentTimeMillis())
        _policy.value = snapshot
    }

    /**
     * Unregisters active network/thermal observers and cancels background disk probes.
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val appContext = context?.applicationContext ?: context
        if (appContext != null) {
            networkCallback?.let { cb ->
                runCatching {
                    val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    cm?.unregisterNetworkCallback(cb)
                }
            }
            networkCallback = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                (thermalListener as? PowerManager.OnThermalStatusChangedListener)?.let { listener ->
                    runCatching {
                        val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        pm?.removeThermalStatusListener(listener)
                    }
                }
            }
            thermalListener = null
        }
        scope.cancel()
    }

    private fun registerSystemCallbacks(appContext: Context) {
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (!testOverrideActive.get()) refreshNow()
                    }

                    override fun onLost(network: Network) {
                        if (!testOverrideActive.get()) refreshNow()
                    }

                    override fun onCapabilitiesChanged(
                        network: Network,
                        networkCapabilities: NetworkCapabilities,
                    ) {
                        if (!testOverrideActive.get()) refreshNow()
                    }
                }
                cm.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            }
        }.onFailure { ex ->
            AppLogger.d("Guardrail", "Default network callback registration skipped: ${ex.message}")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    val listener = PowerManager.OnThermalStatusChangedListener {
                        if (!testOverrideActive.get()) refreshNow()
                    }
                    pm.addThermalStatusListener(listener)
                    thermalListener = listener
                }
            }.onFailure { ex ->
                AppLogger.d("Guardrail", "Thermal listener registration skipped: ${ex.message}")
            }
        }
    }

    private fun resolveProbeDir(): File? {
        if (diskProbeDir != null) return diskProbeDir
        val appContext = context?.applicationContext ?: context ?: return null
        return runCatching { appContext.cacheDir ?: appContext.filesDir }.getOrNull()
    }

    private fun maybeScheduleAsyncDiskProbe(force: Boolean) {
        val dir = resolveProbeDir() ?: return
        val now = System.currentTimeMillis()
        val last = lastDiskProbeMs.get()
        if (!force && last > 0L && (now - last) <= DISK_PROBE_STALE_MS) {
            return
        }
        if (!diskProbeInFlight.compareAndSet(false, true)) {
            return
        }
        scope.launch {
            try {
                val available = probeAvailableBytes(dir)
                if (available >= 0L) {
                    cachedAvailableBytes.set(available)
                    lastDiskProbeMs.set(System.currentTimeMillis())
                    if (!testOverrideActive.get()) {
                        val current = _policy.value
                        if (current.availableOpportunisticBytes != available) {
                            _policy.value = current.copy(availableOpportunisticBytes = available)
                        }
                    }
                } else if (lastDiskProbeMs.get() == 0L) {
                    cachedAvailableBytes.set(ResourcePolicySnapshot.UNAVAILABLE_BYTES)
                    if (!testOverrideActive.get()) {
                        val current = _policy.value
                        if (current.availableOpportunisticBytes != ResourcePolicySnapshot.UNAVAILABLE_BYTES) {
                            _policy.value = current.copy(
                                availableOpportunisticBytes = ResourcePolicySnapshot.UNAVAILABLE_BYTES,
                            )
                        }
                    }
                }
            } finally {
                diskProbeInFlight.set(false)
            }
        }
    }

    private fun probeAvailableBytes(dir: File): Long {
        val target = if (dir.exists()) dir else (dir.parentFile ?: dir)
        val statFsBytes = try {
            val statFs = StatFs(target.path)
            // Guard against JVM unit-test stubs (isReturnDefaultValues = true) where totalBytes == 0L.
            if (statFs.totalBytes > 0L) {
                maxOf(0L, statFs.availableBytes)
            } else {
                ResourcePolicySnapshot.UNAVAILABLE_BYTES
            }
        } catch (_: Throwable) {
            ResourcePolicySnapshot.UNAVAILABLE_BYTES
        }
        if (statFsBytes >= 0L) {
            return statFsBytes
        }
        return try {
            if (!target.exists()) {
                ResourcePolicySnapshot.UNAVAILABLE_BYTES
            } else if (target.totalSpace > 0L) {
                maxOf(0L, target.usableSpace)
            } else {
                ResourcePolicySnapshot.UNAVAILABLE_BYTES
            }
        } catch (_: Throwable) {
            ResourcePolicySnapshot.UNAVAILABLE_BYTES
        }
    }

    companion object {
        const val DISK_PROBE_STALE_MS: Long = 15_000L
    }
}
