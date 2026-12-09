package com.lyricssync.app.lrc

/**
 * Turns whatever lyrics a song has into something that follows the playhead.
 *
 * Real `.lrc` timestamps are always kept. When a song only has plain text (a
 * pasted sheet, a plain-text online result, a half-stamped file) the missing
 * stamps are estimated from the song length by [Lrc.autoTimed], so the sheet,
 * the floating card and the widget still move with the music instead of
 * sitting on the first line.
 */
object LyricsSync {

    /** Prepared lines plus whether their timeline is estimated rather than real. */
    data class Prepared(val lines: List<LyricLine>, val estimated: Boolean)

    /**
     * Makes [lines] playhead-ready.
     *
     * A sheet is treated as **unfinished** if any line is still unstamped — that
     * includes the mixed case of a half-stamped file, which used to be spread out
     * from line 1 alone, and a sheet whose lines all carry the *same* timestamp
     * (a broken or lazy export that would otherwise pin every line to one instant).
     * An empty duration means the player had not reported one yet: the caller should
     * retry later rather than estimate across a guessed length.
     */
    fun prepare(
        lines: List<LyricLine>,
        durationMs: Long,
        estimate: Boolean = true
    ): Prepared {
        if (lines.isEmpty()) return Prepared(lines, false)
        if (lines.all { it.isTimed }) {
            val first = lines.first().startMs
            if (lines.none { it.startMs != first }) {
                // Every line at the same time: a broken file, not a valid sheet.
                return if (estimate) {
                    val timed = Lrc.autoTimed(lines.map { LyricLine(-1L, it.text) }, durationMs)
                    Prepared(timed, timed.all { it.isTimed })
                } else Prepared(lines, false)
            }
            return Prepared(lines, false)
        }
        if (!estimate || durationMs < 5_000L) return Prepared(lines, false)
        val timed = Lrc.autoTimed(lines, durationMs)
        if (timed.none { it.isTimed }) return Prepared(lines, false)
        return Prepared(timed, estimated = timed.all { it.isTimed })
    }

    /** Provenance label shown next to the lyrics, e.g. `local .lrc · auto sync`. */
    fun label(source: String, prepared: Prepared): String = when {
        !prepared.estimated -> source
        source.isBlank() -> AUTO
        else -> "$source · $AUTO"
    }

    const val AUTO = "auto sync"
}
