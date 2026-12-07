package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.Sheets
import com.lyricssync.app.ui.Theme
import java.io.File

/**
 * The lyric sheet, now attached to the real music player: it follows whichever
 * song is playing, saves an `.lrc` next to the audio file (and in the app's own
 * store), and falls back to a virtual clock when a song has no audio.
 */
class LyricsActivity : Activity(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var store: LyricsStore
    private lateinit var prefs: Prefs
    private lateinit var syncView: SyncView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var playButton: Button
    private lateinit var clockView: TextView
    private lateinit var seekBar: SeekBar

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var scrubbing = false
    private var editing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_sync)
        player = PlayerController.get(this)
        store = LyricsStore.library(filesDir)
        prefs = Prefs(this)
        player.addListener(this)
        Theme.apply(this)
        bind()
        loadForCurrent()
    }

    private fun bind() {
        syncView = findViewById(R.id.syncView)
        titleView = findViewById(R.id.syncTitle)
        subtitleView = findViewById(R.id.syncSubtitle)
        playButton = findViewById(R.id.btnPlay)
        clockView = findViewById(R.id.clockText)
        seekBar = findViewById(R.id.seekBar)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        playButton.setOnClickListener { player.toggle() }
        findViewById<View>(R.id.btnStamp).setOnClickListener { stampNextLine() }
        findViewById<View>(R.id.btnBack100).setOnClickListener { player.nudge(-100) }
        findViewById<View>(R.id.btnFwd100).setOnClickListener { player.nudge(100) }
        findViewById<View>(R.id.btnEditLyrics).setOnClickListener { editFullSheet() }
        findViewById<View>(R.id.btnImport).setOnClickListener {
            runCatching { startActivityForResult(pickLrc(), REQ_IMPORT) }
                .onFailure { toast("No file manager available") }
        }
        findViewById<View>(R.id.btnExport).setOnClickListener { exportLrc() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    player.seekTo(progress.toLong())
                    syncView.focusLine(Lrc.indexAt(lines, progress.toLong()), smooth = false)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) { scrubbing = true }
            override fun onStopTrackingTouch(bar: SeekBar) { scrubbing = false }
        })

        syncView.onLineTapped = tap@ { index ->
            val line = lines.getOrNull(index) ?: return@tap
            if (line.isTimed) player.seekTo(line.startMs)
            showLineEditor(index)
        }
        syncView.onLineLongPressed = press@ { index ->
            val line = lines.getOrNull(index) ?: return@press
            if (!line.isTimed) {
                val updated = lines.toMutableList()
                updated[index] = line.copy(startMs = player.positionMs)
                persist(updated)
                toast("Stamped line ${index + 1}")
            } else {
                showLineEditor(index)
            }
        }
    }

    // ---------------------------------------------------------------- content

    private fun loadForCurrent() {
        val track = player.current()
        if (track == null) {
            titleView.text = "No song playing"
            subtitleView.text = "Play a song to sync its lyrics"
            lines = emptyList()
            syncView.setLines(emptyList())
            return
        }
        titleView.text = track.title
        lines = loadLyrics(track)
        activeIndex = -1
        syncView.setLines(lines)
        renderCounts(track)
        onTick(player.positionMs, player.durationMs, player.isPlaying)
    }

    /** Lyrics come from a sibling .lrc, the app's store, or an empty sheet. */
    private fun loadLyrics(track: com.lyricssync.app.media.Track): List<LyricLine> {
        MediaRepository.siblingLrc(track.folder)?.let { file ->
            runCatching { return Lrc.parse(file.readText()).sorted().lines }
        }
        val stored = store.song(idFor(track))
        if (stored != null && stored.lrc.isNotBlank()) {
            return Lrc.parse(stored.lrc).sorted().lines
        }
        return emptyList()
    }

    private fun renderCounts(track: com.lyricssync.app.media.Track) {
        val stamped = lines.count { it.isTimed }
        subtitleView.text = buildString {
            append(track.subtitle)
            append("  ·  ")
            append("$stamped/${lines.size} lines stamped")
        }
    }

    private fun idFor(track: com.lyricssync.app.media.Track): String =
        "track-" + track.uri.hashCode().toUInt().toString(16)

    // ---------------------------------------------------------------- editing

    private fun stampNextLine() {
        val track = player.current() ?: return
        if (lines.isEmpty()) {
            toast("Add lyrics first")
            editFullSheet()
            return
        }
        val index = lines.indexOfFirst { !it.isTimed }
        if (index < 0) {
            toast("Every line is already stamped")
            return
        }
        val updated = lines.toMutableList()
        updated[index] = updated[index].copy(startMs = player.positionMs)
        persist(updated)
        toast("Stamped line ${index + 1}")
        renderCounts(track)
    }

    private fun showLineEditor(index: Int) {
        val content = LayoutInflater.from(this).inflate(R.layout.sheet_line_editor, null)
        val title = content.findViewById<TextView>(R.id.lineEdTitle)
        val text = content.findViewById<TextView>(R.id.lineEdText)
        val stamp = content.findViewById<TextView>(R.id.lineEdStamp)
        title.text = "Line ${index + 1}"
        fun render() {
            val line = lines.getOrNull(index) ?: return
            text.text = line.text
            stamp.text = if (line.isTimed) {
                "Starts at ${Lrc.clockFine(line.startMs)} · tap ±10 ms to nudge"
            } else {
                "Not stamped yet"
            }
        }
        render()
        content.findViewById<View>(R.id.lineEdMinus).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = (updated[index].startMs - 10).coerceAtLeast(0))
            persist(updated)
            render()
        }
        content.findViewById<View>(R.id.lineEdPlus).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = updated[index].startMs + 10)
            persist(updated)
            render()
        }
        content.findViewById<View>(R.id.lineEdRestamp).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = player.positionMs)
            persist(updated)
            render()
        }
        Sheets.show(this, content, 0.58f)
    }

    private fun editFullSheet() {
        val content = LayoutInflater.from(this).inflate(R.layout.dialog_song, null)
        val title = content.findViewById<EditText>(R.id.inputTitle)
        val artist = content.findViewById<EditText>(R.id.inputArtist)
        val lyrics = content.findViewById<EditText>(R.id.inputLyrics)
        val track = player.current()
        title.setText(track?.title.orEmpty())
        artist.setText(track?.subtitle.orEmpty())
        lyrics.setText(Lrc.format(com.lyricssync.app.lrc.LrcDocument().apply { lines.addAll(lines) }))
        val container = FrameLayout(this).apply {
            setPadding(Sheets.dp(this@LyricsActivity, 20), Sheets.dp(this@LyricsActivity, 8),
                Sheets.dp(this@LyricsActivity, 20), 0)
            addView(content)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Lyrics for ${track?.title ?: "song"}")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val parsed = Lrc.parse(lyrics.text.toString()).sorted().lines
                if (parsed.isEmpty()) {
                    toast("Add at least one line")
                    return@setOnClickListener
                }
                lines = parsed
                syncView.setLines(lines)
                saveAll()
                renderCounts(track ?: return@setOnClickListener)
                dialog.dismiss()
                editing = !editing
            }
        }
        dialog.show()
    }

    // ----------------------------------------------------------------- saving

    private fun persist(updated: List<LyricLine>) {
        lines = updated.sortedWith(compareBy({ if (it.isTimed) 0 else 1 }, { if (it.isTimed) it.startMs else Long.MAX_VALUE }))
        syncView.setLines(lines)
        activeIndex = Lrc.indexAt(lines, player.positionMs)
        syncView.focusLine(activeIndex, smooth = false)
        saveAll(quiet = true)
    }

    /** Writes the .lrc beside the audio file when possible, plus the app store copy. */
    private fun saveAll(quiet: Boolean = false) {
        val track = player.current() ?: return
        val doc = com.lyricssync.app.lrc.LrcDocument()
        doc.lines.addAll(lines)
        doc.tags["ti"] = track.title
        doc.tags["ar"] = track.subtitle
        doc.tags["by"] = "Lyrics Sync"
        val text = Lrc.format(doc)

        store.song(idFor(track))?.let { store.save(it.copy(lrc = text)) }
            ?: store.save(
                com.lyricssync.app.Song(
                    id = idFor(track),
                    title = track.title,
                    artist = track.subtitle,
                    audioName = track.title,
                    lrc = text
                )
            )

        val neighbour = siblingPath(track.folder)
        if (neighbour != null) {
            runCatching { neighborFile(neighbour).writeText(text) }
        }
        if (!quiet) toast("Lyrics saved")
    }

    private fun siblingPath(folder: String): String? {
        val audio = File(folder)
        return if (audio.exists()) audio.parent else null
    }

    private fun neighborFile(parent: String): File {
        val track = player.current()!!
        val audio = File(track.folder)
        val base = audio.name.substringBeforeLast('.')
        return File(parent, "$base.lrc")
    }

    private fun exportLrc() {
        val track = player.current() ?: return
        val doc = com.lyricssync.app.lrc.LrcDocument()
        doc.lines.addAll(lines)
        doc.tags["ti"] = track.title
        doc.tags["ar"] = track.subtitle
        val name = track.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "lyrics" }
        pendingExport = Lrc.format(doc)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "$name.lrc")
        }
        runCatching { startActivityForResult(intent, REQ_EXPORT) }
            .onFailure { toast("No file manager available") }
    }

    private var pendingExport: String? = null

    private fun pickLrc(): Intent = Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            REQ_IMPORT -> {
                val text = runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (text.isNullOrBlank()) {
                    toast("Could not read that file")
                    return
                }
                lines = Lrc.parse(text).sorted().lines
                syncView.setLines(lines)
                saveAll()
                player.current()?.let { renderCounts(it) }
                toast("Imported ${lines.size} lines")
            }
            REQ_EXPORT -> {
                val text = pendingExport
                if (text != null) {
                    runCatching {
                        contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) }
                    }.onSuccess { toast("Exported .lrc") }
                        .onFailure { toast("Export failed") }
                }
            }
        }
    }

    // --------------------------------------------------------------- listener

    override fun onTrackChanged(track: com.lyricssync.app.media.Track?) = loadForCurrent()

    override fun onStateChanged(playing: Boolean) {
        playButton.text = getString(if (playing) R.string.pause else R.string.play)
    }

    override fun onProgress(positionMs: Long, durationMs: Long) = onTick(positionMs, durationMs, player.isPlaying)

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
        playButton.text = getString(if (playing) R.string.pause else R.string.play)
    }

    override fun onDestroy() {
        super.onDestroy()
        player.removeListener(this)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val REQ_IMPORT = 3001
        const val REQ_EXPORT = 3002
    }
}
