package com.lyricssync.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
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

    fun show(
        activity: Activity,
        content: View,
        heightFraction: Float = 0.72f,
        onDismiss: (() -> Unit)? = null,
        animate: Boolean = true,
        spring: Boolean = false
    ): android.app.AlertDialog {
        val colors = Theme.colors(activity)
        val animateIn = animate && systemAnimationsEnabled(activity)
        val container = FrameLayout(activity)
        container.setBackgroundColor(0x88000000.toInt())
        container.alpha = if (animateIn) 0f else 1f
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
        container.setOnClickListener {
            if (animateIn) dismissAnimated(dialog, content, container) else dialog.dismiss()
        }
        content.setOnClickListener { /* swallow */ }
        if (content.tag != "card") content.background = Theme.rounded(colors.surface, 0f)
        openSheet = dialog
        dialog.setOnDismissListener {
            if (openSheet === dialog) openSheet = null
            onDismiss?.invoke()
        }
        dialog.show()
        // AlertDialog may apply its theme's wrap-content width during show(); set
        // the full-screen sheet bounds afterward so match-parent content is truly
        // measured across the window (not squeezed to a narrow dialog column).
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setGravity(Gravity.BOTTOM)
        }

        val lift = 48f * activity.resources.displayMetrics.density
        if (animateIn) {
            // Sheets rise from the bottom edge and settle, while the scrim fades in.
            content.translationY = lift
            container.animate().alpha(1f).setDuration(160L).start()
            content.animate()
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(
                    if (spring) android.view.animation.OvershootInterpolator(1.35f)
                    else android.view.animation.DecelerateInterpolator(1.6f)
                )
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
        } else {
            content.translationY = 0f
            container.alpha = 1f
        }
        return dialog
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

    private fun systemAnimationsEnabled(activity: Activity): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            activity.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            activity.contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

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

/** Queue screen with drag reordering, play/remove, and "save as playlist". */
object QueueSheet {

    fun show(activity: Activity, player: PlayerController) {
        val content = activity.layoutInflater.inflate(R.layout.sheet_queue, null)
        val list = content.findViewById<ListView>(R.id.queueList)
        val colors = Theme.colors(activity)
        content.findViewById<View>(R.id.queueTitleHeader).let { (it as TextView).setTextColor(colors.textPrimary) }
        content.findViewById<View>(R.id.queueSubtitleHeader).let { (it as TextView).setTextColor(colors.textSecondary) }

        var deleteController: QueueDeleteController? = null
        val undoBar = QueueUndoBar(activity) { deleteController?.undoLatest() == true }
        val undoParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            setMargins(
                Sheets.dp(activity, 12), 0,
                Sheets.dp(activity, 12), Sheets.dp(activity, 12)
            )
        }
        content.findViewById<FrameLayout>(R.id.queueListContainer).addView(undoBar, undoParams)
        val adapter = QueueAdapter(
            onPlay = { index ->
                // Picking a queue row means starting that song.
                player.playFromStartNext()
                player.jumpTo(index)
            },
            onRemove = { removal ->
                val removed = player.removeOccurrence(removal.occurrenceId)
                if (removed) undoBar.show("Removed \"${removal.track.title}\"")
                removed
            },
            onMoved = { from, to -> player.reorder(from, to) }
        )
        list.adapter = adapter
        var dragController: QueueDragController? = null
        fun refresh() {
            val queue = player.queue
            content.findViewById<TextView>(R.id.queueSubtitleHeader).text =
                "${queue.size} songs · ${queue.origin.ifBlank { "Queue" }}"
            adapter.submit(queue.all(), queue.currentIndex(), queue.occurrenceIds())
        }
        refresh()
        val playerListener = object : PlayerController.Listener {
            override fun onTrackChanged(track: Track?) = refresh()
            override fun onQueueChanged() = refresh()
        }
        player.addListener(playerListener)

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
        list.setOnItemLongClickListener { _, view, position, _ ->
            val index = position - list.headerViewsCount
            dragController?.startLongPressDrag(index, view) == true
        }
        list.setOnTouchListener { _, event -> dragController?.onListTouch(event) ?: false }

        val dialog = Sheets.show(
            activity,
            content,
            0.8f,
            onDismiss = {
                deleteController?.dispose()
                dragController?.dispose()
                undoBar.dispose()
                player.removeListener(playerListener)
            }
        )
        val overlayHost = (dialog.window?.decorView as? android.view.ViewGroup)
            ?: (content as? android.view.ViewGroup)
            ?: (activity.window.decorView as android.view.ViewGroup)
        val activeDragController = QueueDragController(activity, list, adapter, overlayHost).also {
            dragController = it
        }
        val activeDeleteController = QueueDeleteController(
            activity, list, adapter, content, resizeContentHost = true
        ).also {
            deleteController = it
            it.onRestore = { removal -> player.restoreOccurrence(removal) }
            it.onRestoreCurrent = { occurrenceId -> player.restoreCurrentOccurrence(occurrenceId) }
        }

        // Swipe the sheet down to dismiss it, except while a row is lifted/dropping.
        var downY = 0f
        var swipeBlocked = false
        content.setOnTouchListener { _, event ->
            val active = activeDragController.isActive || activeDeleteController.isActive
            if (active) {
                swipeBlocked = true
                return@setOnTouchListener true
            }
            if (swipeBlocked) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> swipeBlocked = false
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        // Consume the tail of the drag gesture, but do not let it
                        // dismiss the sheet after the drop has finished.
                        swipeBlocked = false
                        return@setOnTouchListener true
                    }
                }
                if (swipeBlocked) return@setOnTouchListener true
            }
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

/** Opens the full-screen equalizer (see [com.lyricssync.app.EqualizerActivity]). */
object Equalizer {

    fun show(activity: Activity) {
        activity.startActivity(Intent(activity, com.lyricssync.app.EqualizerActivity::class.java))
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
                    // The label used to stop updating the moment the fade began, so a
                    // sheet left open said "in 0 min" while the music was audibly
                    // fading. The status now reports the fade in its own words.
                    if (timer.isFading) {
                        refreshStatus("fading out")
                    } else if (left > 0) {
                        refreshStatus("in ${(left / 60_000) + 1} min")
                    }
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
