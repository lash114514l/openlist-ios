package com.openlist.android.service

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.openlist.android.core.util.AppLogger
import com.openlist.android.data.network.OpenListApi
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground-capable Media3 [MediaSessionService] backing background audio playback
 * with audio-focus management, noisy-output auto-pause, and per-URL same-origin header injection.
 */
@UnstableApi
class OpenListAudioService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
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
        mediaSession = MediaSession.Builder(this, exoPlayer).build()
        AppLogger.i("AudioService", "OpenListAudioService initialized")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = player
        if (currentPlayer == null || !currentPlayer.playWhenReady || currentPlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
        AppLogger.i("AudioService", "OpenListAudioService destroyed")
    }

    companion object {
        private val urlHeaders = ConcurrentHashMap<String, Map<String, String>>()

        fun registerHeaders(url: String, headers: Map<String, String>) {
            if (headers.isEmpty()) {
                urlHeaders.remove(url)
            } else {
                urlHeaders[url] = headers.toMap()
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
                    if (extra.isNullOrEmpty()) {
                        chain.proceed(original)
                    } else {
                        val builder = original.newBuilder()
                        for ((k, v) in extra) {
                            if (original.header(k) == null) {
                                builder.header(k, v)
                            }
                        }
                        chain.proceed(builder.build())
                    }
                }
                .build()
    }
}
