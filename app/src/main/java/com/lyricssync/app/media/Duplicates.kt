package com.lyricssync.app.media

import java.util.Locale

/**
 * Finds the same song stored twice.
 *
 * Nothing in the app looked for this before. A library scanned from two folders —
 * `Music/` and a backup, or an album that was re-ripped — silently plays doubles, and
 * the only way to notice was to spot the same title twice while scrolling.
 *
 * Matching is deliberately **conservative**. A false positive means offering to delete
 * a song the user only has one of, so the rules require agreement on all of:
 *
 *  - **title** (normalised: case, punctuation and bracket qualifiers — `(Remastered
 *    2011)` is stripped, because the re-rip is exactly the file we want to catch);
 *  - **artist**;
 *  - **duration** within [DURATION_TOLERANCE_MS], since a VBR re-encode changes the
 *    reported length by a fraction of a second.
 *
 * Same title by two different artists is a cover, not a duplicate. Same title and
 * artist but a very different length is a live version or an extended mix, and those
 * are usually both wanted.
 *
 * Pure functions over [Track]: no Android, no filesystem, so the rules are unit-testable.
 */
object Duplicates {

    /** Two copies of one recording can disagree slightly on length. */
    const val DURATION_TOLERANCE_MS = 2_000L

    /** One group of copies. The first entry is the one [best] recommends keeping. */
    data class Group(val key: String, val copies: List<Track>) {
        val size: Int get() = copies.size

        /** Roughly the space that would come back if all but the kept copy went. */
        val wastedMs: Long get() = copies.drop(1).sumOf { it.durationMs.coerceAtLeast(0L) }
    }

    /**
     * The identity used for grouping: normalised title + artist + a coarse duration
     * band, so files within the tolerance land in the same bucket without comparing
     * every pair.
     */
    fun key(track: Track): String {
        val band = track.durationMs.coerceAtLeast(0L) / DURATION_TOLERANCE_MS
        return "${normalise(track.title)}|${normalise(track.artist)}|$band"
    }

    /**
     * Lowercase, strip bracketed qualifiers, and keep only letters and digits.
     *
     * The qualifier step is what makes a re-rip a duplicate: `Song (Remastered 2011)`
     * and `Song` are the same recording.
     */
    fun normalise(raw: String): String {
        val withoutQualifiers = raw
            .replace(QUALIFIER, " ")
            .lowercase(Locale.US)
        val out = StringBuilder(withoutQualifiers.length)
        withoutQualifiers.forEach { ch ->
            when {
                ch.isLetterOrDigit() -> out.append(ch)
                // An apostrophe joins the halves of one word: "Don't" must normalise to
                // "dont", not "don t", or it will not match a title stored without the
                // apostrophe. A test caught exactly that.
                ch == '\'' || ch == '\u2019' || ch == '\u02BC' -> Unit
                else -> out.append(' ')
            }
        }
        return out.toString().trim().replace(WHITESPACE, " ")
    }

    /**
     * Groups that actually contain more than one copy.
     *
     * Sorted by how much space they waste, so the most valuable clean-up is first
     * rather than the alphabetically earliest.
     */
    fun groups(tracks: List<Track>): List<Group> =
        tracks
            .groupBy { key(it) }
            .filter { it.value.size > 1 }
            .map { (key, copies) -> Group(key, copies.sortedByDescending { quality(it) }) }
            .sortedByDescending { it.wastedMs }

    /**
     * Which copy to keep.
     *
     * Highest bitrate first, then the longest — a truncated rip is the one to lose —
     * and finally the larger file, which is the better guess when bitrate is unknown
     * (some files report none). Deliberately deterministic: the same library always
     * recommends the same copy, so a second look does not propose the opposite.
     */
    fun best(copies: List<Track>): Track? =
        copies.maxWithOrNull(
            compareBy<Track> { it.bitrate }
                .thenBy { it.durationMs }
                .thenBy { it.sizeBytes }
                // Final tie-break on the URI. Without it two genuinely identical files
                // compared equal and maxWithOrNull returned whichever came first, so
                // asking twice could recommend different copies to keep.
                .thenBy { it.uri }
        )

    private fun quality(track: Track): Long =
        track.bitrate.toLong() * 1_000_000L + track.durationMs * 100L + track.sizeBytes / 1024L

    /** Every copy except the recommended one, for a one-tap clean-up. */
    fun redundant(group: Group): List<Track> =
        group.copies.filterNot { it.sameFile(best(group.copies)) }

    private val QUALIFIER = Regex("""[\(\[\{][^\)\]\}]*[\)\]\}]""")
    private val WHITESPACE = Regex("\\s+")
}

/** Same file on disk, by URI — the only id that is guaranteed unique. */
fun Track.sameFile(other: Track?): Boolean = other != null && uri == other.uri
