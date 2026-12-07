package com.lyricssync.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.lyricssync.app.LyricsActivity
import com.lyricssync.app.WidgetHelper
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.SleepTimer
import com.lyricssync.app.storage.Prefs

/** Long-press / overflow menu for a single song. */
object TrackSheet {

    fun show(
        activity: Activity,
        track: Track,
        player: PlayerController,
        sleep: SleepTimer,
        onLibraryChanged: () -> Unit = {}
    ) {
        val prefs = Prefs(activity)
        val actions = arrayListOf(
            "Play now",
            "Play next",
            "Add to queue",
            "Add to playlist…",
            "Play with lyrics",
            "Album artwork…",
            "Edit song info…",
            "Home screen widget…",
            "Sleep timer",
            "Equalizer",
            if (prefs.isBookmarked(track)) "Remove from favorites" else "Add to favorites"
        )
        if (track.id > 0) actions += "Show file info"

        AlertDialog.Builder(activity)
            .setTitle(track.title)
            .setItems(actions.toTypedArray()) { _, index ->
                when (actions[index]) {
                    "Play now" -> player.playTrack(track, listOf(track), "Song")
                    "Play next" -> { player.enqueueNext(listOf(track)); toast(activity, "Playing next") }
                    "Add to queue" -> { player.append(listOf(track)); toast(activity, "Added to queue") }
                    "Add to playlist…" -> addToPlaylist(activity, track, prefs)
                    "Play with lyrics" -> activity.startActivity(Intent(activity, LyricsActivity::class.java))
                    "Album artwork…" -> ArtworkSheet.pickCover(activity, track.albumKey, listOf(track)) {}
                    "Edit song info…" -> editInfo(activity, track, prefs) { onLibraryChanged() }
                    "Home screen widget…" -> WidgetHelper.showPinDialog(activity)
                    "Sleep timer" -> SleepSheet.show(activity, sleep, prefs)
                    "Equalizer" -> Equalizer.show(activity)
                    "Add to favorites", "Remove from favorites" -> {
                        val added = prefs.toggleBookmark(track)
                        toast(activity, if (added) "Added to favorites" else "Removed from favorites")
                        onLibraryChanged()
                    }
                    "Show file info" -> showInfo(activity, track)
                }
            }
            .show()
    }

    private fun addToPlaylist(activity: Activity, track: Track, prefs: Prefs) {
        val names = prefs.playlistNames().toMutableList()
        names += "New playlist…"
        AlertDialog.Builder(activity)
            .setTitle("Add to playlist")
            .setItems(names.toTypedArray()) { _, index ->
                if (index == names.lastIndex) {
                    promptName(activity) { name ->
                        prefs.savePlaylist(name, listOf(track.uri))
                        toast(activity, "Created \"$name\"")
                    }
                } else {
                    val name = names[index]
                    prefs.savePlaylist(name, prefs.playlistTracks(name) + track.uri)
                    toast(activity, "Added to $name")
                }
            }
            .show()
    }

    private fun promptName(activity: Activity, onName: (String) -> Unit) {
        val colors = Theme.colors(activity)
        val input = EditText(activity).apply {
            hint = "Playlist name"
            background = Theme.rounded(colors.surfaceAlt, Headers.dp(activity, 14).toFloat(), colors.divider)
            setPadding(Headers.dp(activity, 14), Headers.dp(activity, 12), Headers.dp(activity, 14), Headers.dp(activity, 12))
        }
        val wrapper = FrameLayout(activity).apply {
            setPadding(Headers.dp(activity, 20), Headers.dp(activity, 8), Headers.dp(activity, 20), 0)
            addView(input, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(activity)
            .setTitle("New playlist")
            .setView(wrapper)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name) else toast(activity, "Name required")
            }
            .show()
    }

    /**
     * Local title/artist overrides. The audio file is never modified - the
     * change is stored per track and wins everywhere the track is shown.
     */
    private fun editInfo(activity: Activity, track: Track, prefs: Prefs, onSaved: () -> Unit) {
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(
                Sheets.dp(activity, 20), Sheets.dp(activity, 8),
                Sheets.dp(activity, 20), Sheets.dp(activity, 0)
            )
        }
        val title = EditText(activity).apply {
            setText(prefs.displayTitle(track.uri, track.title))
            hint = "Title"
        }
        val artist = EditText(activity).apply {
            setText(prefs.displayArtist(track.uri, track.subtitle))
            hint = "Artist"
        }
        content.addView(title)
        content.addView(artist)
        content.addView(android.widget.TextView(activity).apply {
            text = "Shown in this app only; the file's tags are left untouched."
            textSize = 11.5f
            setPadding(0, Sheets.dp(activity, 6), 0, 0)
        })
        AlertDialog.Builder(activity)
            .setTitle("Edit song info")
            .setView(content)
            .setNeutralButton("Reset") { _, _ ->
                prefs.clearInfo(track.uri)
                onSaved()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                prefs.editInfo(track.uri, title.text.toString().trim(), artist.text.toString().trim())
                onSaved()
            }
            .show()
    }

    private fun showInfo(activity: Activity, track: Track) {
        val lrc = MediaRepository.siblingLrc(track.folder)
        val message = buildString {
            append("Artist: ").append(track.subtitle).append('\n')
            append("Album: ").append(track.album).append('\n')
            append("File: ").append(track.folder).append('\n')
            append("Lyrics file: ").append(lrc?.name ?: "none next to the audio file")
        }
        AlertDialog.Builder(activity)
            .setTitle(track.title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun toast(activity: Activity, message: String) =
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
}
