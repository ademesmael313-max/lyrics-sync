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

    /** Position in the queue list, used by the queue screen's "now playing" marker. */
    fun isCurrent(track: Track): Boolean = current()?.sameAs(track) == true

    fun indexOf(track: Track): Int = items.indexOfFirst { it.sameAs(track) }

    /** Replaces the whole queue and plays [index]. */
    fun set(list: List<Track>, index: Int, origin: String = this.origin) {
        items.clear()
        items += list
        position = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
        this.origin = origin
        rebuildOrder()
    }

    fun append(list: List<Track>) {
        items += list
        rebuildOrder()
    }

    fun insertNext(list: List<Track>): Int {
        if (list.isEmpty()) return position
        val at = (position + 1).coerceAtMost(items.size)
        items.addAll(at, list)
        rebuildOrder()
        return position
    }

    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        items.removeAt(index)
        if (index < position) position--
        if (position > items.lastIndex) position = items.lastIndex.coerceAtLeast(0)
        rebuildOrder()
        return true
    }

    fun clear() {
        items.clear()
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

    fun moveTo(index: Int): Boolean {
        if (index !in items.indices) return false
        position = index
        return true
    }

    /** Re-applies the queue order after external edits, keeping the current track. */
    fun rebuildOrder(keep: Track? = current()) {
        order.clear()
        val base = items.indices.toMutableList()
        if (shuffled) {
            base.shuffle(random)
            val keepAt = keep?.let { track -> items.indexOfFirst { it.sameAs(track) } } ?: -1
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

    companion object {
        fun sameTrack(a: Track, b: Track) = a.sameAs(b)
    }
}

fun Track.sameAs(other: Track): Boolean =
    id == other.id && uri == other.uri
