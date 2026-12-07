package com.lyricssync.app

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricsFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules of the online lyric lookup: names, durations, JSON, ranking. */
class LyricsFinderTest {

    @Test
    fun cleanTitleDropsQualifiersAndFormatSuffixes() {
        assertEquals("Song", LyricsFinder.cleanTitle("Song (Remastered 2011)"))
        assertEquals("Song", LyricsFinder.cleanTitle("Song [Official Video]"))
        assertEquals("Song", LyricsFinder.cleanTitle("Song - Live at Wembley"))
        assertEquals("Song (Part 2)", LyricsFinder.cleanTitle("Song (Part 2)"))
        assertEquals("Plain", LyricsFinder.cleanTitle("  Plain  "))
        // Never returns blank, even for junk input.
        assertEquals("(((", LyricsFinder.cleanTitle("((("))
    }

    @Test
    fun normalizeIgnoresPunctuationAndCase() {
        assertEquals(LyricsFinder.normalize("Beyoncé!"), LyricsFinder.normalize("beyonce"))
        assertEquals("", LyricsFinder.normalize("  --  "))
    }

    @Test
    fun durationsParseFromSecondsAndClocks() {
        assertEquals(221_000L, LyricsFinder.parseDuration("221"))
        assertEquals(221_400L, LyricsFinder.parseDuration("3:41.4"))
        assertEquals(60_000L, LyricsFinder.parseDuration("1:00"))
        assertNull(LyricsFinder.parseDuration(""))
        assertNull(LyricsFinder.parseDuration("abc"))
        assertNull(LyricsFinder.parseDuration("0"))
    }

    @Test
    fun timedDetectionNeedsTwoStamps() {
        assertTrue(LyricsFinder.isTimed("[00:01.00]one\n[00:04.00]two"))
        assertFalse(LyricsFinder.isTimed("[00:01.00]only one"))
        assertFalse(LyricsFinder.isTimed("plain\ntext"))
    }

    @Test
    fun syncedOnlyKeepsTimedLinesAndRejectsPlainText() {
        val synced = LyricsFinder.syncedOnly("[ti:X]\n[00:01.00]a\n[00:03.50]b\nno stamp here")!!
        val doc = Lrc.parse(synced)
        assertEquals(2, doc.lines.size)
        assertTrue(doc.lines.all { it.isTimed })
        assertNull(LyricsFinder.syncedOnly("just text\nmore text"))
    }

    @Test
    fun estimatedTimingSpreadsLinesAcrossTheSong() {
        val timed = LyricsFinder.estimateTiming("one\ntwo\nthree\nfour", 200_000L)!!
        val lines = Lrc.parse(timed).lines
        assertEquals(4, lines.size)
        assertTrue(lines.all { it.isTimed })
        assertTrue(lines[0].startMs > 0L)
        assertTrue(lines[3].startMs < 200_000L)
        // Monotonic and roughly even.
        assertEquals(3L, lines.map { it.startMs }.zipWithNext { a, b -> b > a }.count { it }.toLong())
        assertNull(LyricsFinder.estimateTiming("one", 200_000L))
        assertNull(LyricsFinder.estimateTiming("one\ntwo", 1_000L))
    }

    @Test
    fun jsonReaderHandlesEscapes() {
        val blob = """{"id":1,"trackName":"Line \"one\"","syncedLyrics":"[00:01.00]a\n[00:02.00]b","plainLyrics":null,"instrumental":false}"""
        assertEquals("Line \"one\"", LyricsFinder.jsonString(blob, "trackName"))
        assertEquals("[00:01.00]a\n[00:02.00]b", LyricsFinder.jsonString(blob, "syncedLyrics"))
        assertNull(LyricsFinder.jsonString(blob, "plainLyrics"))
        assertEquals(1.0, LyricsFinder.jsonNumber(blob, "id")!!, 0.0001)
        assertFalse(LyricsFinder.jsonBoolean(blob, "instrumental"))
    }

    @Test
    fun objectsSplitArraysWithNestedQuotedBraces() {
        val array = """[{"a":"}{"},{"b":{"c":1}}]"""
        val objects = LyricsFinder.objects(array)
        assertEquals(2, objects.size)
        assertTrue(objects[0].contains("\"}{\""))
        assertEquals("{\"c\":1}", objects[1].substringAfter(":").dropLast(1))
    }

    @Test
    fun scoringPrefersExactNameAndMatchingDuration() {
        val hit = LyricsFinder.Hit("Song", "Artist", 200_000L, false, "[00:01.00]a\n[00:02.00]b", null)
        val good = LyricsFinder.score(hit, "Song", "Artist", 201_000L)
        val wrongTitle = LyricsFinder.score(hit.copy(trackName = "Other"), "Song", "Artist", 201_000L)
        val wrongLength = LyricsFinder.score(hit, "Song", "Artist", 320_000L)
        assertTrue(good > 0)
        assertEquals(-1, wrongTitle)
        assertTrue(good > wrongLength)
    }

    @Test
    fun bestHitPicksTheClosestCandidate() {
        val json = """
            [
              {"trackName":"Song","artistName":"Someone Else","duration":200,"instrumental":false,"syncedLyrics":"[00:01.00]a\n[00:02.00]b"},
              {"trackName":"Song (Live)","artistName":"Artist","duration":201,"instrumental":false,"syncedLyrics":"[00:01.00]x\n[00:02.00]y"},
              {"trackName":"Song","artistName":"Artist","duration":260,"instrumental":false,"syncedLyrics":"[00:01.00]p\n[00:02.00]q"},
              {"trackName":"Instrumental","artistName":"Artist","duration":200,"instrumental":true,"syncedLyrics":null}
            ]
        """.trimIndent()
        val best = LyricsFinder.bestHit(json, "Song", "Artist", 200_000L)
        assertNotNull(best)
        assertTrue(best!!.synced!!.contains("x"))
    }

    @Test
    fun urlsCarryTheExpectedQuery() {
        val exact = LyricsFinder.exactUrl("Song (Live)", "Artist", 221_400L)
        assertTrue(exact.startsWith("https://lrclib.net/api/get?"))
        assertTrue(exact.contains("track_name=Song&artist_name=Artist&duration=221"))
        val search = LyricsFinder.searchUrl("Song", "Artist")
        assertTrue(search.contains("q=Song+Artist") || search.contains("q=Song%20Artist"))
    }

    @Test
    fun plainFallbackUrlIsEscapedAndSkippedForUnknownArtists() {
        val url = LyricsFinder.plainUrl("My Song (Remastered)", "An Artist")!!
        assertEquals("https://api.lyrics.ovh/v1/An%20Artist/My%20Song", url)
        assertNull(LyricsFinder.plainUrl("Song", "Unknown artist"))
        assertNull(LyricsFinder.plainUrl("Song", ""))
    }
}
