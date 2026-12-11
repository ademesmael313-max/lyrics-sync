package com.lyricssync.app.lrc

/**
 * Which lyric line is *the* line at a given moment.
 *
 * `Lrc.indexAt` answers "the last line whose stamp has passed", which is right for
 * the editor and for the seek bar, but wrong for a sheet that bolds a line: during
 * the four seconds where the next line's stamp has passed and its music has not
 * started yet, it makes the next line active a beat early. That is exactly the
 * "the bold line is on the wrong lyric" complaint.
 *
 * This adds the two things a display needs:
 *
 *  - **Where the line actually starts.** A blank "♪" row is not a lyric you bold;
 *    the line you bold is the first *sung* line at or before the playhead, which is
 *    what a stamp on a written row means.
 *  - **Dwell.** A line that is replaced less than [DWELL_MS] after it starts cannot
 *    steal the bold from the line before it: a stamp 900 ms before the next one is
 *    the tagger correcting an offset, not a lyric anybody read.
 *
 * It also answers "how far through this line is the singing", so the word-by-word
 * fill and the karaoke clip share one definition of where the edge is.
 */
object ActiveLine {

    /**
     * Where the bold belongs at [timeMs].
     *
     * - **-1 before the first sung line** — the intro. Bolding line one through a
     *   thirty-second intro is a claim the song is making that it is not: nothing is
     *   being sung yet.
     * - **the last sung line whose start has passed**, unless it is due to be
     *   replaced sooner than [dwellMs], in which case the line before it keeps the
     *   bold.
     * - **-1 when nothing is stamped**, so an unsynced sheet highlights nothing.
     */
    fun activeAt(lines: List<LyricLine>, timeMs: Long, dwellMs: Long = DWELL_MS): Int {
        if (lines.isEmpty()) return -1
        val reached = lastTimedAtOrBefore(lines, timeMs)
        if (reached < 0) return -1
        // A stamp on a blank "♪" row marks where the music gets to, not a lyric:
        // the bold stays on the last thing that was actually written and sung.
        var index = if (lines[reached].text.isNotBlank()) reached else previousSung(lines, reached)
        if (index < 0) return -1
        val next = nextSungAfter(lines, index)
        // Only a line that is *itself* shorter than the dwell can be swallowed. The
        // first draft applied this to every line, which silenced the bold for the
        // first 1.4 s of every lyric in the song.
        if (next >= 0 && lines[next].startMs - lines[index].startMs < dwellMs) {
            val before = previousSung(lines, index)
            if (before >= 0) {
                index = before
                // The line before it may be short too (a tagger's run of corrections);
                // step back only as far as one dwell's worth of lines.
                var guard = 0
                while (guard++ < 8) {
                    val further = nextSungAfter(lines, index)
                    if (further < 0 || lines[further].startMs - lines[index].startMs >= dwellMs) break
                    val again = previousSung(lines, index)
                    if (again < 0) break
                    index = again
                }
            }
        }
        return index
    }

    /**
     * The index that *will* be active next, or -1. Used by the floating card to
     * show the line after this one without duplicating the dwell rule.
     */
    fun nextAfter(lines: List<LyricLine>, index: Int): Int =
        if (index < 0) firstSung(lines) else nextSungAfter(lines, index)

    /** The index before [index] that carries words, or -1. */
    fun previousBefore(lines: List<LyricLine>, index: Int): Int =
        if (index <= 0) -1 else previousSung(lines, index)

    /** True when a line has words to sing, i.e. it can be the bold one. */
    fun isSung(line: LyricLine): Boolean = line.isTimed && line.text.isNotBlank()

    /** Fraction of the line's own duration that has played, 0..1. */
    fun lineProgress(lines: List<LyricLine>, index: Int, timeMs: Long): Float {
        val line = lines.getOrNull(index) ?: return 0f
        if (!line.isTimed) return 0f
        val start = line.startMs
        val next = nextSungAfter(lines, index)
        // A last line has no successor: four seconds is the honest assumption, and
        // it is what the editor shows when it stamps one.
        val end = if (next >= 0) lines[next].startMs else start + 4_000L
        if (end <= start) return 1f
        return ((timeMs - start).toFloat() / (end - start).toFloat()).coerceIn(0f, 1f)
    }

    // ----------------------------------------------------------------- helpers

    /**
     * Last *timed* row at or before [timeMs], sung or not.
     *
     * Deliberately ignores the blank rows while searching — a first version skipped
     * them, which walked the cursor past an earlier written line and returned -1 in
     * the middle of a verse as soon as one "♪" row appeared before it. Whether the
     * row can carry the bold is decided afterwards by [previousSung].
     */
    private fun lastTimedAtOrBefore(lines: List<LyricLine>, timeMs: Long): Int {
        var low = 0
        var high = lines.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val line = lines[mid]
            // Sheet order is timed-first then unstamped, so an unstamped row can only
            // be to the right of everything already played: search the left half.
            if (!line.isTimed) {
                high = mid - 1
                continue
            }
            if (line.startMs <= timeMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    private fun firstSung(lines: List<LyricLine>): Int {
        for (i in lines.indices) if (isSung(lines[i])) return i
        return -1
    }

    private fun nextSungAfter(lines: List<LyricLine>, index: Int): Int {
        var i = index + 1
        while (i < lines.size) {
            if (isSung(lines[i])) return i
            i++
        }
        return -1
    }

    private fun previousSung(lines: List<LyricLine>, index: Int): Int {
        var i = index - 1
        while (i >= 0) {
            if (isSung(lines[i])) return i
            i--
        }
        return -1
    }

    /**
     * Shortest a line is bold before the sheet may replace it.
     *
     * A tagger that is 3 s out leaves two stamps 200 ms apart. Rendering that as a
     * real line change is a flash of text nobody read; holding the previous line
     * simply means the sheet stays on the last thing that was sung.
     */
    const val DWELL_MS = 1_400L
}
