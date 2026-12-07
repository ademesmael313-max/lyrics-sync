package com.lyricssync.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.media.audiofx.Equalizer as AudioEqualizer
import android.view.Gravity
import android.view.MotionEvent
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
        container.alpha = 0f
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
        container.setOnClickListener { dismissAnimated(dialog, content, container) }
        content.setOnClickListener { /* swallow */ }
        if (content.tag != "card") content.background = Theme.rounded(colors.surface, 0f)
        openSheet = dialog
        dialog.setOnDismissListener { if (openSheet === dialog) openSheet = null }
        dialog.show()

        // Sheets rise from the bottom edge and settle, while the scrim fades in.
        val lift = 48f * activity.resources.displayMetrics.density
        content.translationY = lift
        container.animate().alpha(1f).setDuration(160L).start()
        content.animate()
            .translationY(0f)
            .setDuration(260L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()

        // Stagger the direct children of the sheet so rows arrive one after another.
        if (content is android.view.ViewGroup) {
            for (index in 0 until content.childCount) {
                val child = content.getChildAt(index)
                child.alpha = 0f
                child.translationY = lift * 0.4f
                child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(60L + index * 30L)
                    .setDuration(240L)
                    .start()
            }
        }
    }

    /** Programmatic close, used by the queue sheet's swipe-down gesture. */
    fun dismiss(activity: Activity) {
        val dialog = openSheet ?: return
        runCatching { dialog.dismiss() }
        openSheet = null
    }

    private var openSheet: android.app.Dialog? = null

    /** Taps outside a sheet shrink it back down instead of snapping it away. */
    private fun dismissAnimated(dialog: android.app.Dialog, content: View, container: View) {
        content.animate().translationY(content.height * 0.25f).setDuration(150L).start()
        container.animate().alpha(0f).setDuration(150L)
            .withEndAction { runCatching { dialog.dismiss() } }
            .start()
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
        // Swipe the sheet down to dismiss it, matching the raised-handle cue.
        var downY = 0f
        content.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = event.rawY; false }
                MotionEvent.ACTION_UP -> {
                    if (event.rawY - downY > Sheets.dp(activity, 72)) {
                        Sheets.dismiss(activity)
                        true
                    } else false
                }
                else -> false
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

/**
 * System equalizer for the *playing* audio session, laid out as one row per band
 * with the device's own presets and a flat reset.
 *
 * Fixes over the first version: the equalizer was created on session 0 (not
 * connected to playback, so nothing happened), bands were rotated sliders in
 * fixed boxes, the frequency label printed kHz in the wrong unit, and "Reset"
 * applied preset 0 instead of flattening every band.
 */
object Equalizer {

    fun show(activity: Activity) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_equalizer, null)
        val bands = content.findViewById<LinearLayout>(R.id.eqBands)
        val presets = content.findViewById<LinearLayout>(R.id.eqPresets)
        val notice = content.findViewById<TextView>(R.id.eqNotice)
        val reset = content.findViewById<View>(R.id.eqReset)
        val colors = Theme.colors(activity)

        // The player owns the only output, so the equalizer hangs off its session.
        val session = PlayerController.get(activity).audioSessionId
        val equalizer = if (session != 0) {
            runCatching { AudioEqualizer(0, session).apply { enabled = true } }.getOrNull()
        } else {
            null
        }
        if (equalizer == null) {
            notice.text = if (session == 0) {
                "Start a song first — the equalizer attaches to the audio session that is playing."
            } else {
                "This device does not expose an equalizer for the audio effect chain."
            }
            bands.visibility = View.GONE
            reset.visibility = View.GONE
            content.findViewById<View>(R.id.eqPresetsLabel).visibility = View.GONE
            presets.visibility = View.GONE
            Sheets.show(activity, content, 0.34f)
            return
        }

        val range = runCatching { equalizer.bandLevelRange }.getOrDefault(shortArrayOf(-1500, 1500))
        notice.text = "Live on this song · ${equalizer.numberOfBands} bands · " +
            "${(range[1] / 100f).toInt()} dB range"

        val sliders = ArrayList<Triple<Short, SeekBar, TextView>>()
        for (bandIndex in 0 until equalizer.numberOfBands) {
            val band = bandIndex.toShort()
            val row = activity.layoutInflater.inflate(R.layout.view_eq_band, bands, false)
            val slider = row.findViewById<SeekBar>(R.id.bandSlider)
            val gainLabel = row.findViewById<TextView>(R.id.bandGain)
            val label = row.findViewById<TextView>(R.id.bandLabel)

            // getCenterFreq() is milliHertz: 60 Hz arrives as 60 000.
            val hz = runCatching { equalizer.getCenterFreq(band) / 1000 }.getOrDefault(0)
            label.text = when {
                hz >= 1000 -> "${hz / 1000}k"
                hz > 0 -> "$hz"
                else -> "${bandIndex + 1}"
            }
            slider.max = (range[1] - range[0]).toInt()
            val current = runCatching { equalizer.getBandLevel(band) }.getOrDefault(0)
            slider.progress = (current - range[0]).toInt()
            gainLabel.text = formatGain(current)
            gainLabel.setTextColor(if (current == 0.toShort()) colors.textSecondary else colors.accent)

            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val mb = (value + range[0]).toShort()
                    runCatching { equalizer.setBandLevel(band, mb) }
                    gainLabel.text = formatGain(mb)
                    gainLabel.setTextColor(if (mb == 0.toShort()) colors.textSecondary else colors.accent)
                }

                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
            sliders.add(Triple(band, slider, gainLabel))
            bands.addView(row)
        }

        val presetNames = runCatching {
            (0 until equalizer.numberOfPresets).map { equalizer.getPresetName(it.toShort()).trim() }
        }.getOrDefault(emptyList())

        presetNames.forEach { name ->
            val chip = Sheets.pill(activity, name, false) {
                runCatching {
                    val index = (0 until equalizer.numberOfPresets)
                        .firstOrNull { equalizer.getPresetName(it.toShort()).trim() == name } ?: return@runCatching
                    equalizer.usePreset(index.toShort())
                    sliders.forEach { (band, slider, _) ->
                        slider.progress = (equalizer.getBandLevel(band) - range[0]).toInt()
                    }
                    syncLabels(sliders, equalizer, colors)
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

        // Real flat: every band to 0 dB, not "preset 0" (NORMAL is often not flat).
        reset.setOnClickListener {
            val flat = ((0 - range[0])).toShort()
            sliders.forEach { (band, _, _) -> runCatching { equalizer.setBandLevel(band, flat) } }
            sliders.forEach { (_, slider, _) -> slider.progress = (flat - range[0]).toInt() }
            syncLabels(sliders, equalizer, colors)
            Toast.makeText(activity, "Equalizer flattened", Toast.LENGTH_SHORT).show()
        }

        Sheets.show(activity, content, 0.78f)
    }

    /** Repaints every dB readout after a preset or the flat reset. */
    private fun syncLabels(
        sliders: List<Triple<Short, SeekBar, TextView>>,
        equalizer: AudioEqualizer,
        colors: Theme.Colors
    ) {
        sliders.forEach { (band, slider, label) ->
            val level = runCatching { equalizer.getBandLevel(band) }.getOrDefault(0)
            label.text = formatGain(level)
            label.setTextColor(if (level == 0.toShort()) colors.textSecondary else colors.accent)
        }
    }

    private fun formatGain(millibels: Short): String {
        val db = millibels / 100f
        val text = if (db > 0) "+${"%.1f".format(db)}" else "%.1f".format(db)
        return if (db == 0f) "0 dB" else "$text dB"
    }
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
