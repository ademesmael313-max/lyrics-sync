package com.lyricssync.app.recap

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.ReplayHeatmap
import com.lyricssync.app.storage.Prefs

/**
 * The numbers behind "Your listening".
 *
 * Pure data: no Android views, no drawing, no storage. [build] takes the three
 * things the app already records — play counts, the recently-played list and each
 * song's replay heatmap — and turns them into the handful of facts a recap screen
 * can say out loud.
 *
 * The deliberate constraint is that **nothing here invents data**. Every field is
 * derived from something already on the device; if a fact cannot be supported the
 * field is null and the screen skips that card rather than showing a placeholder.
 */
data class Recap(
    /** Total plays recorded, across every song. */
    val totalPlays: Int,
    /** Distinct songs that have ever been played. */
    val songsPlayed: Int,
    /** Most-played song, with its count. */
    val topSong: PlayedSong?,
    /** Up to five most-played songs, highest first. */
    val topSongs: List<PlayedSong>,
    /** Artist with the most plays summed across their songs. */
    val topArtist: String?,
    val topArtistPlays: Int,
    /** The song the user rewinds into the most, and how often. */
    val replaySong: PlayedSong?,
    /** The single most replayed line of that song, if its lyrics are available. */
    val favouriteLine: FavouriteLine?,
    /** 0..1 share of the catalogue that has been played at least once. */
    val libraryCoverage: Float,
    /** Days since the first recorded play, for a "since" label. */
    val daysSinceFirstPlay: Int?
)

/** A song plus how many times it was played. */
data class PlayedSong(val track: Track, val plays: Int)

/** A lyric line plus how often its part of the song was replayed. */
data class FavouriteLine(val text: String, val hits: Int, val song: PlayedSong)

object RecapRanking {

    /**
     * The pure part of the recap: given play counts, the library, and each song's
     * heatmap peak, produce the ranking. Kept free of Prefs and Views so it can be
     * unit-tested on the JVM — `RecapBuilder` below is the thin Android wrapper.
     */
    fun rank(
        counts: Map<String, Int>,
        library: List<Track>,
        peaks: Map<String, Int>
    ): Ranking {
        val byUri = library.associateBy { it.uri }
        val played = counts.mapNotNull { (uri, plays) ->
            byUri[uri]?.let { PlayedSong(it, plays) }
        }.sortedByDescending { it.plays }

        val artistPlays = played.groupBy { it.track.artist }
            .filterKeys { it.isNotBlank() }
            .mapValues { (_, songs) -> songs.sumOf { it.plays } }
        val topArtist = artistPlays.maxByOrNull { it.value }

        val replay = played
            .mapNotNull { song -> peaks[song.track.uri]?.let { peak -> song to peak } }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }

        return Ranking(
            totalPlays = counts.values.sum(),
            songsPlayed = counts.size,
            topSongs = played.take(5),
            topArtist = topArtist?.key,
            topArtistPlays = topArtist?.value ?: 0,
            replaySong = replay?.first,
            replayHits = replay?.second ?: 0,
            coverage = if (library.isEmpty()) 0f
            else (played.size.toFloat() / library.size).coerceIn(0f, 1f)
        )
    }

    /** Intermediate result of [rank]; `RecapBuilder` adds the lyric lookup. */
    data class Ranking(
        val totalPlays: Int,
        val songsPlayed: Int,
        val topSongs: List<PlayedSong>,
        val topArtist: String?,
        val topArtistPlays: Int,
        val replaySong: PlayedSong?,
        val replayHits: Int,
        val coverage: Float
    )
}

object RecapBuilder {

    /**
     * Builds a [Recap] from what is already stored.
     *
     * @param library the full track list, used to resolve stored URIs back to tracks
     *   and to report coverage. May be empty: the recap still reports plays.
     */
    fun build(
        prefs: Prefs,
        heatmap: ReplayHeatmap,
        library: List<Track>,
        lyricsFor: (Track) -> List<LyricLine>
    ): Recap {
        val peaks = library.associate { it.uri to heatmap.peak(it.uri) }
        val ranking = RecapRanking.rank(prefs.playCounts(), library, peaks)

        val favouriteLine = ranking.replaySong?.let { song ->
            val bucket = heatmap.climaxBucket(song.track.uri)
            if (bucket < 0) return@let null
            val lines = lyricsFor(song.track)
            if (lines.isEmpty()) return@let null
            // The hotspot is a time; find the line playing then. Estimated lyrics
            // resolve sensibly because the estimate is spread across the same
            // duration the buckets were recorded against.
            val duration = lines.lastOrNull()?.startMs?.plus(8_000L) ?: 0L
            if (duration <= 0L) return@let null
            val timeMs = heatmap.timeFor(bucket, duration)
            val index = Lrc.indexAt(lines, timeMs).coerceIn(0, lines.lastIndex)
            val line = lines[index]
            if (line.text.isBlank()) return@let null
            FavouriteLine(line.text.trim(), ranking.replayHits, song)
        }

        return Recap(
            totalPlays = ranking.totalPlays,
            songsPlayed = ranking.songsPlayed,
            topSong = ranking.topSongs.firstOrNull(),
            topSongs = ranking.topSongs,
            topArtist = ranking.topArtist,
            topArtistPlays = ranking.topArtistPlays,
            replaySong = ranking.replaySong,
            favouriteLine = favouriteLine,
            libraryCoverage = ranking.coverage,
            daysSinceFirstPlay = null
        )
    }

    /**
     * True when there is enough history for a recap to be worth showing. A single
     * play is not a year in review; the screen says so instead of drawing empty
     * charts.
     */
    fun hasEnough(recap: Recap): Boolean = recap.totalPlays >= MIN_PLAYS && recap.topSong != null

    /** Plays needed before the recap is offered at all. */
    const val MIN_PLAYS = 10
}
