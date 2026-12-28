package com.lyricssync.app

import com.lyricssync.app.driving.DrivingModeLogic
import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingModeLogicTest {

    private val lines = listOf(
        LyricLine(1_000L, "First line"),
        LyricLine(5_000L, "Second line"),
        LyricLine(9_000L, "")
    )

    @Test
    fun currentLineIsOnlyTheRowAtThePlayhead() {
        assertEquals("First line", DrivingModeLogic.currentLine(lines, 1_000L)?.text)
        assertEquals("Second line", DrivingModeLogic.currentLine(lines, 5_000L)?.text)
        assertNull(DrivingModeLogic.currentLine(lines, 999L))
        assertNull(DrivingModeLogic.currentLine(lines, 9_000L))
    }

    @Test
    fun untimedAndEmptyLyricsHaveNoCurrentLine() {
        assertNull(DrivingModeLogic.currentLine(emptyList(), 5_000L))
        assertNull(DrivingModeLogic.currentLine(listOf(LyricLine(-1L, "Plain text")), 5_000L))
    }

    @Test
    fun mixedAndUnsortedRowsStillUseTheCurrentTimedLine() {
        val mixed = listOf(
            LyricLine(-1L, "Draft"),
            LyricLine(5_000L, "Later"),
            LyricLine(1_000L, "First")
        )
        assertEquals("First", DrivingModeLogic.currentLine(mixed, 2_000L)?.text)
        assertEquals("Later", DrivingModeLogic.currentLine(mixed, 6_000L)?.text)
        assertNull(DrivingModeLogic.currentLine(mixed, 999L))
    }

    @Test
    fun leftIsNextAndRightIsPrevious() {
        assertEquals(DrivingModeLogic.Swipe.NEXT, DrivingModeLogic.swipeDirection(-1_400f, 100f))
        assertEquals(DrivingModeLogic.Swipe.PREVIOUS, DrivingModeLogic.swipeDirection(1_400f, -100f))
        assertEquals(DrivingModeLogic.Swipe.NONE, DrivingModeLogic.swipeDirection(500f, 0f))
        assertEquals(DrivingModeLogic.Swipe.NONE, DrivingModeLogic.swipeDirection(-1_400f, -1_500f))
    }

    @Test
    fun screenStaysOnOnlyForOpenResumedPlayingMode() {
        assertTrue(DrivingModeLogic.shouldKeepScreenOn(modeOpen = true, resumed = true, playing = true))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(true, true, false))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(true, false, true))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(false, true, true))
    }
}
