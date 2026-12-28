package com.lyricssync.app.ui

import com.lyricssync.app.lrc.LyricLine

/**
 * Android-free timing rules for the lyric island's automatic pill mode.
 *
 * A blank LRC row is an explicit instrumental marker. Without one, the sung part
 * of a line is estimated conservatively; a short gap between two line stamps is
 * not mistaken for an instrumental break.
 */
object LyricIslandTiming {

    const val MIN_INSTRUMENTAL_GAP_MS = 8_000L

    data class Gap(val startMs: Long, val endMs: Long) {
        val durationMs: Long get() = endMs - startMs
    }

    /**
     * Returns the instrumental gap containing [positionMs], if it is long enough
     * to justify shrinking the island. [activeIndex] is the same active-line index
     * supplied to [PopupLyricsView].
     */
    fun longGap(
        lines: List<LyricLine>,
        activeIndex: Int,
        positionMs: Long
    ): Gap? {
        if (lines.isEmpty() || positionMs < 0L) return null
        val currentIndex = activeIndex.takeIf { index ->
            index in lines.indices && isSungAtOrBefore(lines[index], positionMs)
        } ?: lines.indices.lastOrNull { index -> isSungAtOrBefore(lines[index], positionMs) }
            ?: return null
        val current = lines[currentIndex]
        val nextIndex = (currentIndex + 1 until lines.size).firstOrNull { index ->
            lines[index].isTimed && lines[index].text.isNotBlank()
        } ?: return null
        val next = lines[nextIndex]
        // The active-line dwell rule can briefly hold the previous line. In that
        // case there is not an instrumental gap at this playhead yet.
        if (next.startMs <= positionMs) return null

        val blank = (currentIndex + 1 until nextIndex).asSequence()
            .map { lines[it] }
            .firstOrNull { it.isTimed && it.text.isBlank() && it.startMs > current.startMs }
        val gapStart = blank?.startMs ?: estimatedGapStart(current, next) ?: return null
        val gap = Gap(gapStart, next.startMs)
        if (gap.durationMs < MIN_INSTRUMENTAL_GAP_MS) return null
        if (positionMs < gap.startMs || positionMs >= gap.endMs) return null
        return gap
    }

    private fun isSungAtOrBefore(line: LyricLine, positionMs: Long): Boolean =
        line.isTimed && line.text.isNotBlank() && line.startMs <= positionMs

    private fun estimatedGapStart(current: LyricLine, next: LyricLine): Long? {
        val span = next.startMs - current.startMs
        // Without a blank marker, require enough time for both a readable sung
        // line and an eight-second instrumental break.
        if (span < MIN_INSTRUMENTAL_GAP_MS + 4_000L) return null
        val latestSung = (span - MIN_INSTRUMENTAL_GAP_MS).coerceAtLeast(1_000L)
        val sung = (span * 0.65f).toLong().coerceIn(1_000L, latestSung)
        return current.startMs + sung
    }
}
