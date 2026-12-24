package com.openlist.android.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Process
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.openlist.android.core.util.AppLogger
import com.openlist.android.data.network.OpenListApi
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground-capable Media3 [MediaSessionService] backing background audio playback
 * with audio-focus management, noisy-output auto-pause, per-URL same-origin header injection,
 * automatic cross-origin redirect Authorization stripping, and strict MediaSession controller
 * access control (AND-CORE-06).
 */
@UnstableApi
class OpenListAudioService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val callerPkg = controller.packageName
            if (callerPkg == packageName) {
                return super.onConnect(session, controller)
            }

            val isTrustedSystemController =
                session.isMediaNotificationController(controller) ||
                    controller.uid == Process.SYSTEM_UID ||
                    isTrustedSystemControllerPackage(callerPkg)

            if (isTrustedSystemController) {
                val restrictedPlayerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    .buildUpon()
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS)
                    .setAvailablePlayerCommands(restrictedPlayerCommands)
                    .build()
            }

            AppLogger.w("AudioService", "Rejected untrusted MediaSession controller: pkg=$callerPkg")
            return MediaSession.ConnectionResult.reject()
        }
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build())

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val httpDataSourceFactory = OkHttpDataSource.Factory(buildHeaderInjectingClient())
        val dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        player = exoPlayer
        val sessionBuilder = MediaSession.Builder(this, exoPlayer)
            .setCallback(sessionCallback)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            sessionBuilder.setSessionActivity(pendingIntent)
        }
        mediaSession = sessionBuilder.build()
        AppLogger.i("AudioService", "OpenListAudioService initialized")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = player
        if (currentPlayer == null ||
            !currentPlayer.playWhenReady ||
            currentPlayer.mediaItemCount == 0 ||
            currentPlayer.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
        AppLogger.i("AudioService", "OpenListAudioService destroyed")
    }

    private data class RegisteredOriginTag(
        val scheme: String,
        val host: String,
        val port: Int,
    )

    companion object {
        private val urlHeaders = ConcurrentHashMap<String, Map<String, String>>()

        internal val TRUSTED_SYSTEM_CONTROLLER_PACKAGES: Set<String> = setOf(
            "com.android.systemui",
            "com.google.android.projection.gearhead",
            "com.android.bluetooth",
            "com.google.android.bluetooth",
            "com.android.wearable.app",
            "com.google.android.wearable.app",
        )

        internal fun isTrustedSystemControllerPackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            return packageName in TRUSTED_SYSTEM_CONTROLLER_PACKAGES
        }

        fun registerHeaders(url: String, headers: Map<String, String>) {
            val canonical = url.toHttpUrlOrNull()?.toString()
            if (headers.isEmpty()) {
                urlHeaders.remove(url)
                if (canonical != null) {
                    urlHeaders.remove(canonical)
                }
            } else {
                val copy = headers.toMap()
                urlHeaders[url] = copy
                if (canonical != null && canonical != url) {
                    urlHeaders[canonical] = copy
                }
            }
        }

        fun clearHeaders() {
            urlHeaders.clear()
        }

        fun buildHeaderInjectingClient(): OkHttpClient =
            OpenListApi.transferClient.newBuilder()
                .addInterceptor { chain ->
                    val original = chain.request()
                    val extra = urlHeaders[original.url.toString()]
                    val hasExistingAuth = original.header("Authorization") != null
                    if (extra.isNullOrEmpty() && !hasExistingAuth) {
                        chain.proceed(original)
                    } else {
                        val builder = original.newBuilder()
                        var authPresent = hasExistingAuth
                        if (!extra.isNullOrEmpty()) {
                            for ((k, v) in extra) {
                                if (original.header(k) == null) {
                                    builder.header(k, v)
                                    if (k.equals("Authorization", ignoreCase = true)) {
                                        authPresent = true
                                    }
                                }
                            }
                        }
                        if (authPresent) {
                            builder.tag(
                                RegisteredOriginTag::class.java,
                                RegisteredOriginTag(
                                    scheme = original.url.scheme,
                                    host = original.url.host,
                                    port = original.url.port,
                                ),
                            )
                        }
                        chain.proceed(builder.build())
                    }
                }
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val origin = request.tag(RegisteredOriginTag::class.java)
                    if (origin != null && request.header("Authorization") != null) {
                        val sameOrigin = request.url.scheme.equals(origin.scheme, ignoreCase = true) &&
                            request.url.host.equals(origin.host, ignoreCase = true) &&
                            request.url.port == origin.port
                        if (!sameOrigin) {
                            return@addNetworkInterceptor chain.proceed(
                                request.newBuilder().removeHeader("Authorization").build(),
                            )
                        }
                    }
                    chain.proceed(request)
                }
                .build()
    }
}
