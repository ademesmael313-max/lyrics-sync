package com.lyricssync.app.art

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Outcome of an automatic artwork pass. */
data class ArtScanResult(
    val albumsChecked: Int = 0,
    val albumsFinished: Int = 0,
    val skipped: Int = 0
) {
    val message: String
        get() = if (albumsFinished == 0) {
            "No new covers found for $albumsChecked album${if (albumsChecked == 1) "" else "s"}"
        } else {
            "Added covers for $albumsFinished of $albumsChecked albums"
        }
}

/**
 * Finds and assigns covers for whole albums.
 *
 * The pass is deliberately conservative: it never overwrites art the user chose,
 * and it prefers the largest image it can find in the album's folders.
 */
object ArtScanner {

    /**
     * Walks [tracks] grouped by album and assigns a cover wherever one can be
     * found locally (folder image, image named after the song, or a picture
     * embedded in one of the files).
     */
    fun autoAssignLocal(
        context: Context,
        tracks: List<Track>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): ArtScanResult {
        val prefs = Prefs(context)
        val albums = tracks.groupBy { it.albumKey }
        var finished = 0
        var skipped = 0
        var done = 0

        for ((albumKey, songs) in albums) {
            done++
            if (ArtStore.assignedFile(context, albumKey) != null) {
                skipped++
                onProgress(done, albums.size)
                continue
            }
            val image = findLocalCover(context, songs)
            if (image != null && ArtStore.assign(context, albumKey, image) != null) {
                finished++
            } else if (!prefs.autoArt) {
                skipped++
            }
            onProgress(done, albums.size)
        }
        return ArtScanResult(albums.size, finished, skipped)
    }

    /** Best local cover for one album: folder covers first, then embedded art. */
    fun findLocalCover(context: Context, songs: List<Track>): File? {
        // 1. Any cover image in any folder the album lives in, biggest first.
        val folders = songs.mapNotNull { ArtStore.albumFolder(it) }.distinct()
        val folderCovers = folders.mapNotNull { ArtStore.coverIn(it) }
        folderCovers.maxByOrNull { it.length() }?.let { return it }

        // 2. An image named after one of the songs.
        for (song in songs) {
            val dir = ArtStore.albumFolder(song) ?: continue
            ArtStore.siblingImage(dir, song)?.let { return it }
        }

        // 3. A picture embedded in the first file that has one.
        for (song in songs) {
            val embedded = ArtStore.embeddedPicture(context, song) ?: continue
            val target = File(ArtStore.folder(context), tempName(song))
            runCatching {
                target.outputStream().use { embedded.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            }.onSuccess { if (target.length() > 0) return target }
        }
        return null
    }

    private fun tempName(track: Track): String =
        "scan_" + track.albumKey.replace(Regex("[^A-Za-z0-9]"), "_").take(40) + ".jpg"

    /** True when [needle] looks like the same release as [title]. */
    fun titlesMatch(title: String, needle: String): Boolean {
        fun words(text: String) = text.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(' ')
            .filter { it.length > 1 && it !in STOP_WORDS }
            .toSet()
        val a = words(title)
        val b = words(needle)
        if (a.isEmpty() || b.isEmpty()) return false
        val overlap = a.count { it in b }
        val coverage = overlap.toDouble() / maxOf(a.size, b.size)
        return coverage >= 0.6
    }

    private val STOP_WORDS = setOf(
        "the", "and", "feat", "ft", "remaster", "remastered", "deluxe", "edition",
        "version", "album", "ep", "single", "ost", "original", "soundtrack"
    )
}

/**
 * Optional online artwork lookup through the Cover Art Archive (MusicBrainz).
 *
 * Only active when the user switches it on; the app has no internet permission
 * by default, so this is the single explicit opt-in.
 */
object OnlineArt {

    private const val AGENT = "LyricsSync/2.1 ( local music player )"

    /** Downloads cover bytes for an album, or null when nothing matches. */
    fun fetchCover(album: String, artist: String): ByteArray? {
        if (album.isBlank()) return null
        val releaseId = findReleaseId(album, artist) ?: return null
        return request("https://coverartarchive.org/release/$releaseId/front-500")
    }

    /** Resolves a MusicBrainz release id for the album + artist pair. */
    fun findReleaseId(album: String, artist: String): String? {
        val query = buildString {
            append("release:\"").append(album).append('"')
            if (artist.isNotBlank() && !artist.equals("unknown artist", ignoreCase = true)) {
                append(" AND artist:\"").append(artist).append('"')
            }
        }
        val encoded = URLEncoder.encode(query, "UTF-8")
        val body = requestText("https://musicbrainz.org/ws/2/release/?query=$encoded&fmt=json&limit=5")
            ?: return null
        // The search is already filtered by album and artist; take the best hit.
        return parseReleaseIds(body).firstOrNull()
    }

    /** Extracts release ids from a MusicBrainz search response (kept tiny on purpose). */
    fun parseReleaseIds(json: String): List<String> {
        val ids = ArrayList<String>()
        val pattern = Regex(""""id"\s*:\s*"([0-9a-fA-F-]{36})"""")
        var count = 0
        for (match in pattern.findAll(json)) {
            val id = match.groupValues[1]
            if (id !in ids) ids += id
            if (++count >= 5) break
        }
        return ids
    }

    fun saveCover(context: Context, albumKey: String, bytes: ByteArray): Boolean {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
        return ArtStore.store(context, albumKey, bitmap) != null
    }

    // ------------------------------------------------------------- networking

    private fun request(url: String): ByteArray? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", AGENT)
            setRequestProperty("Accept", "image/*")
        }
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun requestText(url: String): String? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10_000
            setRequestProperty("User-Agent", AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
