package com.lyricssync.app.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.lyricssync.app.media.MediaRowMapper
import com.lyricssync.app.media.Track
import kotlin.math.max

/** Grouping helpers shared by the Albums / Artists / Folders tabs. */
object Grouping {

    data class Group(val name: String, val tracks: List<Track>, val art: Track?)

    fun albums(tracks: List<Track>): List<Group> =
        tracks.groupBy { it.albumId to it.album }
            .map { (key, list) ->
                Group(
                    name = key.second,
                    tracks = list.sortedWith(compareBy({ it.trackNumber }, { it.title })),
                    art = list.firstOrNull { it.albumId > 0 } ?: list.firstOrNull()
                )
            }
            .sortedBy { it.name.lowercase() }

    fun artists(tracks: List<Track>): List<Group> =
        tracks.groupBy { it.artist }
            .map { (name, list) ->
                Group(name, list.sortedBy { it.title.lowercase() }, list.firstOrNull { it.albumId > 0 })
            }
            .sortedBy { it.name.lowercase() }

    fun folders(tracks: List<Track>): List<Group> =
        tracks.groupBy { it.folder.substringBeforeLast('/') }
            .map { (path, list) ->
                Group(
                    name = MediaRowMapper.folderName(path).ifBlank { "Storage" },
                    tracks = list.sortedWith(compareBy({ it.trackNumber }, { it.title })),
                    art = list.firstOrNull { it.albumId > 0 }
                )
            }
            .sortedBy { it.name.lowercase() }

    /**
     * Genres come from MediaStore, which [Track] does not carry yet, so they are
     * derived from the folder/album names the user actually sees. Cheap and
     * offline; a real genre column can replace this later.
     */
    fun genres(context: android.content.Context, tracks: List<Track>): List<Group> =
        tracks.groupBy { genreOf(it) }
            .map { (name, list) ->
                Group(name, list.sortedBy { it.title.lowercase() }, list.firstOrNull { it.albumId > 0 })
            }
            .sortedBy { it.name.lowercase() }

    private fun genreOf(track: Track): String {
        val haystack = (track.album + " " + track.folder + " " + track.title).lowercase()
        return when {
            listOf("hip hop", "hip-hop", "rap", "trap").any { haystack.contains(it) } -> "Hip-hop"
            listOf("rock", "metal", "punk", "grunge").any { haystack.contains(it) } -> "Rock"
            listOf("jazz", "blues", "soul", "funk").any { haystack.contains(it) } -> "Jazz & soul"
            listOf("classical", "orchestra", "piano", "sonata").any { haystack.contains(it) } -> "Classical"
            listOf("edm", "house", "techno", "dance", "remix").any { haystack.contains(it) } -> "Electronic"
            listOf("amharic", "ethiop", "habesha", "tizita").any { haystack.contains(it) } -> "Ethiopian"
            listOf("pop", "single").any { haystack.contains(it) } -> "Pop"
            else -> "Other"
        }
    }

    fun totalDuration(tracks: List<Track>): String {
        val seconds = tracks.sumOf { it.durationMs } / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) "$hours h $minutes min" else "$minutes min"
    }
}

/** Screen scaffolding: a scrolling list plus an empty-state message. */
class ListScreen(context: Context) : FrameLayout(context) {

    val listView = ListView(context).apply {
        divider = null
        clipToPadding = false
        setPadding(0, 4, 0, 24)
    }

    private val emptyView = TextView(context).apply {
        gravity = Gravity.CENTER
        setPadding(dp(32), dp(32), dp(32), dp(32))
        textSize = 14f
        visibility = View.GONE
    }

    private val footer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(24))
    }

    init {
        addView(listView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(emptyView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        emptyView.setTextColor(Theme.colors(context).textSecondary)
    }

    fun showEmpty(message: String) {
        emptyView.text = message
        emptyView.visibility = View.VISIBLE
        listView.visibility = View.GONE
    }

    fun hideEmpty() {
        emptyView.visibility = View.GONE
        listView.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

/** Small builder for the "shuffle all / filter" header used above lists. */
object Headers {

    fun quickActions(
        context: Context,
        labels: List<Pair<String, () -> Unit>>
    ): LinearLayout {
        val colors = Theme.colors(context)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 8))
        }
        labels.forEach { (label, action) ->
            val button = TextView(context).apply {
                text = label
                setTextColor(colors.textPrimary)
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(dp(context, 14), dp(context, 9), dp(context, 14), dp(context, 9))
                background = Theme.rounded(colors.surfaceAlt, dp(context, 999).toFloat(), colors.divider)
                setOnClickListener { action() }
            }
            val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.marginEnd = dp(context, 8)
            row.addView(button, params)
        }
        return row
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun sectionTitle(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(Theme.colors(context).textSecondary)
            textSize = 11f
            letterSpacing = 0.1f
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 6))
        }

    fun maxHeight(default: Int): Int = max(default, 0)
}
