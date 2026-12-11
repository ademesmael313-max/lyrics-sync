package com.lyricssync.app.ui

/**
 * The set of songs picked for a bulk action.
 *
 * Selection is stored as **uris**, not positions or [com.lyricssync.app.media.Track]
 * objects. A song keeps its identity when the list is re-sorted, filtered, or
 * re-loaded, and a track that disappears from the library cannot silently become a
 * different song — the prune step drops it instead.
 *
 * Kept free of Android so the rules can be tested without a device. The adapter only
 * asks this what to draw; the activity only asks it what to act on.
 */
class Selection {

    private val chosen = LinkedHashSet<String>()

    /** True while the list is in selection mode. Empty selection does **not** turn it off. */
    var active: Boolean = false
        private set

    val count: Int get() = chosen.size
    val isEmpty: Boolean get() = chosen.isEmpty()
    fun contains(uri: String): Boolean = uri in chosen

    /** Urls in the order they were picked, which is the order a bulk action uses. */
    fun uris(): List<String> = chosen.toList()

    /** Starts selection mode with [uri] chosen. Used by a long-press. */
    fun start(uri: String) {
        active = true
        chosen.clear()
        chosen += uri
    }

    /** Toggles [uri]; returns the new state, so the caller can animate the right way. */
    fun toggle(uri: String): Boolean {
        val nowChosen = if (uri in chosen) {
            chosen.remove(uri)
            false
        } else {
            chosen.add(uri)
            true
        }
        // Deselecting the last song leaves selection mode: a mode with an empty
        // selection has no actions and no meaning, and would swallow every tap.
        if (chosen.isEmpty()) active = false
        return nowChosen
    }

    /**
     * Picks every song in [uris] that is not already picked.
     *
     * Only adds — a second press of "Select all" must not clear what the user picked
     * by hand, which is what a toggle would do and what makes select-all feel like a
     * trap.
     */
    fun selectAll(uris: List<String>) {
        if (uris.isEmpty()) return
        chosen.addAll(uris)
        active = true
    }

    /** Leaves selection mode and forgets the set. */
    fun clear() {
        chosen.clear()
        active = false
    }

    /**
     * Drops uris that are no longer in [available] — a song removed, or a filter that
     * no longer matches. Without this a bulk remove would act on a song the user
     * cannot see.
     */
    fun prune(available: List<String>) {
        val keep = available.toHashSet()
        chosen.retainAll(keep)
        if (chosen.isEmpty()) active = false
    }
}
