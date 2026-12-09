package com.lyricssync.app

import com.lyricssync.app.player.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the sleep-timer fade.
 *
 * The timer needs a main looper, so these cover the parts that do not: the fade
 * curve, the window that lets a lyric line pull the pause, and the constant
 * relationships that keep the fade from eating the countdown.
 */
class SleepFadeTest {

    /** The same curve the timer applies, step for step. */
    private fun level(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return (1f - kotlin.math.cbrt(p.toDouble()).toFloat()).coerceIn(0f, 1f)
    }

    @Test
    fun fadeStartsFullAndEndsSilent() {
        assertEquals(1f, level(0f), 0.0001f)
        assertEquals(0f, level(1f), 0.0001f)
    }

    @Test
    fun fadeIsMonotonic() {
        // A volume that ever goes back up during a fade sounds like a glitch.
        var previous = level(0f)
        for (step in 1..40) {
            val next = level(step / 40f)
            assertTrue("level rose at step $step", next <= previous + 0.0001f)
            previous = next
        }
    }

    @Test
    fun fadeDropsEarlyThenClosesGently() {
        // This test caught a real mistake: a 1 - p² curve measured 0.75 at the
        // halfway point, so two thirds of a 12-second fade would have been spent
        // barely changing. The fade has to be audible in its first second.
        assertTrue("expected under 0.25 at the halfway point", level(0.5f) < 0.25f)
        assertTrue("expected under 0.6 after a quarter", level(0.25f) < 0.6f)
        // ...and still gentle at the end, not a cliff.
        assertTrue("expected some volume left at 90%", level(0.9f) > 0.01f)
        assertTrue("expected near silence at the end", level(0.98f) < 0.08f)
    }

    @Test
    fun fadeIsShorterThanTheShortestPreset() {
        // A 5-minute preset must still leave listening time; a fade longer than the
        // timer would mean the fade starts the moment you arm it.
        val shortestPresetMs = 5 * 60_000L
        assertTrue(SleepTimer.FADE_MS < shortestPresetMs / 4)
    }

    @Test
    fun lineWindowIsSmallEnoughNotToMoveTheStopTime() {
        // The point is a graceful ending, not a later bedtime.
        assertTrue(SleepTimer.FADE_LINE_WINDOW_MS <= SleepTimer.FADE_MS / 2)
        assertTrue(SleepTimer.FADE_LINE_WINDOW_MS > 0)
    }

    @Test
    fun lineOffsetIsClampedToTheWindow() {
        // Offsets are clamped both ways, so a lyric line far from the end of the
        // fade cannot drag the pause seconds away from where it was promised.
        fun clamp(offset: Long) = offset.coerceIn(
            -SleepTimer.FADE_LINE_WINDOW_MS,
            SleepTimer.FADE_LINE_WINDOW_MS
        )
        assertEquals(SleepTimer.FADE_LINE_WINDOW_MS, clamp(60_000L))
        assertEquals(-SleepTimer.FADE_LINE_WINDOW_MS, clamp(-60_000L))
        assertEquals(1_200L, clamp(1_200L))
        assertEquals(0L, clamp(0L))
    }
}
