package com.lyricssync.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.R
import com.lyricssync.app.art.ArtScanner
import com.lyricssync.app.art.ArtStore
import com.lyricssync.app.art.OnlineArt
import com.lyricssync.app.media.MediaRowMapper
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.util.concurrent.Executors

/**
 * "Album artwork" screen: one pass that fills in every missing cover, plus a
 * per-album list to pick, replace or clear a cover by hand.
 */
object ArtworkSheet {

    fun show(activity: Activity, tracks: List<Track>, onFinished: () -> Unit = {}) {
        val prefs = Prefs(activity)
        val colors = Theme.colors(activity)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.rounded(colors.surface, 0f)
        }

        // Header ------------------------------------------------------------
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Sheets.dp(activity, 20), Sheets.dp(activity, 18), Sheets.dp(activity, 20), 0)
        }
        val titles = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(TextView(activity).apply {
            text = "Album artwork"
            setTextColor(colors.textPrimary)
            textSize = 18f
            paint.isFakeBoldText = true
        })
        val albums = tracks.groupBy { it.albumKey }
        val missing = albums.count { (_, songs) -> !ArtStore.hasArt(activity, songs.first()) }
        val summary = TextView(activity).apply {
            text = "${albums.size} albums · $missing without a cover"
            setTextColor(colors.textSecondary)
            textSize = 12f
        }
        titles.addView(summary)
        header.addView(titles)
        content.addView(header)

        // Actions ------------------------------------------------------------
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Sheets.dp(activity, 20), Sheets.dp(activity, 14), Sheets.dp(activity, 20), 0)
        }
        val scanButton = TextView(activity).apply {
            text = "Find missing covers"
            setTextColor(colors.background)
            textSize = 14f
            gravity = Gravity.CENTER
            background = Theme.rounded(colors.accent, Sheets.dp(activity, 14).toFloat())
            setPadding(0, Sheets.dp(activity, 13), 0, Sheets.dp(activity, 13))
        }
        actions.addView(scanButton)

        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Sheets.dp(activity, 4)
            ).apply { topMargin = Sheets.dp(activity, 10) }
        }
        actions.addView(progress)

        val status = TextView(activity).apply {
            text = "Finds covers in your folders and inside the audio files. Nothing is replaced unless you ask."
            setTextColor(colors.textSecondary)
            textSize = 11.5f
            setPadding(0, Sheets.dp(activity, 10), 0, 0)
        }
        actions.addView(status)

        val onlineSwitch = TextView(activity).apply {
            val on = prefs.onlineArt
            text = (if (on) "✓ " else "○ ") + "Look up covers online when local ones are missing"
            setTextColor(if (on) colors.accent else colors.textSecondary)
            textSize = 12.5f
            setPadding(0, Sheets.dp(activity, 12), 0, 0)
            setOnClickListener {
                prefs.onlineArt = !prefs.onlineArt
                val now = prefs.onlineArt
                text = (if (now) "✓ " else "○ ") + "Look up covers online when local ones are missing"
                setTextColor(if (now) colors.accent else colors.textSecondary)
                if (now) {
                    AlertDialog.Builder(activity)
                        .setTitle("Online artwork")
                        .setMessage(
                            "Covers are looked up by album and artist name on the Cover Art Archive " +
                                "(MusicBrainz) over the internet, and saved on this device.\n\n" +
                                "This is the only feature that uses the network. Turn it off to stay fully offline."
                        )
                        .setPositiveButton("Got it", null)
                        .show()
                }
            }
        }
        actions.addView(onlineSwitch)
        content.addView(actions)

        // Per-album list -----------------------------------------------------
        val list = ListView(activity).apply {
            divider = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = Sheets.dp(activity, 12) }
        }
        content.addView(list)

        lateinit var adapter: AlbumArtAdapter
        fun refresh() {
            val grouped = tracks.groupBy { it.albumKey }
            adapter.submit(grouped.entries.map { it.key to it.value })
            val nowMissing = grouped.count { (_, songs) -> !ArtStore.hasArt(activity, songs.first()) }
            summary.text = "${grouped.size} albums · $nowMissing without a cover"
            onFinished()
        }

        adapter = AlbumArtAdapter(
            activity,
            albums.entries.map { it.key to it.value },
            onAlbum = { key, songs -> pickCover(activity, key, songs) { refresh() } }
        )
        list.adapter = adapter

        scanButton.setOnClickListener {
            scanButton.isEnabled = false
            scanButton.alpha = 0.6f
            progress.visibility = View.VISIBLE
            status.text = "Scanning your folders…"
            val worker = Executors.newSingleThreadExecutor()
            worker.execute {
                val result = ArtScanner.autoAssignLocal(activity, tracks) { done, total ->
                    val percent = if (total == 0) 100 else done * 100 / total
                    activity.runOnUiThread { progress.progress = percent }
                }
                val onlineFilled = mutableListOf<String>()
                if (prefs.onlineArt) {
                    val grouped = tracks.groupBy { it.albumKey }
                    val todo = grouped.filter { (key, songs) ->
                        ArtStore.assignedFile(activity, key) == null && !ArtStore.hasArt(activity, songs.first())
                    }
                    todo.entries.forEachIndexed { index, (key, songs) ->
                        activity.runOnUiThread {
                            status.text = "Looking up ${songs.first().album}…"
                            progress.progress = (index * 100) / todo.size.coerceAtLeast(1)
                        }
                        val bytes = OnlineArt.fetchCover(songs.first().album, songs.first().subtitle)
                        if (bytes != null && OnlineArt.saveCover(activity, key, bytes)) {
                            onlineFilled += songs.first().album
                        }
                        Thread.sleep(1100) // be polite to the public API
                    }
                }
                Artwork.clearMemory()
                activity.runOnUiThread {
                    worker.shutdown()
                    progress.visibility = View.GONE
                    scanButton.isEnabled = true
                    scanButton.alpha = 1f
                    status.text = buildString {
                        append(result.message)
                        if (onlineFilled.isNotEmpty()) {
                            append(" · ${onlineFilled.size} from the internet")
                        }
                    }
                    refresh()
                    list.invalidateViews()
                }
            }
        }

        Sheets.show(activity, content, 0.86f)
    }

    /** Choose a specific image for an album (system picker). */
    fun pickCover(activity: Activity, albumKey: String, songs: List<Track>, onDone: () -> Unit) {
        val track = songs.first()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(track.album)
            .setItems(arrayOf("Choose image…", "Clear cover", "Use art from audio file")) { _, index ->
                when (index) {
                    0 -> {
                        pendingAlbum = albumKey
                        pendingCallback = onDone
                        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            type = "image/*"
                        }
                        runCatching { activity.startActivityForResult(intent, REQ_PICK) }
                    }
                    1 -> {
                        ArtStore.clear(activity, albumKey)
                        Artwork.clearMemory()
                        onDone()
                        toast(activity, "Cover cleared")
                    }
                    2 -> {
                        val embedded = songs.firstNotNullOfOrNull { ArtStore.embeddedPicture(activity, it) }
                        if (embedded == null) {
                            toast(activity, "No picture inside these files")
                        } else {
                            ArtStore.store(activity, albumKey, embedded)
                            Artwork.clearMemory()
                            onDone()
                            toast(activity, "Cover taken from the audio file")
                        }
                    }
                }
            }
        dialog.show()
    }

    const val REQ_PICK = 4001

    private var pendingAlbum: String? = null
    private var pendingCallback: (() -> Unit)? = null

    /** Called from the activity's onActivityResult for [REQ_PICK]. */
    fun handlePicked(context: Context, data: android.content.Intent?): Boolean {
        val uri = data?.data ?: return false
        val key = pendingAlbum ?: return false
        val bitmap: Bitmap? = runCatching {
            context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        if (bitmap == null) {
            Toast.makeText(context, "Could not read that image", Toast.LENGTH_SHORT).show()
            return false
        }
        ArtStore.store(context, key, bitmap)
        Artwork.clearMemory()
        pendingCallback?.invoke()
        pendingAlbum = null
        pendingCallback = null
        Toast.makeText(context, "Cover updated", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ adapter

    private class AlbumArtAdapter(
        private val activity: Activity,
        entries: List<Pair<String, List<Track>>>,
        private val onAlbum: (String, List<Track>) -> Unit
    ) : android.widget.BaseAdapter() {

        private val rows = ArrayList<Pair<String, List<Track>>>()
        private val cache = HashMap<String, Bitmap?>()

        init {
            rows += entries
        }

        fun submit(entries: List<Pair<String, List<Track>>>) {
            rows.clear()
            rows += entries
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Pair<String, List<Track>> = rows[position]
        override fun getItemId(position: Int): Long = rows[position].first.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup?): View {
            val view = convertView ?: android.view.LayoutInflater.from(activity)
                .inflate(R.layout.item_track, parent, false)
            val (key, songs) = rows[position]
            val track = songs.first()
            val colors = Theme.colors(activity)

            view.findViewById<TextView>(R.id.trackTitle).text = track.album
            view.findViewById<TextView>(R.id.trackTitle).setTextColor(colors.textPrimary)
            val art = ArtStore.hasArt(activity, track)
            view.findViewById<TextView>(R.id.trackSubtitle).text = buildString {
                append(track.subtitle)
                append(" · ")
                append(if (art) "cover set" else "no cover")
            }
            view.findViewById<TextView>(R.id.trackDuration).text = "${songs.size}"
            view.findViewById<View>(R.id.trackBadge).visibility = View.GONE
            view.findViewById<View>(R.id.trackMore).visibility = View.GONE

            val image = view.findViewById<ImageView>(R.id.trackArt)
            val cached = cache[key]
            image.setImageBitmap(cached)
            if (cached == null) {
                Artwork.load(activity, track, 160) { bitmap ->
                    cache[key] = bitmap
                    image.setImageBitmap(bitmap)
                }
            }
            view.setOnClickListener { onAlbum(key, songs) }
            return view
        }
    }
}
