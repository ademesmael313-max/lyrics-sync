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

    fun prepare(
        lines: List<LyricLine>,
        durationMs: Long,
        estimate: Boolean = true
    ): Prepared {
        if (lines.isEmpty() || lines.all { it.isTimed }) return Prepared(lines, false)
        if (!estimate) return Prepared(lines, false)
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
