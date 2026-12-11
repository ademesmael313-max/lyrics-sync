package com.lyricssync.app

import com.lyricssync.app.media.Track
import com.lyricssync.app.player.Queue
import com.lyricssync.app.player.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jumping several songs at once — what a long swipe on the cover asks for.
 *
 * The rules that matter: a jump lands exactly where repeated next/previous would,
 * a shuffle walks the shuffled order rather than the queue's insertion order, and a
 * jump is only clamped by the ends of the queue, never silently shortened to one.
 */
class QueueJumpTest {

    private fun track(n: Int) = Track(
        id = n.toLong(),
        title = "Song $n",
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        folder = "/music/$n.mp3",
        uri = "file:///music/$n.mp3"
    )

    private fun queue(vararg numbers: Int, start: Int = 0) =
        Queue(numbers.map { track(it) }, start)

    @Test
    fun oneForwardIsTheNextRow() {
        val q = queue(1, 2, 3, 4)
        assertEquals(q.nextIndex(), q.destination(1))
    }

    @Test
    fun oneBackIsThePreviousRow() {
        val q = queue(1, 2, 3, 4, start = 2)
        assertEquals(q.previousIndex(), q.destination(-1))
    }

    @Test
    fun threeForwardSkipsThreeRows() {
        val q = queue(1, 2, 3, 4, 5, start = 0)
        val index = q.destination(3)
        assertEquals("Song 4", q.all()[index!!].title)
    }

    @Test
    fun twoBackGoesBackTwoRows() {
        val q = queue(1, 2, 3, 4, start = 3)
        val index = q.destination(-2)
        assertEquals("Song 2", q.all()[index!!].title)
    }

    @Test
    fun pastTheEndIsNoJumpAtAll() {
        val q = queue(1, 2, start = 1)
        // Repeat is off: there is nothing after the last song, so nothing happens.
        assertNull(q.destination(1))
        assertNull(q.destination(5))
    }

    @Test
    fun beforeTheStartIsNoJumpAtAll() {
        val q = queue(1, 2, 3, start = 0)
        assertNull(q.destination(-1))
    }

    @Test
    fun zeroStepsIsNotAMove() {
        val q = queue(1, 2, 3)
        assertNull(q.destination(0))
    }

    @Test
    fun repeatQueueWrapsForward() {
        val q = queue(1, 2, 3, start = 2)
        // cycleRepeat() walks OFF -> ALL -> ONE -> OFF; one cycle is repeat-queue.
        q.cycleRepeat()
        val index = q.destination(1)
        assertEquals("Song 1", q.all()[index!!].title)
    }

    @Test
    fun repeatQueueWrapsBackward() {
        val q = queue(1, 2, 3, start = 0)
        // cycleRepeat() walks OFF -> ALL -> ONE -> OFF; one cycle is repeat-queue.
        q.cycleRepeat()
        val index = q.destination(-1)
        assertEquals("Song 3", q.all()[index!!].title)
    }

    @Test
    fun countStopsAtTheQueueEndWithoutRepeat() {
        // Fourth row of four songs: one song ahead, two behind.
        val q = queue(1, 2, 3, 4, start = 2)
        assertEquals(1, q.nextCount())
        assertEquals(2, q.previousCount())
    }

    @Test
    fun countWrapsWithRepeatQueue() {
        val q = queue(1, 2, 3, start = 1)
        // cycleRepeat() walks OFF -> ALL -> ONE -> OFF; one cycle is repeat-queue.
        q.cycleRepeat()
        // A looping queue can keep going, so the count is the whole queue.
        assertEquals(3, q.nextCount())
        assertEquals(3, q.previousCount())
    }

    @Test
    fun peekNamesTheDestinationWithoutMoving() {
        val q = queue(1, 2, 3, start = 0)
        val before = q.current()?.title
        assertEquals("Song 2", q.peek(1)?.title)
        assertEquals("Song 3", q.peek(2)?.title)
        assertNull(q.peek(9))
        // The marker never moved: peeking is only a preview.
        assertEquals(before, q.current()?.title)
    }

    @Test
    fun aJumpMatchesWalkingStepByStep() {
        // Three single steps and one jump of three must land on the same song:
        // that is the whole promise of a multi-song swipe.
        val walked = queue(1, 2, 3, 4, 5, start = 0)
        repeat(3) { walked.moveTo(walked.nextIndex()!!) }
        val jumped = queue(1, 2, 3, 4, 5, start = 0)
        jumped.moveTo(jumped.destination(3)!!)
        assertEquals(walked.current()?.title, jumped.current()?.title)
        assertEquals("Song 4", jumped.current()?.title)
    }

    @Test
    fun aBackwardJumpAlsoMatchesWalking() {
        val walked = queue(1, 2, 3, 4, 5, start = 4)
        repeat(2) { walked.moveTo(walked.previousIndex()!!) }
        val jumped = queue(1, 2, 3, 4, 5, start = 4)
        jumped.moveTo(jumped.destination(-2)!!)
        assertEquals(walked.current()?.title, jumped.current()?.title)
        assertEquals("Song 3", jumped.current()?.title)
    }
}
