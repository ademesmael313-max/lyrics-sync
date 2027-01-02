package com.lyricssync.app.player

/**
 * Pure calculations shared by queue and playlist drag interactions.
 *
 * This file deliberately has no Android dependencies so the scrolling and
 * center-crossing rules can be tested on the JVM.
 */
object QueueDragMath {

    /**
     * Returns the row under a fixed-height list coordinate.
     *
     * [y] and [firstChildTop] are both relative to the ListView. The first
     * visible position and child top are essential after scrolling: using
     * `y / rowHeight` alone addresses a different row.
     */
    fun fixedRowTarget(
        y: Int,
        rowHeight: Int,
        firstVisiblePosition: Int,
        firstChildTop: Int,
        count: Int
    ): Int {
        if (count <= 0 || rowHeight <= 0) return -1
        val offset = kotlin.math.floor((y - firstChildTop).toFloat() / rowHeight).toInt()
        return (firstVisiblePosition + offset).coerceIn(0, count - 1)
    }

    /**
     * Advances a target only when the dragged center crosses an adjacent row's
     * center. [centerAt] supplies original, untranslated row centers.
     */
    fun advanceTarget(
        currentTarget: Int,
        draggedCenter: Float,
        count: Int,
        centerAt: (Int) -> Float
    ): Int {
        if (count <= 0) return -1
        var target = currentTarget.coerceIn(0, count - 1)
        while (target > 0 && draggedCenter < centerAt(target - 1)) target--
        while (target < count - 1 && draggedCenter > centerAt(target + 1)) target++
        return target
    }

    /** Maps the playing row's index through a remove-and-insert move. */
    fun movedIndexAfterMove(index: Int, from: Int, to: Int): Int {
        if (index < 0 || from < 0 || to < 0 || from == to) return index
        return when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
    }

    fun canMove(from: Int, to: Int, count: Int): Boolean =
        from != to && from in 0 until count && to in 0 until count

    /** Returns null for a no-op or an invalid move; otherwise preserves every entry. */
    fun <T> move(items: List<T>, from: Int, to: Int): List<T>? {
        if (!canMove(from, to, items.size)) return null
        val out = items.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    /** The occurrence IDs and the next unused ID after reconciling two lists. */
    data class OccurrenceIdUpdate(val ids: List<Long>, val nextId: Long)

    /**
     * Matches occurrences by key, rather than by URI alone. Equal duplicate keys
     * are matched in their old relative order, so each occurrence keeps a distinct
     * ID; reordered distinct keys keep their IDs with them. New occurrences receive
     * IDs from [nextId].
     */
    fun <K> reconcileOccurrenceIds(
        oldKeys: List<K>,
        oldIds: List<Long>,
        newKeys: List<K>,
        nextId: Long
    ): OccurrenceIdUpdate {
        require(oldKeys.size == oldIds.size) { "Each old occurrence needs one ID" }
        val available = HashMap<K, ArrayDeque<Int>>()
        oldKeys.forEachIndexed { index, key ->
            available.getOrPut(key) { ArrayDeque() }.addLast(index)
        }
        val ids = ArrayList<Long>(newKeys.size)
        val usedIds = oldIds.toHashSet()
        var followingId = nextId
        for (key in newKeys) {
            val oldIndex = available[key]?.removeFirstOrNull()
            if (oldIndex == null) {
                while (followingId in usedIds) followingId++
                ids.add(followingId)
                usedIds.add(followingId)
                followingId++
            } else {
                ids.add(oldIds[oldIndex])
            }
        }
        return OccurrenceIdUpdate(ids, followingId)
    }
}
