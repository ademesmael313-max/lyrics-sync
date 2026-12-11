package com.lyricssync.app

import com.lyricssync.app.player.Crossfade
import com.lyricssync.app.player.Crossfade.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a hand-over starts, how the two gains move, and when it ends.
 *
 * Getting the *timing* wrong is the difference between a mix and a fault: start too
 * early and the last verse is buried under the next song, start too late and the same
 * verse is cut off entirely.
 */
class CrossfadeTest {

    @Test
    fun offMeansNoTransitionLength() {
        assertEquals(0L, Crossfade.durationMs(Mode.OFF, 6))
    }

    @Test
    fun secondsAreClampedToSomethingUsable() {
        assertEquals(1_000L, Crossfade.durationMs(Mode.OVERLAP, 0))
        assertEquals(20_000L, Crossfade.durationMs(Mode.OVERLAP, 99))
        assertEquals(6_000L, Crossfade.durationMs(Mode.JOIN, 6))
    }

    @Test
    fun aTransitionStartsInsideItsWindow() {
        assertTrue(
            Crossfade.shouldStart(
                mode = Mode.OVERLAP,
                remainingMs = 5_000L,
                transitionMs = 6_000L,
                trackMs = 200_000L,
                alreadyRunning = false,
                hasNext = true
            )
        )
    }

    @Test
    fun itDoesNotStartBeforeTheWindow() {
        assertFalse(
            Crossfade.shouldStart(
                mode = Mode.OVERLAP,
                remainingMs = 30_000L,
                transitionMs = 6_000L,
                trackMs = 200_000L,
                alreadyRunning = false,
                hasNext = true
            )
        )
    }

    @Test
    fun itDoesNotStartTwice() {
        assertFalse(
            Crossfade.shouldStart(
                mode = Mode.OVERLAP,
                remainingMs = 5_000L,
                transitionMs = 6_000L,
                trackMs = 200_000L,
                alreadyRunning = true,
                hasNext = true
            )
        )
    }

    @Test
    fun nothingToHandOverToMeansNoTransition() {
        assertFalse(
            Crossfade.shouldStart(
                mode = Mode.OVERLAP,
                remainingMs = 2_000L,
                transitionMs = 6_000L,
                trackMs = 200_000L,
                alreadyRunning = false,
                hasNext = false
            )
        )
    }

    @Test
    fun offNeverStarts() {
        assertFalse(
            Crossfade.shouldStart(Mode.OFF, 1_000L, 6_000L, 200_000L, false, true)
        )
    }

    @Test
    fun aSongShorterThanTheTransitionIsLeftAlone() {
        // A 4-second track with a 6-second crossfade would fade from its first second.
        assertFalse(
            Crossfade.shouldStart(Mode.OVERLAP, 3_000L, 6_000L, 4_000L, false, true)
        )
    }

    @Test
    fun aFinishedTrackDoesNotStartOne() {
        assertFalse(
            Crossfade.shouldStart(Mode.OVERLAP, 0L, 6_000L, 200_000L, false, true)
        )
    }

    @Test
    fun theOutgoingGainStartsAtFullAndEndsSilent() {
        assertEquals(1f, Crossfade.outgoingGain(0L, 6_000L), 0.001f)
        assertEquals(0f, Crossfade.outgoingGain(6_000L, 6_000L), 0.001f)
        assertEquals(0f, Crossfade.outgoingGain(9_000L, 6_000L), 0.001f)
    }

    @Test
    fun theIncomingGainStartsSilentAndEndsFull() {
        assertEquals(0f, Crossfade.incomingGain(0L, 6_000L), 0.001f)
        assertEquals(1f, Crossfade.incomingGain(6_000L, 6_000L), 0.001f)
    }

    @Test
    fun theTwoGainsAreEqualPowerNotLinear() {
        // Halfway through, linear would give 0.5 and 0.5 — a dip in loudness. The
        // equal-power pair sums to sqrt(2) so the mix stays level.
        val out = Crossfade.outgoingGain(3_000L, 6_000L)
        val inc = Crossfade.incomingGain(3_000L, 6_000L)
        assertEquals(0.7071f, out, 0.001f)
        assertEquals(0.7071f, inc, 0.001f)
        assertTrue(out > 0.5f && inc > 0.5f)
    }

    @Test
    fun gainsOnlyEverGoDownThenUpAcrossTheWindow() {
        var lastOut = 1f
        var lastIn = 0f
        for (step in 0..12) {
            val elapsed = step * 500L
            val out = Crossfade.outgoingGain(elapsed, 6_000L)
            val inc = Crossfade.incomingGain(elapsed, 6_000L)
            assertTrue("outgoing must not rise", out <= lastOut + 0.0001f)
            assertTrue("incoming must not fall", inc >= lastIn - 0.0001f)
            lastOut = out
            lastIn = inc
        }
    }

    @Test
    fun aZeroLengthTransitionDoesNotDivideByZero() {
        assertEquals(1f, Crossfade.outgoingGain(100L, 0L), 0.001f)
        assertEquals(1f, Crossfade.incomingGain(100L, 0L), 0.001f)
    }

    @Test
    fun theIncomingSongStartsAtZeroNotAtAResumePoint() {
        // Starting the next track 40 s in, where it was left last week, would delete
        // the first verse of a crossfade.
        assertEquals(0L, Crossfade.incomingStartMs())
    }

    @Test
    fun theTransitionFinishesWhenItsWindowEnds() {
        assertFalse(Crossfade.finished(5_999L, 6_000L))
        assertTrue(Crossfade.finished(6_000L, 6_000L))
    }
}
