package com.lyricssync.app

import com.lyricssync.app.media.Track
import com.lyricssync.app.player.Queue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for dragging rows in the queue.
 *
 * The interesting part is not the list move — it is keeping the *playing* track's
 * marker correct when a row is dragged across it. Getting that wrong makes the
 * "now playing" arrow point at the wrong song, which is worse than no drag at all.
 */
class QueueReorderTest {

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

    private fun titles(queue: Queue) = queue.all().map { it.title }

    @Test
    fun movesARowDown() {
        val q = queue(1, 2, 3, 4)
        q.reorder(0, 2)
        assertEquals(listOf("Song 2", "Song 3", "Song 1", "Song 4"), titles(q))
    }

    @Test
    fun movesARowUp() {
        val q = queue(1, 2, 3, 4)
        q.reorder(3, 1)
        assertEquals(listOf("Song 1", "Song 4", "Song 2", "Song 3"), titles(q))
    }

    @Test
    fun markerFollowsThePlayingTrackWhenItIsTheOneMoved() {
        val q = queue(1, 2, 3, 4, start = 1) // Song 2 playing
        val newIndex = q.reorder(1, 3)
        assertEquals(3, newIndex)
        assertEquals("Song 2", q.current()?.title)
        assertEquals(3, q.currentIndex())
    }

    @Test
    fun markerShiftsWhenARowIsDraggedAboveIt() {
        val q = queue(1, 2, 3, 4, start = 2) // Song 3 playing
        val newIndex = q.reorder(0, 2) // Song 1 goes below Song 3
        // Song 3 has moved up one row because Song 1 left its position.
        assertEquals(1, newIndex)
        assertEquals("Song 3", q.current()?.title)
        assertEquals(1, q.currentIndex())
    }

    @Test
    fun markerShiftsWhenARowIsDraggedBelowIt() {
        val q = queue(1, 2, 3, 4, start = 1) // Song 2 playing
        val newIndex = q.reorder(3, 0) // Song 4 jumps to the top
        assertEquals(2, newIndex)
        assertEquals("Song 2", q.current()?.title)
        assertEquals(2, q.currentIndex())
    }

    @Test
    fun draggingAcrossThePlayerNeverChangesWhatIsPlaying() {
        // The whole grid: whatever moves where, the same song keeps playing.
        for (from in 0..3) {
            for (to in 0..3) {
                val q = queue(1, 2, 3, 4, start = 2)
                q.reorder(from, to)
                assertEquals(
                    "from=$from to=$to changed the current track",
                    "Song 3",
                    q.current()?.title
                )
                assertEquals("from=$from to=$to", 3L, q.current()?.id)
            }
        }
    }

    @Test
    fun ignoresOutOfRangeAndNoOpMoves() {
        val q = queue(1, 2, 3)
        q.reorder(-1, 1)
        q.reorder(0, 9)
        q.reorder(1, 1)
        assertEquals(listOf("Song 1", "Song 2", "Song 3"), titles(q))
    }

    @Test
    fun queueStillAdvancesInTheNewOrder() {
        val q = queue(1, 2, 3)
        q.reorder(2, 0) // Song 3 to the front
        q.moveTo(0)
        assertEquals("Song 3", q.current()?.title)
        val nextIndex = q.nextIndex()
        assertTrue("expected a next track", nextIndex != null)
        assertEquals("Song 1", q.all()[nextIndex!!].title)
    }
}
