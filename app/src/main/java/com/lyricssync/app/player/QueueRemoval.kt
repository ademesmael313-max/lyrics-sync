package com.lyricssync.app.player

import com.lyricssync.app.media.Track
import kotlin.math.roundToInt

/**
 * A committed row removal, including the occurrence identity needed for undo.
 * [before] is captured before the adapter removes the row; [after] is derived
 * from that exact index rather than from a URI, so duplicate songs stay distinct.
 */
data class QueueRemoval(
    val occurrenceId: Long,
    val index: Int,
    val track: Track,
    val before: List<Track>,
    /** Position at the animation request, used when undo unfolds the row. */
    val restoreIndex: Int = index,
    /** Occurrence IDs before removal, used to relocate undo after other edits. */
    val beforeIds: List<Long> = emptyList()
) {
    val after: List<Track>
        get() = if (index in before.indices) {
            before.toMutableList().apply { removeAt(index) }
        } else {
            before
        }
}

/** Pure timing and index rules shared by the Views animator and JVM tests. */
object QueueRemovalMath {
    const val COLOR_DURATION_MS = 150L
    const val HOLD_END_MS = 300L
    const val TOTAL_DURATION_MS = 750L
    const val UNDO_DURATION_MS = 750L

    /** 0–150 ms color fade; the row remains fully visible during the hold. */
    fun colorProgress(elapsedMs: Long): Float =
        smoothstep((elapsedMs / COLOR_DURATION_MS.toFloat()).coerceIn(0f, 1f))

    /** 300–750 ms fold progress, with a smooth ease-in-out and no overshoot. */
    fun foldProgress(elapsedMs: Long): Float {
        if (elapsedMs <= HOLD_END_MS) return 0f
        val linear = ((elapsedMs - HOLD_END_MS) /
            (TOTAL_DURATION_MS - HOLD_END_MS).toFloat()).coerceIn(0f, 1f)
        return smoothstep(linear)
    }

    fun heightAt(originalHeight: Int, elapsedMs: Long): Int {
        val original = originalHeight.coerceAtLeast(0)
        return (original * (1f - foldProgress(elapsedMs))).roundToInt()
            .coerceIn(0, original)
    }

    fun scaleAt(elapsedMs: Long): Float = 1f - foldProgress(elapsedMs)

    /** A slight fade avoids a hard disappearance without hiding the fold early. */
    fun alphaAt(elapsedMs: Long): Float = 1f - 0.18f * foldProgress(elapsedMs)

    /**
     * Finds the undo position relative to surviving occurrences, rather than
     * blindly reusing a numeric index after earlier rows were removed.
     */
    fun restorationIndex(removal: QueueRemoval, currentIds: List<Long>): Int {
        val beforeIds = removal.beforeIds
        if (beforeIds.isEmpty()) return removal.restoreIndex.coerceIn(0, currentIds.size)
        val target = beforeIds.indexOf(removal.occurrenceId)
        if (target < 0) return removal.restoreIndex.coerceIn(0, currentIds.size)
        val current = currentIds.toSet()
        val firstAfter = beforeIds.drop(target + 1).firstOrNull { it in current }
        if (firstAfter != null) {
            val index = currentIds.indexOf(firstAfter)
            if (index >= 0) return index
        }
        val lastBefore = beforeIds.take(target).lastOrNull { it in current }
        if (lastBefore != null) {
            val index = currentIds.indexOf(lastBefore)
            if (index >= 0) return (index + 1).coerceAtMost(currentIds.size)
        }
        return beforeIds.take(target).count { it in current }.coerceIn(0, currentIds.size)
    }

    /** QueueAdapter's current-row mapping after removing [removed]. */
    fun currentIndexAfterRemoval(current: Int, removed: Int, newSize: Int): Int {
        if (current < 0 || newSize <= 0) return -1
        val mapped = when {
            current == removed -> removed.coerceAtMost(newSize - 1)
            removed < current -> current - 1
            else -> current
        }
        return mapped.coerceIn(0, newSize - 1)
    }

    /** Keeps the playing occurrence in place when an undo inserts a row. */
    fun currentIndexAfterInsertion(current: Int, inserted: Int, oldSize: Int): Int {
        if (current < 0) return -1
        val mapped = if (inserted <= current) current + 1 else current
        return mapped.coerceIn(0, oldSize) // oldSize + 1 rows, last index == oldSize
    }

    private fun smoothstep(value: Float): Float = value * value * (3f - 2f * value)
}
