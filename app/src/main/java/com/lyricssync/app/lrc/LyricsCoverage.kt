package com.lyricssync.app.lrc

/**
 * Pure rules for the automatic lyric fill.
 *
 * The fill itself is a background loop in [LyricAutoFill]; everything it decides —
 * *which* songs still need lyrics, *how many* are left, *which* result is worth
 * keeping — lives here so it can be tested on the JVM without a device.
 *
 * What "needs lyrics" means, and why each case is excluded:
 *
 *  - **A sibling `.lrc`** next to the audio file. Already there, belongs to the
 *    user; a lookup could only spend data.
 *  - **A saved copy in the app's store** (a pasted sheet, an imported file, or an
 *    earlier auto-fill). Also already there.
 *  - **Bundled demo lyrics**. Already there.
 *  - **A song it failed to find, recently.** Asking again every launch for a song
 *    LRCLIB has never heard of is how a background job turns into a battery drain;
 *    the failure is remembered for [RETRY_AFTER_MS] and then given one more go.
 */
object LyricsCoverage {

    /** Store id for a track: the same formula the sheet and the card already use. */
    fun storeId(uri: String): String = "track-" + uri.hashCode().toUInt().toString(16)

    /** True when the found document is worth saving. */
    fun worthSaving(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val doc = Lrc.parse(text)
        // Two timed lines is the bar `LyricsFinder.isTimed` already uses for
        // "this actually scrolls"; anything less is a page of static text that
        // would look broken in the sheet.
        return doc.lines.count { it.isTimed && it.text.isNotBlank() } >= 2
    }

    /**
     * One row per song that still needs a lookup, given what is already known.
     *
     * [storedIds] is the set of store ids with non-blank lyrics; [siblingExists]
     * answers "is there an `.lrc` beside this file?"; [demoTitles] are the songs
     * that ship with written lyrics. Order is preserved, so the caller's sort
     * (alphabetical, or queue order) is what the fill follows.
     */
    fun candidates(
        songs: List<Candidate>,
        storedIds: Set<String>,
        siblingExists: (String) -> Boolean,
        demoTitles: Set<String>,
        failedAt: Map<String, Long>,
        now: Long,
        retryAfterMs: Long = RETRY_AFTER_MS
    ): List<Candidate> = songs.filter { song ->
        if (song.uri.isBlank()) return@filter false
        if (storeId(song.uri) in storedIds) return@filter false
        if (siblingExists(song.path)) return@filter false
        if (song.title in demoTitles) return@filter false
        val failed = failedAt[song.uri]
        !(failed != null && now - failed < retryAfterMs)
    }

    /** How a run ended, for the one summary that is shown at the end. */
    data class Result(
        val saved: Int,
        val missing: Int,
        val stopped: Boolean
    ) {
        /** Runs that found nothing are not worth a notification. */
        val isWorthReporting: Boolean get() = saved > 0 || stopped

        /** One line, naming both counts when both exist. */
        fun summary(): String = when {
            stopped && saved == 0 -> "Stopped. No new lyrics were added."
            stopped -> "Stopped after $saved song${plural(saved)}."
            saved == 0 -> "No lyrics found in this pass."
            missing == 0 -> "Added lyrics for $saved song${plural(saved)}."
            else -> "Added lyrics for $saved, $missing still missing."
        }
    }

    private fun plural(count: Int) = if (count == 1) "" else "s"

    /** A song the fill may look up. Deliberately not the library's own type. */
    data class Candidate(
        val uri: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        /** Real file path on disk (the track's `folder`), for the sibling check. */
        val path: String
    )

    /** A failed lookup is retried after this long, not before. */
    const val RETRY_AFTER_MS = 3L * 24 * 60 * 60 * 1000

    /**
     * Gap inside the loop, so a big library fills gently instead of firing fifty
     * requests at a free API in a minute. Small libraries finish in a few seconds.
     */
    const val PAUSE_MS = 1_200L

    /** Songs per pass; whatever is left waits for the next launch. */
    const val MAX_PER_PASS = 60
}
