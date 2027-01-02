package com.lyricssync.app.player

import com.lyricssync.app.media.Track
import kotlin.random.Random

enum class RepeatMode { OFF, ALL, ONE }

/**
 * Play order + repeat/shuffle state.
 *
 * Track identity is the pair (id, uri) so that an imported file, which has no
 * MediaStore id, still compares correctly.
 */
class Queue(
    tracks: List<Track> = emptyList(),
    startIndex: Int = 0
) {
    private val items = ArrayList<Track>()
    /** Occurrence identity is independent of the track URI; duplicates stay distinct. */
    private val occurrenceIds = ArrayList<Long>()
    private var nextOccurrenceId = 1L
    private val order = ArrayList<Int>()
    private var position = 0
    private val random = Random.Default

    var repeatMode: RepeatMode = RepeatMode.OFF
        private set

    /** Where we came from before the current queue, so "back" can return there. */
    var origin: String = ""
        private set

    init {
        items += tracks
        repeat(tracks.size) { occurrenceIds.add(allocateOccurrenceId()) }
        if (tracks.isNotEmpty()) {
            position = startIndex.coerceIn(0, tracks.lastIndex)
        }
        rebuildOrder()
    }

    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()
    val shuffleEnabled: Boolean get() = shuffled
    private var shuffled = false

    fun current(): Track? = items.getOrNull(position)

    fun currentIndex(): Int = if (isEmpty) -1 else position

    fun all(): List<Track> = items.toList()

    /** Snapshot parallel to [all], with one stable ID per queue occurrence. */
    fun occurrenceIds(): List<Long> = occurrenceIds.toList()

    fun occurrenceIdAt(index: Int): Long? = occurrenceIds.getOrNull(index)

    fun indexOfOccurrence(occurrenceId: Long): Int = occurrenceIds.indexOf(occurrenceId)

    /** Position in the queue list, used by the queue screen's "now playing" marker. */
    fun isCurrent(track: Track): Boolean = current()?.sameAs(track) == true

    fun indexOf(track: Track): Int = items.indexOfFirst { it.sameAs(track) }

    /** Replaces the whole queue and plays [index]. */
    fun set(list: List<Track>, index: Int, origin: String = this.origin) {
        items.clear()
        items += list
        occurrenceIds.clear()
        repeat(list.size) { occurrenceIds.add(allocateOccurrenceId()) }
        position = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
        this.origin = origin
        rebuildOrder()
    }

    fun append(list: List<Track>) {
        items += list
        repeat(list.size) { occurrenceIds.add(allocateOccurrenceId()) }
        rebuildOrder()
    }

    fun insertNext(list: List<Track>): Int {
        if (list.isEmpty()) return position
        val at = (position + 1).coerceAtMost(items.size)
        items.addAll(at, list)
        occurrenceIds.addAll(at, List(list.size) { allocateOccurrenceId() })
        rebuildOrder()
        return position
    }

    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        items.removeAt(index)
        occurrenceIds.removeAt(index)
        if (index < position) position--
        if (position > items.lastIndex) position = items.lastIndex.coerceAtLeast(0)
        rebuildOrder()
        return true
    }

    fun removeOccurrence(occurrenceId: Long): Boolean {
        val index = indexOfOccurrence(occurrenceId)
        return index >= 0 && removeAt(index)
    }

    /**
     * Restores one occurrence without restarting the playing track. Inserting at
     * or before the current row shifts that row, rather than changing playback.
     * [occurrenceId] is supplied by undo so duplicate rows keep their identity.
     */
    fun insertAt(index: Int, track: Track, occurrenceId: Long? = null): Boolean {
        if (index !in 0..items.size) return false
        if (occurrenceId != null && occurrenceId in occurrenceIds) return false
        val id = occurrenceId ?: allocateOccurrenceId()
        if (id >= nextOccurrenceId) nextOccurrenceId = id + 1
        val wasEmpty = items.isEmpty()
        val currentId = occurrenceIds.getOrNull(position)
        items.add(index, track)
        occurrenceIds.add(index, id)
        val restoredCurrentIndex = currentId?.let { occurrenceIds.indexOf(it) } ?: -1
        position = when {
            restoredCurrentIndex >= 0 -> restoredCurrentIndex
            wasEmpty -> 0
            index <= position -> position + 1
            else -> position
        }
        rebuildOrder()
        return true
    }

    fun clear() {
        items.clear()
        occurrenceIds.clear()
        position = 0
        rebuildOrder()
    }

    fun toggleShuffle(): Boolean {
        shuffled = !shuffled
        rebuildOrder()
        return shuffled
    }

    fun cycleRepeat(): RepeatMode {
        repeatMode = when (repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        return repeatMode
    }

    /** Next index honouring repeat/shuffle, or null at the end of a non-looping queue. */
    fun nextIndex(auto: Boolean = false): Int? {
        if (items.isEmpty()) return null
        if (auto && repeatMode == RepeatMode.ONE) return position
        val at = order.indexOf(position)
        return when {
            at < 0 -> position
            at < order.lastIndex -> order[at + 1]
            repeatMode == RepeatMode.ALL || shuffleEnabled -> order.first()
            else -> null
        }
    }

    /**
     * The [limit] tracks that would play next, in play order, without changing
     * anything. Used for look-ahead work (lyric prefetch) that needs to know what is
     * coming up while respecting shuffle and repeat.
     */
    fun upcoming(limit: Int): List<Track> {
        if (items.isEmpty() || limit <= 0) return emptyList()
        val from = order.indexOf(position)
        if (from < 0) return emptyList()
        val out = ArrayList<Track>(limit)
        var index = from
        // Walk forward once, wrapping only if the queue loops; a non-looping queue
        // ends, and looking past the end would warm a song that will never play.
        val loops = repeatMode == RepeatMode.ALL || shuffleEnabled
        var guard = 0
        while (out.size < limit && guard < items.size * 2) {
            guard++
            index++
            if (index > order.lastIndex) {
                if (!loops) break
                index = 0
            }
            if (index == from) break
            items.getOrNull(order[index])?.let { out.add(it) }
        }
        return out
    }

    /**
     * The row [steps] songs away from the current one in play order, or null when
     * there is no such row.
     *
     * Walks `order` one link at a time so shuffle, repeat-queue and the end of a
     * repeating-off queue all behave exactly as [nextIndex] / [previousIndex] do,
     * without moving the marker or loading anything on the way.
     */
    /** How many songs exist forward from here, honouring repeat and shuffle. */
    fun nextCount(max: Int = 50): Int {
        if (items.isEmpty()) return 0
        var at = order.indexOf(position).let { if (it < 0) position else it }
        val loops = repeatMode == RepeatMode.ALL || shuffleEnabled
        // A looping queue has no last song, so "how far forward can I go" is the
        // length of one full cycle rather than an open-ended walk: past that the
        // swipe would only revisit rows it already offered.
        if (loops) return items.size.coerceAtMost(max)
        var count = 0
        while (count < max) {
            at++
            if (at > order.lastIndex) break
            count++
        }
        return count
    }

    /** How many songs exist backward from here. */
    fun previousCount(max: Int = 50): Int {
        if (items.isEmpty()) return 0
        var at = order.indexOf(position).let { if (it < 0) position else it }
        if (repeatMode == RepeatMode.ALL) return items.size.coerceAtMost(max)
        var count = 0
        while (count < max) {
            at--
            if (at < 0) break
            count++
        }
        return count
    }

    /**
     * The track [steps] away without moving anything — what the swipe preview names.
     */
    fun peek(steps: Int): Track? = destination(steps)?.let { index -> items.getOrNull(index) }

    fun destination(steps: Int): Int? {
        if (steps == 0 || items.isEmpty()) return null
        var at = order.indexOf(position)
        if (at < 0) at = position
        val forward = steps > 0
        // Shuffle wraps like repeat does in nextIndex(); repeat-queue wraps the other
        // way, which is the only place "previous" at the top has somewhere to go.
        val wrapsForward = repeatMode == RepeatMode.ALL || shuffleEnabled
        val wrapsBackward = repeatMode == RepeatMode.ALL
        var left = kotlin.math.abs(steps)
        while (left > 0) {
            val next = if (forward) (at + 1) else (at - 1)
            at = when {
                next in order.indices -> next
                forward && wrapsForward -> order.first()
                !forward && wrapsBackward -> order.lastIndex
                else -> return null
            }
            left--
        }
        return at
    }

    fun previousIndex(): Int? {
        if (items.isEmpty()) return null
        val at = order.indexOf(position)
        return when {
            at < 0 -> position
            at > 0 -> order[at - 1]
            repeatMode == RepeatMode.ALL -> order.last()
            else -> null
        }
    }

    /**
     * Makes [index] the current track. This is "jump to", not "move": despite the
     * name it never reorders anything. [reorder] below is the one that moves rows.
     */
    fun moveTo(index: Int): Boolean {
        if (index !in items.indices) return false
        position = index
        return true
    }

    /**
     * Moves the row at [from] to [to], shifting everything between them.
     *
     * Returns the new index of the *playing* track, so the caller can keep the
     * marker pointing at the right row — moving a row above the current one
     * renumbers it, and the marker must follow rather than drift.
     *
     * Shuffle order is rebuilt around the playing track. Dragging rows only makes
     * sense against the list you can see, and with shuffle on that list is not the
     * play order, so the order is re-derived with the current track kept first.
     */
    fun reorder(from: Int, to: Int): Int {
        if (from !in items.indices || to !in items.indices || from == to) return currentIndex()
        val moved = items.removeAt(from)
        items.add(to, moved)
        val movedId = occurrenceIds.removeAt(from)
        occurrenceIds.add(to, movedId)
        // The playing row's index shifts if a row crossed over it.
        position = when {
            from == position -> to
            from < position && to >= position -> position - 1
            from > position && to <= position -> position + 1
            else -> position
        }
        rebuildOrder()
        return position
    }

    /** Re-applies the queue order after external edits, keeping the current track. */
    fun rebuildOrder(keep: Track? = current()) {
        order.clear()
        val base = items.indices.toMutableList()
        if (shuffled) {
            base.shuffle(random)
            // Use the playing occurrence, not Track.sameAs(): equal duplicate rows
            // must not make shuffle keep the first copy instead of the playing row.
            val keepAt = when {
                keep == null -> -1
                keep === current() && position in items.indices -> position
                else -> items.indexOfFirst { it === keep }
            }
            if (keepAt >= 0) {
                base.remove(keepAt)
                base.add(0, keepAt)
            }
        }
        order += base
        if (!shuffled) return
        rotateToCurrent()
    }

    private fun rotateToCurrent() {
        val at = order.indexOf(position)
        if (at > 0) {
            repeat(at) { order.add(order.removeAt(0)) }
        }
    }

    private fun allocateOccurrenceId(): Long {
        while (nextOccurrenceId in occurrenceIds) nextOccurrenceId++
        return nextOccurrenceId++
    }

    companion object {
        fun sameTrack(a: Track, b: Track) = a.sameAs(b)
    }
}

fun Track.sameAs(other: Track): Boolean =
    id == other.id && uri == other.uri
