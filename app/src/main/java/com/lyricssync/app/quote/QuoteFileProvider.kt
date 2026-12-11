package com.lyricssync.app.quote

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * Minimal file provider for exported story cards.
 *
 * Written by hand instead of using `androidx.core.content.FileProvider` because
 * this app has no AndroidX dependency. It exposes exactly one directory
 * (`cache/quotes`) read-only, refuses path traversal, and answers only `openFile`
 * — which is all `Intent.ACTION_SEND` with `EXTRA_STREAM` needs.
 */
class QuoteFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") return null
        val context = context ?: return null
        val name = uri.lastPathSegment ?: return null
        // Never resolve anything but a direct child of cache/quotes.
        if (name.contains('/') || name.contains("..")) return null
        val root = File(context.cacheDir, "quotes").canonicalFile
        val file = File(root, name).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.exists()) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /**
     * The provider serves PNG, PDF and CSV, so the type has to come from the name.
     * Hard-coding "image/png" made every shared PDF claim to be an image, which made
     * some receiving apps reject the attachment or render it as a broken picture.
     */
    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment?.lowercase().orEmpty()
        return when {
            name.endsWith(".pdf") -> "application/pdf"
            name.endsWith(".csv") -> "text/csv"
            name.endsWith(".jpg") || name.endsWith(".jpeg") -> "image/jpeg"
            else -> "image/png"
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.lyricssync.app.quotes"

        /** Writes [bytes] into the provider directory and returns the share URI. */
        fun uriFor(context: Context, fileName: String, bytes: ByteArray): Uri? = runCatching {
            val dir = File(context.cacheDir, "quotes").apply { mkdirs() }
            File(dir, fileName).outputStream().use { it.write(bytes) }
            Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(fileName).build()
        }.getOrNull()
    }
}
