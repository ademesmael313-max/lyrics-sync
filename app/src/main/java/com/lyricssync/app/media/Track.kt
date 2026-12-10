package com.lyricssync.app.media

import java.util.Locale

/** A track in the device's audio library. */
data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val folder: String,
    val uri: String,
    val trackNumber: Int = 0,
    val year: Int = 0,
    val hasLyricsTag: Boolean = false,
    /** Bits per second, or 0 when the file does not report one. */
    val bitrate: Int = 0,
    /** File size in bytes, or 0 when unknown. */
    val sizeBytes: Long = 0L
) {
    /** Stable per-album key: real albums by id, loose files by folder. */
    val albumKey: String
        get() = if (albumId > 0L) "id:$albumId" else "folder:" + folder.substringBeforeLast('/')

    /** Text used by the search box. */
    val searchKey: String by lazy {
        (title + " " + artist + " " + album + " " + folder).lowercase(Locale.US)
    }

    val subtitle: String get() = artist.ifBlank { "Unknown artist" }

    companion object {
        val ALBUM_ART_URI = { albumId: Long -> "content://media/external/audio/albumart/$albumId" }
    }
}

/**
 * Turns raw MediaStore rows into [Track]s, tolerating trash rows (missing
 * display names, negative durations, missing album ids) that a malformed file
 * on the SD card can produce.
 *
 * Kept free of framework calls so it can be unit-tested on the JVM.
 */
object MediaRowMapper {

    fun album(track: Track): String = track.album.ifBlank { "Unknown album" }

    fun folderName(path: String): String {
        val trimmed = path.trimEnd('/')
        val cut = trimmed.lastIndexOf('/')
        val name = if (cut >= 0) trimmed.substring(cut + 1) else trimmed
        return name.ifBlank { trimmed.ifBlank { "Storage" } }
    }

    /** Normalized row; returns null when the row cannot describe a playable song. */
    fun map(
        id: Long,
        title: String?,
        artist: String?,
        album: String?,
        albumId: Long,
        durationMs: Long,
        path: String?,
        uri: String?,
        trackNumber: Int,
        year: Int,
        hasLyrics: Boolean,
        bitrate: Int = 0,
        sizeBytes: Long = 0L
    ): Track? {
        if (id <= 0L) return null
        if (uri.isNullOrBlank()) return null
        val cleanPath = path.orEmpty()
        val cleanTitle = (title ?: "").trim().substringAfterLast('/').trim().ifBlank {
            folderName(cleanPath).takeIf { it.isNotBlank() && cleanPath.endsWith(it) } ?: "Untitled"
        }
        return Track(
            id = id,
            title = cleanTitle,
            artist = (artist ?: "").trim().ifBlank { "Unknown artist" },
            album = (album ?: "").trim().ifBlank { "Unknown album" },
            albumId = albumId.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            folder = cleanPath,
            uri = uri,
            trackNumber = trackNumber,
            year = year,
            hasLyricsTag = hasLyrics,
            bitrate = bitrate,
            sizeBytes = sizeBytes
        )
    }
}
