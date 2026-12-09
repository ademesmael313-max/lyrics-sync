package com.lyricssync.app

import com.lyricssync.app.media.Track
import com.lyricssync.app.recap.RecapBuilder
import com.lyricssync.app.recap.RecapRanking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the recap maths.
 *
 * The ranking is deliberately free of Android types (no Prefs, no View, no
 * Bitmap), which is what makes it testable here: these assertions run without a
 * device, and they are the part of the recap where a bug would be invisible on
 * screen — a wrong total or a mis-ranked artist looks plausible.
 */
class RecapTest {

    private fun track(id: Long, artist: String = "Artist", title: String = "Song $id") = Track(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        folder = "/storage/music/$title.mp3",
        uri = "content://media/external/audio/media/$id"
    )

    private val a = track(1, artist = "Adele")
    private val b = track(2, artist = "Adele")
    private val c = track(3, artist = "Beyoncé")

    @Test
    fun totalsCountEveryPlayIncludingSongsNoLongerInTheLibrary() {
        // A play of a deleted file still happened, so it belongs in the total but
        // cannot be named — the song lists are built from the library.
        val counts = mapOf(a.uri to 4, b.uri to 3, "content://gone" to 5)
        val ranking = RecapRanking.rank(counts, listOf(a, b, c), emptyMap())
        assertEquals(12, ranking.totalPlays)
        assertEquals(3, ranking.songsPlayed)
        assertEquals(2, ranking.topSongs.size)
        assertEquals(a, ranking.topSongs.first().track)
    }

    @Test
    fun topArtistSumsPlaysAcrossTheirSongs() {
        val counts = mapOf(a.uri to 4, b.uri to 3, c.uri to 6)
        val ranking = RecapRanking.rank(counts, listOf(a, b, c), emptyMap())
        // Adele: 7 across two songs; Beyoncé: 6 in one. The artist ranking is about
        // total plays, not the single biggest song.
        assertEquals("Adele", ranking.topArtist)
        assertEquals(7, ranking.topArtistPlays)
    }

    @Test
    fun mostReplayedIsTheHighestHeatPeakNotTheMostPlayedSong() {
        val counts = mapOf(a.uri to 9, b.uri to 2)
        val peaks = mapOf(a.uri to 3, b.uri to 40)
        val ranking = RecapRanking.rank(counts, listOf(a, b), peaks)
        assertEquals(a, ranking.topSongs.first().track)
        // b is played far less, but its chorus is replayed far more.
        assertEquals(b, ranking.replaySong?.track)
        assertEquals(40, ranking.replayHits)
    }

    @Test
    fun noHeatDataMeansNoReplaySong() {
        val counts = mapOf(a.uri to 2)
        val ranking = RecapRanking.rank(counts, listOf(a), mapOf(a.uri to 0))
        assertNull(ranking.replaySong)
    }

    @Test
    fun coverageIsTheShareOfTheLibraryEverPlayed() {
        val counts = mapOf(a.uri to 1)
        val ranking = RecapRanking.rank(counts, listOf(a, b, c, track(4)), mapOf())
        assertEquals(0.25f, ranking.coverage, 0.001f)
    }

    @Test
    fun emptyLibraryDoesNotDivideByZero() {
        val ranking = RecapRanking.rank(emptyMap(), emptyList(), emptyMap())
        assertEquals(0f, ranking.coverage, 0.001f)
        assertTrue(ranking.topSongs.isEmpty())
        assertNull(ranking.topArtist)
    }

    @Test
    fun blankArtistNeverWinsTheArtistRanking() {
        val untagged = track(9, artist = "")
        val counts = mapOf(untagged.uri to 100, c.uri to 1)
        val ranking = RecapRanking.rank(counts, listOf(untagged, c), emptyMap())
        assertEquals("Beyoncé", ranking.topArtist)
    }

    @Test
    fun recapIsNotOfferedForAHandfulOfPlays() {
        val thin = com.lyricssync.app.recap.Recap(
            totalPlays = 3, songsPlayed = 2, topSong = null, topSongs = emptyList(),
            topArtist = null, topArtistPlays = 0, replaySong = null, favouriteLine = null,
            libraryCoverage = 0f, daysSinceFirstPlay = null
        )
        assertTrue(!RecapBuilder.hasEnough(thin))
    }
}
