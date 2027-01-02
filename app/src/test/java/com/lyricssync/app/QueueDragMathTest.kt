package com.lyricssync.app

import com.lyricssync.app.player.QueueDragMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the scroll and center-crossing rules used by both drag hosts. */
class QueueDragMathTest {

    @Test
    fun fixedRowTargetIncludesScrollPositionAndChildOffset() {
        // The first visible adapter row starts 30 px above the list. A finger at
        // y=50 is therefore in relative row 1 (absolute row 5), not row 4 as
        // y / rowHeight would suggest.
        assertEquals(5, QueueDragMath.fixedRowTarget(50, 80, 4, -30, 20))
        assertEquals(4, QueueDragMath.fixedRowTarget(0, 80, 4, -30, 20))
        assertEquals(6, QueueDragMath.fixedRowTarget(190, 80, 4, -30, 20))
    }

    @Test
    fun fixedRowTargetClampsAtFirstAndLastRows() {
        assertEquals(0, QueueDragMath.fixedRowTarget(-500, 80, 4, 0, 20))
        assertEquals(19, QueueDragMath.fixedRowTarget(5_000, 80, 4, 0, 20))
        assertEquals(-1, QueueDragMath.fixedRowTarget(10, 80, 0, 0, 0))
        assertEquals(-1, QueueDragMath.fixedRowTarget(10, 0, 0, 0, 20))
    }

    @Test
    fun centerCrossingMovesOnlyAfterCrossingAdjacentCenter() {
        val centers = listOf(50f, 150f, 250f, 350f)
        fun center(index: Int) = centers[index]

        assertEquals(0, QueueDragMath.advanceTarget(0, 149f, centers.size, ::center))
        assertEquals(1, QueueDragMath.advanceTarget(0, 151f, centers.size, ::center))
        assertEquals(1, QueueDragMath.advanceTarget(1, 149f, centers.size, ::center))
        assertEquals(0, QueueDragMath.advanceTarget(1, 49f, centers.size, ::center))
    }

    @Test
    fun aFastFingerCanCrossSeveralRowsButCannotPassTheEnds() {
        val centers = listOf(50f, 150f, 250f, 350f)
        fun center(index: Int) = centers[index]

        assertEquals(3, QueueDragMath.advanceTarget(0, 900f, centers.size, ::center))
        assertEquals(0, QueueDragMath.advanceTarget(3, -900f, centers.size, ::center))
        assertEquals(-1, QueueDragMath.advanceTarget(0, 100f, 0, ::center))
    }

    @Test
    fun currentSongIndexFollowsEveryMoveDirection() {
        assertEquals(3, QueueDragMath.movedIndexAfterMove(1, 1, 3))
        assertEquals(1, QueueDragMath.movedIndexAfterMove(2, 0, 2))
        assertEquals(3, QueueDragMath.movedIndexAfterMove(2, 3, 0))
        assertEquals(2, QueueDragMath.movedIndexAfterMove(2, 1, 1))
        assertEquals(2, QueueDragMath.movedIndexAfterMove(2, -1, 2))
        assertEquals(2, QueueDragMath.movedIndexAfterMove(2, 1, -1))
        assertEquals(-1, QueueDragMath.movedIndexAfterMove(-1, 0, 2))
    }

    @Test
    fun movePreservesDuplicateEntriesAndRejectsInvalidMoves() {
        val input = listOf("same", "same", "last")
        assertEquals(listOf("same", "last", "same"), QueueDragMath.move(input, 1, 2))
        assertNull(QueueDragMath.move(input, 0, 0))
        assertNull(QueueDragMath.move(input, -1, 2))
        assertNull(QueueDragMath.move(input, 0, 3))
        assertFalse(QueueDragMath.canMove(0, 0, input.size))
        assertTrue(QueueDragMath.canMove(0, 2, input.size))
    }

    @Test
    fun occurrenceIdsFollowRowsAndKeepDuplicateOccurrencesDistinct() {
        val update = QueueDragMath.reconcileOccurrenceIds(
            oldKeys = listOf("a", "b", "a"),
            oldIds = listOf(11L, 12L, 13L),
            newKeys = listOf("a", "a", "b"),
            nextId = 20L
        )
        assertEquals(listOf(11L, 13L, 12L), update.ids)
        assertEquals(20L, update.nextId)
    }

    @Test
    fun newlyAddedOccurrencesReceiveFreshIds() {
        val update = QueueDragMath.reconcileOccurrenceIds(
            oldKeys = listOf("a", "a"),
            oldIds = listOf(1L, 2L),
            newKeys = listOf("a", "b", "a"),
            nextId = 3L
        )
        assertEquals(listOf(1L, 3L, 2L), update.ids)
        assertEquals(4L, update.nextId)

        val collision = QueueDragMath.reconcileOccurrenceIds(
            oldKeys = listOf("a"),
            oldIds = listOf(1L),
            newKeys = listOf("a", "b"),
            nextId = 1L
        )
        assertEquals(listOf(1L, 2L), collision.ids)
        assertEquals(3L, collision.nextId)
    }
}
