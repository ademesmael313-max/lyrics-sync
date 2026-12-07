package com.lyricssync.app

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LrcDocument
import java.io.File

/**
 * Song library on disk. One folder per song under [root]:
 *
 * ```
 * <root>/<song-id>/song.lrc      timed lyrics
 * <root>/<song-id>/meta.txt      key=value (title, artist, audio)
 * <root>/<song-id>/audio.<ext>   optional copied audio file
 * ```
 *
 * Plain files keep the library readable, exportable and easy to back up.
 */
class LyricsStore(private val root: File) {

    init {
        if (!root.exists()) root.mkdirs()
    }

    fun songs(): List<Song> =
        (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { read(it) }
            .sortedByDescending { it.updatedAt }

    fun song(id: String): Song? {
        val dir = File(root, id)
        return if (dir.isDirectory) read(dir) else null
    }

    fun create(title: String, artist: String, lrcText: String, audio: File? = null): Song {
        val id = "song-" + System.currentTimeMillis().toString(36)
        val dir = File(root, id)
        dir.mkdirs()
        if (audio != null && audio.exists()) {
            audio.copyTo(File(dir, "audio" + audio.extension.let { if (it.isBlank()) "" else ".$it" }), overwrite = true)
        }
        val doc = Lrc.parse(lrcText)
        doc.tags["ti"] = title
        if (artist.isNotBlank()) doc.tags["ar"] = artist
        val song = Song(
            id = id,
            title = title,
            artist = artist,
            audioName = audio?.name,
            lrc = if (lrcText.isBlank()) "" else Lrc.format(doc),
            updatedAt = System.currentTimeMillis()
        )
        save(song)
        return song
    }

    fun save(song: Song): Song {
        val dir = File(root, song.id)
        dir.mkdirs()
        File(dir, "song.lrc").writeText(song.lrc)
        File(dir, "meta.txt").writeText(
            buildString {
                append("title=").append(song.title).append('\n')
                append("artist=").append(song.artist).append('\n')
                append("audio=").append(song.audioName.orEmpty()).append('\n')
                append("source=").append(song.source.orEmpty()).append('\n')
                append("duration=").append(song.durationMs).append('\n')
                append("updated=").append(System.currentTimeMillis()).append('\n')
            }
        )
        return song.copy(updatedAt = System.currentTimeMillis())
    }

    /** Folder that holds one song's files. */
    fun folder(id: String): File = File(root, id)

    /** Copies [audio] into the song folder and remembers its display name. */
    fun attachAudio(song: Song, audio: File): Song {
        val dir = folder(song.id).apply { mkdirs() }
        (dir.listFiles() ?: emptyArray())
            .filter { it.name.startsWith("audio.") }
            .forEach { it.delete() }
        val extension = audio.extension.ifBlank { "mp3" }
        audio.copyTo(File(dir, "audio.$extension"), overwrite = true)
        return save(song.copy(audioName = audio.name))
    }

    fun delete(id: String): Boolean {
        val dir = File(root, id)
        return dir.deleteRecursively()
    }

    fun audioFile(song: Song): File? {
        val dir = File(root, song.id)
        return (dir.listFiles() ?: emptyArray()).firstOrNull { it.name.startsWith("audio.") }
    }

    private fun read(dir: File): Song? {
        val meta = HashMap<String, String>()
        val metaFile = File(dir, "meta.txt")
        if (metaFile.exists()) {
            metaFile.readLines().forEach { line ->
                val at = line.indexOf('=')
                if (at > 0) meta[line.substring(0, at).trim()] = line.substring(at + 1)
            }
        }
        val lrcFile = File(dir, "song.lrc")
        val lrc = if (lrcFile.exists()) lrcFile.readText() else ""
        val doc = Lrc.parse(lrc)
        val title = meta["title"]?.takeIf { it.isNotBlank() } ?: doc.tags["ti"] ?: dir.name
        return Song(
            id = dir.name,
            title = title,
            artist = meta["artist"] ?: doc.tags["ar"].orEmpty(),
            audioName = meta["audio"]?.takeIf { it.isNotBlank() },
            source = meta["source"].orEmpty(),
            durationMs = meta["duration"]?.toLongOrNull() ?: 0L,
            lrc = lrc,
            updatedAt = meta["updated"]?.toLongOrNull() ?: dir.lastModified()
        )
    }

    companion object {
        fun library(root: File): LyricsStore = LyricsStore(File(root, "library"))
    }
}

data class Song(
    val id: String,
    val title: String,
    val artist: String = "",
    val audioName: String? = null,
    val lrc: String = "",
    val updatedAt: Long = 0L,
    /** Where the text came from: "local .lrc", "LRCLIB (synced)", ... */
    val source: String = "",
    /** Song length when the lyrics came from the network. */
    val durationMs: Long = 0L
) {
    val document: LrcDocument get() = Lrc.parse(lrc)
    val lineCount: Int get() = document.lines.count { it.text.isNotBlank() }
    val timedCount: Int get() = document.lines.count { it.isTimed }
}
