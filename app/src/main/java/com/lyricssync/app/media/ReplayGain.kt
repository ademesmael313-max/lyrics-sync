package com.lyricssync.app.media

import java.io.File
import java.util.Locale

/**
 * ReplayGain: find the loudness tags a tagger already wrote, and turn them into a
 * playback gain.
 *
 * The problem this solves is real and has nothing to do with the app: albums are
 * mastered at wildly different levels, and a player that respects none of them asks
 * you to reach for the volume knob between songs. The Quiet one, then the loud one.
 *
 * The important decision here is what this does **not** do: it does not analyse
 * audio. Computing ReplayGain from a file means decoding it, running the
 * equal-loudness filter, computing the RMS over ~50 ms windows and then fitting a
 * histogram curve — that is a decoder-plus-DSP job, it costs seconds per song, and
 * it would have to run over an entire library to be worth anything. Instead the app
 * reads the `REPLAYGAIN_TRACK_GAIN` / `REPLAYGAIN_ALBUM_GAIN` values that ReplayGain,
 * mp3gain, foobar2000, Quod Libet and MusicBrainz Picard have been writing into
 * files since 2001. If a file has none, it plays as mastered, which is exactly what
 * the app did before this existed.
 *
 * Everything in this file is `java.io` and arithmetic, so it runs and is tested on
 * the JVM. [ReplayGainIndex] does the file walking.
 */
object ReplayGain {

    /** Where a gain value came from, which decides how much it can be trusted. */
    enum class Source { TRACK, ALBUM }

    /** One reading: gain in dB, plus the source it came from. */
    data class Reading(val gainDb: Double, val source: Source)

    /**
     * Playback gain cannot exceed this. A tag claiming +30 dB would clip the output
     * into distortion, and one claiming -40 dB would silence the song; both are
     * corrupt data more often than they are real mastering.
     */
    const val MAX_GAIN_DB = 12.0
    const val MIN_GAIN_DB = -18.0

    /** ReplayGain 2.0 convention: loudness is normalised to this level. */
    const val TARGET_LUFS = -18.0

    /** Where the gain is applied for one track. */
    enum class Basis {
        /** Each song pushed to the same level, using its own reading. */
        TRACK,

        /** One gain per album, so an album keeps its internal dynamics. */
        ALBUM
    }

    /**
     * A player-level gain in dB, clamped. Returns 0 (no change) for null.
     *
     * The clamp is deliberately asymmetric and narrow: +12 dB is already enough to
     * make a quiet acoustic track sit next to a loud one, and anything past it is a
     * clipping risk. A song at -18 dB is inaudible, so a tag asking for more than
     * that is broken data, not a quiet master.
     */
    fun clampDb(db: Double?): Double {
        if (db == null || db.isNaN() || db.isInfinite()) return 0.0
        return db.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    /**
     * Picks the reading to use for one song.
     *
     * Track gain always wins over album gain when the basis is [Basis.TRACK]; under
     * [Basis.ALBUM] the album gain wins and the track gain is only a fallback for a
     * file that belongs to no album tag. A file with neither plays untouched.
     */
    fun pick(track: Reading?, album: Reading?, basis: Basis): Double? = when (basis) {
        Basis.TRACK -> track?.gainDb ?: album?.gainDb
        Basis.ALBUM -> album?.gainDb ?: track?.gainDb
    }

    /** Amplitude multiplier for a dB gain: 1.0 for 0 dB, ~1.41 for +3 dB. */
    fun linear(db: Double): Float =
        if (db.isNaN() || db.isInfinite()) 1f
        else Math.pow(10.0, clampDb(db) / 20.0).toFloat()

    /** `-7.2 dB`, `+1.5 dB`, `0.0 dB` — one decimal, explicit sign. */
    fun label(db: Double): String {
        val clamped = clampDb(db)
        val sign = if (clamped > 0.0) "+" else ""
        return String.format(Locale.US, "%s%.1f dB", sign, clamped)
    }

    /** `-23.4 LUFS` … `-8.1 LUFS`, the loudness behind a gain, when a file has it. */
    fun loudnessLabel(lufs: Double): String =
        String.format(Locale.US, "%.1f LUFS", lufs)

    /**
     * Gain that brings a measured loudness to [TARGET_LUFS].
     *
     * ReplayGain 2.0 files carry `REPLAYGAIN_TRACK_LOUDNESS` (an ITU-R BS.1770
     * measurement, negative LUFS) and some tools write only that, leaving the gain
     * field off. Converting is one subtraction, and it is the same number the tagger
     * would have written.
     */
    fun gainFromLoudness(lufs: Double?): Double? {
        if (lufs == null || lufs.isNaN() || lufs.isInfinite()) return null
        if (lufs > 0.0) return null // Loudness is always negative; a positive value is garbage.
        return TARGET_LUFS - lufs
    }

    // ---------------------------------------------------------------- tag values

    /**
     * Parses the inside of a gain tag: `-7.20 dB`, `+3.0dB`, ` -1,5 dB ` (a comma
     * decimal from a localised tagger), or a bare number.
     *
     * Anything else — `-inf`, `nan`, an empty string, a peak value accidentally
     * written into the gain field — parses to null rather than to zero, because zero
     * means "leave it alone" and a corrupt tag must not silently become a real
     * instruction to change the volume.
     */
    fun parseGain(raw: String?): Double? {
        val text = raw?.trim()?.replace(',', '.') ?: return null
        if (text.isEmpty()) return null
        val numeric = Regex("""^([+-]?\d+(?:\.\d+)?)\s*(?:dB)?$""", RegexOption.IGNORE_CASE)
            .find(text) ?: return null
        val value = numeric.groupValues[1].toDoubleOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return value
    }

    /** Parses `-23.40 LUFS` / `-23.40`, rejecting positives. */
    fun parseLoudness(raw: String?): Double? {
        val text = raw?.trim()?.replace(',', '.') ?: return null
        val numeric = Regex("""^([+-]?\d+(?:\.\d+)?)\s*(?:LUFS)?$""", RegexOption.IGNORE_CASE)
            .find(text) ?: return null
        val value = numeric.groupValues[1].toDoubleOrNull() ?: return null
        if (value.isNaN() || value.isInfinite() || value > 0.0) return null
        return value
    }

    /**
     * The `REPLAYGAIN_*` keys as taggers actually spell them, mapped to one shape.
     *
     * The underscores and the trailing `_GAIN` are not universal: Vorbis comments and
     * APE tags use the underscore form, but ID3v2 has no standard frame for it and
     * taggers fall back to a TXXX frame, whose *description* is the key. [canonical]
     * normalises case, spaces, dashes and underscores so one lookup covers both.
     */
    fun canonical(key: String): String =
        key.trim().lowercase(Locale.US)
            .replace('-', '_')
            .replace(' ', '_')
            .replace("__", "_")

    /** True when [key] is any spelling of the track gain field. */
    fun isTrackGain(key: String): Boolean = canonical(key) in setOf(
        "replaygain_track_gain", "rg_track_gain", "track_gain", "replaygain_track_gain_db"
    )

    /** True when [key] is any spelling of the album gain field. */
    fun isAlbumGain(key: String): Boolean = canonical(key) in setOf(
        "replaygain_album_gain", "rg_album_gain", "album_gain", "replaygain_album_gain_db"
    )

    /** True when [key] is any spelling of a loudness field. */
    fun isLoudness(key: String): Boolean = canonical(key) in setOf(
        "replaygain_track_loudness", "replaygain_album_loudness", "rg_track_loudness"
    )

    /**
     * Finds the readings in an arbitrary tag map.
     *
     * The map is whatever the file reader could pull out — ID3 frames keyed by their
     * human label, or Vorbis/APE comments keyed by their raw name — so the lookup is
     * by [canonical] and accepts either case.
     */
    fun readings(tags: Map<String, String>): Pair<Double?, Double?> {
        var track: Double? = null
        var album: Double? = null
        var loudness: Double? = null
        for ((key, value) in tags) {
            when {
                isTrackGain(key) -> if (track == null) track = parseGain(value)
                isAlbumGain(key) -> if (album == null) album = parseGain(value)
                isLoudness(key) -> if (loudness == null) loudness = parseLoudness(value)
            }
        }
        // A file with loudness but no gain is common enough to be worth converting.
        if (track == null) track = gainFromLoudness(loudness)
        return track to album
    }

    /**
     * Reads a raw byte window for `REPLAYGAIN_*` fields.
     *
     * Used for the formats whose tags are plain text in the file (FLAC and Ogg
     * Vorbis comments, and APE tags in any container). Scanned rather than parsed for
     * the same reason [TagIndex] scans for `genre=`: the values are short and the
     * keys are distinctive, so a byte window over the first 256 KB covers the tag
     * block without a container parser.
     */
    fun scanText(window: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val regex = Regex(
            """(?i)\b(REPLAYGAIN_(?:TRACK|ALBUM)_(?:GAIN|PEAK|LOUDNESS|RANGE))\s*[=\u0000]\s*([^\u0000\r\n]{1,40})"""
        )
        for (match in regex.findAll(window)) {
            val key = canonical(match.groupValues[1])
            val value = match.groupValues[2].trim()
            if (value.isNotEmpty()) out.putIfAbsent(key, value)
        }
        return out
    }

    /** Reads a file's text tag block, or an empty map when it cannot be read. */
    fun fromFile(file: File): Map<String, String> {
        if (!file.exists() || file.length() == 0L) return emptyMap()
        return runCatching {
            val size = minOf(file.length(), 256L * 1024).toInt()
            val buffer = ByteArray(size)
            var read = 0
            file.inputStream().use { input ->
                while (read < size) {
                    val n = input.read(buffer, read, size - read)
                    if (n <= 0) break
                    read += n
                }
            }
            scanText(String(buffer, 0, read, Charsets.ISO_8859_1))
        }.getOrDefault(emptyMap())
    }
}
