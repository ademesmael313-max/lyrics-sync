package com.lyricssync.app

import com.lyricssync.app.media.M3u
import com.lyricssync.app.media.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests for the M3U reader and writer.
 *
 * Playlist files in the wild are messy in specific, well-known ways, and each of those
 * is a test here: a BOM, CRLF, Windows separators, relative paths, HLS directives, and
 * `#EXTINF` lines that carry a hint instead of a duration. Every one of them, handled
 * wrong, loses an entry.
 */
class M3uTest {

    private fun track(uri: String, artist: String, title: String) = Track(
        id = uri.hashCode().toLong(),
        title = title,
        artist = artist,
        album = "Album",
        albumId = 1L,
        durationMs = 200_000L,
        folder = "/music/${uri.substringAfterLast('/')}",
        uri = uri
    )

    @Test
    fun readsAPlainListOfPaths() {
        val parsed = M3u.parse(
            """
            /music/a.mp3
            /music/b.mp3
            """.trimIndent()
        )
        assertEquals(listOf("/music/a.mp3", "/music/b.mp3"), parsed.entries.map { it.path })
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun skipsDirectivesIncludingHlsOnes() {
        // "#EXT-X-..." lines come from HLS streams and must never become filenames.
        val parsed = M3u.parse(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            /music/a.mp3
            """.trimIndent()
        )
        assertEquals(1, parsed.entries.size)
        assertEquals("/music/a.mp3", parsed.entries.first().path)
    }

    @Test
    fun aBomDoesNotBecomePartOfTheFirstLine() {
        // A UTF-8 BOM makes "#EXTM3U" look like a filename to a naive parser.
        val parsed = M3u.parse("\uFEFF#EXTM3U\n/music/a.mp3\n")
        assertEquals(1, parsed.entries.size)
        assertEquals("/music/a.mp3", parsed.entries.first().path)
    }

    @Test
    fun handlesCrlfLineEndings() {
        val parsed = M3u.parse("#EXTM3U\r\n/music/a.mp3\r\n/music/b.mp3\r\n")
        assertEquals(listOf("/music/a.mp3", "/music/b.mp3"), parsed.entries.map { it.path })
    }

    @Test
    fun normalisesWindowsSeparators() {
        val parsed = M3u.parse("""C:\Users\me\Music\a.mp3""")
        assertEquals("C:/Users/me/Music/a.mp3", parsed.entries.first().path)
    }

    @Test
    fun resolvesRelativePathsAgainstThePlaylistFolder() {
        val parsed = M3u.parse("../music/a.mp3", baseDir = File("/storage/playlists"))
        assertEquals("/storage/playlists/../music/a.mp3", parsed.entries.first().path)
        // Normalising with File keeps the meaning; the point is that the base was used.
        assertTrue(File(parsed.entries.first().path).name == "a.mp3")
    }

    @Test
    fun aRelativePathWithNoBaseIsKeptAsWritten() {
        assertEquals("a.mp3", M3u.resolve("a.mp3", null))
    }

    @Test
    fun anEmptyPathLineIsRejected() {
        assertNull(M3u.resolve("   ", null))
    }

    @Test
    fun readsExtinfDurationAndHint() {
        val (ms, hint) = M3u.parseExtInf("#EXTINF:210,Radiohead - Creep")
        assertEquals(210L, ms)
        assertEquals("Radiohead" to "Creep", hint)
    }

    @Test
    fun readsExtinfWithoutADuration() {
        val (ms, hint) = M3u.parseExtInf("#EXTINF:-1,Creep")
        assertEquals(-1L, ms)
        assertEquals("" to "Creep", hint)
    }

    @Test
    fun aDashInsideATitleDoesNotSplitTwice() {
        val (_, hint) = M3u.parseExtInf("#EXTINF:200,Artist - Song - Live Version")
        assertEquals("Artist" to "Song - Live Version", hint)
    }

    @Test
    fun theHintAppliesToExactlyOneFileLine() {
        val parsed = M3u.parse(
            """
            #EXTM3U
            #EXTINF:200,Artist - First
            /music/a.mp3
            /music/b.mp3
            """.trimIndent()
        )
        assertEquals("First", parsed.entries[0].title)
        // The second file has no #EXTINF of its own and must not inherit one.
        assertEquals("", parsed.entries[1].title)
    }

    @Test
    fun writesAnExtendedPlaylistThatReadsBack() {
        val text = M3u.write(
            listOf(
                M3u.Entry("/music/a.mp3", "Artist", "Title", 200_000L),
                M3u.Entry("/music/b.mp3", "", "", 0L)
            )
        )
        assertTrue(text.startsWith("#EXTM3U"))
        val back = M3u.parse(text)
        assertEquals(listOf("/music/a.mp3", "/music/b.mp3"), back.entries.map { it.path })
        assertEquals("Artist" to "Title", back.entries[0].artist to back.entries[0].title)
        // An entry with no tags falls back to the file name, not an empty label.
        assertEquals("b", back.entries[1].title)
    }

    @Test
    fun matchesByExactPathFirst() {
        val library = listOf(track("file:///music/a.mp3", "Artist", "Song"))
        val entries = listOf(M3u.Entry("/music/a.mp3"))
        val (matched, missing) = M3u.match(entries, library)
        assertEquals(1, matched.size)
        assertEquals(0, missing)
    }

    @Test
    fun fallsBackToTheExtinfHintWhenThePathIsForeign() {
        // A playlist copied from someone else's machine: the path is meaningless here,
        // but "#EXTINF" carried the artist and title.
        val library = listOf(track("file:///music/real.mp3", "Radiohead", "Creep"))
        val entries = listOf(M3u.Entry("/Users/someone/Music/01.mp3", "Radiohead", "Creep"))
        val (matched, missing) = M3u.match(entries, library)
        assertEquals(1, matched.size)
        assertEquals("Creep", matched.first().title)
        assertEquals(0, missing)
    }

    @Test
    fun countsEntriesItCannotMatchRatherThanDroppingThemSilently() {
        val library = listOf(track("file:///music/a.mp3", "Artist", "Song"))
        val entries = listOf(M3u.Entry("/nowhere/x.mp3"), M3u.Entry("/music/a.mp3"))
        val (matched, missing) = M3u.match(entries, library)
        assertEquals(1, matched.size)
        assertEquals(1, missing)
    }

    @Test
    fun preservesPlaylistOrder() {
        val library = listOf(
            track("file:///music/a.mp3", "A", "One"),
            track("file:///music/b.mp3", "B", "Two"),
            track("file:///music/c.mp3", "C", "Three")
        )
        val entries = listOf(
            M3u.Entry("/music/c.mp3"),
            M3u.Entry("/music/a.mp3"),
            M3u.Entry("/music/b.mp3")
        )
        val (matched, _) = M3u.match(entries, library)
        assertEquals(listOf("Three", "One", "Two"), matched.map { it.title })
    }

    @Test
    fun anEmptyFileIsEmptyNotACrash() {
        assertTrue(M3u.parse("").isEmpty)
        assertTrue(M3u.parse("#EXTM3U\n").isEmpty)
    }
}
