package com.lyricssync.app.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.ReplayGain
import com.lyricssync.app.media.TagReader
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The complete "Song info" sheet: every tag MediaStore knows, the tags it does
 * not (read straight from the file's ID3 header), the audio format details, and
 * the library bookkeeping (added / modified / played).
 *
 * Rows are grouped under headings and separated by hairlines, and a note under
 * each value says where it came from — MediaStore, the file, or the app.
 */
object SongInfoSheet {

    fun show(activity: Activity, track: Track, onEditTags: () -> Unit = {}) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val padSmall = dp(3)

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }

        // Header: cover + file name, like the reference sheet.
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val art = ImageView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(colors.surfaceAlt)
        }
        Artwork.load(activity, track, 256) { bitmap -> if (bitmap != null) art.setImageBitmap(bitmap) }
        header.addView(art)
        val heading = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        heading.addView(text(activity, "File name", 11f, colors.textSecondary))
        heading.addView(text(activity, File(track.folder).name.ifBlank { track.title }, 15f, colors.textPrimary))
        heading.addView(text(activity, trackLocation(track), 12f, colors.textSecondary).apply {
            setPadding(0, padSmall, 0, 0)
        })
        header.addView(heading, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(header)

        val store = MediaRepository(activity)
        val prefs = Prefs(activity)
        val media = store.metadata(track)
        val file = track.folder.takeIf { it.isNotBlank() }?.let { File(it) }
        val id3 = if (file != null && file.exists()) TagReader.readId3(file) else emptyMap()
        val frame = if (file != null && file.exists() && file.name.lowercase().endsWith(".mp3")) {
            TagReader.readMpegFrame(file)
        } else {
            null
        }

        /** First usable string, so a null tag renders as [unknown] rather than blank. */
        fun value(primary: String?, fallback: String? = null): String {
            val clean = primary?.trim()?.takeIf { it.isNotBlank() && it != "<unknown>" }
            return clean ?: fallback ?: "[unknown]"
        }

        // --- tags
        section(activity, column, "Tags", colors, ::dp)
        field(activity, column, "Title", value(media["Title"] ?: track.title), colors, ::dp, editable = true)
        field(activity, column, "Album", value(media["Album"] ?: track.album), colors, ::dp, editable = true)
        field(activity, column, "Artist", value(media["Artist"] ?: track.artist), colors, ::dp, editable = true)
        field(activity, column, "Album-Artist", value(media["Album-Artist"] ?: id3["Album-Artist"]), colors, ::dp, editable = true)
        field(activity, column, "Composer", value(media["Composer"] ?: id3["Composer"]), colors, ::dp, editable = true)
        field(activity, column, "Genre", value(id3["Genre"]), colors, ::dp, editable = true)
        field(activity, column, "Lyricist", value(id3["Lyricist"]), colors, ::dp, editable = true)
        field(activity, column, "Track number", value(media["Track number"] ?: track.trackNumber.takeIf { it > 0 }?.toString()), colors, ::dp)
        field(activity, column, "Disc number", value(id3["Disc number"]), colors, ::dp)
        field(activity, column, "Year", value(media["Year"] ?: id3["Year"] ?: track.year.takeIf { it > 0 }?.toString()), colors, ::dp)
        field(activity, column, "Comment", value(id3["Comment"]), colors, ::dp)
        field(activity, column, "Copyright", value(id3["Copyright"]), colors, ::dp)
        field(activity, column, "Encoding software", value(id3["Encoding software"]), colors, ::dp)
        field(activity, column, "Cover", value(id3["Artwork"] ?: if (com.lyricssync.app.art.ArtStore.hasArt(activity, track)) "assigned in app" else null), colors, ::dp)
        field(activity, column, "Lyrics", lyricSource(activity, track), colors, ::dp)

        // --- audio
        section(activity, column, "Audio", colors, ::dp)
        field(activity, column, "Duration", Lrc0(track.durationMs, media["Duration"]), colors, ::dp)
        field(activity, column, "Bitrate", value(frame?.bitrateKbps?.let { "$it kbps" }), colors, ::dp)
        field(activity, column, "Sample rate", value(frame?.sampleRateHz?.let { "${it} Hz" }), colors, ::dp)
        field(activity, column, "Bits per sample", value(frame?.bitDepth?.toString()), colors, ::dp)
        field(activity, column, "Format", formatLabel(media["MIME type"], file?.name), colors, ::dp)
        field(activity, column, "Encoding", value(frame?.encoding), colors, ::dp)
        field(activity, column, "Channels", value(frame?.channels), colors, ::dp)
        field(activity, column, "Size", sizeLabel(media["Size"], file), colors, ::dp)
        field(activity, column, "MIME type", value(media["MIME type"]), colors, ::dp)

        // --- levelling
        // Shown only when the file carries the tags: a row of "[unknown]" under every
        // untagged song would read as a fault rather than as "this file has none".
        val fromId3 = ReplayGain.readings(id3)
        val hasId3Gain = fromId3.first != null || fromId3.second != null
        val gainTags = if (hasId3Gain) {
            fromId3
        } else {
            file?.let { ReplayGain.readings(ReplayGain.fromFile(it)) }
        }?.takeIf { it.first != null || it.second != null }
        if (gainTags != null) {
            section(activity, column, "Level", colors, ::dp)
            gainTags.first?.let {
                field(activity, column, "ReplayGain (track)", ReplayGain.label(it), colors, ::dp)
            }
            gainTags.second?.let {
                field(activity, column, "ReplayGain (album)", ReplayGain.label(it), colors, ::dp)
            }
        }

        // --- library
        section(activity, column, "Library", colors, ::dp)
        field(activity, column, "Date added", value(dateLabel(media["Date added"], seconds = true)), colors, ::dp)
        field(activity, column, "Date modified", value(dateLabel(media["Date modified"], seconds = true) ?: file?.let { dateLabel(it.lastModified() / 1000L) }), colors, ::dp)
        field(activity, column, "Date last played", lastPlayed(activity, track), colors, ::dp)
        field(activity, column, "Played", playCount(activity, track), colors, ::dp)
        field(activity, column, "Path", value(media["Path"] ?: track.folder), colors, ::dp)

        // Sticky action bar: edit tags · done.
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.getDrawable(com.lyricssync.app.R.drawable.bg_sheet)
            tag = "card"
        }
        val scroller = ScrollView(activity).apply {
            addView(column)
            isFillViewport = false
        }
        root.addView(scroller, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(14))
        }
        actions.addView(TextView(activity).apply {
            text = "Edit tags"
            setTextColor(colors.accent)
            textSize = 14f
            letterSpacing = 0.06f
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener {
                Sheets.dismiss(activity)
                onEditTags()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(TextView(activity).apply {
            text = "Done"
            setTextColor(colors.accent)
            textSize = 14f
            letterSpacing = 0.06f
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { Sheets.dismiss(activity) }
        })
        root.addView(actions)

        Sheets.show(activity, root, 0.94f)
    }

    // ------------------------------------------------------------- row builders

    private fun text(activity: Activity, value: String, sizeSp: Float, color: Int): TextView =
        TextView(activity).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            includeFontPadding = false
        }

    private fun section(
        activity: Activity,
        parent: LinearLayout,
        title: String,
        colors: Theme.Colors,
        dp: (Int) -> Int
    ) {
        val label = text(activity, title.uppercase(Locale.US), 10.5f, colors.textSecondary).apply {
            letterSpacing = 0.16f
            setPadding(0, dp(20), 0, dp(6))
        }
        parent.addView(label)
        parent.addView(View(activity).apply {
            setBackgroundColor(Theme.withAlpha(colors.textPrimary, 0x1A))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            bottomMargin = dp(4)
        })
    }

    /** Label above the value, with a small pencil for tags the app can rewrite. */
    private fun field(
        activity: Activity,
        parent: LinearLayout,
        label: String,
        value: String,
        colors: Theme.Colors,
        dp: (Int) -> Int,
        editable: Boolean = false
    ) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val labelRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(text(activity, label, 12.5f, colors.textSecondary))
        if (editable) {
            labelRow.addView(TextView(activity).apply {
                text = "  ✎"
                textSize = 11f
                setTextColor(colors.accent)
            })
        }
        row.addView(labelRow)
        row.addView(text(activity, value, 15f, colors.textPrimary).apply {
            setPadding(0, dp(2), 0, 0)
            setTextIsSelectable(true)
        })
        parent.addView(row)
    }

    // ------------------------------------------------------------------ helpers

    private fun trackLocation(track: Track): String {
        val path = track.folder.ifBlank { return "Library" }
        val parts = path.trim('/').split('/').filter { it.isNotBlank() }
        val tail = parts.takeLast(2)
        val root = if (path.startsWith("/storage/emulated/0")) "Internal storage" else "Storage"
        return (listOf(root) + tail).joinToString(" › ")
    }

    private fun lyricSource(activity: Activity, track: Track): String {
        val sibling = MediaRepository.siblingLrc(track.folder)
        val stored = com.lyricssync.app.LyricsStore.library(activity.filesDir)
            .song("track-" + track.uri.hashCode().toUInt().toString(16))
        return when {
            sibling != null -> "Local .lrc file"
            stored != null && stored.lrc.isNotBlank() -> "Stored in app (${stored.source.ifBlank { "manual" }})"
            else -> "Not saved yet"
        }
    }

    private fun Lrc0(trackMs: Long, mediaDuration: String?): String {
        val ms = trackMs.takeIf { it > 0 } ?: mediaDuration?.toLongOrNull() ?: return "[unknown]"
        return com.lyricssync.app.lrc.Lrc.clockReadable(ms)
    }

    private fun formatLabel(mime: String?, fileName: String?): String {
        mime?.substringAfterLast('/')?.let { if (it.isNotBlank()) return it.uppercase(Locale.US) }
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US)
        return ext?.takeIf { it.isNotBlank() }?.uppercase(Locale.US) ?: "[unknown]"
    }

    private fun sizeLabel(mediaSize: String?, file: File?): String {
        val bytes = mediaSize?.toLongOrNull()?.takeIf { it > 0 } ?: file?.length() ?: 0L
        return if (bytes > 0) TagReader.bytesLabel(bytes) else "[unknown]"
    }

    private fun dateLabel(raw: String?, seconds: Boolean = false): String? {
        val value = raw?.toLongOrNull() ?: return null
        return dateLabel(value, seconds)
    }

    private fun dateLabel(value: Long, seconds: Boolean = false): String {
        val millis = if (seconds || value < 100_000_000_000L) value * 1000L else value
        return SimpleDateFormat("d MMMM yyyy h:mm a", Locale.US).format(Date(millis))
    }

    private fun lastPlayed(activity: Activity, track: Track): String {
        val counts = Prefs(activity).playCounts()
        return if ((counts[track.uri] ?: 0) > 0) "In this app" else "Never"
    }

    private fun playCount(activity: Activity, track: Track): String {
        val count = Prefs(activity).playCounts()[track.uri] ?: 0
        return if (count == 1) "1 time before" else "$count times before"
    }
}
