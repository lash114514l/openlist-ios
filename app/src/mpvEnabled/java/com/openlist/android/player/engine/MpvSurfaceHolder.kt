package com.openlist.android.player.engine

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.openlist.android.core.util.AppLogger
import dev.jdtech.mpv.MPVLib

/**
 * Thread-safe SurfaceView lifecycle bridge for `dev.jdtech.mpv:libmpv:1.0.0`.
 *
 * Enforces the native `render.cpp` contract:
 *  - Strictly binds to `android.view.SurfaceView` + `SurfaceHolder.Callback`.
 *  - Always detaches an existing Surface before attaching a replacement Surface.
 *  - Never calls `detachSurface()` unless a Surface is currently attached.
 *  - Updates `android-surface-size` on `surfaceChanged` for clean rotation & PiP resizing.
 *  - Suspends `vo` to `"null"` on `surfaceDestroyed` and restores `preferredVo` when recreated.
 */
internal class MpvSurfaceHolder(
    private val preferredVo: String,
) {
    private val surfaceLock = Any()

    private var mpv: MPVLib? = null
    private var activeHolder: SurfaceHolder? = null
    private var currentSurface: Surface? = null
    private var surfaceAttached: Boolean = false
    private var voSuspended: Boolean = false
    private var released: Boolean = false
    private var lastWidth: Int = 0
    private var lastHeight: Int = 0

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            synchronized(surfaceLock) {
                if (released || holder !== activeHolder) return
                val frame = holder.surfaceFrame
                val width = frame?.width()?.takeIf { it > 0 } ?: lastWidth
                val height = frame?.height()?.takeIf { it > 0 } ?: lastHeight
                attachLocked(holder.surface, width, height)
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            synchronized(surfaceLock) {
                if (released || holder !== activeHolder) return
                lastWidth = width
                lastHeight = height
                if (!surfaceAttached) {
                    attachLocked(holder.surface, width, height)
                } else if (width > 0 && height > 0) {
                    applySurfaceSizeLocked(width, height)
                }
            }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            synchronized(surfaceLock) {
                if (holder !== activeHolder && holder.surface !== currentSurface) return
                detachLocked(suspendVo = true)
            }
        }
    }

    fun bindMpv(instance: MPVLib) {
        synchronized(surfaceLock) {
            if (released) return
            mpv = instance
            val holder = activeHolder ?: return
            val surface = holder.surface ?: return
            if (surface.isValid) {
                val frame = holder.surfaceFrame
                val width = frame?.width()?.takeIf { it > 0 } ?: lastWidth
                val height = frame?.height()?.takeIf { it > 0 } ?: lastHeight
                attachLocked(surface, width, height)
            }
        }
    }

    fun bindSurfaceView(surfaceView: SurfaceView) {
        synchronized(surfaceLock) {
            if (released) return
            val newHolder = surfaceView.holder
            if (activeHolder === newHolder) {
                val surface = newHolder.surface
                if (!surfaceAttached && surface != null && surface.isValid) {
                    val width = surfaceView.width.takeIf { it > 0 } ?: newHolder.surfaceFrame?.width() ?: 0
                    val height = surfaceView.height.takeIf { it > 0 } ?: newHolder.surfaceFrame?.height() ?: 0
                    attachLocked(surface, width, height)
                }
                return
            }

            activeHolder?.removeCallback(surfaceCallback)
            detachLocked(suspendVo = true)

            activeHolder = newHolder
            newHolder.addCallback(surfaceCallback)

            val surface = newHolder.surface
            if (surface != null && surface.isValid) {
                val width = surfaceView.width.takeIf { it > 0 } ?: newHolder.surfaceFrame?.width() ?: 0
                val height = surfaceView.height.takeIf { it > 0 } ?: newHolder.surfaceFrame?.height() ?: 0
                attachLocked(surface, width, height)
            }
        }
    }

    fun unbindSurfaceView(surfaceView: SurfaceView) {
        synchronized(surfaceLock) {
            val holder = surfaceView.holder
            if (activeHolder !== holder) return
            holder.removeCallback(surfaceCallback)
            activeHolder = null
            detachLocked(suspendVo = true)
        }
    }

    fun detachAndRelease() {
        synchronized(surfaceLock) {
            released = true
            activeHolder?.removeCallback(surfaceCallback)
            activeHolder = null
            detachLocked(suspendVo = true)
            mpv = null
        }
    }

    private fun attachLocked(surface: Surface?, width: Int, height: Int) {
        if (released || surface == null || !surface.isValid) return
        val instance = mpv ?: return

        if (surfaceAttached) {
            if (currentSurface === surface) {
                if (width > 0 && height > 0) {
                    applySurfaceSizeLocked(width, height)
                }
                return
            }
            // CRITICAL: Always detach previous surface before attaching a replacement.
            detachLocked(suspendVo = true)
        }

        runCatching {
            instance.attachSurface(surface)
            surfaceAttached = true
            currentSurface = surface
            if (width > 0 && height > 0) {
                lastWidth = width
                lastHeight = height
                instance.setPropertyString("android-surface-size", "${width}x${height}")
            }
            if (voSuspended) {
                instance.setPropertyString("vo", preferredVo)
                voSuspended = false
            }
        }.onFailure { err ->
            AppLogger.e(LOG_CATEGORY, "Failed to attach Surface to libmpv: ${err.message}")
            surfaceAttached = false
            currentSurface = null
        }
    }

    private fun applySurfaceSizeLocked(width: Int, height: Int) {
        val instance = mpv ?: return
        if (!surfaceAttached || released) return
        runCatching {
            instance.setPropertyString("android-surface-size", "${width}x${height}")
        }.onFailure { err ->
            AppLogger.e(LOG_CATEGORY, "Failed to update android-surface-size: ${err.message}")
        }
    }

    private fun detachLocked(suspendVo: Boolean) {
        val instance = mpv
        if (!surfaceAttached) {
            currentSurface = null
            return
        }
        try {
            if (instance != null) {
                if (suspendVo) {
                    runCatching {
                        instance.setPropertyString("vo", "null")
                        voSuspended = true
                    }
                }
                runCatching {
                    instance.detachSurface()
                }.onFailure { err ->
                    AppLogger.e(LOG_CATEGORY, "Failed to detach Surface from libmpv: ${err.message}")
                }
            }
        } finally {
            surfaceAttached = false
            currentSurface = null
        }
    }

    private companion object {
        private const val LOG_CATEGORY = "MpvSurfaceHolder"
    }
}
