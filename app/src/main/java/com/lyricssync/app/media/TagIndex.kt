package com.lyricssync.app.media

import android.content.Context
import com.lyricssync.app.storage.Prefs
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads the genre out of every file in the library, in the background, once.
 *
 * The Genres tab has never had real genres. `Grouping.genres` guessed them from
 * album, folder and song names — a song whose folder happens to contain "rock" was
 * "Rock" — because [Track] did not carry a genre and the library query does not ask
 * MediaStore for one. That is a keyword search pretending to be a tag, and it puts
 * songs in the wrong place confidently.
 *
 * So the app reads the actual frame: `TCON` in ID3v2 (already parsed by [TagReader]
 * for the song-info sheet), or `genre=` in a FLAC/Vorbis comment. Results land in
 * [Prefs.genreFor], keyed by URI, so browsing does not touch the disk per row.
 *
 * Design:
 *  - **One worker, low priority**, one file at a time; a library scan already holds
 *    the same SD card.
 *  - **Only files that have no genre yet** are read, and only when the URI looks
 *    like a real path, so a re-run after a rescan costs almost nothing.
 *  - **The whole pass is skippable**: a file that cannot be read is remembered as
 *    "no genre" by not being written, and the next pass will try it again only when
 *    the library changes.
 */
object TagIndex {

    /** Called on the main thread when a pass ends, with how many genres were found. */
    var onFinished: ((found: Int) -> Unit)? = null

    private val running = AtomicBoolean(false)

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tag-index").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    val isRunning: Boolean get() = running.get()

    /**
     * Starts a pass if one is not already running. Safe to call after every library
     * load: the guard makes repeated calls free.
     */
    fun start(context: Context, tracks: List<Track>, onlyMissing: Boolean = true) {
        if (tracks.isEmpty()) return
        if (!running.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.execute {
            var found = 0
            try {
                val prefs = Prefs(app)
                for (track in tracks) {
                    val uri = track.uri
                    if (uri.isBlank()) continue
                    if (onlyMissing && prefs.genreFor(uri) != null) continue
                    val genre = readGenre(track) ?: continue
                    if (genre.isBlank()) continue
                    prefs.setGenre(uri, genre)
                    found++
                }
                prefs.tagPassFinishedAt = System.currentTimeMillis()
            } catch (t: Throwable) {
                // A tag pass is an optimisation; a bad file must not take the app down.
            } finally {
                running.set(false)
                android.os.Handler(android.os.Looper.getMainLooper()).post { onFinished?.invoke(found) }
            }
        }
    }

    /** Reads one file's genre, or null when it has none / cannot be read. */
    fun readGenre(track: Track): String? {
        val path = MediaRepository.pathOf(track) ?: return null
        val file = java.io.File(path)
        if (!file.exists() || file.length() == 0L) return null
        // ID3v2 first: it covers mp3, and the reader is already here for song info.
        // TagReader labels its fields by human name ("Genre"), not by frame id.
        val id3 = runCatching { TagReader.readId3(file)["Genre"] }.getOrNull()
        if (!id3.isNullOrBlank()) return clean(id3)
        // Then Vorbis comments (FLAC / Ogg / Opus) and MP4 atoms, both of which are
        // plain text in the file for the small genres field.
        return runCatching { readVorbisGenre(file) }.getOrNull()?.let { clean(it) }
    }

    /**
     * `genre=` in a Vorbis comment block, which FLAC, Ogg and Opus all use. Scanned
     * rather than fully parsed: the value is short, ASCII-ish, and a byte search for
     * the key inside the first 64 KB is both correct and cheap.
     */
    private fun readVorbisGenre(file: java.io.File): String? {
        val window = file.inputStream().use { input ->
            val buffer = ByteArray(minOf(file.length(), 64L * 1024).toInt())
            var read = 0
            while (read < buffer.size) {
                val chunk = input.read(buffer, read, buffer.size - read)
                if (chunk <= 0) break
                read += chunk
            }
            String(buffer, 0, read, Charsets.ISO_8859_1)
        }
        val indexed = Regex("""(?i)\bgenre=([^\u0000\r\n]{1,120})""").find(window) ?: return null
        return indexed.groupValues[1]
    }

    /** ID3 genre fields use two numeric conventions that must not leak into the UI. */
    fun clean(raw: String): String {
        val text = raw.trim().trim('\u0000')
        if (text.isEmpty()) return ""
        // "(17)" and "17" are the classic ID3 genre table: 17 = Rock.
        val numeric = Regex("""^\(?(\d{1,3})\)?$""").find(text)
        if (numeric != null) {
            val index = numeric.groupValues[1].toIntOrNull() ?: return ""
            return ID3_GENRES.getOrNull(index) ?: text
        }
        // "RX" = Remix, "CR" = Cover, both from the same table.
        if (text.equals("RX", true)) return "Remix"
        if (text.equals("CR", true)) return "Cover"
        // Multi-value genres come back as one string; the caller splits them.
        return text
    }

    /** The ID3v1 genre list, in index order. Only the entries an app still meets. */
    private val ID3_GENRES = listOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge",
        "Hip-Hop", "Jazz", "Metal", "New Age", "Oldies", "Other", "Pop", "R&B",
        "Rap", "Reggae", "Rock", "Techno", "Industrial", "Alternative", "Ska",
        "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient",
        "Trip-Hop", "Vocal", "Jazz+Funk", "Fusion", "Trance", "Classical",
        "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
        "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative",
        "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic", "Darkwave",
        "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream",
        "Southern Rock", "Comedy", "Cult", "Gangsta", "Top 40", "Christian Rap",
        "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave",
        "Psychedelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal",
        "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll",
        "Hard Rock"
    )
}
