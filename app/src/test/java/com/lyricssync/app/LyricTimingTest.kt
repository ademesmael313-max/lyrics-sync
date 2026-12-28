package com.lyricssync.app

import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricTimingTest {

    @Test
    fun savedRangeSurvivesAndWheelHasItsOwnRange() {
        assertEquals(-30_000L, LyricTiming.clamp(-40_000L))
        assertEquals(30_000L, LyricTiming.clamp(40_000L))
        assertEquals(50L, LyricTiming.clamp(50L))
        assertEquals(-50L, LyricTiming.clamp(-50L))
        assertEquals(-10_000L, LyricTiming.clampWheel(-20_000L))
        assertEquals(10_000L, LyricTiming.clampWheel(20_000L))
        assertEquals(20_000L, LyricTiming.clamp(20_000L))
    }

    @Test
    fun wheelSnapsToOneHundredMillisecondsInBothDirections() {
        assertEquals(200L, LyricTiming.quantize(249L))
        assertEquals(300L, LyricTiming.quantize(250L))
        assertEquals(-200L, LyricTiming.quantize(-249L))
        assertEquals(-300L, LyricTiming.quantize(-250L))
        assertEquals(10_000L, LyricTiming.quantize(9_999L))
        assertEquals(-10_000L, LyricTiming.quantize(-9_999L))
    }

    @Test
    fun positiveOffsetDelaysAndNegativeOffsetAdvancesLyrics() {
        assertEquals(10_000L, LyricTiming.correctedPosition(12_000L, 2_000L))
        assertEquals(10_000L, LyricTiming.correctedPosition(8_000L, -2_000L))
        assertEquals(-10_000L, LyricTiming.correctedPosition(0L, 10_000L))
    }

    @Test
    fun audibleStartUsesTheSameSignAndNeverGoesBeforeZero() {
        assertEquals(3_000L, LyricTiming.audioStart(1_000L, 2_000L))
        assertEquals(0L, LyricTiming.audioStart(1_000L, -2_000L))
        assertEquals(-1L, LyricTiming.audioStart(-1L, 2_000L))
    }

    @Test
    fun tapCalculatesAndSnapsTheCorrection() {
        assertEquals(2_000L, LyricTiming.offsetForTap(10_000L, 12_000L))
        assertEquals(-2_000L, LyricTiming.offsetForTap(10_000L, 8_000L))
        assertEquals(300L, LyricTiming.offsetForTap(10_000L, 10_250L))
        assertNull(LyricTiming.offsetForTap(-1L, 12_000L))
    }

    @Test
    fun labelIsPlainAndDoesNotRoundFineNudgesAway() {
        assertEquals("Lyrics in step", LyricTiming.label(0L))
        assertEquals("Lyrics 0.3 s later", LyricTiming.label(300L))
        assertEquals("Lyrics 0.3 s earlier", LyricTiming.label(-300L))
        assertEquals("Lyrics 50 ms later", LyricTiming.label(50L))
        assertEquals("Lyrics 10.0 s earlier", LyricTiming.label(-10_000L))
    }

    @Test
    fun exportShiftCreatesACopyAndClampsAtZero() {
        val original = listOf(LyricLine(1_000L, "one"), LyricLine(-1L, "draft"))
        val later = LyricTiming.shiftedLines(original, 2_000L)
        assertEquals(3_000L, later[0].startMs)
        assertEquals(-1L, later[1].startMs)
        assertEquals(1_000L, original[0].startMs)

        val earlier = LyricTiming.shiftedLines(original, -5_000L)
        assertEquals(0L, earlier[0].startMs)
        assertEquals(1_000L, original[0].startMs)
    }
}
