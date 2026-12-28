package com.lyricssync.app.player

import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineLoopTest {

    private fun lines(vararg pairs: Pair<Long, String>): List<LyricLine> =
        pairs.map { LyricLine(it.first, it.second) }

    private fun armedLoop(lyrics: List<LyricLine>, durationMs: Long = 30_000L): LineLoop =
        LineLoop().apply {
            toggleMode()
            updateLyrics(lyrics, 0L, durationMs)
        }

    @Test
    fun rangeStartsThreeHundredMsEarlyAndEndsAtNextTimedLine() {
        val lyrics = lines(1_000L to "one", 4_000L to "two", 9_000L to "three")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 30_000L)!!

        assertEquals(700L, range.startMs)
        assertEquals(4_000L, range.endMs)
        assertFalse(range.endsWithSong)
        assertTrue(range.contains(700L, 30_000L))
        assertTrue(range.contains(3_999L, 30_000L))
        assertFalse(range.contains(4_000L, 30_000L))
    }

    @Test
    fun secondTapExtendsAcrossEveryRowBetweenTheEndpoints() {
        val loop = armedLoop(
            lines(1_000L to "one", 3_000L to "", 5_000L to "two", 9_000L to "three")
        )

        assertEquals(LineLoop.TapResult.STARTED, loop.selectLine(0, 1.5f).result)
        val extended = loop.selectLine(2, 1.5f)

        assertEquals(LineLoop.TapResult.EXTENDED, extended.result)
        assertEquals(0, extended.range!!.firstLine)
        assertEquals(2, extended.range.lastLine)
        assertEquals(3, extended.range.lineCount)
        assertEquals(700L, extended.range.startMs)
        assertEquals(9_000L, extended.range.endMs)
        assertEquals(0, loop.repeatCount)
    }

    @Test
    fun tappingInsideEndsTheRangeAndRestoresNormalSpeed() {
        val loop = armedLoop(lines(1_000L to "one", 4_000L to "two", 9_000L to "three"))
        loop.selectLine(0, 1.5f)
        assertTrue(loop.setTemporarySpeed(0.5f))

        val ended = loop.selectLine(0, 1.5f)

        assertEquals(LineLoop.TapResult.ENDED, ended.result)
        assertNull(loop.range)
        assertEquals(1.5f, loop.temporarySpeed, 0.001f)
        assertTrue(loop.modeEnabled)
    }

    @Test
    fun lastLineUsesSongEndAndWaitsForAnUnknownDuration() {
        val lyrics = lines(1_000L to "one", 9_000L to "last")
        val unknown = LineLoop.calculateRange(lyrics, 1, 1, durationMs = 0L)!!
        assertNull(unknown.endMs)
        assertTrue(unknown.endsWithSong)

        val known = LineLoop.calculateRange(lyrics, 1, 1, durationMs = 12_000L)!!
        assertEquals(12_000L, known.endMs)
        assertTrue(known.endsWithSong)
    }

    @Test
    fun durationUpdateResolvesSongEndWithoutResettingTheRange() {
        val loop = armedLoop(lines(1_000L to "one", 9_000L to "last"), durationMs = 0L)
        loop.selectLine(1, 1f)
        loop.restarted()
        assertNull(loop.range!!.endMs)

        val update = loop.updateDuration(12_000L)

        assertTrue(update.rangeChanged)
        assertFalse(update.ended)
        assertEquals(12_000L, loop.range!!.endMs)
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun duplicateTimestampsDoNotCreateAZeroLengthBoundary() {
        val lyrics = lines(1_000L to "one", 1_000L to "duplicate", 3_000L to "next")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 10_000L)!!

        assertEquals(700L, range.startMs)
        assertEquals(3_000L, range.endMs)
        assertTrue(range.endMs!! > range.startMs)
    }

    @Test
    fun blankAndUntimedRowsAreContainedButCannotBeEndpoints() {
        val lyrics = lines(
            1_000L to "one",
            -1L to "draft",
            2_000L to "",
            4_000L to "two",
            8_000L to "three"
        )
        val loop = armedLoop(lyrics)

        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(1, 1f).result)
        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(2, 1f).result)
        loop.selectLine(0, 1f)
        val extended = loop.selectLine(3, 1f)

        val active = extended.range!!
        assertEquals(0, active.firstLine)
        assertEquals(3, active.lastLine)
        assertEquals(8_000L, active.endMs)
    }

    @Test
    fun aBlankTimedRowCanBeTheNextBoundaryButNotAnEndpoint() {
        val lyrics = lines(1_000L to "one", 2_000L to "", 4_000L to "two")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 10_000L)!!
        assertEquals(2_000L, range.endMs)

        val loop = armedLoop(lyrics)
        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(1, 1f).result)
        assertNull(loop.range)
    }

    @Test
    fun veryShortPositiveRangeIsNotCollapsed() {
        val lyrics = lines(0L to "short", 1L to "next", 2_000L to "later")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 2_000L)!!

        assertEquals(0L, range.startMs)
        assertEquals(1L, range.endMs)
        assertTrue(range.endMs!! > range.startMs)
    }

    @Test
    fun positiveOffsetMovesLoopLaterWithoutResettingRepeats() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two", 9_000L to "three"))
        loop.selectLine(0, 1f)
        loop.restarted()

        val update = loop.updateLyrics(
            lines(1_000L to "one", 5_000L to "two", 9_000L to "three"),
            newOffsetMs = 1_000L,
            newDurationMs = 30_000L
        )

        assertTrue(update.rangeChanged)
        assertFalse(update.ended)
        // Original 1 s line + 1 s later offset = 2 s; the 300 ms lead-in is 1.7 s.
        assertEquals(1_700L, loop.range!!.startMs)
        assertEquals(6_000L, loop.range!!.endMs)
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun negativeOffsetClampsAnEarlierLineToTheStartOfAudio() {
        val range = LineLoop.calculateRange(
            lines(1_000L to "one", 5_000L to "two"),
            0,
            0,
            offsetMs = -2_000L,
            durationMs = 10_000L
        )!!

        assertEquals(0L, range.startMs)
        assertEquals(3_000L, range.endMs)
    }

    @Test
    fun previewKeepsALoopUntilTheDraftIsFinalized() {
        val lyrics = lines(1_000L to "one", 5_000L to "two")
        val loop = armedLoop(lyrics, durationMs = 10_000L)
        loop.selectLine(0, 1f)
        val originalRange = loop.range

        val preview = loop.updateLyrics(
            lyrics,
            newOffsetMs = 10_000L,
            newDurationMs = 10_000L,
            preserveRangeOnInvalid = true
        )
        assertFalse(preview.ended)
        assertEquals(originalRange, loop.range)

        val restored = loop.updateLyrics(lyrics, 0L, 10_000L)
        assertFalse(restored.ended)
        assertEquals(originalRange, loop.range)
    }

    @Test
    fun anEditedUnselectableEndpointEndsTheRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(1, 1.25f)
        loop.setTemporarySpeed(0.75f)

        val update = loop.updateLyrics(
            lines(1_000L to "one", -1L to "draft"),
            0L,
            30_000L
        )

        assertTrue(update.ended)
        assertNull(loop.range)
        assertEquals(1.25f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun replacingAnEndpointWithDifferentWordsEndsTheOldRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1f)

        val update = loop.updateLyrics(
            lines(1_000L to "replacement", 5_000L to "two"),
            0L,
            30_000L
        )

        assertTrue(update.ended)
        assertNull(loop.range)
    }

    @Test
    fun temporarySpeedChoicesAreValidatedAndRestored() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1.5f)

        assertEquals(1f, loop.temporarySpeed, 0.001f)
        assertTrue(loop.setTemporarySpeed(0.5f))
        assertTrue(loop.setTemporarySpeed(0.75f))
        assertFalse(loop.setTemporarySpeed(1.25f))
        assertEquals(0.75f, loop.temporarySpeed, 0.001f)

        loop.endRange()
        assertEquals(1.5f, loop.normalSpeed, 0.001f)
        assertEquals(1.5f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun tickReportsRestartAndStartSeekAtTheRangeBoundaries() {
        val loop = armedLoop(lines(1_000L to "one", 4_000L to "two"))
        loop.selectLine(0, 1f)

        assertEquals(LineLoop.TickResult.SEEK_START, loop.tick(699L))
        assertEquals(LineLoop.TickResult.NONE, loop.tick(700L))
        assertEquals(LineLoop.TickResult.NONE, loop.tick(3_999L))
        assertEquals(LineLoop.TickResult.RESTART, loop.tick(4_000L))
        loop.restarted()
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun sameWordTimestampRefreshRecalculatesWithoutEndingTheLoop() {
        val original = lines(1_000L to "one", 5_000L to "two", 9_000L to "three")
        val loop = armedLoop(original)
        loop.selectLine(0, 1.5f)
        assertTrue(loop.setTemporarySpeed(0.5f))
        loop.restarted()

        val refreshed = original.mapIndexed { index, line ->
            if (index == 0) line.copy(startMs = 1_500L) else line
        }
        val update = loop.updateLyrics(refreshed, 0L, 30_000L)

        assertFalse(update.ended)
        assertTrue(update.rangeChanged)
        assertEquals(1_200L, loop.range!!.startMs)
        assertEquals(5_000L, loop.range!!.endMs)
        assertEquals(1, loop.repeatCount)
        assertEquals(0.5f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun sameWordEndpointThatBecomesUntimedEndsTheLoop() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1f)

        val update = loop.updateLyrics(
            lines(-1L to "one", 5_000L to "two"),
            0L,
            30_000L
        )

        assertTrue(update.ended)
        assertNull(loop.range)
    }

    @Test
    fun secondTapCanExtendBackwardsThroughEveryRowBetween() {
        val loop = armedLoop(
            lines(1_000L to "one", 3_000L to "two", 5_000L to "three", 9_000L to "four")
        )
        loop.selectLine(2, 1f)

        val extended = loop.selectLine(0, 1f)

        assertEquals(LineLoop.TapResult.EXTENDED, extended.result)
        assertEquals(0, extended.range!!.firstLine)
        assertEquals(2, extended.range.lastLine)
        assertEquals(700L, extended.range.startMs)
        assertEquals(9_000L, extended.range.endMs)
    }

    @Test
    fun normalSpeedChangedDuringLoopIsRestoredWhenItEnds() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1.5f)
        assertTrue(loop.setTemporarySpeed(0.5f))

        loop.setNormalSpeed(1.25f)
        assertEquals(0.5f, loop.temporarySpeed, 0.001f)
        loop.endRange()

        assertEquals(1.25f, loop.normalSpeed, 0.001f)
        assertEquals(1.25f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun disablingModeEndsAnActiveRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1f)

        assertFalse(loop.toggleMode())
        assertNull(loop.range)
        assertFalse(loop.modeEnabled)
    }
}
