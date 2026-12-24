package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.lyricssync.app.art.ArtStore
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Album art loader: album-art provider first, then embedded picture, then a
 * cover image sitting next to the audio file, with a one-bit memory cache and
 * background decoding so list scrolling never blocks.
 */
object Artwork {

    private val cache = object : LruCache<String, Bitmap>(48) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private val missing = HashSet<String>()
    private val missingLock = Any()
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** Cheap synchronous lookup from the memory cache (used by the notification). */
    fun forTrack(context: Context, track: Track, sizePx: Int = 256): Bitmap? {
        val key = key(track, sizePx)
        cache.get(key)?.let { return it }
        if (synchronized(missingLock) { key in missing }) return null
        val bitmap = runCatching { decode(context, track, sizePx) }
            .onFailure { android.util.Log.e("Artwork", "Decode failed for track=${track.id}", it) }
            .getOrNull()
        if (bitmap == null) {
            synchronized(missingLock) { missing += key }
        } else {
            cache.put(key, bitmap)
        }
        return bitmap
    }

    /** Loads on a worker thread and hands the bitmap to [callback] on the main thread. */
    fun load(context: Context, track: Track?, sizePx: Int = 256, callback: (Bitmap?) -> Unit) {
        if (track == null) {
            callback(null)
            return
        }
        val key = key(track, sizePx)
        val cached = cache.get(key)
        if (cached != null) {
            callback(cached)
            return
        }
        val app = context.applicationContext
        try {
            executor.execute {
                val bitmap = try {
                    if (synchronized(missingLock) { key in missing }) null else forTrack(app, track, sizePx)
                } catch (failure: RuntimeException) {
                    android.util.Log.e("Artwork", "Background load failed for track=${track.id}", failure)
                    null
                }
                main.post {
                    try {
                        callback(bitmap)
                    } catch (failure: RuntimeException) {
                        android.util.Log.e("Artwork", "UI callback failed for track=${track.id}", failure)
                    }
                }
            }
        } catch (failure: RuntimeException) {
            android.util.Log.e("Artwork", "Could not schedule load for track=${track.id}", failure)
            runCatching { callback(null) }
                .onFailure { android.util.Log.e("Artwork", "Fallback callback failed for track=${track.id}", it) }
        }
    }

    /** Cache key; includes the assigned-art marker so new covers show up immediately. */
    fun key(track: Track, sizePx: Int): String {
        val assigned = try {
            PrefsHolder.version
        } catch (t: Throwable) {
            0
        }
        return "${track.albumId}:${track.uri}:$sizePx:$assigned"
    }

    /**
     * Resolution order: art the user picked for the album, then a cover file in
     * the album folder, then the system provider and finally embedded art.
     */
    private fun decode(context: Context, track: Track, sizePx: Int): Bitmap? {
        ArtStore.loadAssigned(context, track, sizePx)?.let { return it }

        ArtStore.bestLocalFile(context, track)?.let { file ->
            val fromDisk = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            if (fromDisk != null) return scale(fromDisk, sizePx)
        }

        val albumUri = MediaRepository.albumArtUri(track.albumId)
        if (albumUri != null) {
            val fromProvider = runCatching {
                context.contentResolver.openInputStream(albumUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()
            if (fromProvider != null) return scale(fromProvider, sizePx)
        }

        val fromFile = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(track.uri))
                retriever.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        if (fromFile != null) return scale(fromFile, sizePx)

        val sibling = MediaRepository.siblingArt(track.folder) ?: return null
        return runCatching { BitmapFactory.decodeFile(File(sibling.path).absolutePath) }
            .getOrNull()
            ?.let { scale(it, sizePx) }
    }

    private fun scale(bitmap: Bitmap, sizePx: Int): Bitmap {
        val largest = maxOf(bitmap.width, bitmap.height)
        if (largest <= sizePx) return bitmap
        val ratio = sizePx.toFloat() / largest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    fun clearMemory() {
        cache.evictAll()
        synchronized(missingLock) { missing.clear() }
        PrefsHolder.version++
    }

    /** Bumped whenever art changes so stale negative lookups are not reused. */
    private object PrefsHolder {
        @Volatile
        var version: Int = 0
    }
}

/**
 * Pulls a two-colour gradient out of an image so the Now Playing screen can
 * dress itself in the album's colours. A tiny downscale + histogram keeps this
 * far cheaper than a full palette implementation.
 */
object ColorPalette {

    data class Palette(val primary: Int, val secondary: Int, val onPrimary: Int) {
        /** Mid stop for a three-stop wash: the cover colour, lifted a little. */
        val middle: Int
            get() = mix(primary, secondary, 0.35f)
    }

    val DEFAULT = Palette(0xFF141A22.toInt(), 0xFF0B0F14.toInt(), 0xFFFFFFFF.toInt())

    fun from(bitmap: Bitmap?): Palette {
        if (bitmap == null) return DEFAULT
        val sample = Bitmap.createScaledBitmap(bitmap, 24, 24, false)
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)

        var bestScore = -1.0
        var best = 0
        var darkest = 0xFF000000.toInt()
        var darkestLum = 999.0
        val buckets = HashMap<Int, IntArray>() // bucket -> [count, rsum, gsum, bsum]

        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val saturation = if (max == 0) 0.0 else (max - min).toDouble() / max
            val lum = 0.299 * r + 0.587 * g + 0.114 * b
            if (lum < darkestLum) {
                darkestLum = lum
                darkest = android.graphics.Color.rgb(r, g, b)
            }
            val bucketKey = (r / 32 shl 10) or (g / 32 shl 5) or (b / 32)
            val entry = buckets.getOrPut(bucketKey) { IntArray(4) }
            entry[0]++
            entry[1] += r
            entry[2] += g
            entry[3] += b

            // Favour saturated mid-tones: they look good as a background wash.
            val balance = 1.0 - abs(lum - 140.0) / 140.0
            val score = saturation * 0.75 + balance * 0.25
            if (score > bestScore) {
                bestScore = score
                best = android.graphics.Color.rgb(r, g, b)
            }
        }

        val primary = if (bestScore <= 0.02) darken(darkest, 0.55f) else darken(best, 0.62f)
        val secondary = darken(mix(primary, 0xFF000000.toInt(), 0.55f), 0.9f)
        return Palette(primary, secondary, onColorFor(primary))
    }

    /** Linear blend of two ARGB colours, [ratio] = 0 gives [a]. */
    fun mix(a: Int, b: Int, ratio: Float): Int {
        fun channel(shift: Int): Int {
            val av = (a shr shift) and 0xFF
            val bv = (b shr shift) and 0xFF
            return (av + (bv - av) * ratio).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun darken(color: Int, factor: Float): Int = mix(color, 0xFF000000.toInt(), factor)

    fun onColorFor(background: Int): Int {
        val r = (background shr 16) and 0xFF
        val g = (background shr 8) and 0xFF
        val b = background and 0xFF
        val lum = 0.299 * r + 0.587 * g + 0.114 * b
        return if (lum > 160) 0xFF0B0F14.toInt() else 0xFFFFFFFF.toInt()
    }
}
