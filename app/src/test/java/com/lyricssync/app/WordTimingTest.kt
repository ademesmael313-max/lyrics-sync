package com.lyricssync.app

import com.lyricssync.app.lrc.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Word-by-word karaoke rules: equal spreading, progress and character offsets. */
class WordTimingTest {

    @Test
    fun wordsAreSpreadEvenlyAcrossTheLine() {
        val words = WordTiming.words("we got so much motion", 10_000L, 15_000L)
        assertEquals(5, words.size)
        assertEquals("we", words.first().text)
        assertEquals("motion", words.last().text)
        assertEquals(10_000L, words.first().startMs)
        assertEquals(15_000L, words.last().endMs)
        // 5 words over 5 s -> the middle gaps share the remainder.
        words.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
        assertTrue(words[1].endMs - words[1].startMs == 1_000L)
        assertEquals(12_000L, words[2].startMs)
        assertEquals(13_000L, words[2].endMs)
        // Irregular spacing still splits on single spaces.
        assertEquals(3, WordTiming.words("a   b\tc", 0L, 3_000L).size)
    }

    @Test
    fun untimedOrEmptyLinesAreSafe() {
        assertTrue(WordTiming.words("", 0L, 1000L).isEmpty())
        assertTrue(WordTiming.words("   ", 0L, 1000L).isEmpty())
        val zero = WordTiming.words("one two", 5_000L, 5_000L)
        assertEquals(2, zero.size)
        assertEquals(0L, zero[0].endMs - zero[0].startMs)
    }

    @Test
    fun progressClampsToTheLine() {
        assertEquals(0f, WordTiming.progress(10_000L, 20_000L, 9_000L), 0.001f)
        assertEquals(0.5f, WordTiming.progress(10_000L, 20_000L, 15_000L), 0.001f)
        assertEquals(1f, WordTiming.progress(10_000L, 20_000L, 30_000L), 0.001f)
        assertEquals(0f, WordTiming.progress(10_000L, 10_000L, 10_000L), 0.001f)
    }

    @Test
    fun charOffsetLandsOnWordBoundaries() {
        val text = "someone hit your block up"
        assertEquals(0, WordTiming.charOffset(text, 0L, 4_000L, 0L))
        // 1 s of a 4 s line = 1 of 5 words ("someone").
        assertEquals("someone".length, WordTiming.charOffset(text, 0L, 4_000L, 1_000L))
        // 1.9 s of a 4 s line spreads over five words: still one word.
        assertEquals("someone".length, WordTiming.charOffset(text, 0L, 4_000L, 1_100L))
        // 2 s = two words -> "someone hit".
        assertEquals("someone hit".length, WordTiming.charOffset(text, 0L, 4_000L, 2_000L))
        // Fully sung: whole text.
        assertEquals(text.length, WordTiming.charOffset(text, 0L, 4_000L, 9_000L))
        // Never exceeds the text length.
        assertEquals(text.length, WordTiming.charOffset(text, 0L, 4_000L, 1_000_000L))
    }

    @Test
    fun renderedWidthsWeightWordTiming() {
        val words = WordTiming.wordsByWidth(
            "short muchlonger tiny",
            1_000L,
            6_000L,
            floatArrayOf(1f, 3f, 1f)
        )
        assertEquals(3, words.size)
        assertEquals(1_000L, words[0].startMs)
        assertEquals(2_000L, words[0].endMs)
        assertEquals(2_000L, words[1].startMs)
        assertEquals(5_000L, words[1].endMs)
        assertEquals(5_000L, words[2].startMs)
        assertEquals(6_000L, words[2].endMs)
    }

    @Test
    fun invalidWidthsFallBackSafely() {
        val words = WordTiming.wordsByWidth(
            "one two", 0L, 2_000L, floatArrayOf(0f, Float.NaN)
        )
        assertEquals(2, words.size)
        assertEquals(1_000L, words[0].endMs - words[0].startMs)
        assertEquals(1_000L, words[1].endMs - words[1].startMs)
        assertEquals(2, WordTiming.wordsByWidth(
            "one two", 0L, 2_000L, floatArrayOf(1f)
        ).size)
    }
}
