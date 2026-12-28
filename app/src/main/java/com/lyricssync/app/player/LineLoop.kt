package com.lyricssync.app.player

import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricTiming
import kotlin.math.abs

/**
 * Pure Kotlin state and timing rules for a lyric line loop.
 *
 * This class deliberately has no Android imports. [PlayerController] owns when a
 * restart is performed; this class owns the range, repeat count and temporary
 * speed so those rules can be tested on a desktop JVM.
 *
 * A range contains every row between its two endpoint indices, including blank
 * and untimed rows. Only a timed row with words can be an endpoint; any timed
 * row can be the next-line timing boundary. Duplicate or non-increasing stamps
 * are skipped so they cannot turn a loop into a zero-length restart. The audio
 * timeline is the lyric timeline plus [offsetMs], matching LyricsActivity's clock.
 * Positive offsets therefore move an audible line later in the audio.
 */
class LineLoop {

    data class Range(
        val firstLine: Int,
        val lastLine: Int,
        val startMs: Long,
        /** Null means the song end, but its duration is not known yet. */
        val endMs: Long?,
        val endsWithSong: Boolean
    ) {
        val lineCount: Int get() = lastLine - firstLine + 1

        fun resolvedEndMs(durationMs: Long): Long =
            endMs ?: durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE

        /** The end is exclusive, so a seek exactly to it is outside the loop. */
        fun contains(positionMs: Long, durationMs: Long): Boolean {
            val end = resolvedEndMs(durationMs)
            return end > startMs && positionMs >= startMs && positionMs < end
        }
    }

    enum class TapResult { STARTED, EXTENDED, ENDED, IGNORED }
    enum class TickResult { NONE, RESTART, SEEK_START }

    data class Tap(val result: TapResult, val range: Range?)
    data class Update(val rangeChanged: Boolean, val ended: Boolean)

    var modeEnabled: Boolean = false
        private set
    var range: Range? = null
        private set
    var repeatCount: Int = 0
        private set
    var normalSpeed: Float = 1f
        private set
    var temporarySpeed: Float = 1f
        private set

    private var lines: List<LyricLine> = emptyList()
    private var offsetMs = 0L
    private var durationMs = 0L
    private var endpointLines: Pair<LyricLine, LyricLine>? = null

    /** Arms/disarms line selection. Disarming also ends an active range. */
    fun toggleMode(): Boolean {
        modeEnabled = !modeEnabled
        if (!modeEnabled) endRange()
        return modeEnabled
    }

    /**
     * Supplies the current lyric timeline to the player. The player retains this
     * data when the activity is gone, so a restart does not depend on a view.
     */
    fun updateLyrics(
        newLines: List<LyricLine>,
        newOffsetMs: Long,
        newDurationMs: Long,
        preserveRangeOnInvalid: Boolean = false
    ): Update {
        val previous = range
        val previousEndpoints = endpointLines
        lines = newLines.toList()
        offsetMs = newOffsetMs
        durationMs = newDurationMs.coerceAtLeast(0L)
        if (previous == null) return Update(rangeChanged = false, ended = false)
        val firstEndpoint = previousEndpoints?.first
        val lastEndpoint = previousEndpoints?.second
        val sameFirst = firstEndpoint != null &&
            lines.getOrNull(previous.firstLine)?.text == firstEndpoint.text
        val sameLast = lastEndpoint != null &&
            lines.getOrNull(previous.lastLine)?.text == lastEndpoint.text
        if (!sameFirst || !sameLast) {
            // Different words at an endpoint mean the old audio range no longer
            // describes the same lyric. A same-word timestamp refresh is instead
            // recalculated below, which keeps screen reopens and timing estimates
            // from discarding an otherwise valid loop.
            endRange()
            return Update(rangeChanged = true, ended = true)
        }

        val updated = calculateRange(
            lines = lines,
            firstLine = previous.firstLine,
            lastLine = previous.lastLine,
            offsetMs = offsetMs,
            durationMs = durationMs
        )
        if (updated == null) {
            // A transient wheel draft may push an endpoint before zero or past
            // the song. Keep the old loop alive until Save/Cancel finalizes it;
            // the next update recalculates from the new lines and offset.
            if (preserveRangeOnInvalid) return Update(rangeChanged = false, ended = false)
            endRange()
            return Update(rangeChanged = true, ended = true)
        }
        range = updated
        return Update(rangeChanged = updated != previous, ended = false)
    }

    /** Recalculates a song-end boundary when MediaPlayer reports its duration. */
    fun updateDuration(
        newDurationMs: Long,
        preserveRangeOnInvalid: Boolean = false
    ): Update {
        val normalized = newDurationMs.coerceAtLeast(0L)
        if (normalized == durationMs) return Update(rangeChanged = false, ended = false)
        return updateLyrics(lines, offsetMs, normalized, preserveRangeOnInvalid)
    }

    /**
     * Handles one line tap while loop mode is armed.
     *
     * A tap inside an existing range ends it. A tap outside extends the range to
     * the nearest outer endpoints; a first valid tap starts a new range. Invalid
     * rows leave an existing range untouched.
     */
    fun selectLine(index: Int, normalSpeed: Float): Tap {
        if (!modeEnabled) return Tap(TapResult.IGNORED, range)
        val current = range
        if (current != null && index in current.firstLine..current.lastLine) {
            endRange()
            return Tap(TapResult.ENDED, null)
        }
        if (!isSelectable(lines, index)) return Tap(TapResult.IGNORED, current)

        val first = current?.firstLine?.let { minOf(it, index) } ?: index
        val last = current?.lastLine?.let { maxOf(it, index) } ?: index
        val updated = calculateRange(
            lines = lines,
            firstLine = first,
            lastLine = last,
            offsetMs = offsetMs,
            durationMs = durationMs
        ) ?: return Tap(TapResult.IGNORED, current)

        if (current == null) {
            this.normalSpeed = normalizeSpeed(normalSpeed)
            // A loop always has an explicit temporary speed. The saved normal
            // speed is restored by endRange(), including after a track change.
            temporarySpeed = 1f
        }
        range = updated
        endpointLines = lines[first] to lines[last]
        repeatCount = 0
        return Tap(if (current == null) TapResult.STARTED else TapResult.EXTENDED, updated)
    }

    /** Ends only the active range; loop mode remains armed for another selection. */
    fun endRange(): Boolean {
        val hadRange = range != null
        range = null
        endpointLines = null
        repeatCount = 0
        temporarySpeed = normalSpeed
        return hadRange
    }

    /** Changes the saved normal speed without overwriting an active temporary choice. */
    fun setNormalSpeed(speed: Float) {
        normalSpeed = normalizeSpeed(speed)
        if (range == null) temporarySpeed = normalSpeed
    }

    /** Accepts only the three choices offered by the floating bar. */
    fun setTemporarySpeed(speed: Float): Boolean {
        if (range == null) return false
        val choice = SPEED_CHOICES.firstOrNull { abs(it - speed) < 0.001f } ?: return false
        temporarySpeed = choice
        return true
    }

    /**
     * Checks a player position. [RESTART] is returned at the exclusive end;
     * [SEEK_START] is returned while playback is before the 300 ms lead-in.
     */
    fun tick(positionMs: Long, durationMs: Long = this.durationMs): TickResult {
        val current = range ?: return TickResult.NONE
        val end = current.resolvedEndMs(durationMs)
        if (end <= current.startMs) return TickResult.NONE
        if (positionMs >= end) return TickResult.RESTART
        if (positionMs < current.startMs) return TickResult.SEEK_START
        return TickResult.NONE
    }

    /** Called by the player when it actually requests a restart seek. */
    fun restarted() {
        if (range != null && repeatCount < Int.MAX_VALUE) repeatCount++
    }

    companion object {
        const val LEAD_MS = 300L
        val SPEED_CHOICES: List<Float> = listOf(0.5f, 0.75f, 1f)

        fun isSelectable(lines: List<LyricLine>, index: Int): Boolean =
            index in lines.indices && lines[index].isTimed && lines[index].text.isNotBlank()

        /**
         * Calculates an audio-timeline range. [offsetMs] has the same sign as
         * LyricsActivity.songOffsetMs: audio start = lyric start + offset.
         */
        fun calculateRange(
            lines: List<LyricLine>,
            firstLine: Int,
            lastLine: Int,
            offsetMs: Long = 0L,
            durationMs: Long = 0L
        ): Range? {
            val first = minOf(firstLine, lastLine)
            val last = maxOf(firstLine, lastLine)
            if (!isSelectable(lines, first) || !isSelectable(lines, last)) return null

            val firstAudio = audioStart(lines[first], offsetMs)
            val lastAudio = audioStart(lines[last], offsetMs)
            if (lastAudio < firstAudio) return null
            val start = (firstAudio - LEAD_MS).coerceAtLeast(0L)

            // Blank rows may be inside the range and may mark the next timed
            // boundary. Untimed rows are skipped. Strictly increasing timestamps
            // prevent duplicate stamps from causing a zero-length loop.
            var nextTimedStart: Long? = null
            for (index in last + 1 until lines.size) {
                if (!lines[index].isTimed) continue
                val candidate = audioStart(lines[index], offsetMs)
                if (candidate > lastAudio) {
                    nextTimedStart = candidate
                    break
                }
            }

            val knownDuration = durationMs.coerceAtLeast(0L)
            val next = nextTimedStart
            val end: Long?
            val endsWithSong: Boolean
            when {
                next != null && (knownDuration <= 0L || next < knownDuration) -> {
                    end = next
                    endsWithSong = false
                }
                knownDuration > 0L -> {
                    end = knownDuration
                    endsWithSong = true
                }
                else -> {
                    end = null
                    endsWithSong = true
                }
            }

            val resolvedEnd = end ?: Long.MAX_VALUE
            if (resolvedEnd <= start) return null
            // A malformed stamp beyond the end of the song must not produce a
            // range which starts before the song but ends before its last line.
            if (endsWithSong && knownDuration > 0L && knownDuration <= lastAudio) return null
            return Range(first, last, start, end, endsWithSong)
        }

        private fun audioStart(line: LyricLine, offsetMs: Long): Long =
            LyricTiming.audioStart(line.startMs, offsetMs)

        private fun normalizeSpeed(speed: Float): Float = speed.coerceIn(0.5f, 2f)
    }
}
