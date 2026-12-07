package com.lyricssync.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.audiofx.Equalizer as AudioEqualizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.LyricPopupService
import com.lyricssync.app.PlayerActivity
import com.lyricssync.app.R
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.SleepTimer
import com.lyricssync.app.storage.Prefs

/** Shared bottom-sheet plumbing (the app avoids Material Components, so a Dialog styled
 *  as a sheet does the job with three lines of code and no dependencies). */
object Sheets {

    fun show(activity: Activity, content: View, heightFraction: Float = 0.72f) {
        val colors = Theme.colors(activity)
        val container = FrameLayout(activity)
        container.setBackgroundColor(0x88000000.toInt())
        container.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (activity.resources.displayMetrics.heightPixels * heightFraction).toInt(),
                Gravity.BOTTOM
            )
        )
        val dialog = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
            .setView(container)
            .create()
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setGravity(Gravity.BOTTOM)
        }
        container.setOnClickListener { dialog.dismiss() }
        content.setOnClickListener { /* swallow */ }
        if (content.tag != "card") content.background = Theme.rounded(colors.surface, 0f)
        dialog.show()
    }

    fun dp(activity: Activity, value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    fun pill(activity: Activity, text: String, selected: Boolean, onClick: (View) -> Unit): TextView {
        val colors = Theme.colors(activity)
        return TextView(activity).apply {
            this.text = text
            setTextColor(if (selected) colors.background else colors.textPrimary)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
            background = Theme.rounded(
                if (selected) colors.accent else colors.surfaceAlt,
                dp(activity, 999).toFloat(),
                if (selected) null else colors.divider
            )
            setOnClickListener(onClick)
        }
    }
}

/** Queue screen: reorder-free list with play/remove plus "save as playlist". */
object QueueSheet {

    fun show(activity: Activity, player: PlayerController) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_queue, null)
        val list = content.findViewById<ListView>(R.id.queueList)
        val colors = Theme.colors(activity)
        content.findViewById<View>(R.id.queueTitleHeader).let { (it as TextView).setTextColor(colors.textPrimary) }
        content.findViewById<View>(R.id.queueSubtitleHeader).let { (it as TextView).setTextColor(colors.textSecondary) }

        var adapter: QueueAdapter? = null
        fun refresh() {
            val queue = player.queue
            content.findViewById<TextView>(R.id.queueSubtitleHeader).text =
                "${queue.size} songs · ${queue.origin.ifBlank { "Queue" }}"
            if (adapter == null) {
                adapter = QueueAdapter(
                    onPlay = { index ->
                        player.jumpTo(index)
                    },
                    onRemove = { index ->
                        player.removeAt(index)
                    }
                )
                list.adapter = adapter
            }
            adapter!!.submit(queue.all(), queue.currentIndex())
        }
        refresh()

        val shuffle = content.findViewById<ImageButton>(R.id.queueShuffle)
        shuffle.setColorFilter(if (player.queue.shuffleEnabled) colors.accent else colors.textSecondary)
        shuffle.setOnClickListener {
            val on = player.toggleShuffle()
            shuffle.setColorFilter(if (on) colors.accent else colors.textSecondary)
            refresh()
        }
        content.findViewById<ImageButton>(R.id.queueSave).setOnClickListener {
            if (player.queue.isEmpty) {
                Toast.makeText(activity, "Queue is empty", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            promptPlaylistName(activity) { name ->
                Prefs(activity).savePlaylist(name, player.queue.all().map { it.uri })
                Toast.makeText(activity, "Saved \"$name\"", Toast.LENGTH_SHORT).show()
            }
        }
        Sheets.show(activity, content, 0.8f)
    }

    private fun promptPlaylistName(activity: Activity, onName: (String) -> Unit) {
        val colors = Theme.colors(activity)
        val input = EditText(activity).apply {
            hint = "Playlist name"
            background = Theme.rounded(colors.surfaceAlt, 14f * activity.resources.displayMetrics.density, colors.divider)
            setPadding(30, 26, 30, 26)
        }
        AlertDialog.Builder(activity)
            .setTitle("Save queue as playlist")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .show()
    }
}

/** System equalizer access, laid out as vertical sliders with a few presets. */
object Equalizer {

    private const val MAX_GAIN_MB = 1500 // ±15 dB in millibels

    fun show(activity: Activity) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_equalizer, null)
        val bands = content.findViewById<LinearLayout>(R.id.eqBands)
        val presets = content.findViewById<LinearLayout>(R.id.eqPresets)
        val notice = content.findViewById<TextView>(R.id.eqNotice)
        val colors = Theme.colors(activity)

        val equalizer = runCatching { openEqualizer() }.getOrNull()
        if (equalizer == null) {
            notice.text = "No equalizer on this device. Sound settings are controlled by the system audio stack."
            Sheets.show(activity, content, 0.6f)
            return
        }
        notice.text = "Device equalizer · ${equalizer.numberOfBands} bands. Changes apply live to playback."

        val range = equalizer.bandLevelRange // [min, max] in millibels
        val sliders = ArrayList<Pair<Short, SeekBar>>()
        for (bandIndex in 0 until equalizer.numberOfBands) {
            val band = bandIndex.toShort()
            val row = activity.layoutInflater.inflate(R.layout.view_eq_band, bands, false)
            val slider = row.findViewById<SeekBar>(R.id.bandSlider)
            val gainLabel = row.findViewById<TextView>(R.id.bandGain)
            val label = row.findViewById<TextView>(R.id.bandLabel)

            val frequency = runCatching { equalizer.getCenterFreq(band) / 1000 }.getOrDefault(0)
            label.text = if (frequency >= 1000) "${frequency / 1000}k" else "$frequency"
            slider.max = (range[1] - range[0]).toInt()
            val current = equalizer.getBandLevel(band)
            slider.progress = (current - range[0]).toInt()
            gainLabel.text = formatGain(current)

            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    val mb = (value + range[0]).toShort()
                    runCatching { equalizer.setBandLevel(band, mb) }
                    gainLabel.text = formatGain(mb)
                }

                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
            sliders.add(band to slider)
            bands.addView(row)
        }

        val presetNames = runCatching {
            (0 until equalizer.numberOfPresets).map { equalizer.getPresetName(it.toShort()) }
        }.getOrDefault(emptyList())

        presetNames.take(6).forEach { name ->
            val chip = Sheets.pill(activity, name.trim(), false) {
                runCatching {
                    val index = (0 until equalizer.numberOfPresets)
                        .firstOrNull { equalizer.getPresetName(it.toShort()) == name } ?: return@runCatching
                    equalizer.usePreset(index.toShort())
                    sliders.forEach { (band, slider) ->
                        slider.progress = (equalizer.getBandLevel(band) - range[0]).toInt()
                    }
                }
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.marginEnd = Sheets.dp(activity, 8)
            presets.addView(chip, params)
        }
        if (presetNames.isEmpty()) {
            presets.addView(TextView(activity).apply {
                text = "Presets unavailable on this device"
                setTextColor(colors.textSecondary)
                textSize = 12f
            })
        }

        content.findViewById<View>(R.id.eqReset).setOnClickListener {
            runCatching { equalizer.usePreset(0.toShort()) }
            sliders.forEach { (band, slider) ->
                slider.progress = (equalizer.getBandLevel(band) - range[0]).toInt()
            }
        }

        Sheets.show(activity, content, 0.78f)
    }

    private fun formatGain(millibels: Short): String {
        val db = millibels / 100f
        return if (db > 0) "+${"%.1f".format(db)}" else "%.1f".format(db)
    }

    /** Equalizer 0 = the global output mix; falls back to audio session 0. */
    private fun openEqualizer(): AudioEqualizer = AudioEqualizer(0, 0).apply { enabled = true }
}

/** Sleep timer with presets for minutes and song counts. */
object SleepSheet {

    fun show(activity: Activity, timer: SleepTimer, prefs: Prefs) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_sleep, null)
        val minutesRow = content.findViewById<LinearLayout>(R.id.sleepMinutes)
        val songsRow = content.findViewById<LinearLayout>(R.id.sleepSongs)
        val status = content.findViewById<TextView>(R.id.sleepStatus)

        fun refreshStatus(text: String = timer.statusText()) {
            status.text = "Stops: $text"
        }
        refreshStatus()

        listOf(5, 10, 15, 30, 45, 60).forEach { minutes ->
            val chip = Sheets.pill(activity, "$minutes min", false) {
                timer.startTimer(minutes) { left ->
                    if (left > 0) refreshStatus("in ${(left / 60_000) + 1} min")
                }
                prefs.sleepMinutes = minutes
                prefs.sleepSongs = 0
                refreshStatus("in $minutes min")
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.marginEnd = Sheets.dp(activity, 8)
            minutesRow.addView(chip, params)
        }

        listOf(1, 3, 5, 10).forEach { songs ->
            val chip = Sheets.pill(activity, "$songs songs", false) {
                timer.startSongCount(songs)
                prefs.sleepSongs = songs
                prefs.sleepMinutes = 0
                refreshStatus("after $songs songs")
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.marginEnd = Sheets.dp(activity, 8)
            songsRow.addView(chip, params)
        }

        content.findViewById<View>(R.id.sleepCancel).setOnClickListener {
            timer.clear()
            prefs.sleepMinutes = 0
            prefs.sleepSongs = 0
            refreshStatus()
        }
        Sheets.show(activity, content, 0.62f)
    }
}

/** Appearance, library info and about. */
object SettingsSheet {

    fun show(activity: Activity, onThemeChanged: () -> Unit) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_settings, null)
        val prefs = Prefs(activity)
        val themes = content.findViewById<LinearLayout>(R.id.settingsThemes)
        val accents = content.findViewById<LinearLayout>(R.id.settingsAccents)

        fun rebuild() {
            themes.removeAllViews()
            listOf("Dark", "Black", "Light").forEachIndexed { index, label ->
                val chip = Sheets.pill(activity, label, prefs.themeMode == index) {
                    prefs.themeMode = index
                    onThemeChanged()
                    rebuild()
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.marginEnd = Sheets.dp(activity, 8)
                themes.addView(chip, params)
            }
            accents.removeAllViews()
            listOf("Rose" to 0, "Teal" to 1, "Amber" to 2, "Violet" to 3).forEach { (label, index) ->
                val chip = Sheets.pill(activity, label, prefs.accent == index) {
                    prefs.accent = index
                    onThemeChanged()
                    rebuild()
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.marginEnd = Sheets.dp(activity, 8)
                accents.addView(chip, params)
            }
        }
        rebuild()

        val autoArtRow = content.findViewById<TextView>(R.id.settingsAutoArt)
        fun renderArtRow() {
            autoArtRow.text = (if (prefs.autoArt) "✓ " else "○ ") + "Add album art automatically"
            autoArtRow.setTextColor(if (prefs.autoArt) Theme.colors(activity).accent else Theme.colors(activity).textSecondary)
        }
        renderArtRow()
        autoArtRow.setOnClickListener {
            prefs.autoArt = !prefs.autoArt
            renderArtRow()
        }
        content.findViewById<View>(R.id.settingsArtwork).setOnClickListener {
            val tracks = (activity as? PlayerActivity)?.libraryTracks().orEmpty()
            if (tracks.isEmpty()) {
                Toast.makeText(activity, "No songs loaded yet", Toast.LENGTH_SHORT).show()
            } else {
                ArtworkSheet.show(activity, tracks) { }
            }
        }

        val onlineLyricsRow = content.findViewById<TextView>(R.id.settingsOnlineLyrics)
        fun renderOnlineLyrics() {
            onlineLyricsRow.text = (if (prefs.onlineLyrics) "✓ " else "○ ") + "Fetch timed lyrics online"
            onlineLyricsRow.setTextColor(if (prefs.onlineLyrics) Theme.colors(activity).accent else Theme.colors(activity).textSecondary)
        }
        renderOnlineLyrics()
        onlineLyricsRow.setOnClickListener {
            if (prefs.onlineLyrics) {
                prefs.onlineLyrics = false
                renderOnlineLyrics()
            } else {
                AlertDialog.Builder(activity)
                    .setTitle("Fetch lyrics online?")
                    .setMessage(
                        "When a song has no local .lrc, Lyrics Sync will ask LRCLIB and public .lrc mirrors " +
                            "for timed lyrics. Only the title, artist and length are sent; the result is " +
                            "saved on this device. You can turn this off at any time."
                    )
                    .setNegativeButton("Keep offline", null)
                    .setPositiveButton("Turn on") { _, _ ->
                        prefs.onlineLyrics = true
                        renderOnlineLyrics()
                    }
                    .show()
            }
        }

        val popupRow = content.findViewById<TextView>(R.id.settingsLyricPopup)
        fun renderPopup() {
            popupRow.text = (if (prefs.lyricPopup) "✓ " else "○ ") + "Floating lyric card"
            popupRow.setTextColor(if (prefs.lyricPopup) Theme.colors(activity).accent else Theme.colors(activity).textSecondary)
        }
        renderPopup()
        popupRow.setOnClickListener {
            val on = LyricPopupService.toggle(activity)
            renderPopup()
            if (on) {
                val canDraw = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M ||
                    android.provider.Settings.canDrawOverlays(activity)
                if (!canDraw) {
                    runCatching {
                        activity.startActivity(
                            Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + activity.packageName)
                            )
                        )
                    }
                }
            }
        }

        content.findViewById<TextView>(R.id.settingsLibraryInfo).text =
            "Library index: ${prefs.playlistNames().size} playlists · ${prefs.bookmarks().size} bookmarks\n" +
                "Music access: " + (if (Prefs(activity).themeMode >= 0) "controls whether your songs appear" else "")

        content.findViewById<View>(R.id.settingsRescan).setOnClickListener {
            (activity as? PlayerActivity)?.recreate()
        }
        content.findViewById<TextView>(R.id.settingsAbout).text =
            "Lyrics Sync Player 2.2\nNo ads · no accounts. Works fully offline;\n" +
                "online artwork and lyrics are opt-in.\n" +
                "Your queue, playlists and lyrics live on this device."
        Sheets.show(activity, content, 0.82f)
    }
}

/** One-shot informational dialog. */
object About {
    fun show(activity: Activity, title: String, message: String) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }
}
