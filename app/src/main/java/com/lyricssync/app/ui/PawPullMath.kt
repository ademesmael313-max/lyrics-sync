package com.lyricssync.app.ui

import kotlin.math.PI
import kotlin.math.sin

/**
 * Pure timing and gesture math for the paw pull-to-refresh indicator.
 *
 * Keeping these rules independent of Android makes the timing boundaries and
 * the single-bounce list spring straightforward to test on a JVM.
 */
object PawPullMath {
    const val THRESHOLD_DP = 74
    const val MAX_PULL_DP = 118
    const val REST_DP = 110
    const val RESISTANCE = 0.62f

    const val RELEASE_MS = 180L
    const val MIN_VISIBLE_MS = 900L
    const val GRIP_MS = 200L
    const val YANK_MS = 350L
    const val SWAY_DEGREES = 10f

    private const val SWAY_PERIOD_MS = 1_800f
    private const val TOE_PERIOD_MS = 1_200f
    private const val YANK_BOUNCE_START = 0.78f

    /** The same resistance and clamping used by the original slingshot gesture. */
    fun resistedDistance(rawDelta: Float, slop: Float, maxPull: Float): Float =
        ((rawDelta - slop) * RESISTANCE).coerceIn(0f, maxPull.coerceAtLeast(0f))

    fun clamp01(value: Float): Float = value.coerceIn(0f, 1f)

    fun easeOutCubic(value: Float): Float {
        val t = clamp01(value)
        val inverse = 1f - t
        return 1f - inverse * inverse * inverse
    }

    fun easeInCubic(value: Float): Float {
        val t = clamp01(value)
        return t * t * t
    }

    fun easeInOut(value: Float): Float {
        val t = clamp01(value)
        return if (t < 0.5f) 2f * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) / 2f
    }

    fun releaseOffset(start: Float, rest: Float, elapsedMs: Long): Float {
        val t = clamp01(elapsedMs.coerceAtLeast(0L) / RELEASE_MS.toFloat())
        return start + (rest - start) * easeOutCubic(t)
    }

    /** A gentle ±10 degree dangle; the value is always within the requested range. */
    fun swayAngle(elapsedMs: Long): Float {
        val phase = (elapsedMs.coerceAtLeast(0L) % SWAY_PERIOD_MS.toLong()) /
            SWAY_PERIOD_MS
        return sin(phase * (2.0 * PI).toFloat()) * SWAY_DEGREES
    }

    /** Toes relax and tighten gently while the paw is dangling. */
    fun toeRelax(elapsedMs: Long): Float {
        val phase = (elapsedMs.coerceAtLeast(0L) % TOE_PERIOD_MS.toLong()) /
            TOE_PERIOD_MS
        return 0.5f + 0.5f * sin(phase * (2.0 * PI).toFloat())
    }

    fun gripProgress(elapsedMs: Long): Float =
        easeInOut(elapsedMs.coerceAtLeast(0L) / GRIP_MS.toFloat())

    fun yankProgress(elapsedMs: Long): Float =
        clamp01(elapsedMs.coerceAtLeast(0L) / YANK_MS.toFloat())

    /** The scan may finish at any time, but gripping waits for the minimum display time. */
    fun shouldStartGrip(nowMs: Long, launchedAtMs: Long, finishRequested: Boolean): Boolean =
        finishRequested && nowMs - launchedAtMs >= MIN_VISIBLE_MS

    /**
     * Moves the list from its 110 dp resting offset to zero. The final 22% is a
     * single, deliberately small negative bounce; it never oscillates repeatedly.
     */
    fun yankOffset(rest: Float, elapsedMs: Long, bouncePx: Float): Float {
        val t = yankProgress(elapsedMs)
        if (t < YANK_BOUNCE_START) {
            return rest * (1f - easeOutCubic(t / YANK_BOUNCE_START))
        }
        val bounceT = (t - YANK_BOUNCE_START) / (1f - YANK_BOUNCE_START)
        return -bouncePx * sin(PI.toFloat() * bounceT) * (1f - bounceT)
    }
}
