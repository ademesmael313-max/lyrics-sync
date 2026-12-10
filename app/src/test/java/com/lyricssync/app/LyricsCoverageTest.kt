package com.lyricssync.app

import com.lyricssync.app.lrc.LyricsCoverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules behind the automatic lyric fill: which songs get looked up, which
 * results are worth saving, and what the one summary line says.
 */
class LyricsCoverageTest {

    private fun song(
        uri: String = "content://media/audio/1",
        title: String = "Golden Hour",
        artist: String = "Nova",
        durationMs: Long = 200_000,
        path: String = "/storage/Music/a.mp3"
    ) = LyricsCoverage.Candidate(uri, title, artist, durationMs, path)

    @Test
    fun storeIdMatchesTheSheetFormula() {
        // "track-" + hashCode as unsigned hex: the same id LyricsActivity writes, so a
        // filled song is found by the sheet without a second lookup path.
        val uri = "content://media/external/audio/media/42"
        val expected = "track-" + uri.hashCode().toUInt().toString(16)
        assertEquals(expected, LyricsCoverage.storeId(uri))
    }

    @Test
    fun storeIdIsStableAndDistinct() {
        val a = LyricsCoverage.storeId("content://a")
        val b = LyricsCoverage.storeId("content://b")
        assertTrue(a.startsWith("track-"))
        assertEquals(a, LyricsCoverage.storeId("content://a"))
        assertTrue(a != b)
    }

    @Test
    fun everySongIsACandidateWhenNothingIsKnown() {
        val songs = listOf(song(), song(uri = "content://2", path = "/storage/Music/b.mp3"))
        val out = LyricsCoverage.candidates(
            songs = songs,
            storedIds = emptySet(),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = emptyMap(),
            now = 1_000L
        )
        assertEquals(2, out.size)
    }

    @Test
    fun aStoredCopyIsSkipped() {
        val track = song()
        val out = LyricsCoverage.candidates(
            listOf(track),
            storedIds = setOf(LyricsCoverage.storeId(track.uri)),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = emptyMap(),
            now = 1_000L
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun aSiblingLrcIsSkipped() {
        val track = song(path = "/storage/Music/has.lrc-side.mp3")
        val out = LyricsCoverage.candidates(
            listOf(track),
            storedIds = emptySet(),
            siblingExists = { path -> path == track.path },
            demoTitles = emptySet(),
            failedAt = emptyMap(),
            now = 1_000L
        )
        // The sibling check is per file: a song whose neighbour has lyrics stays out.
        assertTrue(out.isEmpty())
    }

    @Test
    fun demoLyricsAreSkippedByTitle() {
        val out = LyricsCoverage.candidates(
            listOf(song(title = "Golden Hour")),
            storedIds = emptySet(),
            siblingExists = { false },
            demoTitles = setOf("Golden Hour"),
            failedAt = emptyMap(),
            now = 1_000L
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun aRecentFailureIsRemembered() {
        val track = song()
        val now = 10_000_000L
        val out = LyricsCoverage.candidates(
            listOf(track),
            storedIds = emptySet(),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = mapOf(track.uri to now - 1_000L),
            now = now
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun anOldFailureIsRetried() {
        val track = song()
        val now = 10_000_000_000L
        val out = LyricsCoverage.candidates(
            listOf(track),
            storedIds = emptySet(),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = mapOf(track.uri to now - LyricsCoverage.RETRY_AFTER_MS - 1L),
            now = now
        )
        assertEquals(1, out.size)
    }

    @Test
    fun aBlankUriIsNeverLookedUp() {
        val out = LyricsCoverage.candidates(
            listOf(song(uri = "")),
            storedIds = emptySet(),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = emptyMap(),
            now = 1_000L
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun orderIsPreserved() {
        val songs = listOf(
            song(uri = "content://1", title = "A", path = "/a.mp3"),
            song(uri = "content://2", title = "B", path = "/b.mp3"),
            song(uri = "content://3", title = "C", path = "/c.mp3")
        )
        val out = LyricsCoverage.candidates(
            songs,
            storedIds = setOf(LyricsCoverage.storeId("content://2")),
            siblingExists = { false },
            demoTitles = emptySet(),
            failedAt = emptyMap(),
            now = 1_000L
        )
        assertEquals(listOf("A", "C"), out.map { it.title })
    }

    @Test
    fun worthSavingNeedsTwoTimedLines() {
        assertTrue(
            LyricsCoverage.worthSaving(
                "[00:01.00]one\n[00:05.00]two\n[00:09.00]three"
            )
        )
        // A single stamped line does not scroll, so it is not "lyrics" yet.
        assertFalse(LyricsCoverage.worthSaving("[00:01.00]only one line"))
        assertFalse(LyricsCoverage.worthSaving("plain\ntext\nno timestamps"))
        assertFalse(LyricsCoverage.worthSaving(""))
        assertFalse(LyricsCoverage.worthSaving(null))
    }

    @Test
    fun resultSummaryNamesBothCounts() {
        val mixed = LyricsCoverage.Result(saved = 4, missing = 2, stopped = false)
        assertEquals("Added lyrics for 4, 2 still missing.", mixed.summary())
        assertTrue(mixed.isWorthReporting)
    }

    @Test
    fun resultSummaryIsSingularForOne() {
        assertEquals(
            "Added lyrics for 1 song.",
            LyricsCoverage.Result(saved = 1, missing = 0, stopped = false).summary()
        )
    }

    @Test
    fun aPassThatFoundNothingIsNotReported() {
        val nothing = LyricsCoverage.Result(saved = 0, missing = 7, stopped = false)
        assertFalse(nothing.isWorthReporting)
        assertEquals("No lyrics found in this pass.", nothing.summary())
    }

    @Test
    fun aStoppedPassIsReported() {
        val stopped = LyricsCoverage.Result(saved = 3, missing = 1, stopped = true)
        assertTrue(stopped.isWorthReporting)
        assertEquals("Stopped after 3 songs.", stopped.summary())
    }

    @Test
    fun stoppingBeforeAnythingSavedSaysSo() {
        val stopped = LyricsCoverage.Result(saved = 0, missing = 0, stopped = true)
        assertEquals("Stopped. No new lyrics were added.", stopped.summary())
        assertTrue(stopped.isWorthReporting)
    }
}
