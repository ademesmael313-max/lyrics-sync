package com.lyricssync.app

import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.ui.LyricIslandTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricIslandTimingTest {

    @Test
    fun explicitBlankMarkerLongGapIsReported() {
        val lines = listOf(
            LyricLine(0L, "first line"),
            LyricLine(1_000L, ""),
            LyricLine(10_000L, "next line")
        )
        val gap = LyricIslandTiming.longGap(lines, activeIndex = 0, positionMs = 5_000L)
        assertEquals(1_000L, gap?.startMs)
        assertEquals(10_000L, gap?.endMs)
    }

    @Test
    fun shortBlankGapDoesNotShrinkIsland() {
        val lines = listOf(
            LyricLine(0L, "first line"),
            LyricLine(1_000L, ""),
            LyricLine(5_000L, "next line")
        )
        assertNull(LyricIslandTiming.longGap(lines, activeIndex = 0, positionMs = 3_000L))
    }

    @Test
    fun estimatedGapMustContainEightSeconds() {
        val lines = listOf(LyricLine(0L, "first line"), LyricLine(13_000L, "next line"))
        val gap = LyricIslandTiming.longGap(lines, activeIndex = 0, positionMs = 7_000L)
        assertEquals(5_000L, gap?.startMs)
        assertEquals(8_000L, gap?.durationMs)
        assertNull(LyricIslandTiming.longGap(lines, activeIndex = 0, positionMs = 4_000L))
    }

    @Test
    fun untimedLyricsNeverTriggerAutomaticShrink() {
        val lines = listOf(LyricLine(-1L, "draft"), LyricLine(-1L, "draft two"))
        assertNull(LyricIslandTiming.longGap(lines, activeIndex = -1, positionMs = 20_000L))
    }
}
