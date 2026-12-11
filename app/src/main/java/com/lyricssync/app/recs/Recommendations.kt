package com.lyricssync.app.recs

import com.lyricssync.app.media.Track
import com.lyricssync.app.stats.PlayLog

/**
 * What to play next, from the library you actually have.
 *
 * Three shelves, and they are three different questions:
 *
 *  - **Trending** — what you have had on repeat *lately*. That is the honest local
 *    reading of "trending": there is no server, and inventing a chart out of nothing
 *    would be a lie. It is deliberately weighted toward the last two weeks so a song
 *    you loved in March cannot hold the top spot forever.
 *  - **For you** — songs that resemble what you already play: same artists, same
 *    albums, and the artists you have bookmarked or play a lot. This is the shelf that
 *    surfaces the track you own but have never touched.
 *  - **Liked artists** — one row per artist you liked (bookmarked) or play heavily,
 *    expanded into their songs, most-played first.
 *
 * Everything here is pure functions over the library and the play data, so the
 * ranking can be tested without a device. The UI only renders what comes back.
 */
object Recommendations {

    /** One shelf, ready to render. */
    data class Shelf(
        val title: String,
        /** Short line under the title explaining where the list came from. */
        val caption: String,
        val tracks: List<Track>
    )

    /** An artist the user has shown a preference for, with the evidence. */
    data class LikedArtist(
        val name: String,
        val tracks: List<Track>,
        /** True when the artist is in the bookmarks rather than only played a lot. */
        val bookmarked: Boolean,
        val plays: Int
    )

    /** What the engine is allowed to look at. Anything absent simply scores zero. */
    data class Signals(
        /** uri -> plays in the recent window (two weeks). */
        val recentPlays: Map<String, Int> = emptyMap(),
        /** uri -> plays over the longer window (a year), for the "for you" shelf. */
        val longPlays: Map<String, Int> = emptyMap(),
        /** uris the user bookmarked. */
        val bookmarks: Set<String> = emptySet(),
        /** uris played in the last few days, most recent first. */
        val recentlyPlayed: List<String> = emptyList()
    )

    /**
     * Trending: recent plays first, never-played songs last, and a cap so the shelf
     * is a shelf rather than the whole library.
     */
    fun trending(library: List<Track>, signals: Signals, limit: Int = 30): Shelf {
        val ranked = library
            .map { track -> track to scoreRecent(track, signals) }
            .filter { it.second > 0 }
            .sortedWith(
                // More plays first; a tie breaks toward the song played most recently
                // rather than alphabetically, because "what I had on yesterday" is a
                // better guess than "what starts with A".
                compareByDescending<Pair<Track, Int>> { it.second }
                    .thenBy { recencyRank(it.first.uri, signals) }
                    .thenBy { it.first.title.lowercase() }
            )
            .map { it.first }
            .take(limit)
        return Shelf(
            title = "Trending on this device",
            caption = if (ranked.isEmpty()) {
                "Play something and this fills up with what you repeat"
            } else {
                "What you have had on repeat in the last two weeks"
            },
            tracks = ranked
        )
    }

    /**
     * "For you": songs near the things you like that you have *not* been playing.
     *
     * The rule is simple and deliberate: the songs you already play are the seed, and
     * the output must not be the seed. A recommendation shelf that is the same six
     * songs as the trending shelf is not a recommendation, it is the same list twice.
     */
    fun forYou(library: List<Track>, signals: Signals, limit: Int = 30): Shelf {
        val artists = preferredArtists(library, signals)
        val albums = preferredAlbums(library, signals)
        val seeds = signals.recentPlays.keys + signals.bookmarks
        val candidates = library.filter { it.uri !in seeds }
        if (candidates.isEmpty()) {
            return Shelf(
                "For you",
                if (library.isEmpty()) "Nothing in your library yet" else "You have played everything in your library",
                emptyList()
            )
        }
        // How many songs of a candidate's artist / album are already favourites. A song
        // by an artist you play constantly beats one by an artist you played once.
        val scored = candidates.map { track ->
            val artistWeight = artists[track.artist.lowercase()] ?: 0f
            val albumWeight = albums[track.albumKey.lowercase()] ?: 0f
            // Album bonus is smaller than artist: owning one song from an album is a
            // weaker signal than playing that artist's whole catalogue.
            track to (artistWeight + albumWeight * 0.6f)
        }.filter { it.second > 0f }
            .sortedWith(compareByDescending<Pair<Track, Float>> { it.second }.thenBy { it.first.title.lowercase() })
            .map { it.first }
            .take(limit)
        return Shelf(
            "For you",
            if (scored.isEmpty()) {
                "Play a few artists and the rest of their songs show up here"
            } else {
                "Songs near what you already play, that you have not played yet"
            },
            scored
        )
    }

    /**
     * Liked artists: bookmarked artists first, then the ones with the most plays.
     *
     * A bookmarked artist is an explicit statement; plays are an inference. Ranking
     * them interleaved would put a thousand accidental plays above a deliberate
     * "this one", which is the wrong way round.
     */
    fun likedArtists(library: List<Track>, signals: Signals, limit: Int = 12): List<LikedArtist> {
        val byArtist = library.groupBy { it.artist.trim() }.filterKeys { it.isNotBlank() }
        val bookmarkedArtists = byArtist.filterValues { tracks ->
            tracks.any { it.uri in signals.bookmarks }
        }
        val artistPlays = byArtist.mapValues { (_, tracks) ->
            tracks.sumOf { signals.longPlays[it.uri] ?: 0 } + tracks.sumOf { signals.recentPlays[it.uri] ?: 0 }
        }
        val ordered = LinkedHashMap<String, LikedArtist>()
        bookmarkedArtists.forEach { (name, tracks) ->
            ordered[name] = LikedArtist(
                name = name,
                tracks = tracks.sortedByDescending { signals.longPlays[it.uri] ?: 0 },
                bookmarked = true,
                plays = artistPlays[name] ?: 0
            )
        }
        // Played artists, but only ones that have earned it: a single play of one song
        // is not a preference, it is one tap.
        byArtist.entries
            .filter { it.key !in ordered }
            .filter { (artistPlays[it.key] ?: 0) >= 2 }
            .sortedByDescending { artistPlays[it.key] ?: 0 }
            .forEach { (name, tracks) ->
                ordered[name] = LikedArtist(
                    name = name,
                    tracks = tracks.sortedByDescending { signals.longPlays[it.uri] ?: 0 },
                    bookmarked = false,
                    plays = artistPlays[name] ?: 0
                )
            }
        return ordered.values.take(limit)
    }

    // ------------------------------------------------------------------ scoring

    /**
     * How much a song belongs on the trending shelf.
     *
     * Plays in the recent window are the base. A song that is also in the
     * recently-played list gets a bonus, because "what I put on last" is a stronger
     * statement than "what happens to have a count" — and the list is ordered, so the
     * bonus falls off with age. Without this the shelf is a static chart that only
     * reorders when a count changes, which is the opposite of trending.
     */
    private fun scoreRecent(track: Track, signals: Signals): Int {
        val plays = signals.recentPlays[track.uri] ?: 0
        if (plays == 0) return 0
        val rank = recencyRank(track.uri, signals)
        if (rank == Int.MAX_VALUE) return plays
        return plays + RECENCY_BONUS.coerceAtLeast(1) - (rank / 4).coerceAtMost(RECENCY_BONUS - 1)
    }

    /** 0 for the most recently played, rising for older ones; MAX for unseen. */
    private fun recencyRank(uri: String, signals: Signals): Int {
        val index = signals.recentlyPlayed.indexOf(uri)
        return if (index < 0) Int.MAX_VALUE else index
    }

    /** artist (lower-case) -> weight from plays and bookmarks. */
    private fun preferredArtists(library: List<Track>, signals: Signals): Map<String, Float> {
        val out = HashMap<String, Float>()
        library.forEach { track ->
            val plays = (signals.longPlays[track.uri] ?: 0) + (signals.recentPlays[track.uri] ?: 0)
            var weight = plays.toFloat()
            if (track.uri in signals.bookmarks) weight += 4f
            if (weight <= 0f) return@forEach
            val key = track.artist.lowercase()
            out[key] = (out[key] ?: 0f) + weight
        }
        // Normalise so an artist with 200 plays does not drown every other rule.
        val max = out.values.maxOrNull() ?: return emptyMap()
        if (max <= 0f) return emptyMap()
        return out.mapValues { (_, value) -> value / max }
    }

    private fun preferredAlbums(library: List<Track>, signals: Signals): Map<String, Float> {
        val out = HashMap<String, Float>()
        library.forEach { track ->
            // Plays only, deliberately: a *liked song* says "I like this artist", not
            // "I like everything filed beside it". With the bookmark weight here, one
            // favourite made every other track on its album look like a match, which
            // is how a "for you" shelf turns into "track 2 of an album you tapped once".
            val weight = ((signals.longPlays[track.uri] ?: 0) + (signals.recentPlays[track.uri] ?: 0)).toFloat()
            if (weight <= 0f) return@forEach
            val key = track.albumKey.lowercase()
            out[key] = (out[key] ?: 0f) + weight
        }
        val max = out.values.maxOrNull() ?: return emptyMap()
        if (max <= 0f) return emptyMap()
        return out.mapValues { (_, value) -> value / max }
    }

    /** All three shelves, in display order. */
    fun all(library: List<Track>, signals: Signals): List<Shelf> = listOf(
        trending(library, signals),
        forYou(library, signals)
    )

    /**
     * Builds [Signals] from the raw stored data. Kept here rather than in the UI so
     * the windows used for "recent" are one definition, not three.
     */
    fun signals(
        log: List<PlayLog.Entry>,
        bookmarks: Set<String>,
        recentlyPlayed: List<String>,
        nowMs: Long
    ): Signals {
        val today = PlayLog.epochDay(nowMs)
        val year = PlayLog.counts(log, today - LONG_WINDOW_DAYS)
        val fortnight = PlayLog.counts(log, today - RECENT_WINDOW_DAYS)
        return Signals(
            recentPlays = fortnight,
            longPlays = year,
            bookmarks = bookmarks,
            recentlyPlayed = recentlyPlayed
        )
    }

    /**
     * "Recently" is two weeks: long enough that a song played on a weekend still
     * counts, short enough that the shelf is about now. The long window is a year,
     * because "what you like" changes slower than "what you are playing".
     */
    const val RECENT_WINDOW_DAYS = 14
    const val LONG_WINDOW_DAYS = 365

    /** Weight added to a song's recent plays when it is in the recently-played list. */
    private const val RECENCY_BONUS = 6
}
