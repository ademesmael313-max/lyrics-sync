package com.lyricssync.app

import com.lyricssync.app.player.ResumePoints
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the resume rules.
 *
 * The storage is shared preferences, so it needs Android; the decisions live in
 * [ResumePoints.isWorthResuming] precisely so they can be checked here. These are
 * the cases that decide whether reopening a song feels helpful or broken.
 */
class ResumePointsTest {

    private val threeMinutes = 180_000L

    @Test
    fun aFreshStartIsNotWorthResuming() {
        assertFalse(ResumePoints.isWorthResuming(0L, threeMinutes))
        assertFalse(ResumePoints.isWorthResuming(3_000L, threeMinutes))
        assertFalse(ResumePoints.isWorthResuming(ResumePoints.MIN_RESUME_MS - 1, threeMinutes))
    }

    @Test
    fun theThresholdItselfIsWorthResuming() {
        // Right at the boundary the answer is yes: the rule is "below 10 s is the
        // start", so exactly 10 s counts as having listened.
        assertTrue(ResumePoints.isWorthResuming(ResumePoints.MIN_RESUME_MS, threeMinutes))
    }

    @Test
    fun aFinishedSongStartsOver() {
        // Resuming three seconds before the end is a song that ends as it opens.
        assertFalse(ResumePoints.isWorthResuming(threeMinutes - 1_000L, threeMinutes))
        // Exactly on the guard is still "finished": this assertion caught an
        // off-by-one where the boundary resumed into the last five seconds.
        assertFalse(ResumePoints.isWorthResuming(threeMinutes - ResumePoints.END_GUARD_MS, threeMinutes))
        assertTrue(
            ResumePoints.isWorthResuming(
                threeMinutes - ResumePoints.END_GUARD_MS - 1L,
                threeMinutes
            )
        )
    }

    @Test
    fun aPositionPastTheEndIsRejected() {
        // A duration read as 0 during prepare, or a corrupted entry, must not resume
        // past the end of the file.
        assertFalse(ResumePoints.isWorthResuming(threeMinutes + 10_000L, threeMinutes))
    }

    @Test
    fun anUnknownDurationKeepsThePosition() {
        // duration 0 means "not known yet". Throwing the position away would lose it
        // on every track whose length arrives late; keeping it is the safe side.
        assertTrue(ResumePoints.isWorthResuming(90_000L, 0L))
        // The start rule still applies, though.
        assertFalse(ResumePoints.isWorthResuming(1_000L, 0L))
    }

    @Test
    fun theMiddleOfAnythingIsWorthResuming() {
        listOf(30_000L, 5 * 60_000L, 3 * 60 * 60_000L).forEach { length ->
            assertTrue(
                "length $length",
                ResumePoints.isWorthResuming(length / 2, length)
            )
        }
    }

    @Test
    fun theCapIsLargeEnoughToCoverAnAlbumAndSmallEnoughToBoundStorage() {
        assertTrue("should hold several albums", ResumePoints.MAX_ENTRIES >= 200)
        assertTrue("should not grow without bound", ResumePoints.MAX_ENTRIES <= 2_000)
    }

    @Test
    fun theEndGuardIsSmallerThanTheStartThreshold() {
        // Otherwise a very short track could be both "too early" and "too late",
        // and the two rules would contradict each other.
        assertTrue(ResumePoints.END_GUARD_MS < ResumePoints.MIN_RESUME_MS)
    }
}
