package com.lyricssync.app

import com.lyricssync.app.media.MediaRowMapper
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.Queue
import com.lyricssync.app.player.sameAs
import com.lyricssync.app.player.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the play queue, repeat/shuffle order and media row mapping. */
class QueueTest {

    private fun track(id: Long, title: String = "Song $id") = Track(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        folder = "/storage/music/$title.mp3",
        uri = "content://media/external/audio/media/$id"
    )

    private val five = (1L..5L).map { track(it) }

    @Test
    fun startsAtRequestedIndex() {
        val queue = Queue(five, startIndex = 2)
        assertEquals(five[2], queue.current())
        assertEquals(2, queue.currentIndex())
    }

    @Test
    fun nextStopsAtTheEndWhenRepeatIsOff() {
        val queue = Queue(five, startIndex = 4)
        assertNull(queue.nextIndex())
    }

    @Test
    fun nextWrapsWhenRepeatAll() {
        val queue = Queue(five, startIndex = 4)
        queue.cycleRepeat() // ALL
        assertEquals(0, queue.nextIndex())
    }

    @Test
    fun repeatOneKeepsAutoAdvanceOnTheSameTrack() {
        val queue = Queue(five, startIndex = 1)
        queue.cycleRepeat()
        queue.cycleRepeat() // ONE
        assertEquals(RepeatMode.ONE, queue.repeatMode)
        assertEquals(1, queue.nextIndex(auto = true))
        // Manual "next" still moves on, like every other player.
        assertEquals(2, queue.nextIndex(auto = false))
    }

    @Test
    fun previousGoesBackAndClampsAtTheStart() {
        val queue = Queue(five, startIndex = 2)
        assertEquals(1, queue.previousIndex())
        queue.moveTo(0)
        assertNull(queue.previousIndex())
    }

    @Test
    fun removingBeforeCurrentKeepsTheSameSongPlaying() {
        val queue = Queue(five, startIndex = 3)
        val playing = queue.current()
        queue.removeAt(0)
        assertEquals(playing, queue.current())
        assertEquals(2, queue.currentIndex())
        assertEquals(4, queue.size)
    }

    @Test
    fun removingCurrentFallsBackToAValidPosition() {
        val queue = Queue(five, startIndex = 4)
        queue.removeAt(4)
        assertEquals(3, queue.currentIndex())
        assertEquals(4, queue.size)
    }

    @Test
    fun shuffleKeepsCurrentTrackAtTheFrontOfTheOrder() {
        val queue = Queue(five, startIndex = 2)
        val playing = queue.current()
        assertTrue(queue.toggleShuffle())
        // Whatever the random order, advance must not land on the current song first.
        val next = queue.nextIndex()
        assertTrue(next != null && next != 2)
        assertTrue(queue.all().contains(playing))
    }

    @Test
    fun shuffleKeepsTheExactCurrentDuplicateOccurrence() {
        val duplicate = track(7, "Same song")
        val other = track(8, "Other")
        val queue = Queue(listOf(duplicate, duplicate, other), startIndex = 1)
        val ids = queue.occurrenceIds()
        val playingId = ids[1]

        assertTrue(queue.toggleShuffle())
        assertEquals(playingId, queue.occurrenceIdAt(queue.currentIndex()))
        val next = queue.nextIndex()
        assertTrue(next != null && queue.occurrenceIdAt(next) != playingId)

        assertFalse(queue.toggleShuffle())
        assertEquals(playingId, queue.occurrenceIdAt(queue.currentIndex()))
    }

    @Test
    fun insertingBeforeCurrentDuplicateKeepsThePlayingOccurrence() {
        val duplicate = track(7, "Same song")
        val other = track(8, "Other")
        val queue = Queue(listOf(duplicate, duplicate, other), startIndex = 0)
        val ids = queue.occurrenceIds()
        val playingId = ids[0]

        assertTrue(queue.removeOccurrence(ids[1]))
        assertEquals(playingId, queue.occurrenceIdAt(queue.currentIndex()))
        assertTrue(queue.insertAt(0, duplicate, ids[1]))
        assertEquals(playingId, queue.occurrenceIdAt(queue.currentIndex()))
        assertEquals(listOf(ids[1], playingId, ids[2]), queue.occurrenceIds())
    }

    @Test
    fun insertNextPlacesTracksRightAfterTheCurrentOne() {
        val queue = Queue(five, startIndex = 0)
        queue.insertNext(listOf(track(99, "Injected")))
        assertEquals(6, queue.size)
        assertEquals("Injected", queue.all()[1].title)
    }

    @Test
    fun setReplacesEverythingAndResetsPosition() {
        val queue = Queue(five, startIndex = 3)
        queue.set(listOf(track(7), track(8)), 1, origin = "Playlist")
        assertEquals(2, queue.size)
        assertEquals(8L, queue.current()?.id)
        assertEquals("Playlist", queue.origin)
    }

    @Test
    fun mediaRowsBecomePlayableTracks() {
        val mapped = MediaRowMapper.map(
            id = 12,
            title = "  Title  ",
            artist = null,
            album = " ",
            albumId = 4,
            durationMs = 200_000,
            path = "/music/Album/track.mp3",
            uri = "content://media/external/audio/media/12",
            trackNumber = 3,
            year = 2020,
            hasLyrics = false
        )
        assertEquals("Title", mapped?.title)
        assertEquals("Unknown artist", mapped?.artist)
        assertEquals("Unknown album", mapped?.album)
        assertEquals(3, mapped?.trackNumber)
    }

    @Test
    fun brokenRowsAreRejected() {
        assertNull(MediaRowMapper.map(0, "x", "y", "z", 1, 1000, "/p", "uri", 0, 0, false))
        assertNull(MediaRowMapper.map(5, "x", "y", "z", 1, 1000, "/p", null, 0, 0, false))
    }

    @Test
    fun folderNamesSurviveTrailingSlashes() {
        assertEquals("Rock", MediaRowMapper.folderName("/storage/emulated/0/Music/Rock/"))
        assertEquals("Music", MediaRowMapper.folderName("/storage/Music"))
    }

    @Test
    fun searchKeyMatchesAcrossFields() {
        val t = track(1, "Golden Hour").copy(artist = "Krosbits", album = "Evenings")
        assertTrue(t.searchKey.contains("golden"))
        assertTrue(t.searchKey.contains("krosbits"))
        assertTrue(t.searchKey.contains("evenings"))
        assertFalse(t.searchKey.contains("midnight"))
    }

    @Test
    fun tracksAreEqualByUriAndIdOnly() {
        val a = track(1)
        val b = a.copy(title = "Different title")
        assertTrue(a.sameAs(b))
        assertFalse(a.sameAs(track(2)))
    }
}
