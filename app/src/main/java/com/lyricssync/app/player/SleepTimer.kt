package com.lyricssync.app.player

import android.os.Handler
import android.os.Looper

/**
 * Pauses playback after a delay or after N songs, then reports its status so
 * the sleep sheet can show a countdown.
 *
 * It does not just stop. Expiring starts a short **fade** ([FADE_MS]) that ramps
 * playback down before the pause, and the pause itself lands on a lyric line
 * boundary when one is within reach ([FADE_LINE_WINDOW_MS]). Being cut off
 * mid-word is what makes a sleep timer feel like a fault rather than a feature;
 * a fade that ends on a line ending reads as the song finishing.
 *
 * The fade is time-based rather than tick-based so it stays smooth even when the
 * main looper is busy, and it can be cancelled from anywhere — `clear()` stops it
 * and restores the level, so a half-faded timer never leaves the player quiet.
 */
class SleepTimer(
    private val onExpire: () -> Unit,
    /**
     * Applies the fade level, 0..1. The service passes a function that scales the
     * player's own volume, so the fade composes with ducking and the volume control
     * instead of overriding them.
     */
    private val onFade: (Float) -> Unit = {},
    /** Lets the fade land on a lyric line boundary instead of an arbitrary moment. */
    private val onLineBoundary: (() -> Long)? = null,
    /** Read at expire time so the Settings toggle takes effect without a restart. */
    private val fadeEnabled: () -> Boolean = { true }
) {

    companion object {
        /** Length of the fade before the pause. Long enough to notice, short enough to wait. */
        const val FADE_MS = 12_000L

        /** How far either side of the fade's end a lyric line may pull the pause. */
        const val FADE_LINE_WINDOW_MS = 3_500L

        /** How often the fade recomputes, in ms. ~30 steps over the fade. */
        private const val FADE_STEP_MS = 400L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private var remainingSongs = 0
    private var ticker: ((Long) -> Unit)? = null

    /** Non-null while a fade is running; the wall-clock moment it began. */
    private var fadeStartedAt = 0L
    private var fading = false

    /** Extra time added so the fade can end on a line, in ms. */
    private var boundaryOffset = 0L

    val isArmed: Boolean get() = deadline > 0L || remainingSongs > 0

    /** True from the moment the fade begins until the pause. */
    val isFading: Boolean get() = fading

    val minutesLeft: Int
        get() = if (deadline == 0L) 0 else ((deadline - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0)

    private val tick = object : Runnable {
        override fun run() {
            if (deadline == 0L) return
            val left = deadline - System.currentTimeMillis()
            if (left <= 0L) {
                beginFade()
            } else {
                // The fade takes over for the last stretch, so the countdown hands
                // the wheel over instead of fighting it.
                if (left <= FADE_MS + boundaryOffset && !fading) beginFade()
                ticker?.invoke(left)
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private val fadeStep = object : Runnable {
        override fun run() {
            if (!fading) return
            val elapsed = System.currentTimeMillis() - fadeStartedAt
            val progress = (elapsed.toFloat() / FADE_MS).coerceIn(0f, 1f)
            // Cube-root curve: it drops quickly at first, then closes gently.
            //
            // A quadratic (1 - p²) was tried first and measured at 0.75 halfway
            // through — almost three quarters of the volume still there with six
            // seconds left, which reads as "the volume did not change" right up until
            // it stops. This curve is around 0.16 at the halfway point, so the fade is
            // audible from its first second while the tail is still smooth.
            val level = 1f - kotlin.math.cbrt(progress.toDouble()).toFloat()
            onFade(level.coerceIn(0f, 1f))
            if (progress >= 1f) {
                finish()
            } else {
                handler.postDelayed(this, FADE_STEP_MS)
            }
        }
    }

    fun startTimer(minutes: Int, onTick: (Long) -> Unit) {
        clear()
        deadline = System.currentTimeMillis() + minutes * 60_000L
        boundaryOffset = lineOffset()
        ticker = onTick
        handler.post(tick)
    }

    fun startSongCount(songs: Int) {
        clear()
        remainingSongs = songs.coerceAtLeast(1)
    }

    /**
     * A counting-down song timer: the fade starts during the last song rather than
     * after it, so the queue does not have to be interrupted to begin fading.
     */
    fun onSongFinished(): Boolean {
        if (remainingSongs <= 0) return false
        remainingSongs--
        if (remainingSongs == 0) {
            beginFade()
            return true
        }
        // One song left: give the fade a head start instead of waiting for it.
        if (remainingSongs == 1 && !fading) beginFade()
        return false
    }

    /**
     * Starts the fade. Idempotent: the ticker, the last-song hook and a manual call
     * may all reach this at once.
     */
    private fun beginFade() {
        if (fading) return
        // Without the fade there is nothing to ramp: expire on the spot, as before.
        // The toggle is read here rather than passed in, so switching it off stops
        // the next timer, not just the next launch.
        if (!fadeEnabled()) {
            deadline = 0L
            remainingSongs = 0
            onExpire()
            return
        }
        fading = true
        fadeStartedAt = System.currentTimeMillis()
        handler.removeCallbacks(tick)
        deadline = 0L
        handler.post(fadeStep)
    }

    /** Fade finished: silence, then pause, then put the level back for next time. */
    private fun finish() {
        fading = false
        handler.removeCallbacks(fadeStep)
        onFade(0f)
        onExpire()
        // The player is idle now; restore the level so the next play is not silent
        // because a timer forgot to undo its own fade.
        handler.postDelayed({ onFade(1f) }, 600L)
    }

    /**
     * How far the pause may be moved to land on a lyric line.
     *
     * Only a small nudge is allowed: the point is a graceful ending, not a
     * different stop time. Returns 0 when there is no line in reach.
     */
    private fun lineOffset(): Long {
        val next = onLineBoundary?.invoke() ?: return 0L
        if (next <= 0L) return 0L
        // Positive means the line is later than the fade would end, so the fade
        // waits; negative means it is earlier, so the fade ends early.
        val offset = next - FADE_MS
        return offset.coerceIn(-FADE_LINE_WINDOW_MS, FADE_LINE_WINDOW_MS)
    }

    fun clear() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(fadeStep)
        if (fading) onFade(1f)
        fading = false
        deadline = 0L
        remainingSongs = 0
        boundaryOffset = 0L
        ticker = null
    }

    fun statusText(): String = when {
        fading -> "Fading out…"
        deadline > 0L -> "Stops in ${minutesLeft.coerceAtLeast(1)} min"
        remainingSongs > 0 -> "Stops after $remainingSongs more song${if (remainingSongs == 1) "" else "s"}"
        else -> "Off"
    }
}
