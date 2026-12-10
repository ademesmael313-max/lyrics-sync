package com.lyricssync.app.player

import android.content.Context
import android.content.SharedPreferences

/**
 * Where you were in each song.
 *
 * The app remembered the last *queue* and its index, so reopening resumed the right
 * song — from the beginning. A forty-track album, or a podcast-length piece, had to
 * be found again by hand every time.
 *
 * This keeps a position per track. The rules for what counts are all in [decide],
 * which is pure so they can be tested:
 *
 *  - **Near the start is not worth remembering.** Ten seconds into a song you have
 *    not "resumed" anything; you have just opened it, and starting partway through
 *    the intro is worse than starting at zero.
 *  - **Near the end is not worth remembering either.** Resuming three seconds before
 *    the end is a song that finishes the instant it opens.
 *  - Recent positions win over old ones simply because they are written last.
 *
 * Storage is a single prefs string of `uri|ms` lines. URIs contain no newline, and
 * the list is capped, so a large library cannot grow this without limit.
 */
class ResumePoints(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("resume_points", Context.MODE_PRIVATE)

    companion object {
        /** Below this, a position is "the start". */
        const val MIN_RESUME_MS = 10_000L

        /** Within this of the end, a position is "finished". */
        const val END_GUARD_MS = 5_000L

        /** How many tracks are kept. Oldest are dropped first. */
        const val MAX_ENTRIES = 400

        private const val KEY = "points"

        /**
         * Whether a stored position is worth resuming from.
         *
         * Split out from the storage so the rules can be tested without Android.
         */
        fun isWorthResuming(positionMs: Long, durationMs: Long): Boolean {
            if (positionMs < MIN_RESUME_MS) return false
            // A track whose length is unknown cannot rule out "we are at the end",
            // so the position is kept rather than thrown away.
            // Inclusive: at exactly `duration - 5 s` you are *within* the guard, which
            // is what the test caught. `>` left that one millisecond range resuming.
            if (durationMs > 0L && positionMs >= durationMs - END_GUARD_MS) return false
            return true
        }
    }

    /** Saved positions, oldest first. */
    private fun entries(): MutableList<Pair<String, Long>> =
        prefs.getString(KEY, "").orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val at = line.lastIndexOf('|')
                if (at <= 0) return@mapNotNull null
                val ms = line.substring(at + 1).toLongOrNull() ?: return@mapNotNull null
                line.substring(0, at) to ms
            }
            .toMutableList()

    fun position(uri: String): Long =
        entries().lastOrNull { it.first == uri }?.second ?: 0L

    /**
     * Records a position, or forgets the track when it is no longer worth resuming.
     *
     * Moving the entry to the end keeps the cap honest: the tracks you have listened
     * to most recently are the ones that survive.
     */
    fun save(uri: String, positionMs: Long, durationMs: Long) {
        if (uri.isBlank()) return
        val kept = entries().filterNot { it.first == uri }.toMutableList()
        if (isWorthResuming(positionMs, durationMs)) kept.add(uri to positionMs)
        val trimmed = kept.takeLast(MAX_ENTRIES)
        prefs.edit()
            .putString(KEY, trimmed.joinToString("\n") { "${it.first}|${it.second}" })
            .apply()
    }

    /** Forgets every position, used by Settings → "Forget resume points". */
    fun clear() = prefs.edit().remove(KEY).apply()

    /** How many tracks currently have a saved position. */
    fun size(): Int = entries().size
}
