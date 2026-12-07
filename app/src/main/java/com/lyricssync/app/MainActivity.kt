package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import java.io.File

class MainActivity : Activity() {

    private lateinit var store: LyricsStore
    private lateinit var adapter: SongAdapter
    private lateinit var playback: PlaybackEngine

    private lateinit var listView: ListView
    private lateinit var emptyView: TextView
    private lateinit var libraryRoot: View
    private lateinit var syncRoot: View
    private lateinit var syncView: SyncView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var playButton: Button
    private lateinit var clockView: TextView
    private lateinit var seekBar: SeekBar

    private var current: Song? = null
    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var scrubbing = false

    /** Activity-for-result plumbing kept on the framework API so the app needs no libraries. */
    private companion object {
        const val REQ_IMPORT = 1001
        const val REQ_EXPORT = 1002
        const val REQ_AUDIO = 1003
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = LyricsStore.library(filesDir)

        bindViews()
        playback = PlaybackEngine(::onTick)
        setupLibrary()
        setupTransport()
        showLibrary()
        if (savedInstanceState == null) seedDemoIfEmpty()
    }

    private fun bindViews() {
        listView = findViewById(R.id.songList)
        emptyView = findViewById(R.id.emptyLibrary)
        libraryRoot = findViewById(R.id.libraryRoot)
        syncRoot = findViewById(R.id.syncRoot)
        syncView = findViewById(R.id.syncView)
        titleView = findViewById(R.id.syncTitle)
        subtitleView = findViewById(R.id.syncSubtitle)
        playButton = findViewById(R.id.btnPlay)
        clockView = findViewById(R.id.clockText)
        seekBar = findViewById(R.id.seekBar)
        findViewById<Button>(R.id.btnNewSong).setOnClickListener { showSongDialog(null) }
        findViewById<Button>(R.id.btnBack).setOnClickListener { showLibrary() }
    }

    // ---------------------------------------------------------------- library

    private fun setupLibrary() {
        adapter = SongAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ -> openSong(adapter.getItem(position)) }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            confirmDelete(adapter.getItem(position))
            true
        }
    }

    private fun showLibrary() {
        playback.pause()
        syncRoot.visibility = View.GONE
        libraryRoot.visibility = View.VISIBLE
        refreshLibrary()
    }

    private fun refreshLibrary() {
        adapter.submit(store.songs())
        val isEmpty = adapter.count == 0
        emptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
        listView.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun seedDemoIfEmpty() {
        if (store.songs().isNotEmpty()) return
        val demo = """
            [ti:Golden Hour]
            [ar:Lyrics Sync demo]
            [by:demo]
            [00:02.000]The city hums a low and steady note
            [00:07.000]Streetlights blink like punctuation marks
            [00:12.500]I keep the chorus folded in my coat
            [00:18.000]And trade my silence for a sky of sparks
            [00:24.000]Every line gets a second of its own
            [00:30.000]Every word a place to land
            [00:36.500]Turn the volume up and let it be known
            [00:42.000]We are learning how to understand
        """.trimIndent()
        store.create("Golden Hour", "Demo track", demo)
        refreshLibrary()
    }

    private fun confirmDelete(song: Song) {
        AlertDialog.Builder(this)
            .setTitle(song.title)
            .setMessage("Delete this song and its lyrics?")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.delete(song.id)
                refreshLibrary()
                toast("Deleted ${song.title}")
            }
            .show()
    }

    private fun showSongDialog(existing: Song?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_song, null)
        val title = view.findViewById<EditText>(R.id.inputTitle)
        val artist = view.findViewById<EditText>(R.id.inputArtist)
        val lyrics = view.findViewById<EditText>(R.id.inputLyrics)
        if (existing != null) {
            title.setText(existing.title)
            artist.setText(existing.artist)
            lyrics.setText(existing.lrc)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.new_song else R.string.edit_lyrics)
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = title.text.toString().trim()
                if (name.isEmpty()) {
                    title.error = "Please add a title"
                    return@setOnClickListener
                }
                val body = lyrics.text.toString()
                val saved = if (existing == null) {
                    store.create(name, artist.text.toString().trim(), body)
                } else {
                    val doc = Lrc.parse(body)
                    doc.tags["ti"] = name
                    if (artist.text.toString().isNotBlank()) doc.tags["ar"] = artist.text.toString().trim()
                    store.save(existing.copy(title = name, lrc = Lrc.format(doc)))
                }
                dialog.dismiss()
                refreshLibrary()
                if (existing != null && current?.id == existing.id) openSong(saved) else if (existing == null) openSong(saved)
            }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
    }

    // ------------------------------------------------------------------- sync

    private fun openSong(song: Song) {
        current = song
        playback.pause()
        playback.load(store.audioFile(song))
        lines = song.document.sorted().lines
        activeIndex = -1
        syncView.setLines(lines)
        titleView.text = song.title
        subtitleView.text = buildString {
            append(song.artist.ifBlank { "Unknown artist" })
            append("  ·  ")
            append("${lines.count { it.isTimed }}/${lines.size} stamped")
        }
        libraryRoot.visibility = View.GONE
        syncRoot.visibility = View.VISIBLE
        seekBar.max = playback.durationMs.toInt().coerceAtLeast(1)
        seekBar.progress = 0
        clockView.text = Lrc.clockFine(0)
        playButton.text = getString(R.string.play)
        syncView.setProgress(0f)
        syncView.focusLine(-1, smooth = false)
    }

    private fun setupTransport() {
        playButton.setOnClickListener {
            playback.toggle()
            playButton.text = getString(if (playback.isPlaying) R.string.pause else R.string.play)
        }
        findViewById<Button>(R.id.btnStamp).setOnClickListener { stampCurrentLine() }
        findViewById<Button>(R.id.btnBack100).setOnClickListener { playback.nudge(-100) }
        findViewById<Button>(R.id.btnFwd100).setOnClickListener { playback.nudge(100) }
        findViewById<Button>(R.id.btnEditLyrics).setOnClickListener { current?.let { showSongDialog(it) } }
        findViewById<Button>(R.id.btnImport).setOnClickListener { launchImport() }
        findViewById<Button>(R.id.btnAudio).setOnClickListener { launchAudioPicker() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { current?.let { exportSong(it) } }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    playback.seekTo(progress.toLong())
                    syncView.focusLine(Lrc.indexAt(lines, progress.toLong()), smooth = false)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                scrubbing = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
            }
        })

        syncView.onLineTapped = { index ->
            val line = lines.getOrNull(index)
            if (line != null && line.isTimed) playback.seekTo(line.startMs)
            showLineDialog(index)
        }
        // Long-pressing a line stamps it with the current clock, so the button
        // is not the only way in.
        syncView.onLineLongPressed = label@ { index ->
            val song = current ?: return@label
            val line = lines.getOrNull(index) ?: return@label
            if (line.isTimed) {
                showLineDialog(index)
            } else {
                val updated = lines.toMutableList()
                updated[index] = line.copy(startMs = playback.positionMs())
                persist(song, updated)
                toast("Stamped line ${index + 1}")
            }
        }
    }

    private fun onTick(positionMs: Long, durationMs: Long, playing: Boolean) {
        if (scrubbing) return
        clockView.text = Lrc.clockFine(positionMs)
        seekBar.max = durationMs.toInt().coerceAtLeast(1)
        seekBar.progress = positionMs.toInt()
        syncView.setProgress(if (durationMs > 0) positionMs.toFloat() / durationMs else 0f)
        val index = Lrc.indexAt(lines, positionMs)
        if (index != activeIndex) {
            activeIndex = index
            syncView.focusLine(index)
        }
        playButton.text = getString(if (playback.isPlaying) R.string.pause else R.string.play)
    }

    /** Stamps the first line at or after the playhead that has no timestamp yet. */
    private fun stampCurrentLine() {
        val song = current ?: return
        val position = playback.positionMs()
        val candidates = lines.withIndex().filter { !it.value.isTimed }
        val target = candidates.firstOrNull()
        if (target == null) {
            toast("Every line is already stamped")
            return
        }
        val updated = lines.toMutableList()
        updated[target.index] = target.value.copy(startMs = position)
        persist(song, updated)
        toast("Stamped \"${target.value.text.take(28)}\"")
    }

    private fun showLineDialog(index: Int) {
        val song = current ?: return
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_tap_line, null)
        val text = view.findViewById<TextView>(R.id.dialogLineText)
        val stamp = view.findViewById<TextView>(R.id.dialogLineStamp)
        val line = lines[index]
        text.text = line.text
        fun render() {
            stamp.text = "Starts at ${Lrc.clockFine(lines[index].startMs)}\nTap ±10 ms to correct the timing."
        }
        render()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Line ${index + 1}")
            .setView(view)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton("Restamp") { _, _ ->
                val updated = lines.toMutableList()
                updated[index] = updated[index].copy(startMs = playback.positionMs())
                persist(song, updated)
            }
            .setPositiveButton(R.string.save, null)
            .create()
        view.findViewById<Button>(R.id.btnDialogFine).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = (updated[index].startMs - 10).coerceAtLeast(0))
            persist(song, updated, quiet = true)
            render()
        }
        view.findViewById<Button>(R.id.btnDialogPlus).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = updated[index].startMs + 10)
            persist(song, updated, quiet = true)
            render()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { dialog.dismiss() }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_card)
    }

    private fun persist(song: Song, updated: List<LyricLine>, quiet: Boolean = false) {
        val doc = song.document
        doc.lines.clear()
        doc.lines.addAll(updated)
        doc.tags["updated"] = System.currentTimeMillis().toString()
        val saved = store.save(song.copy(lrc = Lrc.format(doc)))
        current = saved
        lines = updated.sortedBy { if (it.isTimed) it.startMs else Long.MAX_VALUE }
        syncView.setLines(lines)
        activeIndex = Lrc.indexAt(lines, playback.positionMs())
        syncView.focusLine(activeIndex, smooth = false)
        subtitleView.text = buildString {
            append(song.artist.ifBlank { "Unknown artist" })
            append("  ·  ")
            append("${lines.count { it.isTimed }}/${lines.size} stamped")
        }
        if (!quiet) refreshLibrary()
    }

    // ------------------------------------------------------------ import/export

    private fun launchImport() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/octet-stream", "text/*"))
        }
        runCatching { startActivityForResult(intent, REQ_IMPORT) }
            .onFailure { toast("No file manager available") }
    }

    private fun launchAudioPicker() {
        if (current == null) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        runCatching { startActivityForResult(intent, REQ_AUDIO) }
            .onFailure { toast("No file manager available") }
    }

    @Deprecated("Framework activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_IMPORT -> importLrc(uri)
            REQ_EXPORT -> exportLrc(uri)
            REQ_AUDIO -> attachAudio(uri)
        }
    }

    /** Copies the picked audio into the song folder so playback survives reboots. */
    private fun attachAudio(uri: Uri) {
        val song = current ?: return
        val copied = runCatching {
            val name = displayName(uri) ?: "track.mp3"
            val target = File(cacheDir, name)
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching null
            target
        }.getOrNull()
        if (copied == null) {
            toast("Could not read that audio file")
            return
        }
        val saved = store.attachAudio(song, copied)
        copied.delete()
        openSong(saved)
        refreshLibrary()
        toast("Audio attached: ${saved.audioName}")
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()

    private fun importLrc(uri: Uri) {
        val song = current ?: return
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            toast("Could not read that file")
            return
        }
        val doc = Lrc.parse(text)
        if (doc.tags["ti"].isNullOrBlank()) doc.tags["ti"] = song.title
        val saved = store.save(song.copy(lrc = Lrc.format(doc)))
        openSong(saved)
        refreshLibrary()
        toast("Imported ${doc.lines.size} lines")
    }

    private fun exportSong(song: Song) {
        val safe = song.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "lyrics" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "$safe.lrc")
        }
        runCatching { startActivityForResult(intent, REQ_EXPORT) }
            .onFailure { toast("No file manager available") }
    }

    private fun exportLrc(uri: Uri) {
        val song = current ?: return
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(song.lrc) }
        }.onSuccess { toast("Exported ${song.title}.lrc") }
            .onFailure { toast("Export failed") }
    }

    // ------------------------------------------------------------------ system

    override fun onPause() {
        super.onPause()
        playback.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        playback.release()
    }

    @Deprecated("Predictive back is disabled in the manifest, so this stays the back entry point.")
    override fun onBackPressed() {
        if (syncRoot.visibility == View.VISIBLE) showLibrary() else super.onBackPressed()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ----------------------------------------------------------------- adapter

    private inner class SongAdapter : BaseAdapter() {
        private val items = ArrayList<Song>()

        fun submit(newItems: List<Song>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Song = items[position]
        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: LayoutInflater.from(parent?.context)
                .inflate(R.layout.item_song, parent, false)
            val song = items[position]
            view.findViewById<TextView>(R.id.songTitle).text = song.title
            val stamped = song.timedCount
            val total = song.lineCount
            view.findViewById<TextView>(R.id.songMeta).text = buildString {
                append(song.artist.ifBlank { "Unknown artist" })
                append("  ·  ")
                append("$stamped/$total stamped")
                if (song.audioName != null) append("  ·  audio")
            }
            val badge = view.findViewById<TextView>(R.id.songBadge)
            badge.text = when {
                total == 0 -> "no lyrics"
                stamped == total -> "ready"
                stamped == 0 -> "draft"
                else -> "syncing"
            }
            return view
        }
    }
}
