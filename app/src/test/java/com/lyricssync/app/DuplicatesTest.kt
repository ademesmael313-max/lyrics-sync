package com.lyricssync.app

import com.lyricssync.app.media.Duplicates
import com.lyricssync.app.media.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for duplicate detection.
 *
 * A false positive here offers to delete a song the user only has one of, so most of
 * these are about *not* matching: covers, live versions, remixes and differently
 * named songs must all stay separate.
 */
class DuplicatesTest {

    private fun track(
        uri: String,
        title: String,
        artist: String = "Artist",
        durationMs: Long = 200_000L,
        bitrate: Int = 320_000,
        sizeBytes: Long = 8_000_000L,
        folder: String = "/music/$uri"
    ) = Track(
        id = uri.hashCode().toLong(),
        title = title,
        artist = artist,
        album = "Album",
        albumId = 1L,
        durationMs = durationMs,
        folder = folder,
        uri = "file://$uri",
        bitrate = bitrate,
        sizeBytes = sizeBytes
    )

    @Test
    fun findsTheSameSongInTwoFolders() {
        val library = listOf(
            track("a.mp3", "Pompeii", folder = "/music/Pompeii.mp3"),
            track("b.mp3", "Pompeii", folder = "/backup/Pompeii.mp3"),
            track("c.mp3", "Hello")
        )
        val groups = Duplicates.groups(library)
        assertEquals(1, groups.size)
        assertEquals(2, groups.first().size)
    }

    @Test
    fun aRemasterSuffixIsTheSameRecording() {
        // The re-rip is exactly the file this feature exists to find.
        val library = listOf(
            track("a.mp3", "Song"),
            track("b.mp3", "Song (Remastered 2011)")
        )
        assertEquals(1, Duplicates.groups(library).size)
    }

    @Test
    fun twoArtistsWithTheSameTitleAreNotDuplicates() {
        // A cover is not a copy.
        val library = listOf(
            track("a.mp3", "Hallelujah", artist = "Leonard Cohen"),
            track("b.mp3", "Hallelujah", artist = "Jeff Buckley")
        )
        assertTrue(Duplicates.groups(library).isEmpty())
    }

    @Test
    fun aLiveVersionIsNotADuplicate() {
        // Same title and artist, very different length: both are wanted.
        val library = listOf(
            track("a.mp3", "Creep", durationMs = 238_000L),
            track("b.mp3", "Creep (Live)", durationMs = 290_000L)
        )
        assertTrue(Duplicates.groups(library).isEmpty())
    }

    @Test
    fun lengthsWithinTheToleranceStillMatch() {
        // A VBR re-encode changes the reported duration by a fraction of a second.
        val library = listOf(
            track("a.mp3", "Song", durationMs = 200_000L),
            track("b.mp3", "Song", durationMs = 201_500L)
        )
        assertEquals(1, Duplicates.groups(library).size)
    }

    @Test
    fun punctuationAndCaseAreIgnored() {
        val library = listOf(
            track("a.mp3", "Don't Stop Me Now"),
            track("b.mp3", "dont stop me now")
        )
        assertEquals(1, Duplicates.groups(library).size)
    }

    @Test
    fun theHighestBitrateCopyIsKept() {
        val low = track("low.mp3", "Song", bitrate = 128_000)
        val high = track("high.mp3", "Song", bitrate = 320_000)
        val best = Duplicates.best(listOf(low, high))
        assertEquals("high.mp3", best?.uri?.substringAfterLast('/'))
    }

    @Test
    fun withoutBitrateTheLargerFileIsKept() {
        // Some files report no bitrate at all; size is the better guess then.
        val small = track("small.mp3", "Song", bitrate = 0, sizeBytes = 3_000_000L)
        val large = track("large.mp3", "Song", bitrate = 0, sizeBytes = 9_000_000L)
        assertEquals("large.mp3", Duplicates.best(listOf(small, large))?.uri?.substringAfterLast('/'))
    }

    @Test
    fun theKeeperIsDeterministic() {
        // Two looks at the same library must not recommend opposite copies.
        val a = track("a.mp3", "Song")
        val b = track("b.mp3", "Song")
        assertEquals(Duplicates.best(listOf(a, b))?.uri, Duplicates.best(listOf(b, a))?.uri)
    }

    @Test
    fun redundantExcludesExactlyTheKeeper() {
        val group = Duplicates.groups(
            listOf(
                track("a.mp3", "Song", bitrate = 128_000),
                track("b.mp3", "Song", bitrate = 320_000),
                track("c.mp3", "Song", bitrate = 192_000)
            )
        ).first()
        val extras = Duplicates.redundant(group)
        assertEquals(2, extras.size)
        assertTrue(extras.none { it.uri.endsWith("b.mp3") })
    }

    @Test
    fun groupsAreSortedBySpaceWasted() {
        val big = listOf(
            track("x1.mp3", "Long Song", durationMs = 400_000L),
            track("x2.mp3", "Long Song", durationMs = 400_000L)
        )
        val small = listOf(
            track("y1.mp3", "Short Song", durationMs = 60_000L),
            track("y2.mp3", "Short Song", durationMs = 60_000L)
        )
        val groups = Duplicates.groups(big + small)
        assertEquals("Long Song", groups.first().copies.first().title)
    }

    @Test
    fun anEmptyOrSingleTrackLibraryHasNoGroups() {
        assertTrue(Duplicates.groups(emptyList()).isEmpty())
        assertTrue(Duplicates.groups(listOf(track("a.mp3", "Song"))).isEmpty())
        assertNull(Duplicates.best(emptyList()))
    }
}
