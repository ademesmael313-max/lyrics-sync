package com.lyricssync.app.media

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/**
 * Reads the on-device audio library through MediaStore and imports individual
 * files picked with the system document picker.
 */
class MediaRepository(private val context: Context) {

    fun hasPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    fun requiredPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /** Result of a library read, including whether the provider failed. */
    data class LibraryLoadResult(
        val tracks: List<Track>,
        val failed: Boolean
    )

    /** All playable songs on the device, name-sorted. Never throws. */
    fun loadLibrary(): List<Track> = loadLibraryWithStatus().tracks

    /** Status-returning variant used by pull-to-refresh; other callers keep the list API. */
    fun loadLibraryWithStatus(): LibraryLoadResult {
        if (!hasPermission()) return LibraryLoadResult(emptyList(), false)
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            // Needed to tell two copies of one recording apart: the keeper is the
            // one with the higher bitrate, then the larger file.
            MediaStore.Audio.Media.BITRATE,
            MediaStore.Audio.Media.SIZE
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND " +
            "${MediaStore.Audio.Media.DURATION} > 5000"
        val tracks = ArrayList<Track>(512)
        var failed = false
        runCatching {
            val cursor = context.contentResolver.query(
                collection, projection, selection, null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )
            if (cursor == null) {
                failed = true
            } else {
                cursor.use { cursor ->
                    val idCol = cursor.column("_id")
                    val titleCol = cursor.column("title")
                    val artistCol = cursor.column("artist")
                    val albumCol = cursor.column("album")
                    val albumIdCol = cursor.column("album_id")
                    val durationCol = cursor.column("duration")
                    val dataCol = cursor.column("_data")
                    val trackCol = cursor.column("track")
                    val yearCol = cursor.column("year")
                    val bitrateCol = cursor.column("bitrate")
                    val sizeCol = cursor.column("_size")

                    while (cursor.moveToNext()) {
                        val id = cursor.long(idCol)
                        val row = MediaRowMapper.map(
                            id = id,
                            title = cursor.str(titleCol),
                            artist = cursor.str(artistCol),
                            album = cursor.str(albumCol),
                            albumId = cursor.long(albumIdCol),
                            durationMs = cursor.long(durationCol),
                            path = cursor.str(dataCol),
                            uri = ContentUris.withAppendedId(collection, id).toString(),
                            trackNumber = cursor.int(trackCol),
                            year = cursor.int(yearCol),
                            hasLyrics = false,
                            bitrate = cursor.int(bitrateCol),
                            sizeBytes = cursor.long(sizeCol)
                        )
                        if (row != null) tracks += row
                    }
                }
            }
        }.onFailure { failed = true }
        return LibraryLoadResult(tracks, failed)
    }

    /** Description of a file chosen with ACTION_OPEN_DOCUMENT. */
    fun describe(uri: Uri): Track? {
        val resolver = context.contentResolver
        var displayName: String? = null
        var size = 0L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameCol >= 0) displayName = cursor.getString(nameCol)
                        if (sizeCol >= 0) size = cursor.getLong(sizeCol)
                    }
                }
        }
        val name = displayName ?: uri.lastPathSegment ?: return null
        val title = name.substringBeforeLast('.', name)
        return Track(
            id = -uri.toString().hashCode().toLong(), // stable negative id for imported files
            title = title,
            artist = "Imported file",
            album = "Imports",
            albumId = 0L,
            durationMs = 0L, // filled in by the player once it is prepared
            folder = uri.toString(),
            uri = uri.toString(),
            sizeBytes = size
        )
    }

    fun delete(uri: Uri): Boolean = runCatching {
        context.contentResolver.delete(uri, null, null) > 0
    }.getOrDefault(false)

    fun fileExists(path: String): Boolean = runCatching { File(path).exists() }.getOrDefault(false)

    /**
     * Everything MediaStore knows about one track, for the Song info sheet.
     *
     * The library projection deliberately stays small; this query runs once for
     * the song on screen and asks for the columns most devices expose.
     */
    fun metadata(track: Track): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ARTIST,
            MediaStore.Audio.Media.COMPOSER,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED
        )
        runCatching {
            val uri = Uri.parse(track.uri)
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use
                fun put(label: String, column: String) {
                    val index = cursor.getColumnIndex(column)
                    val value = if (index >= 0 && !cursor.isNull(index)) {
                        runCatching { cursor.getString(index) }.getOrNull()
                    } else null
                    if (!value.isNullOrBlank()) out[label] = value
                }
                put("Title", MediaStore.Audio.Media.TITLE)
                put("Artist", MediaStore.Audio.Media.ARTIST)
                put("Album", MediaStore.Audio.Media.ALBUM)
                put("Album-Artist", MediaStore.Audio.Media.ALBUM_ARTIST)
                put("Composer", MediaStore.Audio.Media.COMPOSER)
                put("Year", MediaStore.Audio.Media.YEAR)
                put("Track number", MediaStore.Audio.Media.TRACK)
                put("File name", MediaStore.Audio.Media.DISPLAY_NAME)
                put("MIME type", MediaStore.Audio.Media.MIME_TYPE)
                put("Path", MediaStore.Audio.Media.DATA)
                val duration = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                if (duration >= 0 && !cursor.isNull(duration)) out["Duration"] = cursor.getLong(duration).toString()
                val size = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                if (size >= 0 && !cursor.isNull(size)) out["Size"] = cursor.getLong(size).toString()
                val added = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                if (added >= 0 && !cursor.isNull(added)) out["Date added"] = cursor.getLong(added).toString()
                val modified = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                if (modified >= 0 && !cursor.isNull(modified)) out["Date modified"] = cursor.getLong(modified).toString()
            }
        }
        return out
    }

    private fun Cursor.column(name: String): Int = getColumnIndex(name)

    private fun Cursor.str(index: Int): String? =
        if (index >= 0 && !isNull(index)) getString(index) else null

    private fun Cursor.long(index: Int): Long =
        if (index >= 0 && !isNull(index)) getLong(index) else 0L

    private fun Cursor.int(index: Int): Int =
        if (index >= 0 && !isNull(index)) getInt(index) else 0

    companion object {
        fun albumArtUri(albumId: Long): Uri? =
            if (albumId > 0) Uri.parse("content://media/external/audio/albumart/$albumId") else null

        /** Recursively finds `<name>.lrc` next to an audio file. */
        /**
         * Real filesystem path for a track, when it has one.
         *
         * [Track.folder] is the path MediaStore reported, but imported files carry a
         * `content://` or `file://` URI there instead, so this strips a scheme before
         * handing the value on. Returns null when there is nothing to open.
         */
        fun pathOf(track: Track): String? {
            val raw = track.folder.ifBlank { track.uri }
            if (raw.isBlank()) return null
            val path = when {
                raw.startsWith("file://") -> Uri.parse(raw).path.orEmpty()
                raw.startsWith("content://") -> null
                else -> raw
            }
            return path?.takeIf { it.isNotBlank() }
        }

        fun siblingLrc(path: String?): File? {
            if (path.isNullOrBlank()) return null
            val audio = File(path)
            val base = audio.name.substringBeforeLast('.')
            val sibling = File(audio.parentFile ?: return null, "$base.lrc")
            return if (sibling.exists()) sibling else null
        }

        fun siblingArt(path: String?): File? {
            if (path.isNullOrBlank()) return null
            val audio = File(path)
            val parent = audio.parentFile ?: return null
            val base = audio.name.substringBeforeLast('.')
            val art = listOf("$base.jpg", "$base.png", "cover.jpg", "folder.jpg", "albumart.jpg")
                .map { File(parent, it) }
                .firstOrNull { it.exists() }
            return art
        }

        fun resolverOf(context: Context): ContentResolver = context.contentResolver
    }
}
