package com.lyricssync.app

import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlaylistEdit
import com.lyricssync.app.player.Queue
import com.lyricssync.app.player.QueueRemoval
import com.lyricssync.app.player.QueueRemovalMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for occurrence-safe removal, undo, and the collapse timeline. */
class QueueRemovalTest {

    private fun track(id: Long, title: String = "Song $id") = Track(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        folder = "/storage/music/$title.mp3",
        uri = "content://media/external/audio/media/$id"
    )

    @Test
    fun duplicateOccurrencesAreRemovedAndRestoredByIdNotUri() {
        val duplicate = track(7, "Same song")
        val other = track(8, "Other")
        val queue = Queue(listOf(duplicate, duplicate, other), startIndex = 1)
        val ids = queue.occurrenceIds()
        assertEquals(3, ids.distinct().size)
        assertTrue(ids[0] != ids[1])

        assertTrue(queue.removeOccurrence(ids[0]))
        assertEquals(listOf(duplicate, other), queue.all())
        assertEquals(ids[1], queue.occurrenceIdAt(0))
        assertEquals(0, queue.currentIndex())

        assertTrue(queue.insertAt(0, duplicate, ids[0]))
        assertEquals(listOf(duplicate, duplicate, other), queue.all())
        assertEquals(ids.toList(), queue.occurrenceIds())
        assertEquals(1, queue.currentIndex())
    }

    @Test
    fun quickSuccessiveRemovalsCannotDeleteTheWrongDuplicate() {
        val duplicate = track(7, "Same song")
        val other = track(8, "Other")
        val queue = Queue(listOf(duplicate, duplicate, other), startIndex = 2)
        val ids = queue.occurrenceIds()

        assertTrue(queue.removeOccurrence(ids[0]))
        assertTrue(queue.removeOccurrence(ids[1]))
        assertEquals(listOf(other), queue.all())
        assertEquals(listOf(ids[2]), queue.occurrenceIds())
        assertEquals(0, queue.currentIndex())

        // Restoring the second occurrence must not reuse the first one's ID.
        assertTrue(queue.insertAt(1, duplicate, ids[1]))
        assertEquals(listOf(other, duplicate), queue.all())
        assertEquals(listOf(ids[2], ids[1]), queue.occurrenceIds())
        assertFalse(queue.insertAt(0, duplicate, ids[1]))
    }

    @Test
    fun firstLastAndOnlyRowsCanBeRemovedAndUndone() {
        val first = track(1)
        val last = track(2)
        val queue = Queue(listOf(first, last), startIndex = 0)
        val firstId = queue.occurrenceIdAt(0)!!
        val lastId = queue.occurrenceIdAt(1)!!

        assertTrue(queue.removeOccurrence(firstId))
        assertEquals(listOf(last), queue.all())
        assertTrue(queue.removeOccurrence(lastId))
        assertTrue(queue.isEmpty)
        assertEquals(-1, queue.currentIndex())

        assertTrue(queue.insertAt(0, first, firstId))
        assertTrue(queue.insertAt(1, last, lastId))
        assertEquals(listOf(first, last), queue.all())
        assertEquals(listOf(firstId, lastId), queue.occurrenceIds())
    }

    @Test
    fun removalRecordKeepsTheOriginalUndoPosition() {
        val rows = listOf(track(1), track(2), track(3))
        val before = rows.toList()
        val removal = QueueRemoval(42L, 1, rows[1], before, restoreIndex = 1)
        assertEquals(listOf(rows[0], rows[2]), removal.after)
        assertEquals(1, removal.restoreIndex)
        assertEquals(before, removal.before)
    }

    @Test
    fun playlistEditRemovesAndInsertsOneDuplicateOccurrence() {
        val uris = listOf("a", "b", "a", "c")
        val removed = PlaylistEdit.removeAt(uris, 2)
        assertEquals(listOf("a", "b", "c"), removed)
        assertEquals(uris, PlaylistEdit.insertAt(removed!!, 2, "a"))
        assertNull(PlaylistEdit.removeAt(uris, -1))
        assertNull(PlaylistEdit.insertAt(uris, 9, "a"))
    }

    @Test
    fun reorderKeepsOccurrenceIdsAttachedToTheirRows() {
        val rows = listOf(track(1), track(2), track(3))
        val queue = Queue(rows, startIndex = 1)
        val ids = queue.occurrenceIds()
        val playingId = queue.occurrenceIdAt(queue.currentIndex())!!

        queue.reorder(0, 2)
        assertEquals(listOf(ids[1], ids[2], ids[0]), queue.occurrenceIds())
        assertEquals(playingId, queue.occurrenceIdAt(queue.currentIndex()))
        assertTrue(queue.removeOccurrence(ids[0]))
        assertEquals(listOf(rows[1], rows[2]), queue.all())
    }

    @Test
    fun undoAfterEarlierRemovalUsesSurvivingOccurrenceNeighborhood() {
        val rows = listOf(track(1), track(2), track(3))
        val queue = Queue(rows, startIndex = 0)
        val ids = queue.occurrenceIds()
        assertTrue(queue.removeOccurrence(ids[0]))

        val secondIndex = queue.indexOfOccurrence(ids[1])
        val secondBefore = queue.all()
        val secondBeforeIds = queue.occurrenceIds()
        val secondRemoval = QueueRemoval(
            occurrenceId = ids[1],
            index = secondIndex,
            track = rows[1],
            before = secondBefore,
            restoreIndex = 1, // original numeric position before the first removal
            beforeIds = secondBeforeIds
        )
        assertTrue(queue.removeOccurrence(ids[1]))
        assertEquals(listOf(rows[2]), queue.all())

        val restoreIndex = QueueRemovalMath.restorationIndex(
            secondRemoval, queue.occurrenceIds()
        )
        assertEquals(0, restoreIndex)
        assertTrue(queue.insertAt(restoreIndex, rows[1], ids[1]))
        assertEquals(listOf(rows[1], rows[2]), queue.all())
        assertEquals(listOf(ids[1], ids[2]), queue.occurrenceIds())
    }

    @Test
    fun duplicateUndoAfterEarlierDuplicateKeepsIdentityAndOrder() {
        val duplicate = track(7, "Same song")
        val other = track(8, "Other")
        val queue = Queue(listOf(duplicate, duplicate, other), startIndex = 0)
        val ids = queue.occurrenceIds()
        assertTrue(queue.removeOccurrence(ids[0]))

        val removal = QueueRemoval(
            occurrenceId = ids[1],
            index = 0,
            track = duplicate,
            before = queue.all(),
            restoreIndex = 1,
            beforeIds = queue.occurrenceIds()
        )
        assertTrue(queue.removeOccurrence(ids[1]))
        val restoreIndex = QueueRemovalMath.restorationIndex(
            removal, queue.occurrenceIds()
        )
        assertEquals(0, restoreIndex)
        assertTrue(queue.insertAt(restoreIndex, duplicate, ids[1]))
        assertEquals(listOf(duplicate, other), queue.all())
        assertEquals(listOf(ids[1], ids[2]), queue.occurrenceIds())
    }

    @Test
    fun reverseCommitOrderRestoresAnEntireDuplicateSafeBatch() {
        val rows = listOf(track(1), track(2), track(3))
        val queue = Queue(rows, startIndex = 0)
        val ids = queue.occurrenceIds()
        val records = ArrayList<QueueRemoval>()

        // This is the same reverse-commit-order rule used by bulk undo. Each
        // record's commit index describes the list at that exact commit.
        for (occurrenceId in ids) {
            val index = queue.indexOfOccurrence(occurrenceId)
            val before = queue.all()
            val track = before[index]
            records.add(QueueRemoval(occurrenceId, index, track, before))
            assertTrue(queue.removeOccurrence(occurrenceId))
        }
        assertTrue(queue.isEmpty)

        for (record in records.asReversed()) {
            val index = record.index.coerceIn(0, queue.size)
            assertTrue(queue.insertAt(index, record.track, record.occurrenceId))
        }
        assertEquals(rows, queue.all())
        assertEquals(ids, queue.occurrenceIds())
    }

    @Test
    fun timelineUsesColorThenHoldThenOneSmoothFold() {
        assertEquals(0f, QueueRemovalMath.colorProgress(0L), 0.0001f)
        assertEquals(1f, QueueRemovalMath.colorProgress(150L), 0.0001f)
        assertEquals(1f, QueueRemovalMath.colorProgress(300L), 0.0001f)
        assertEquals(0f, QueueRemovalMath.foldProgress(150L), 0.0001f)
        assertEquals(0f, QueueRemovalMath.foldProgress(300L), 0.0001f)
        assertEquals(1f, QueueRemovalMath.foldProgress(750L), 0.0001f)
        assertEquals(100, QueueRemovalMath.heightAt(100, 300L))
        assertEquals(0, QueueRemovalMath.heightAt(100, 750L))
        assertEquals(1f, QueueRemovalMath.scaleAt(300L), 0.0001f)
        assertEquals(0f, QueueRemovalMath.scaleAt(750L), 0.0001f)
        assertTrue(QueueRemovalMath.foldProgress(525L) in 0f..1f)
        assertEquals(750L, QueueRemovalMath.TOTAL_DURATION_MS)
    }

    @Test
    fun editorNormalizationCanRetainDuplicatesWithoutChangingLegacySanitise() {
        assertEquals(listOf("a", "a"), PlaylistEdit.sanitiseOccurrences(listOf("a", "", "a")))
        assertEquals(listOf("a"), PlaylistEdit.sanitise(listOf("a", "a")))
    }
}
