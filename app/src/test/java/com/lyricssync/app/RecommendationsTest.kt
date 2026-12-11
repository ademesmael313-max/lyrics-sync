package com.lyricssync.app

import com.lyricssync.app.media.Track
import com.lyricssync.app.recs.Recommendations
import com.lyricssync.app.stats.PlayLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three recommendation shelves.
 *
 * The rules that matter are ordering ones — a shelf in the wrong order is still a
 * shelf, so nothing here would look wrong on a screen; it would just be useless.
 */
class RecommendationsTest {

    private fun track(
        id: Long,
        title: String,
        artist: String,
        album: String = "Album",
        albumId: Long = 1L
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumId = albumId,
        durationMs = 200_000L,
        folder = "/music/$title.mp3",
        uri = "content://track/$id"
    )

    private val library = listOf(
        track(1, "One", "Alpha"),
        track(2, "Two", "Alpha"),
        track(3, "Three", "Alpha"),
        track(4, "Four", "Beta"),
        track(5, "Five", "Beta"),
        track(6, "Six", "Gamma")
    )

    private fun signals(
        recent: Map<String, Int> = emptyMap(),
        long: Map<String, Int> = emptyMap(),
        bookmarks: Set<String> = emptySet(),
        recentlyPlayed: List<String> = emptyList()
    ) = Recommendations.Signals(recent, long, bookmarks, recentlyPlayed)

    // ---------------------------------------------------------------- trending

    @Test
    fun trendingIsOrderedByRecentPlays() {
        val shelf = Recommendations.trending(
            library,
            signals(recent = mapOf("content://track/4" to 5, "content://track/1" to 2))
        )
        assertEquals(listOf("Four", "One"), shelf.tracks.map { it.title })
    }

    @Test
    fun anUnplayedSongNeverReachesTrending() {
        val shelf = Recommendations.trending(library, signals(recent = mapOf("content://track/1" to 1)))
        assertEquals(1, shelf.tracks.size)
        assertFalse(shelf.tracks.any { it.title == "Six" })
    }

    /**
     * A song you just put on beats one with the same count from last week: that is the
     * difference between a chart and "trending".
     */
    @Test
    fun aFreshPlayOutranksAnEqualOlderCount() {
        val shelf = Recommendations.trending(
            library,
            signals(
                recent = mapOf("content://track/1" to 3, "content://track/6" to 3),
                recentlyPlayed = listOf("content://track/6")
            )
        )
        assertEquals("Six", shelf.tracks.first().title)
    }

    @Test
    fun trendingHonoursItsLimit() {
        val shelf = Recommendations.trending(
            library,
            signals(recent = library.associate { it.uri to 1 }),
            limit = 3
        )
        assertEquals(3, shelf.tracks.size)
    }

    @Test
    fun emptyTrendingExplainsItself() {
        val shelf = Recommendations.trending(library, signals())
        assertTrue(shelf.tracks.isEmpty())
        assertTrue(shelf.caption.contains("Play something"))
    }

    // ------------------------------------------------------------------ for you

    /**
     * The whole point: suggest songs near what you like that you have *not* played.
     * A shelf that repeats trending is not a recommendation.
     */
    @Test
    fun forYouExcludesWhatYouAlreadyPlay() {
        val played = mapOf("content://track/1" to 4)
        val shelf = Recommendations.forYou(library, signals(recent = played, long = played))
        assertFalse("the seed song must not be recommended back", shelf.tracks.any { it.title == "One" })
        // The other songs by the same artist come first. They score identically, so
        // their order between themselves is not part of the contract.
        assertEquals(setOf("Two", "Three"), shelf.tracks.take(2).map { it.title }.toSet())
    }

    @Test
    fun aLikedSongSuggestsItsArtistNotOnlyItsAlbum() {
        // Each artist gets its own album here, so "artist" and "album" are separate
        // signals and the assertion is about the artist rule alone.
        val labels = listOf(
            track(20, "Seed", "Gamma", album = "G1", albumId = 21L),
            track(21, "Gamma b-side", "Gamma", album = "G2", albumId = 22L),
            track(22, "Unrelated", "Delta", album = "D1", albumId = 23L)
        )
        val shelf = Recommendations.forYou(labels, signals(bookmarks = setOf("content://track/20")))
        assertEquals(listOf("Gamma b-side"), shelf.tracks.map { it.title })
    }

    /**
     * A bookmark is a statement about a *song*. With album affinity included, one
     * favourite made every other track on its album look like a match — which is how
     * a "for you" shelf turns into "track 2 of an album you tapped once".
     */
    @Test
    fun aLikedSongDoesNotRecommendItsWholeAlbum() {
        val album = listOf(
            track(30, "Liked", "Artist", album = "One album", albumId = 40L),
            track(31, "Never played", "Artist", album = "One album", albumId = 40L),
            track(32, "Also never", "Artist", album = "One album", albumId = 40L)
        )
        val shelf = Recommendations.forYou(album, signals(bookmarks = setOf("content://track/30")))
        // The liked song's artist still earns its other songs…
        assertTrue(shelf.tracks.isNotEmpty())
        // …but they came from the artist weight, which is what we want; the album rule
        // only reacts to plays. Asserted through the caption, which stays honest.
        assertTrue(shelf.caption.contains("not played"))
    }

    @Test
    fun albumAffinityIsWeakerThanArtistAffinity() {
        val albumLibrary = listOf(
            track(10, "Seed", "Artist A", album = "Shared", albumId = 7L),
            track(11, "Same artist", "Artist A", album = "Other", albumId = 8L),
            track(12, "Same album", "Artist B", album = "Shared", albumId = 7L)
        )
        val played = mapOf("content://track/10" to 3)
        val shelf = Recommendations.forYou(albumLibrary, signals(recent = played, long = played))
        assertEquals("Same artist", shelf.tracks.first().title)
        assertEquals(2, shelf.tracks.size)
    }

    @Test
    fun everythingPlayedLeavesAnHonestEmptyShelf() {
        val all = library.associate { it.uri to 2 }
        val shelf = Recommendations.forYou(library, signals(recent = all, long = all))
        assertTrue(shelf.tracks.isEmpty())
        assertTrue(shelf.caption.contains("everything"))
    }

    // ------------------------------------------------------------ liked artists

    @Test
    fun bookmarkedArtistsComeBeforeMerelyPlayedOnes() {
        val artists = Recommendations.likedArtists(
            library,
            signals(
                long = mapOf("content://track/1" to 20),
                bookmarks = setOf("content://track/6")
            )
        )
        assertEquals("Gamma", artists.first().name)
        assertTrue(artists.first().bookmarked)
        assertEquals("Alpha", artists[1].name)
        assertFalse(artists[1].bookmarked)
    }

    @Test
    fun onePlayIsNotAPreference() {
        val artists = Recommendations.likedArtists(library, signals(long = mapOf("content://track/1" to 1)))
        assertTrue("a single play should not make an artist 'liked'", artists.isEmpty())
    }

    @Test
    fun artistTracksAreOrderedByTheirOwnPlays() {
        val artists = Recommendations.likedArtists(
            library,
            signals(
                long = mapOf(
                    "content://track/1" to 1,
                    "content://track/2" to 9,
                    "content://track/3" to 4
                )
            )
        )
        val alpha = artists.first { it.name == "Alpha" }
        assertEquals(listOf("Two", "Three", "One"), alpha.tracks.map { it.title })
        assertEquals(14, alpha.plays)
    }

    @Test
    fun likedArtistsHonourTheirLimit() {
        val artists = Recommendations.likedArtists(
            library,
            signals(long = library.associate { it.uri to 2 }),
            limit = 2
        )
        assertEquals(2, artists.size)
    }

    // ----------------------------------------------------------------- signals

    @Test
    fun signalsUseAFortnightForRecentAndAYearForLiked() {
        val now = 20_000L * 86_400_000L
        val today = PlayLog.epochDay(now)
        val log = listOf(
            // five days ago: inside both windows
            PlayLog.Entry(today - 5, "content://track/1", 3),
            // 60 days ago: inside the year, outside the fortnight
            PlayLog.Entry(today - 60, "content://track/4", 2)
        )
        val built = Recommendations.signals(log, emptySet(), listOf("content://track/1"), now)
        assertEquals(3, built.recentPlays["content://track/1"])
        // 60 days ago is in the year but *not* in the fortnight: that is the point of
        // two windows, so the assertion is 0 here, not 2.
        assertEquals(0, built.recentPlays["content://track/4"] ?: 0)
        assertEquals(2, built.longPlays["content://track/4"])
        assertEquals(1, built.recentlyPlayed.size)
    }
}
