package com.lyricssync.app.player

import android.content.Context
import com.lyricssync.app.storage.Prefs
import org.json.JSONObject

/**
 * "Lyric Memories": how often each lyric line of a song has been sung through.
 *
 * The heatmap in [ReplayHeatmap] answers *where in the track*; this answers *which
 * line*. It is the "you were here before" layer: a small pill on the active lyric
 * reads **Played ×47**, and a track can carry one attached photo that peeks in from
 * the margin as a memory chip.
 *
 * Storage is the same honest compromise as the heatmap: a bounded preference file of
 * JSON rather than a Room table, because this build resolves no dependencies. One
 * entry per song (`line:<hash>` → `{index: count}`) and one for the photo
 * (`photo:<hash>` → persisted document URI), capped at [MAX_SONGS] entries.
 */
class LyricMemory(context: Context) {

    private val app = context.applicationContext
    private val prefs = Prefs(context).raw

    /** Increments the counter for [lineIndex] of [uri] and returns the new count. */
    fun remember(uri: String, lineIndex: Int): Int {
        if (lineIndex < 0) return 0
        val counts = counts(uri).toMutableMap()
        val next = (counts[lineIndex] ?: 0) + 1
        counts[lineIndex] = next
        write(uri, counts)
        return next
    }

    /** All remembered line counts for [uri]. */
    fun counts(uri: String): Map<Int, Int> {
        val raw = prefs.getString(key(uri), null) ?: return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            val out = HashMap<Int, Int>(json.length())
            json.keys().forEach { line ->
                out[line.toIntOrNull() ?: return@forEach] = json.optInt(line, 0)
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun countFor(uri: String, lineIndex: Int): Int = counts(uri)[lineIndex] ?: 0

    /** Total times this song's lyric sheet has been followed, for a header line. */
    fun total(uri: String): Int = counts(uri).values.sum()

    private fun write(uri: String, counts: Map<Int, Int>) {
        runCatching {
            val json = JSONObject()
            counts.forEach { (line, value) -> if (value > 0) json.put(line.toString(), value) }
            val editor = prefs.edit().putString(key(uri), json.toString())
            // Bound the file: drop the oldest entries once it grows past the cap.
            val keys = prefs.all.keys.filter { it.startsWith(PREFIX) || it.startsWith(PHOTO_PREFIX) }
            if (keys.size > MAX_SONGS) {
                keys.sorted().take(keys.size - MAX_SONGS).forEach { editor.remove(it) }
            }
            editor.apply()
        }
    }

    // ------------------------------------------------------------------ photos

    /** A memory photo for this track, as a URI string the caller can open. */
    fun photo(uri: String): String? = prefs.getString(photoKey(uri), null)

    /**
     * Pins a photo to a track. [uriString] should be a persisted document URI so it
     * survives a reboot; passing null forgets the memory.
     */
    fun setPhoto(trackUri: String, uriString: String?) {
        val editor = prefs.edit()
        if (uriString == null) editor.remove(photoKey(trackUri))
        else editor.putString(photoKey(trackUri), uriString)
        editor.apply()
    }

    private fun key(uri: String): String = PREFIX + uri.hashCode().toUInt().toString(16)

    private fun photoKey(uri: String): String = PHOTO_PREFIX + uri.hashCode().toUInt().toString(16)

    companion object {
        private const val PREFIX = "line:"
        private const val PHOTO_PREFIX = "photo:"

        /** 400 songs × (100 line counters + a photo) stays a small preference file. */
        const val MAX_SONGS = 400

        /**
         * Lines only count once they have actually been *reached*: a line needs two
         * views before the pill appears, so a one-off glance is not "nostalgia".
         */
        const val MIN_SHOWS = 2

        /** Human label: "Played here before ×47". */
        fun label(count: Int): String = "Played here before ×$count"
    }
}
