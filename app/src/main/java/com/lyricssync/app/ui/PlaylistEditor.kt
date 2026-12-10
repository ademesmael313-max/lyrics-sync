package com.lyricssync.app.ui

import android.app.Activity
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.R
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlaylistEdit
import com.lyricssync.app.storage.Prefs

/**
 * The playlist editor: remove, reorder, rename.
 *
 * A playlist used to be write-only once created — songs could be added from a song's
 * menu and the playlist deleted, but nothing could be taken out or moved. This screen
 * exists to make a saved playlist feel like a thing you own.
 *
 * It reuses [QueueAdapter] rather than adding a sixth list adapter: that one already
 * draws an index, a remove button, a drag handle and the lifted-drag styling, which is
 * exactly the shape of an editable list. The only difference is where the rows come
 * from and what a change writes back.
 *
 * Every edit is saved immediately, so there is no Save button to forget. A removal
 * leaves an **Undo** strip for a few seconds: the delete glyph sits where the row's
 * menu used to be, and a mis-tap there is the classic way to lose something in these
 * apps.
 */
object PlaylistEditor {

    /** How long the undo strip stays up after a removal. */
    private const val UNDO_MS = 4_000L

    fun open(activity: Activity, name: String, prefs: Prefs, library: List<Track>) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        // URIs are the source of truth; missing files are dropped rather than shown
        // as blank rows, and the list is sanitised once up front.
        fun tracks(): List<Track> {
            val byUri = library.associateBy { it.uri }
            return PlaylistEdit.sanitise(prefs.playlistTracks(name)).mapNotNull { byUri[it] }
        }

        fun save(list: List<Track>) {
            prefs.savePlaylist(name, list.map { it.uri })
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // ---- header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(14), dp(6))
        }
        header.addView(android.widget.ImageButton(activity).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(colors.textPrimary)
            background = null
            contentDescription = "Back"
            setOnClickListener { activity.finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titles = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleView = TextView(activity).apply {
            text = name
            setTextColor(colors.textPrimary)
            textSize = 20f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val countView = TextView(activity).apply {
            setTextColor(colors.textSecondary)
            textSize = 12f
        }
        titles.addView(titleView)
        titles.addView(countView)
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // Rename lives in the header: it is a property of the list, not of a row.
        header.addView(android.widget.ImageButton(activity).apply {
            setImageResource(R.drawable.ic_edit)
            setColorFilter(colors.textPrimary)
            background = null
            contentDescription = "Rename playlist"
            setOnClickListener { promptRename(activity, name, prefs) { renamed -> activity.recreate() } }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(header)

        // ---- hint + undo strip
        val hint = TextView(activity).apply {
            text = "Long-press a song to drag it. The ✕ removes it."
            setTextColor(colors.textSecondary)
            textSize = 11.5f
            setPadding(dp(20), 0, dp(20), dp(8))
        }
        root.addView(hint)

        val undo = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(20), dp(8), dp(14), dp(8))
            background = Theme.rounded(
                Theme.withAlpha(colors.accent, 0x1F),
                12f * density,
                Theme.withAlpha(colors.accent, 0x33)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(14), 0, dp(14), dp(6)) }
        }
        val undoText = TextView(activity).apply {
            setTextColor(colors.textPrimary)
            textSize = 12.5f
        }
        undo.addView(undoText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val undoButton = TextView(activity).apply {
            text = "UNDO"
            setTextColor(colors.accent)
            textSize = 12f
            letterSpacing = 0.08f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        undo.addView(undoButton)
        root.addView(undo)

        // ---- list
        // Declared before the views that call it: Kotlin requires a local function or
        // variable to exist before the point of use, and the adapter, the undo strip
        // and the drag handler all refresh the list.
        lateinit var refresh: () -> Unit

        val list = ListView(activity).apply {
            divider = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(24))
        }
        // Same reason as [refresh]: the drag callback reads the adapter it belongs to.
        lateinit var adapter: QueueAdapter
        adapter = QueueAdapter(
            onPlay = { },
            onRemove = { },
            onMoved = { from, to ->
                // The adapter has already reordered what is on screen; persist that.
                val visible = currentRows(adapter)
                PlaylistEdit.move(visible.map { it.uri }, from, to)?.let { uris ->
                    val byUri = visible.associateBy { it.uri }
                    save(uris.mapNotNull { byUri[it] })
                    refresh.invoke()
                }
            }
        )
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- play all. The host supplies the action through [onPlayAllRef]; the
        // lambda is read at click time, not captured now, so it can be set afterwards.
        val play = Button(activity).apply {
            text = "Play playlist"
            setOnClickListener {
                val rows = currentRows(adapter)
                if (rows.isEmpty()) {
                    Toast.makeText(activity, "Nothing in this playlist", Toast.LENGTH_SHORT).show()
                } else {
                    onPlayAllRef?.invoke(rows)
                    activity.finish()
                }
            }
        }
        root.addView(play, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(20), dp(4), dp(20), dp(18)) })

        undoButton.setOnClickListener {
            undo.visibility = View.GONE
            refresh.invoke()
        }

        refresh = {
            val rows = tracks()
            adapter.submit(rows, rows.size)
            countView.text = if (rows.isEmpty()) {
                "Empty"
            } else {
                "${rows.size} song${if (rows.size == 1) "" else "s"}"
            }
        }

        // Long-press drag, same machinery as the queue sheet. Rows are built by the
        // adapter, so a tap opens the song's own menu instead of doing nothing.
        list.setOnItemLongClickListener { _, view, position, _ ->
            adapter.startDrag(position)
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            true
        }
        list.setOnTouchListener { _, event ->
            if (!adapter.isDragging) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    list.parent?.requestDisallowInterceptTouchEvent(true)
                    adapter.dragOver(event.y.toInt(), rowHeightPx(list, activity))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    adapter.endDrag()
                    true
                }
                else -> false
            }
        }

        /** Removes one row, keeping the previous list for the undo strip. */
        fun removeWithUndo(track: Track) {
            val before = currentRows(adapter)
            val after = PlaylistEdit.remove(before.map { it.uri }, track.uri) ?: return
            val byUri = before.associateBy { it.uri }
            save(after.mapNotNull { byUri[it] })
            refresh.invoke()
            undoText.text = "Removed \"${track.title}\""
            undo.visibility = View.VISIBLE
            undo.alpha = 0f
            undo.animate().alpha(1f).setDuration(180L).start()
            undoButton.setOnClickListener {
                // Restore the whole previous order rather than appending: a removing
                // mid-list should come back where it was.
                save(before)
                refresh.invoke()
                undo.animate().alpha(0f).setDuration(140L)
                    .withEndAction { undo.visibility = View.GONE }.start()
            }
            undo.removeCallbacks(null)
            undo.postDelayed({
                if (undo.visibility == View.VISIBLE) {
                    undo.animate().alpha(0f).setDuration(160L)
                        .withEndAction { undo.visibility = View.GONE }.start()
                }
            }, UNDO_MS)
        }

        list.setOnItemClickListener { _, _, position, _ ->
            val rows = currentRows(adapter)
            val track = rows.getOrNull(position) ?: return@setOnItemClickListener
            val options = arrayOf("Remove from playlist")
            android.app.AlertDialog.Builder(activity)
                .setTitle(track.title)
                .setItems(options) { _, _ ->
                    removeWithUndo(track)
                }
                .show()
        }

        refresh.invoke()
        val container = android.widget.FrameLayout(activity).apply {
            addView(root, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
        activity.setContentView(container)
        Motion.riseIn(root, riseDp = 8f)
        // Rows are filled after the first layout pass, so the entrance is not lost to
        // a list that was empty when the animation started.
        root.post { refresh.invoke() }
    }

    /** Set by the host screen before [open]; plays the edited list. */
    var onPlayAllRef: ((List<Track>) -> Unit)? = null

    /** Current rows in the adapter, falling back to an empty list before first bind. */
    private fun currentRows(adapter: QueueAdapter): List<Track> =
        (0 until adapter.count).mapNotNull { adapter.getItem(it) }

    private fun rowHeightPx(list: ListView, activity: Activity): Int {
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index)
            if (child.height > 0) return child.height
        }
        return (64 * activity.resources.displayMetrics.density).toInt()
    }

    /** Renames a playlist, refusing an empty or duplicate name. */
    private fun promptRename(activity: Activity, old: String, prefs: Prefs, onDone: (String) -> Unit) {
        val colors = Theme.colors(activity)
        val input = android.widget.EditText(activity).apply {
            setText(old)
            setSelection(old.length)
            background = Theme.rounded(colors.surfaceAlt, 14f * activity.resources.displayMetrics.density, colors.divider)
            setPadding(30, 26, 30, 26)
        }
        android.app.AlertDialog.Builder(activity)
            .setTitle("Rename playlist")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Rename") { _, _ ->
                val name = input.text.toString().trim()
                when {
                    name.isBlank() -> Toast.makeText(activity, "Name cannot be empty", Toast.LENGTH_SHORT).show()
                    name == old -> Unit
                    prefs.playlistNames().any { it.equals(name, ignoreCase = true) } ->
                        Toast.makeText(activity, "\"$name\" already exists", Toast.LENGTH_SHORT).show()
                    else -> {
                        // Copy then delete, so the tracks move with the name.
                        prefs.savePlaylist(name, prefs.playlistTracks(old))
                        prefs.deletePlaylist(old)
                        onDone(name)
                    }
                }
            }
            .show()
    }
}
