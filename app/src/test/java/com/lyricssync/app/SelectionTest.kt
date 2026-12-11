package com.lyricssync.app

import com.lyricssync.app.ui.Selection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picked set behind multi-select.
 *
 * These are the rules that are invisible on screen until they are wrong: a bulk
 * "remove" that acts on a song the user cannot see, or a mode that stays on with
 * nothing in it and swallows every tap.
 */
class SelectionTest {

    private fun picked(vararg uris: String): Selection =
        Selection().apply { if (uris.isNotEmpty()) start(uris.first()) }.also { sel ->
            uris.drop(1).forEach { sel.toggle(it) }
        }

    @Test
    fun longPressStartsTheModeWithThatSong() {
        val sel = Selection()
        assertFalse(sel.active)
        sel.start("a")
        assertTrue(sel.active)
        assertEquals(1, sel.count)
        assertTrue(sel.contains("a"))
    }

    @Test
    fun toggleAddsAndRemoves() {
        val sel = picked("a")
        assertTrue(sel.toggle("b"))
        assertEquals(2, sel.count)
        assertFalse(sel.toggle("a"))
        assertEquals(1, sel.count)
        assertFalse(sel.contains("a"))
    }

    /**
     * Dropping the last song must leave the mode. A mode with an empty selection has
     * no actions and no meaning, and would turn every tap into a no-op.
     */
    @Test
    fun unpickingTheLastSongLeavesTheMode() {
        val sel = picked("a")
        sel.toggle("a")
        assertTrue(sel.isEmpty)
        assertFalse(sel.active)
    }

    @Test
    fun orderIsTheOrderPicked() {
        val sel = picked("c", "a", "b")
        assertEquals(listOf("c", "a", "b"), sel.uris())
    }

    @Test
    fun pickingTheSameSongTwiceKeepsOneEntry() {
        val sel = picked("a")
        sel.toggle("b")
        sel.toggle("a")   // off
        sel.toggle("a")   // back on
        // Re-picking moves it to the end: the order is "the order you picked", and
        // the last pick of that song is what counts.
        assertEquals(listOf("b", "a"), sel.uris())
    }

    /**
     * Select-all only adds. A second press must not clear a hand-picked song — that
     * is what makes a toggle behave like a trap.
     */
    @Test
    fun selectAllOnlyAdds() {
        val sel = Selection()
        sel.toggle("keep")
        sel.selectAll(listOf("a", "b"))
        assertEquals(3, sel.count)
        sel.selectAll(listOf("a", "b"))
        assertEquals(3, sel.count)
        assertTrue(sel.contains("keep"))
    }

    @Test
    fun selectAllOnAnEmptyListDoesNothing() {
        val sel = Selection()
        sel.selectAll(emptyList())
        assertFalse(sel.active)
        assertEquals(0, sel.count)
    }

    /**
     * The dangerous case: a filter change drops rows, so a bulk remove must never act
     * on a song that is no longer on screen.
     */
    @Test
    fun pruneDropsSongsThatLeftTheScreen() {
        val sel = picked("a", "b", "c")
        sel.prune(listOf("b", "d"))
        assertEquals(listOf("b"), sel.uris())
        assertTrue(sel.active)
    }

    @Test
    fun pruneCanEndTheMode() {
        val sel = picked("a")
        sel.prune(emptyList())
        assertTrue(sel.isEmpty)
        assertFalse(sel.active)
    }

    @Test
    fun clearForgetsEverything() {
        val sel = picked("a", "b")
        sel.clear()
        assertTrue(sel.isEmpty)
        assertFalse(sel.active)
    }

    @Test
    fun selectionSurvivesAResort() {
        // Positions mean nothing; uris are identity. A re-order must not re-pick.
        val sel = picked("track-2", "track-9")
        sel.prune(listOf("track-9", "track-2", "track-5"))
        assertEquals(2, sel.count)
        assertTrue(sel.contains("track-9"))
    }
}
