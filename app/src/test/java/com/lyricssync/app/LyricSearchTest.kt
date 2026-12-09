package com.lyricssync.app

import com.lyricssync.app.lrc.LyricSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for search-by-lyric.
 *
 * The cases here are the ones that actually broke while this was being written:
 * accented letters never matched, and a three-letter query matched every song in
 * the library. Both are covered below so they cannot come back.
 */
class LyricSearchTest {

    private val pompeii = LyricSearch.Source(
        trackKey = "pompeii",
        lrcText = """
            [00:12.00]And the walls kept tumbling down
            [00:18.50]In the city that we love
            [00:25.00]Great clouds roll over the hills
        """.trimIndent()
    )

    private val hello = LyricSearch.Source(
        trackKey = "hello",
        lrcText = """
            [00:10.00]Hello, it's me
            [00:15.00]I was wondering if after all these years you'd like to meet
        """.trimIndent()
    )

    private val cafe = LyricSearch.Source(
        trackKey = "cafe",
        lrcText = "[00:05.00]We met at the café on the corner"
    )

    private val corpus = listOf(pompeii, hello, cafe)

    @Test
    fun findsTheSongFromAnExactLine() {
        val hits = LyricSearch.search(corpus, "and the walls kept tumbling down")
        assertEquals(1, hits.size)
        assertEquals("pompeii", hits.first().trackKey)
        assertEquals(0, hits.first().lineIndex)
    }

    @Test
    fun findsALineWhenSomeWordsAreForgotten() {
        // "walls tumbling" skipping "kept" is exactly how people remember a line.
        val hits = LyricSearch.search(corpus, "walls tumbling")
        assertEquals("pompeii", hits.first().trackKey)
    }

    @Test
    fun ignoresCaseAndApostrophes() {
        val hits = LyricSearch.search(corpus, "hello its me")
        assertEquals("hello", hits.first().trackKey)
        // "don't" and "dont" must be the same word.
        assertTrue(LyricSearch.scoreLine("Don't stop", "dont stop") > 0)
    }

    @Test
    fun ignoresAccents() {
        // This failed before folding: "cafe" and "café" were different strings.
        assertEquals("cafe", LyricSearch.search(corpus, "cafe on the corner").first().trackKey)
        assertTrue(LyricSearch.scoreLine("We met at the café", "cafe") > 0)
        // And in the other direction, accented query against plain text.
        assertTrue(LyricSearch.scoreLine("We met at the cafe", "café") > 0)
    }

    @Test
    fun rejectsQueriesTooShortToBeUseful() {
        // Three letters matched the entire library, which reads as a broken search.
        assertFalse(LyricSearch.isSearchable("the"))
        assertFalse(LyricSearch.isSearchable("you"))
        assertTrue(LyricSearch.isSearchable("walls"))
        assertTrue(LyricSearch.search(corpus, "the").isEmpty())
    }

    @Test
    fun returnsNothingForWordsThatAreNotThere() {
        assertTrue(LyricSearch.search(corpus, "xyzzy plugh").isEmpty())
    }

    @Test
    fun oneHitPerSongEvenWhenTheChorusRepeats() {
        val repeated = LyricSearch.Source(
            trackKey = "repeat",
            lrcText = """
                [00:01]hold on
                [00:02]hold on
                [00:03]hold on
            """.trimIndent()
        )
        assertEquals(1, LyricSearch.search(listOf(repeated), "hold on").size)
    }

    @Test
    fun reportsTheTimestampSoTheSheetCanJumpThere() {
        val hit = LyricSearch.search(corpus, "city that we love").first()
        assertEquals("pompeii", hit.trackKey)
        assertEquals(18_500L, hit.timeMs)
        // lineIndex counts the real lines of the document, for LyricsActivity.
        assertEquals(1, hit.lineIndex)
    }

    @Test
    fun prefersTheShortestLineAmongExactMatches() {
        val source = LyricSearch.Source(
            trackKey = "t",
            lrcText = """
                [00:01]I said the words and the words were long and the words went on
                [00:02]the words
            """.trimIndent()
        )
        val hit = LyricSearch.findIn(source, "the words")
        assertNotNull(hit)
        assertEquals(1, hit!!.lineIndex)
    }

    @Test
    fun snippetKeepsTheMatchedWordsVisible() {
        val long = "one two three four five six seven eight nine ten eleven twelve " +
            "thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty"
        val cut = LyricSearch.snippet(long, "seventeen")
        assertTrue(cut.length <= 82)
        assertTrue(cut.contains("seventeen"))
        assertTrue(cut.endsWith("…") || cut.startsWith("…"))
    }

    @Test
    fun blankAndUntimedLinesAreSkippedNotCrashed() {
        val messy = LyricSearch.Source(
            trackKey = "messy",
            lrcText = "[ti:Title]\n\n   \n[00:01]real line here"
        )
        val hit = LyricSearch.findIn(messy, "real line")
        assertNotNull(hit)
        // [00:01] is one second in; the header tag and the blank lines are skipped.
        assertEquals(1_000L, hit!!.timeMs)
        assertNull(LyricSearch.findIn(messy, "   "))
    }
}
