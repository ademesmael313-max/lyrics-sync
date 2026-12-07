package com.lyricssync.app

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain JVM tests for the lyric engine (run with `./gradlew :app:testDebugUnitTest`). */
class LrcTest {

    @Test
    fun parsesTimestampsWithDifferentPrecisions() {
        val doc = Lrc.parse(
            """
            [00:01]one
            [00:02.5]two
            [00:03.25]three
            [00:04.123]four
            """.trimIndent()
        )
        assertEquals(listOf(1_000L, 2_500L, 3_250L, 4_123L), doc.lines.map { it.startMs })
    }

    @Test
    fun readsMetadataTags() {
        val doc = Lrc.parse("[ti:Golden Hour]\n[ar:Someone]\n[00:01.00]line")
        assertEquals("Golden Hour", doc.tags["ti"])
        assertEquals("Someone", doc.tags["ar"])
    }

    @Test
    fun expandsRepeatedTimestamps() {
        val doc = Lrc.parse("[00:10.00][00:40.00]chorus")
        assertEquals(2, doc.lines.size)
        assertEquals(listOf(10_000L, 40_000L), doc.lines.map { it.startMs })
        assertTrue(doc.lines.all { it.text == "chorus" })
    }

    @Test
    fun keepsUnstampedLinesAsDrafts() {
        val doc = Lrc.parse("[00:05.00]first\nnot stamped yet")
        assertEquals(2, doc.lines.size)
        // Timed lines sort before drafts
        assertTrue(doc.lines[0].isTimed)
        assertFalse(doc.lines[1].isTimed)
        assertEquals(-1L, doc.lines[1].startMs)
    }

    @Test
    fun roundTripsThroughFormat() {
        val source = """
            [ti:Round Trip]
            [ar:Tester]
            [00:01.000]one
            [01:02.345]two
        """.trimIndent()
        val once = Lrc.format(Lrc.parse(source))
        val twice = Lrc.format(Lrc.parse(once))
        assertEquals(once, twice)
        assertEquals("Round Trip", Lrc.parse(once).tags["ti"])
    }

    @Test
    fun formatsStampsAsMinutesSecondsMillis() {
        assertEquals("[00:00.000]", Lrc.stamp(0))
        assertEquals("[01:02.345]", Lrc.stamp(62_345))
        assertEquals("[10:00.000]", Lrc.stamp(600_000))
    }

    @Test
    fun clockStringsAreHumanReadable() {
        assertEquals("0:00", Lrc.clock(0))
        assertEquals("1:05", Lrc.clock(65_000))
        assertEquals("2:05.500", Lrc.clockFine(125_500))
        assertEquals("--:--.---", Lrc.clockFine(-1))
    }

    @Test
    fun findsActiveLineWithBinarySearch() {
        val lines = listOf(
            LyricLine(1_000, "a"),
            LyricLine(5_000, "b"),
            LyricLine(9_000, "c")
        )
        assertEquals(-1, Lrc.indexAt(lines, 0))
        assertEquals(-1, Lrc.indexAt(lines, 999))
        assertEquals(0, Lrc.indexAt(lines, 1_000))
        assertEquals(1, Lrc.indexAt(lines, 7_000))
        assertEquals(2, Lrc.indexAt(lines, 90_000))
    }

    @Test
    fun shiftMovesTimedLinesAndClampsAtZero() {
        val lines = listOf(LyricLine(2_000, "a"), LyricLine(9_000, "b"), LyricLine(-1, "draft"))
        val shifted = Lrc.shift(lines, -500)
        assertEquals(1_500L, shifted[0].startMs)
        assertEquals(8_500L, shifted[1].startMs)
        assertEquals(-1L, shifted[2].startMs)

        val clamped = Lrc.shift(lines, -5_000)
        assertEquals(0L, clamped[0].startMs)
    }

    @Test
    fun draftsIgnoreBlankLines() {
        val lines = Lrc.drafts("one\n\n  \ntwo ")
        assertEquals(listOf("one", "two"), lines.map { it.text })
        assertTrue(lines.all { !it.isTimed })
    }
}
