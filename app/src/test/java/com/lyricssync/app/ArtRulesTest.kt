package com.lyricssync.app

import com.lyricssync.app.art.ArtScanner
import com.lyricssync.app.media.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for the album-art rules: which file counts as a cover, and how an
 * album's tracks are keyed so one cover serves the whole album.
 *
 * Folder scanning is pure file-system logic, so it can be tested without a
 * device. The Bitmap-dependent paths are exercised on-device instead.
 */
class ArtRulesTest {

    private val root: File = Files.createTempDirectory("art").toFile()

    private fun folder(vararg files: String): File {
        val dir = File(root, "album${System.nanoTime()}").apply { mkdirs() }
        files.forEach { name ->
            File(dir, name).apply {
                writeBytes(ByteArray(if (name.endsWith(".mp3")) 64 else 200) { 1 })
            }
        }
        return dir
    }

    private fun trackIn(dir: File, name: String = "song.mp3", albumId: Long = 7L, album: String = "Evenings"): Track =
        Track(
            id = 1,
            title = name.substringBeforeLast('.'),
            artist = "Artist",
            album = album,
            albumId = albumId,
            durationMs = 100_000,
            folder = File(dir, name).absolutePath,
            uri = "content://media/external/audio/media/1"
        )

    // ------------------------------------------------------------- cover lookup

    @Test
    fun recognisesCommonCoverFileNames() {
        val dir = folder("song.mp3", "cover.jpg")
        val cover = com.lyricssync.app.art.ArtStore.coverIn(dir)
        assertEquals("cover.jpg", cover?.name)
    }

    @Test
    fun prefersANamedCoverOverOtherImages() {
        val dir = folder("song.mp3", "screenshot.png", "folderart.jpg")
        assertEquals("folderart.jpg", com.lyricssync.app.art.ArtStore.coverIn(dir)?.name)
    }

    @Test
    fun fallsBackToAnyImageWhenNothingIsNamedLikeACover() {
        val dir = folder("song.mp3", "random-picture.png")
        assertEquals("random-picture.png", com.lyricssync.app.art.ArtStore.coverIn(dir)?.name)
    }

    @Test
    fun picksTheLargestImage() {
        val dir = folder("song.mp3", "cover.jpg", "cover-large.jpg")
        File(dir, "cover-large.jpg").writeBytes(ByteArray(5000) { 2 })
        assertEquals("cover-large.jpg", com.lyricssync.app.art.ArtStore.coverIn(dir)?.name)
    }

    @Test
    fun folderWithNoImagesYieldsNoCover() {
        val dir = folder("song.mp3", "notes.txt", "song.lrc")
        assertEquals(null, com.lyricssync.app.art.ArtStore.coverIn(dir))
    }

    @Test
    fun imageNamedAfterTheSongIsFound() {
        val dir = folder("midnight.mp3", "midnight.jpeg")
        val track = trackIn(dir, "midnight.mp3")
        assertEquals("midnight.jpeg", com.lyricssync.app.art.ArtStore.siblingImage(dir, track)?.name)
    }

    @Test
    fun onlyRealImageExtensionsCount() {
        val dir = folder("song.mp3", "cover.txt", "cover.gif")
        assertEquals(null, com.lyricssync.app.art.ArtStore.coverIn(dir))
    }

    // -------------------------------------------------------------- album keys

    @Test
    fun albumsAreKeyedByIdSoAllTheirSongsShareOneCover() {
        val a = trackIn(root, albumId = 42L)
        val b = a.copy(id = 2, title = "Another", uri = "content://media/external/audio/media/2")
        assertEquals(a.albumKey, b.albumKey)
    }

    @Test
    fun filesWithoutAnAlbumIdAreKeyedByFolder() {
        val dir = File(root, "loose").apply { mkdirs() }
        val a = trackIn(dir, "one.mp3", albumId = 0L)
        val b = trackIn(dir, "two.mp3", albumId = 0L)
        assertEquals(a.albumKey, b.albumKey)
    }

    @Test
    fun differentFoldersOfLooseFilesAreDifferentAlbums() {
        val one = File(root, "a").apply { mkdirs() }
        val two = File(root, "b").apply { mkdirs() }
        assertTrue(trackIn(one, albumId = 0L).albumKey != trackIn(two, albumId = 0L).albumKey)
    }

    // ------------------------------------------------------------ title matching

    @Test
    fun titleMatchingIgnoresCaseAndPunctuation() {
        assertTrue(ArtScanner.titlesMatch("Golden Hour", "golden hour"))
        assertTrue(ArtScanner.titlesMatch("Golden Hour!", "golden-hour"))
    }

    @Test
    fun titleMatchingIgnoresEditionsAndFeatureCredits() {
        assertTrue(ArtScanner.titlesMatch("Evenings (Deluxe Edition)", "Evenings"))
        assertTrue(ArtScanner.titlesMatch("Midnight Drive feat. Someone", "Midnight Drive"))
    }

    @Test
    fun titleMatchingRejectsUnrelatedAlbums() {
        assertFalse(ArtScanner.titlesMatch("Golden Hour", "Midnight Drive"))
        assertFalse(ArtScanner.titlesMatch("Evenings", ""))
    }

    // ------------------------------------------------------ MusicBrainz parsing

    @Test
    fun parsesReleaseIdsFromASearchResponse() {
        val json = """
            {"releases":[
              {"id":"0f0f0f0f-1111-2222-3333-444444444444","title":"Evenings"},
              {"id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","title":"Other"}
            ]}
        """.trimIndent()
        val ids = com.lyricssync.app.art.OnlineArt.parseReleaseIds(json)
        assertEquals(2, ids.size)
        assertEquals("0f0f0f0f-1111-2222-3333-444444444444", ids.first())
    }

    @Test
    fun parseReleaseIdsHandlesGarbage() {
        assertTrue(com.lyricssync.app.art.OnlineArt.parseReleaseIds("not json").isEmpty())
        assertTrue(com.lyricssync.app.art.OnlineArt.parseReleaseIds("""{"releases":[]}""").isEmpty())
    }
}
