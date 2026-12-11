package com.lyricssync.app

import com.lyricssync.app.lrc.ActiveLine
import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which line the sheet bolds.
 *
 * These are the cases that made the active line land on the wrong lyric, written as
 * times rather than as screenshots: an intro, a stray stamp, a blank row.
 */
class ActiveLineTest {

    private fun timed(vararg pairs: Pair<Long, String>) =
        pairs.map { LyricLine(it.first, it.second) }

    /** The normal case: the bold moves as each stamp arrives. */
    @Test
    fun theBoldFollowsTheStamps() {
        val lines = timed(1_000L to "one", 5_000L to "two", 9_000L to "three")
        assertEquals(0, ActiveLine.activeAt(lines, 1_000L))
        assertEquals(0, ActiveLine.activeAt(lines, 4_999L))
        assertEquals(1, ActiveLine.activeAt(lines, 5_000L))
        assertEquals(2, ActiveLine.activeAt(lines, 60_000L))
    }

    /**
     * Before the first line nothing is bold. Bolding line one through a long intro
     * is the sheet claiming a line is being sung when the song has not started.
     */
    @Test
    fun anIntroHasNoActiveLine() {
        val lines = timed(14_000L to "first words")
        assertEquals(-1, ActiveLine.activeAt(lines, 0L))
        assertEquals(-1, ActiveLine.activeAt(lines, 13_999L))
        assertEquals(0, ActiveLine.activeAt(lines, 14_000L))
    }

    /**
     * A blank row is an instrumental marker, not a lyric: the bold belongs to the
     * stamp, and a stamp on a "♪" row means "the music reaches here".
     */
    @Test
    fun aBlankRowIsNeverTheBoldLine() {
        val lines = timed(1_000L to "sung", 6_000L to "", 12_000L to "next")
        assertEquals(0, ActiveLine.activeAt(lines, 6_000L))
        assertEquals(0, ActiveLine.activeAt(lines, 11_000L))
        assertEquals(2, ActiveLine.activeAt(lines, 12_000L))
        assertFalse(ActiveLine.isSung(lines[1]))
        assertTrue(ActiveLine.isSung(lines[0]))
    }

    /**
     * A tagger that is out by a few seconds leaves two stamps a fraction apart.
     * Flashing the first for 200 ms is a line nobody can read.
     */
    @Test
    fun aLineThatLivesUnderTheDwellDoesNotStealTheBold() {
        // A tagger that is out leaves a stamp that is replaced 900 ms later.
        val lines = timed(1_000L to "real line", 1_900L to "stray stamp", 2_800L to "after")
        // 1.95 s: the stray is technically current, but it is replaced before anyone
        // could read it, so the line being read keeps the bold.
        assertEquals(0, ActiveLine.activeAt(lines, 1_950L))
        // A line that lives long enough to read does get it.
        assertEquals(2, ActiveLine.activeAt(lines, 2_800L))
        assertEquals(2, ActiveLine.activeAt(lines, 20_000L))
    }

    @Test
    fun anUnsyncedSheetHighlightsNothing() {
        val plain = listOf(LyricLine(-1L, "a"), LyricLine(-1L, "b"))
        assertEquals(-1, ActiveLine.activeAt(plain, 10_000L))
        assertEquals(-1, ActiveLine.activeAt(emptyList(), 10_000L))
    }

    @Test
    fun nextAndPreviousSkipWhatCannotBeSung() {
        val lines = timed(1_000L to "one", 2_000L to "", 3_000L to "three", 4_000L to "four")
        assertEquals(2, ActiveLine.nextAfter(lines, 0))
        assertEquals(3, ActiveLine.nextAfter(lines, 2))
        assertEquals(0, ActiveLine.previousBefore(lines, 2))
        assertEquals(-1, ActiveLine.previousBefore(lines, 0))
        // From nothing, the first thing that is actually sung.
        assertEquals(0, ActiveLine.nextAfter(lines, -1))
    }

    @Test
    fun theLineFillUsesItsOwnSpan() {
        val lines = timed(10_000L to "one", 14_000L to "two")
        assertEquals(0f, ActiveLine.lineProgress(lines, 0, 10_000L), 0.001f)
        assertEquals(0.5f, ActiveLine.lineProgress(lines, 0, 12_000L), 0.001f)
        assertEquals(1f, ActiveLine.lineProgress(lines, 0, 30_000L), 0.001f)
        // The last line has no successor: four seconds, the same assumption the
        // editor makes when it stamps one.
        assertEquals(0.5f, ActiveLine.lineProgress(lines, 1, 16_000L), 0.001f)
    }

    /** Untimed rows mixed into a sorted sheet must not break the binary search. */
    @Test
    fun unsortedUntimedTailIsHandled() {
        val mixed = listOf(
            LyricLine(2_000L, "a"),
            LyricLine(5_000L, "b"),
            LyricLine(-1L, "unstamped c"),
            LyricLine(-1L, "unstamped d")
        )
        assertEquals(0, ActiveLine.activeAt(mixed, 2_500L))
        assertEquals(1, ActiveLine.activeAt(mixed, 8_000L))
    }
}
