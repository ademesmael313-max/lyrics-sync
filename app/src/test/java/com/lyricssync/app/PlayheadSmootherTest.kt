package com.lyricssync.app

import com.lyricssync.app.lrc.ActiveLine
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.player.PlayheadSmoother
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The playhead the full-screen sheet draws from.
 *
 * The sheet's frame loop calls `smooth.advance()` every frame and bolds the line that
 * `ActiveLine.activeAt` returns for that value. Two properties have to hold for the
 * words to match the music, and both were broken by a dead frame loop in 3.24:
 *
 *  1. between two 250 ms ticks the value must move *forward* on its own, so a line
 *     change lands on the stamp rather than up to a quarter second late;
 *  2. the value must never run backwards, so a bold line cannot flicker.
 *
 * `SystemClock` is a framework call, so these tests drive the class by sleeping for a
 * few milliseconds — the assertions are about direction and order, not exact values.
 */
class PlayheadSmootherTest {

    private fun tick() = Thread.sleep(6)

    @Test
    fun itMovesForwardBetweenTicks() {
        val smoother = PlayheadSmoother()
        smoother.onTick(10_000L, isPlaying = true)
        val first = smoother.advance()
        repeat(5) { tick() }
        val second = smoother.advance()
        assertTrue("the playhead must advance on its own between ticks", second > first)
    }

    @Test
    fun itNeverRunsBackwards() {
        val smoother = PlayheadSmoother()
        smoother.onTick(5_000L, isPlaying = true)
        var last = smoother.advance()
        repeat(40) {
            tick()
            val value = smoother.advance()
            assertTrue("went backwards: $last → $value", value >= last)
            last = value
        }
    }

    /** A pause freezes the value: a paused song must not creep forward. */
    @Test
    fun itFreezesWhenPaused() {
        val smoother = PlayheadSmoother()
        smoother.onTick(3_000L, isPlaying = false)
        smoother.advance()
        tick()
        val frozen = smoother.advance()
        repeat(3) { tick() }
        assertEquals(frozen, smoother.advance())
    }

    /** A seek is applied immediately, not eased into: easing would show the old line. */
    @Test
    fun aSeekIsAdoptedAtOnce() {
        val smoother = PlayheadSmoother()
        smoother.onTick(2_000L, isPlaying = true)
        tick()
        smoother.advance()
        smoother.onTick(120_000L, isPlaying = true)
        tick()
        val after = smoother.advance()
        assertTrue("a 2-minute jump should land at the new position, got $after", after >= 120_000L)
    }

    /**
     * The end-to-end property the user reported: with the smoother driving the sheet,
     * the bold line follows the song rather than sticking on one verse.
     */
    @Test
    fun theBoldLineFollowsTheSmoothedClock() {
        val lines = listOf(
            LyricLine(0L, "first verse"),
            LyricLine(2_000L, "second verse"),
            LyricLine(4_000L, "third verse"),
            LyricLine(6_000L, "fourth verse")
        )
        val smoother = PlayheadSmoother()
        val seen = LinkedHashSet<Int>()
        var position = 0L
        // Drive it the way the player does: a tick every 250 ms, a frame loop between.
        while (position <= 6_400L) {
            smoother.onTick(position, isPlaying = true)
            repeat(4) {
                tick()
                seen.add(ActiveLine.activeAt(lines, smoother.advance()))
            }
            position += 250L
        }
        // Every verse must have had its turn as the bold one.
        assertEquals(setOf(0, 1, 2, 3), seen)
    }
}
