package com.lyricssync.app.lrc

import java.util.Locale
import kotlin.math.abs

/**
 * Shared, Android-free calculations for a song's whole-lyrics timing offset.
 *
 * Positive offsets make lyrics later; negative offsets make them earlier. The
 * original LRC timestamps are never changed by these calculations. A corrected
 * playback clock is `audioPosition - offset`, while an audible lyric starts at
 * `originalTimestamp + offset`.
 */
object LyricTiming {
    const val STEP_MS: Long = 100L
    const val MIN_SAVED_OFFSET_MS: Long = -30_000L
    const val MAX_SAVED_OFFSET_MS: Long = 30_000L
    const val MIN_WHEEL_OFFSET_MS: Long = -10_000L
    const val MAX_WHEEL_OFFSET_MS: Long = 10_000L

    /** Preserve the existing preference store's ±30 s compatibility range. */
    fun clamp(offsetMs: Long): Long = offsetMs.coerceIn(MIN_SAVED_OFFSET_MS, MAX_SAVED_OFFSET_MS)

    /** The whole-song wheel itself is limited to the requested ±10 s. */
    fun clampWheel(offsetMs: Long): Long = offsetMs.coerceIn(MIN_WHEEL_OFFSET_MS, MAX_WHEEL_OFFSET_MS)

    /** Snap to the wheel's 100 ms grid, with halfway values away from zero. */
    fun quantize(offsetMs: Long): Long {
        val clamped = clampWheel(offsetMs)
        val quotient = clamped / STEP_MS
        val remainder = clamped % STEP_MS
        val rounded = when {
            remainder >= STEP_MS / 2 -> quotient + 1
            remainder <= -STEP_MS / 2 -> quotient - 1
            else -> quotient
        }
        return (rounded * STEP_MS).coerceIn(MIN_WHEEL_OFFSET_MS, MAX_WHEEL_OFFSET_MS)
    }

    /** Convert an audio position to the timeline used by lyric views. */
    fun correctedPosition(positionMs: Long, offsetMs: Long): Long =
        positionMs - clamp(offsetMs)

    /** Audio position at which an original lyric timestamp becomes audible. */
    fun audioStart(lineStartMs: Long, offsetMs: Long): Long {
        if (lineStartMs < 0L) return -1L
        return (lineStartMs + clamp(offsetMs)).coerceAtLeast(0L)
    }

    /** Offset that puts [lineStartMs] under the playhead at [tapPositionMs]. */
    fun offsetForTap(lineStartMs: Long, tapPositionMs: Long): Long? {
        if (lineStartMs < 0L) return null
        return quantize(tapPositionMs - lineStartMs)
    }

    /** Plain language for the wheel and the saved-offset badge. */
    fun label(offsetMs: Long): String {
        val offset = clamp(offsetMs)
        if (offset == 0L) return "Lyrics in step"
        val direction = if (offset > 0L) "later" else "earlier"
        val absolute = abs(offset)
        val amount = if (absolute % STEP_MS == 0L) {
            String.format(Locale.US, "%.1f s", absolute / 1000.0)
        } else {
            "$absolute ms"
        }
        return "Lyrics $amount $direction"
    }

    /** Return a shifted export copy; callers keep the original list untouched. */
    fun shiftedLines(lines: List<LyricLine>, offsetMs: Long): List<LyricLine> =
        lines.map { line ->
            if (!line.isTimed) line else line.copy(startMs = audioStart(line.startMs, offsetMs))
        }
}
