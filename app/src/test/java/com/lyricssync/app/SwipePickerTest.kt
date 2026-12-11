package com.lyricssync.app

import com.lyricssync.app.ui.SwipePicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The swipe-up-for-next / swipe-down-for-previous rule on the cover: how far a
 * drag has to travel, how many songs it skips, and what it does at the ends of
 * the queue.
 */
class SwipePickerTest {

    private val cover = 900f

    @Test
    fun aSmallNudgeIsNotAGesture() {
        // 300 px on a 900 px cover is a third of a swipe: nothing should happen.
        assertEquals(0, SwipePicker.songsAway(-300f, cover))
        assertEquals(0, SwipePicker.songsAway(300f, cover))
    }

    @Test
    fun aFullCoverUpIsTheNextSong() {
        assertEquals(1, SwipePicker.songsAway(-cover, cover))
    }

    @Test
    fun aFullCoverDownIsThePreviousSong() {
        assertEquals(-1, SwipePicker.songsAway(cover, cover))
    }

    @Test
    fun halfWayRoundsUp() {
        // Just past half a cover commits, just short of half does not.
        assertEquals(1, SwipePicker.songsAway(-cover * 0.51f, cover))
        assertEquals(0, SwipePicker.songsAway(-cover * 0.49f, cover))
        assertEquals(-1, SwipePicker.songsAway(cover * 0.51f, cover))
    }

    @Test
    fun aLongDragSkipsSeveral() {
        assertEquals(3, SwipePicker.songsAway(-cover * 3f, cover))
        assertEquals(-2, SwipePicker.songsAway(cover * 1.6f, cover))
    }

    @Test
    fun noCoverMeansNoGesture() {
        assertEquals(0, SwipePicker.songsAway(-900f, 0f))
    }

    @Test
    fun aJumpIsClampedToWhatTheQueueHas() {
        // Asking for three forward songs when only one is left lands on that one.
        assertEquals(1, SwipePicker.clamp(3, next = 1, previous = 5))
        // Same at the front: two back is impossible when this is the first song.
        assertEquals(-2, SwipePicker.clamp(-3, next = 4, previous = 2))
        // A queue with nothing either way stays put.
        assertEquals(0, SwipePicker.clamp(2, next = 0, previous = 0))
    }

    @Test
    fun negativeClampsWhenThereIsNoHistory() {
        assertEquals(0, SwipePicker.clamp(-1, next = 2, previous = 0))
    }

    @Test
    fun offsetStartsAtZeroAndGrowsTowardsOneCover() {
        assertEquals(0f, SwipePicker.offsetFraction(0f, cover), 0.001f)
        // One cover of travel moves the artwork one cover; past that it damps, so
        // the fifth cover of drag is barely more than the second.
        assertEquals(1f, SwipePicker.offsetFraction(-cover, cover), 0.001f)
        val two = SwipePicker.offsetFraction(-cover * 2f, cover)
        val five = SwipePicker.offsetFraction(-cover * 5f, cover)
        // Each extra cover of drag moves the artwork less than the one before, and
        // none of them push it further than one cover.
        assertTrue(two < 1f && five < two && five > 0.5f)
        assertTrue(SwipePicker.offsetFraction(-cover * 0.5f, cover) in 0f..0.5f)
    }

    @Test
    fun offsetIsSignSymmetric() {
        val up = SwipePicker.offsetFraction(-cover * 0.4f, cover)
        val down = SwipePicker.offsetFraction(cover * 0.4f, cover)
        assertEquals(up, -down, 0.001f)
    }

    @Test
    fun alphaNeverFullyDisappears() {
        assertEquals(1f, SwipePicker.offsetAlpha(0f), 0.001f)
        assertTrue(SwipePicker.offsetAlpha(1f) >= 0.5f)
        assertEquals(SwipePicker.offsetAlpha(1f), SwipePicker.offsetAlpha(-1f), 0.001f)
    }
}
