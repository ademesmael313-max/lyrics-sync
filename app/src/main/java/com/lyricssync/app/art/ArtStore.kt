package com.lyricssync.app.art

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Automatic album art.
 *
 * Art is resolved in this order, and the first hit is remembered per album so
 * every song of that album shows the same cover:
 *
 *  1. art the user picked (or that was auto-assigned) in [Prefs]
 *  2. the system album-art provider
 *  3. a picture embedded in the audio file
 *  4. a cover file in the album's folder (`cover`, `folder`, `albumart`, `front`, ...)
 *  5. the cover of a track from the same album that does have artwork
 *
 * Assignments are stored as files in `filesDir/albumart` so they survive the
 * original folder being moved, and can optionally be written back into the
 * audio file's tags (see [writeEmbeddedArt]).
 */
object ArtStore {

    private const val DIR = "albumart"
    private val artNames = listOf(
        "cover", "folder", "albumart", "album art", "front", "artwork",
        "album", "thumb", "folderart"
    )
    private val artExtensions = listOf("jpg", "jpeg", "png", "webp")

    fun folder(context: Context): File = File(context.filesDir, DIR).apply { if (!exists()) mkdirs() }

    /** File holding the art assigned to [albumKey], if any. */
    fun assignedFile(context: Context, albumKey: String): File? {
        val name = Prefs(context).artFor(albumKey) ?: return null
        val file = File(folder(context), name)
        return if (file.exists() && file.length() > 0) file else null
    }

    /**
     * The best local picture file for a track *before* any extraction: an
     * assigned file, an image next to the audio, or a cover in the album folder.
     */
    fun bestLocalFile(context: Context, track: Track): File? {
        assignedFile(context, track.albumKey)?.let { return it }
        albumFolder(track)?.let { dir ->
            siblingImage(dir, track)?.let { return it }
            coverIn(dir)?.let { return it }
        }
        return null
    }

    /** True when artwork can be shown for this album without doing any work. */
    fun hasArt(context: Context, track: Track): Boolean = bestLocalFile(context, track) != null

    // ------------------------------------------------------------- discovery

    /**
     * Finds a cover image for an album folder. Used by the bulk scanner to
     * "inherit" one folder's cover for a whole album spanning several folders.
     */
    fun coverIn(dir: File): File? {
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return null
        val images = files.filter { it.isFile && isImage(it) }
        if (images.isEmpty()) return null
        // Explicitly named covers win over whatever else is lying around.
        val byName = images.filter { image ->
            val base = image.name.substringBeforeLast('.').lowercase(Locale.US)
            artNames.any { artName -> base == artName || base.startsWith(artName) }
        }
        val candidates = byName.ifEmpty { images }
        return candidates.maxByOrNull { it.length() }
    }

    /** An image named after the audio file (`song.jpg` for `song.mp3`). */
    fun siblingImage(dir: File, track: Track): File? {
        val audio = File(track.folder)
        val base = audio.name.substringBeforeLast('.')
        return artExtensions
            .map { File(dir, "$base.$it") }
            .firstOrNull { it.exists() && it.length() > 0 }
    }

    /** The folder that holds the audio file, if it is readable. */
    fun albumFolder(track: Track): File? {
        val audio = File(track.folder)
        if (!audio.exists()) return null
        val parent = audio.parentFile ?: return null
        return if (parent.canRead()) parent else null
    }

    fun isImage(file: File): Boolean =
        file.extension.lowercase(Locale.US) in artExtensions

    /** Reads a picture embedded in the audio file, if the format exposes one. */
    fun embeddedPicture(context: Context, track: Track): Bitmap? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            if (track.uri.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(track.uri))
            } else {
                retriever.setDataSource(track.folder)
            }
            retriever.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    /** Writes a picture into the audio file's tags (works for mp3/m4a/flac on API 30+). */
    fun writeEmbeddedArt(context: Context, track: Track, image: File): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@runCatching false
        if (!track.uri.startsWith("content://")) return@runCatching false
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = Uri.parse(track.uri)
        val inserted = runCatching { context.contentResolver.update(uri, values, null, null) }.isSuccess
        // MediaStore's album-art cache is keyed by album id; clearing it makes
        // players see the new picture immediately.
        val albumArt = MediaRepository.albumArtUri(track.albumId)
        if (albumArt != null) {
            runCatching {
                context.contentResolver.delete(albumArt, null, null)
            }
        }
        inserted
    }.getOrDefault(false)

    // ------------------------------------------------------------- storing

    /**
     * Copies [image] into the art folder and assigns it to [albumKey].
     * Returns the stored file.
     */
    fun assign(context: Context, albumKey: String, image: File): File? {
        val bitmap = runCatching { BitmapFactory.decodeFile(image.absolutePath) }.getOrNull() ?: return null
        return store(context, albumKey, bitmap)
    }

    fun store(context: Context, albumKey: String, bitmap: Bitmap): File? = runCatching {
        val target = File(folder(context), safeName(albumKey) + ".jpg")
        target.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        Prefs(context).setArt(albumKey, target.name)
        target
    }.getOrNull()

    fun clear(context: Context, albumKey: String) {
        val prefs = Prefs(context)
        prefs.artFor(albumKey)?.let { runCatching { File(folder(context), it).delete() } }
        prefs.setArt(albumKey, null)
    }

    private fun safeName(key: String): String =
        key.replace(Regex("[^A-Za-z0-9]"), "_").take(60)

    /** Loads an assigned cover scaled to [sizePx], for the loader and the UI. */
    fun loadAssigned(context: Context, track: Track, sizePx: Int): Bitmap? {
        val file = assignedFile(context, track.albumKey) ?: return null
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return null
        val largest = max(bitmap.width, bitmap.height)
        if (largest <= sizePx) return bitmap
        val ratio = sizePx.toFloat() / largest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }
}
