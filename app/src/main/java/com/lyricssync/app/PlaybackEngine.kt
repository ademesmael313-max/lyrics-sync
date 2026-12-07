package com.lyricssync.app

import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Wraps [MediaPlayer] with a "virtual clock".
 *
 * When the song has audio the clock follows the player. When it does not (or
 * the user prefers it) the clock runs on its own, which is enough to stamp
 * lyrics against a song playing somewhere else in the room.
 */
class PlaybackEngine(
    private val onTick: (positionMs: Long, durationMs: Long, playing: Boolean) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    var durationMs: Long = 0L
        private set
    private var startedAt = 0L
    private var pausedAt = 0L
    var isPlaying: Boolean = false
        private set

    /** Base duration used when there is no audio file. */
    var virtualDurationMs: Long = 4 * 60_000L

    private val ticker = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            onTick(positionMs(), durationMs, true)
            handler.postDelayed(this, 50L)
        }
    }

    fun load(audio: File?) {
        releasePlayer()
        if (audio != null && audio.exists()) {
            runCatching {
                MediaPlayer().apply {
                    setDataSource(audio.absolutePath)
                    prepare()
                    player = this
                    durationMs = duration.toLong().coerceAtLeast(1000L)
                }
            }.onFailure {
                player = null
                durationMs = virtualDurationMs
            }
        } else {
            durationMs = virtualDurationMs
        }
        pausedAt = 0L
        onTick(pausedAt, durationMs, false)
    }

    fun play() {
        if (isPlaying) return
        val p = player
        if (p != null) {
            runCatching {
                if (p.currentPosition >= p.duration) p.seekTo(0)
                p.start()
                startedAt = System.currentTimeMillis() - p.currentPosition
            }
        } else {
            startedAt = System.currentTimeMillis() - pausedAt
        }
        isPlaying = true
        handler.post(ticker)
    }

    fun pause() {
        if (!isPlaying) return
        val p = player
        if (p != null) {
            pausedAt = p.currentPosition.toLong()
            runCatching { p.pause() }
        } else {
            pausedAt = positionMs()
        }
        isPlaying = false
        handler.removeCallbacks(ticker)
        onTick(pausedAt, durationMs, false)
    }

    fun toggle() = if (isPlaying) pause() else play()

    fun seekTo(ms: Long) {
        val target = ms.coerceIn(0L, durationMs)
        val p = player
        if (p != null) runCatching { p.seekTo(target.toInt()) }
        pausedAt = target
        startedAt = System.currentTimeMillis() - target
        onTick(target, durationMs, isPlaying)
    }

    fun nudge(deltaMs: Long) = seekTo(positionMs() + deltaMs)

    fun positionMs(): Long {
        val p = player
        if (p != null) {
            return runCatching { p.currentPosition.toLong() }.getOrDefault(pausedAt)
        }
        return if (isPlaying) (System.currentTimeMillis() - startedAt).coerceIn(0L, durationMs) else pausedAt
    }

    fun setVirtualDuration(ms: Long) {
        virtualDurationMs = ms.coerceAtLeast(30_000L)
        if (player == null) durationMs = virtualDurationMs
    }

    fun release() {
        handler.removeCallbacks(ticker)
        isPlaying = false
        releasePlayer()
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.release() } }
        player = null
    }
}
