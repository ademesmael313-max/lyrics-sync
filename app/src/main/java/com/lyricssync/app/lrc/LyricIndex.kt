package com.lyricssync.app.lrc

import android.content.Context
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import java.util.concurrent.Executors

/**
 * Reads the lyrics this device already has, so they can be searched.
 *
 * Only local text is used: a `.lrc` beside the audio file, or the copy the app
 * keeps in its own store. Nothing is fetched — searching lyrics must not turn a
 * search box into network traffic, and the app is offline by default.
 *
 * The scan is asynchronous and cached. Lyrics do not change while the app is
 * open, so the first search pays for the read and every later one is instant.
 * Results are reported on the main thread through [onReady].
 */
class LyricIndex(private val context: Context) {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lyric-index").apply { isDaemon = true }
    }

    @Volatile
    private var sources: List<LyricSearch.Source>? = null

    /** Tracks already read, so a second scan skips files it has seen. */
    private val byUri = HashMap<String, LyricSearch.Source?>(1024)

    /** How many tracks the last completed scan covered. */
    private var scannedCount = 0

    /** True once a scan has finished at least once. */
    val isReady: Boolean get() = sources != null

    /** How many songs had lyrics worth searching. */
    val indexed: Int get() = sources?.size ?: 0

    /**
     * Ensures the index covers [tracks], then calls [onReady] on the main thread.
     *
     * Re-entrant by design: the search screen calls this on every keystroke, and
     * after the first pass it answers immediately without touching the disk.
     */
    fun ensure(tracks: List<Track>, onReady: (List<LyricSearch.Source>) -> Unit) {
        // Counting *tracks* rather than lyric sources: songs without lyrics still
        // belong to the covered set, so comparing against the source count made the
        // cache look stale on every keystroke and rebuilt the list each time.
        val cached = sources
        if (cached != null && scannedCount >= tracks.size) {
            onReady(cached)
            return
        }
        worker.execute {
            val built = ArrayList<LyricSearch.Source>()
            tracks.forEach { track ->
                val text = byUri.getOrPut(track.uri) { read(track) }
                if (text != null && text.lrcText.isNotBlank()) built.add(text)
            }
            sources = built
            scannedCount = tracks.size
            android.os.Handler(android.os.Looper.getMainLooper()).post { onReady(built) }
        }
    }

    /**
     * The lyric document for one track, or null when there is none on disk.
     *
     * Order matters and matches what the lyric screen shows: the sibling `.lrc`
     * wins, the app's own store is the fallback.
     */
    private fun read(track: Track): LyricSearch.Source? {
        val sibling = runCatching {
            MediaRepository.siblingLrc(track.folder)?.takeIf { it.exists() }?.readText()
        }.getOrNull()
        val text = sibling ?: storedLyrics(track)
        if (text.isNullOrBlank()) return null
        return LyricSearch.Source(
            trackKey = track.uri,
            lrcText = text,
            durationMs = track.durationMs
        )
    }

    /**
     * The app's own copy. Uses [com.lyricssync.app.LyricsStore] rather than guessing
     * the folder layout, so the id rule stays in the one place that defines it.
     */
    private fun storedLyrics(track: Track): String? = runCatching {
        val store = com.lyricssync.app.LyricsStore.library(context.filesDir)
        store.song(idFor(track))?.lrc
    }.getOrNull()

    /** Must match `LyricsActivity.idFor`, which names these folders. */
    private fun idFor(track: Track): String =
        "track-" + track.uri.hashCode().toUInt().toString(16)
}
