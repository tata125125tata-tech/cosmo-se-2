package com.example.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class VideoPlayerManager(private val context: Context) {

    interface Callbacks {
        fun onBufferingChanged(isBuffering: Boolean)
        fun onPlaybackError(message: String)
        fun onDurationResolved(durationMs: Long)
    }

    private var player: ExoPlayer? = null
    private var attachedView: PlayerView? = null
    private var currentUrl: String? = null
    private var callbacks: Callbacks? = null
    private var playbackSpeed: Float = 1.0f

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> callbacks?.onBufferingChanged(true)
                Player.STATE_READY -> {
                    callbacks?.onBufferingChanged(false)
                    val duration = player?.duration ?: C.TIME_UNSET
                    if (duration != C.TIME_UNSET && duration > 0L) {
                        callbacks?.onDurationResolved(duration)
                    }
                }
                Player.STATE_ENDED,
                Player.STATE_IDLE -> callbacks?.onBufferingChanged(false)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            callbacks?.onBufferingChanged(false)
            val detail = error.cause?.localizedMessage ?: error.localizedMessage ?: "Playback failed"
            callbacks?.onPlaybackError(detail)
        }
    }

    fun attachAndPrepare(
        playerView: PlayerView,
        mediaUrl: String,
        playWhenReady: Boolean = true,
        seekPositionMs: Long = 0L,
        speed: Float = 1.0f,
        listener: Callbacks
    ) {
        callbacks = listener
        playbackSpeed = speed

        val exo = player ?: ExoPlayer.Builder(context.applicationContext)
            .build()
            .also { instance ->
                val audioAttrs = AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .setUsage(C.USAGE_MEDIA)
                    .build()
                instance.setAudioAttributes(audioAttrs, true)
                instance.setHandleAudioBecomingNoisy(true)
                instance.addListener(playerListener)
                player = instance
            }

        if (attachedView !== playerView) {
            attachedView?.player = null
            playerView.player = exo
            attachedView = playerView
        }

        if (currentUrl != mediaUrl) {
            currentUrl = mediaUrl
            val mediaItem = MediaItem.fromUri(Uri.parse(mediaUrl))
            exo.setMediaItem(mediaItem)
            if (seekPositionMs > 0L) {
                exo.seekTo(seekPositionMs)
            }
            exo.prepare()
        } else if (seekPositionMs > 0L && kotlin.math.abs(exo.currentPosition - seekPositionMs) > 500L) {
            exo.seekTo(seekPositionMs)
        }

        exo.playbackParameters = PlaybackParameters(playbackSpeed)
        exo.playWhenReady = playWhenReady
    }

    fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = speed
        player?.playbackParameters = PlaybackParameters(speed)
    }

    fun retry() {
        val exo = player ?: return
        exo.prepare()
        exo.playWhenReady = true
    }

    fun pause() {
        player?.pause()
    }

    fun currentPositionMs(): Long {
        return player?.currentPosition?.coerceAtLeast(0L) ?: 0L
    }

    fun isPlayWhenReady(): Boolean {
        return player?.playWhenReady ?: false
    }

    fun detachPlayerView() {
        attachedView?.player = null
        attachedView = null
    }

    fun release() {
        callbacks = null
        currentUrl = null
        detachPlayerView()
        player?.let { exo ->
            runCatching { exo.removeListener(playerListener) }
            runCatching { exo.stop() }
            runCatching { exo.release() }
        }
        player = null
    }
}
