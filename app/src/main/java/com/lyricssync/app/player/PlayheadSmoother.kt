package com.lyricssync.app.player

import android.os.SystemClock

/**
 * Turns a coarse position (a 250 ms tick, a buffered decoder's rough estimate) into
 * a smooth, monotonic playhead.
 *
 * The screen only learns the position four times a second. Drawing the lyric line
 * whenever a tick lands makes a sheet that steps: a word-by-word fill jumps in
 * quarter-second chunks and a line change can arrive up to a quarter of a second
 * late. The fix is to *interpolate* between ticks and *ease* toward each new
 * measurement, so the words run at the speed of the audio instead of the speed of
 * the ticker.
 *
 * Three rules keep it honest:
 *  1. **Never run backwards** while playing — a jittery decoder would otherwise
 *     make the fill flicker back and forth.
 *  2. **Snap, do not glide, on a jump.** A seek of more than [SNAP_MS] is applied
 *     immediately; easing into it would show the wrong line for a moment.
 *  3. **Stop when paused.** The value freezes at the last position, so a paused
 *     song does not creep forward.
 *
 * Everything is wall-clock based, so a dropped frame changes nothing about speed.
 */
class PlayheadSmoother {

    /** Where the words should be drawn *right now*. */
    var positionMs: Long = 0L
        private set

    /** Last value heard from the player. */
    private var reportedMs = 0L

    /** Clock reading when [reportedMs] was received. */
    private var reportedAtMs = 0L

    /** Clock reading of the last frame that advanced the value. */
    private var lastFrameMs = 0L

    var playing: Boolean = false
        private set

    /** True on the first value after a track change, so callers can jump instead of animating. */
    private var fresh = true

    /** Called on every progress tick from the player. */
    fun onTick(positionMs: Long, isPlaying: Boolean) {
        val now = SystemClock.uptimeMillis()
        val jump = kotlin.math.abs(positionMs - reportedMs) > SNAP_MS ||
            // A pause/resume is a discontinuity as far as this class is concerned.
            isPlaying != playing
        if (fresh || jump) {
            this.positionMs = positionMs
            fresh = false
        }
        reportedMs = positionMs
        reportedAtMs = now
        playing = isPlaying
        if (!isPlaying) lastFrameMs = now
    }

    /** Call from a frame loop; returns the smoothed position. */
    fun advance(): Long {
        val now = SystemClock.uptimeMillis()
        if (playing) {
            val dt = if (lastFrameMs == 0L) 0L else (now - lastFrameMs).coerceIn(0L, 64L)
            lastFrameMs = now
            if (dt > 0L) {
                // Run forward by the elapsed time, then ease toward the reported
                // position. The blend keeps long-term drift at zero without ever
                // producing a visible step.
                val predicted = positionMs + dt
                val target = reportedMs + (now - reportedAtMs)
                val gap = target - predicted
                val correction = (gap * CORRECTION).toLong()
                positionMs = (predicted + correction).coerceAtLeast(positionMs)
            }
        } else {
            lastFrameMs = now
            // Paused: settle to the reported position rather than drifting.
            if (positionMs < reportedMs) positionMs = reportedMs
        }
        return positionMs
    }

    /** Drops all state, for a new track or a stopped player. */
    /**
     * Seeds the clock with where the song actually is *right now*.
     *
     * [reset] alone leaves [playing] at whatever the last tick said, and a screen
     * opened while paused never receives a tick at all — the smoother then sat at
     * 0 ms with `playing` stuck on, and the lyrics ran from the start of the song
     * regardless of the audio. This sets both halves of the state from the player.
     */
    fun sync(positionMs: Long, isPlaying: Boolean) {
        this.positionMs = positionMs
        reportedMs = positionMs
        reportedAtMs = SystemClock.uptimeMillis()
        lastFrameMs = 0L
        fresh = true
        playing = isPlaying
    }

    fun reset(positionMs: Long) {
        this.positionMs = positionMs
        reportedMs = positionMs
        reportedAtMs = SystemClock.uptimeMillis()
        lastFrameMs = 0L
        fresh = true
    }

    private companion object {
        /** A reported move bigger than this is a seek, not jitter. */
        const val SNAP_MS = 900L

        /** How hard each frame pulls toward the reported position (per frame). */
        const val CORRECTION = 0.18f
    }
}
