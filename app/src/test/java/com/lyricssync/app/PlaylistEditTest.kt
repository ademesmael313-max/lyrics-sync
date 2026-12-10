package com.lyricssync.app

import com.lyricssync.app.player.PlaylistEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the playlist edits.
 *
 * A playlist is user-created data, so the interesting cases are the ones that can
 * lose it: removing the last song, removing something that is not there, and a drag
 * that lands where it started rewriting the list for no reason.
 */
class PlaylistEditTest {

    private val three = listOf("a.mp3", "b.mp3", "c.mp3")

    @Test
    fun removesTheNamedEntry() {
        assertEquals(listOf("a.mp3", "c.mp3"), PlaylistEdit.remove(three, "b.mp3"))
    }

    @Test
    fun removingTheLastSongLeavesAnEmptyListNotEmptyNull() {
        // Empty is a valid playlist state and must be saved as such; null means "no
        // change" and would leave the removed song in storage.
        assertEquals(emptyList<String>(), PlaylistEdit.remove(listOf("a.mp3"), "a.mp3"))
    }

    @Test
    fun removingSomethingAbsentReportsNoChange() {
        assertNull(PlaylistEdit.remove(three, "zzz.mp3"))
    }

    @Test
    fun movesAnEntryDown() {
        assertEquals(listOf("b.mp3", "a.mp3", "c.mp3"), PlaylistEdit.move(three, 0, 1))
    }

    @Test
    fun movesAnEntryUp() {
        assertEquals(listOf("c.mp3", "a.mp3", "b.mp3"), PlaylistEdit.move(three, 2, 0))
    }

    @Test
    fun aDragThatLandsWhereItStartedChangesNothing() {
        // A long-press that does not travel must not rewrite the playlist and replay
        // the list animation.
        assertNull(PlaylistEdit.move(three, 1, 1))
    }

    @Test
    fun outOfRangeMovesAreIgnored() {
        assertNull(PlaylistEdit.move(three, -1, 1))
        assertNull(PlaylistEdit.move(three, 0, 3))
        assertNull(PlaylistEdit.move(emptyList(), 0, 0))
    }

    @Test
    fun movingPreservesEveryEntry() {
        // Whatever the move, nothing may be dropped: a reorder is a permutation.
        for (from in three.indices) {
            for (to in three.indices) {
                val moved = PlaylistEdit.move(three, from, to) ?: continue
                assertEquals("from=$from to=$to", three.sorted(), moved.sorted())
                assertEquals(three.size, moved.size)
            }
        }
    }

    @Test
    fun sanitisieDropsBlanksAndDuplicates() {
        // savePlaylist deduped, hand-edited or imported lists may not have been.
        assertEquals(
            listOf("a.mp3", "b.mp3"),
            PlaylistEdit.sanitise(listOf("a.mp3", "", "b.mp3", "a.mp3", "  "))
        )
    }

    @Test
    fun stabilityCheckAcceptsCleanListsOnly() {
        assertTrue(PlaylistEdit.isStable(listOf("a.mp3", "b.mp3")))
        assertFalse("empty is not stable", PlaylistEdit.isStable(emptyList()))
        assertFalse("duplicates are not stable", PlaylistEdit.isStable(listOf("a.mp3", "a.mp3")))
        assertFalse("blank is not stable", PlaylistEdit.isStable(listOf("a.mp3", " ")))
    }
}
