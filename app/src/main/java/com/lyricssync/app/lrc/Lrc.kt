package com.lyricssync.app.lrc

import java.util.Locale

/** One timed (or draft) lyric line. A negative [startMs] means "not stamped yet". */
data class LyricLine(val startMs: Long, val text: String) {
    val isTimed: Boolean get() = startMs >= 0L
}

/** A parsed LRC document: free-form header tags plus sorted lyric lines. */
class LrcDocument(
    val tags: MutableMap<String, String> = LinkedHashMap(),
    val lines: MutableList<LyricLine> = ArrayList()
) {
    fun sorted(): LrcDocument {
        lines.sortWith(compareBy({ if (it.isTimed) 0 else 1 }, { it.startMs }))
        return this
    }
}

/**
 * Minimal but strict LRC (lyrics file) reader/writer.
 *
 * Supported syntax:
 *  - metadata: `[ti:Title]`, `[ar:Artist]`, `[offset:+250]`, ...
 *  - timestamps: `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]`
 *  - several timestamps on one line: `[00:10.00][00:42.00]same words`
 */
object Lrc {

    private val TIME = Regex("""\[(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val META = Regex("""^\[([A-Za-z][A-Za-z0-9_#-]*):(.*)]$""")

    /** Header tags this app writes, in a stable order. */
    val KNOWN_TAGS = listOf("ti", "ar", "al", "by", "id", "audio", "updated")

    fun parse(raw: String): LrcDocument {
        val doc = LrcDocument()
        raw.split('\n').forEach { physical ->
            val line = physical.trimEnd('\r', ' ')
            if (line.isBlank()) return@forEach

            val times = TIME.findAll(line).toList()
            val startsWithTime = times.isNotEmpty() && times.first().range.first == 0

            if (startsWithTime) {
                // Strip the run of leading timestamps, keep the words that follow.
                var cut = 0
                for (m in times) {
                    if (m.range.first != cut) break
                    cut = m.range.last + 1
                }
                val text = line.substring(cut).trim()
                val leading = times.filter { it.range.last < cut }
                for (m in leading) {
                    doc.lines += LyricLine(toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3]), text)
                }
            } else {
                val meta = META.find(line)
                if (meta != null) {
                    doc.tags[meta.groupValues[1].lowercase(Locale.US)] = meta.groupValues[2].trim()
                } else if (!line.startsWith("[")) {
                    // Plain text pasted straight from a lyrics page: keep it as a
                    // draft line so the user only has to stamp, not retype.
                    doc.lines += LyricLine(-1L, line)
                }
                // Unrecognised `[...]` lines are treated as comments and skipped.
            }
        }
        return doc.sorted()
    }

    /** Serializes a document. Untimed lines are written as plain text lines. */
    fun format(doc: LrcDocument): String = buildString {
        val written = HashSet<String>()
        for (key in KNOWN_TAGS) {
            val value = doc.tags[key] ?: continue
            if (value.isEmpty()) continue
            written += key
            append('[').append(key).append(':').append(value).append(']').append('\n')
        }
        for ((key, value) in doc.tags) {
            if (key in written || value.isEmpty()) continue
            append('[').append(key).append(':').append(value).append(']').append('\n')
        }
        if (doc.tags.isNotEmpty()) append('\n')
        for (line in doc.sorted().lines) {
            if (line.isTimed) append(stamp(line.startMs))
            append(line.text).append('\n')
        }
    }

    /** `[mm:ss.mmm]` for a millisecond value. */
    fun stamp(ms: Long): String {
        val safe = if (ms < 0L) 0L else ms
        val minutes = safe / 60_000L
        val seconds = (safe % 60_000L) / 1000L
        val millis = safe % 1000L
        return String.format(Locale.US, "[%02d:%02d.%03d]", minutes, seconds, millis)
    }

    /** `m:ss` clock used in the UI. */
    fun clock(ms: Long): String {
        val safe = if (ms < 0L) 0L else ms
        return String.format(Locale.US, "%d:%02d", safe / 60_000L, (safe % 60_000L) / 1000L)
    }

    /** `m:ss.mmm` clock used in the editor chips. */
    fun clockFine(ms: Long): String {
        if (ms < 0L) return "--:--.---"
        return String.format(Locale.US, "%d:%02d.%03d", ms / 60_000L, (ms % 60_000L) / 1000L, ms % 1000L)
    }

    /** Clock for the lyric sheet: `4:16` under an hour, `1:02:16` above it. */
    fun clockReadable(ms: Long): String {
        if (ms < 0L) return "--:--"
        val total = ms / 1000L
        val hours = total / 3600L
        val minutes = (total % 3600L) / 60L
        val seconds = total % 60L
        return if (hours > 0) String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    /**
     * Index of the line that is "active" at [timeMs]: the last timed line whose
     * start is at or before the playhead. Returns -1 before the first line.
     */
    fun indexAt(lines: List<LyricLine>, timeMs: Long): Int {
        var low = 0
        var high = lines.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val line = lines[mid]
            if (line.isTimed && line.startMs <= timeMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /** Shifts every stamped line by [deltaMs], never below zero. */
    fun shift(lines: List<LyricLine>, deltaMs: Long): List<LyricLine> =
        lines.map { if (it.isTimed) it.copy(startMs = (it.startMs + deltaMs).coerceAtLeast(0L)) else it }

    /** Splits pasted text into draft lines, dropping blank ones. */
    fun drafts(text: String): List<LyricLine> =
        text.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(-1L, it) }

    fun withOffset(lines: List<LyricLine>, offsetMs: Long): List<LyricLine> = shift(lines, offsetMs)

    private fun toMillis(minutes: String, seconds: String, fraction: String): Long {
        val mm = minutes.toLongOrNull() ?: 0L
        val ss = seconds.toLongOrNull() ?: 0L
        val frac = when {
            fraction.isEmpty() -> 0L
            fraction.length == 1 -> fraction.toLong() * 100L
            fraction.length == 2 -> fraction.toLong() * 10L
            else -> fraction.take(3).toLong()
        }
        return mm * 60_000L + ss * 1000L + frac
    }
}
