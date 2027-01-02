package com.lyricssync.app.player

/**
 * Pure list edits for a playlist.
 *
 * Playlists used to be write-only after creation: you could add a song from a song's
 * menu, and you could delete the whole playlist, but there was no way to take one
 * song back out, move a song, or rename it. `Prefs.savePlaylist` was called with
 * "the whole list" or not at all.
 *
 * These are plain functions on a list of URIs so the edge cases — the row you remove
 * is the last one, the drag lands where it started, the list is empty — are unit
 * tests rather than things to discover on a device.
 */
object PlaylistEdit {

    /** Removes [uri]. Null when it was not there, so the caller can skip a save. */
    fun remove(uris: List<String>, uri: String): List<String>? {
        if (uri !in uris) return null
        return uris.filterNot { it == uri }
    }

    /** Removes exactly one occurrence, which is required for duplicate-safe undo. */
    fun removeAt(uris: List<String>, index: Int): List<String>? {
        if (index !in uris.indices) return null
        return uris.toMutableList().apply { removeAt(index) }
    }

    /** Restores one occurrence at a clamped position without deleting any file. */
    fun insertAt(uris: List<String>, index: Int, uri: String): List<String>? {
        if (uri.isBlank() || index !in 0..uris.size) return null
        return uris.toMutableList().apply { add(index, uri) }
    }

    /**
     * Moves the entry at [from] to [to].
     *
     * Null for a no-op or an out-of-range move: an accidental long-press that does
     * not travel should not rewrite the playlist and re-trigger the list animation.
     */
    fun move(uris: List<String>, from: Int, to: Int): List<String>? {
        if (from == to) return null
        if (from !in uris.indices || to !in uris.indices) return null
        val out = uris.toMutableList()
        val moved = out.removeAt(from)
        out.add(to, moved)
        return out
    }

    /** True when [uris] can be saved as-is (nothing to clean up). */
    fun isStable(uris: List<String>): Boolean =
        uris.isNotEmpty() && uris.distinct().size == uris.size && uris.none { it.isBlank() }

    /**
     * Normalises a stored list: drops blanks and duplicates, keeping first
     * occurrences. Duplicates can appear because `savePlaylist` used to dedupe but
     * a hand-edited or imported list may not be.
     */
    fun sanitise(uris: List<String>): List<String> =
        uris.filter { it.isNotBlank() }.distinct()

    /** Editor-only normalization that retains repeated URI occurrences. */
    fun sanitiseOccurrences(uris: List<String>): List<String> =
        uris.filter { it.isNotBlank() }
}
