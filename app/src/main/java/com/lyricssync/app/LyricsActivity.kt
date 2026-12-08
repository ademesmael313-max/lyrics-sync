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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LrcDocument
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricsFinder
import com.lyricssync.app.lrc.LyricsSync
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.LyricOptionsSheet
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.player.RepeatMode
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
    private lateinit var syncView: com.lyricssync.app.ui.SpotifyLyricsView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var playButton: ImageButton
    private lateinit var clockView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var artView: ImageView
    private lateinit var durationView: TextView

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var scrubbing = false
    private var editing = false
    private var source = ""
    private var fetching = false

    /** True while [lines] carry estimated times, so they are never written to a user's own `.lrc`. */
    private var timingsEstimated = false
    private var backdropKey: String? = null
    private var firstBackdrop = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.screen_sync)
        player = PlayerController.get(this)
        store = LyricsStore.library(filesDir)
        prefs = Prefs(this)
        player.addListener(this)
        Theme.apply(this)
        bind()
        Theme.enter(this, findViewById(R.id.syncRootLayout), delayMs = 0L, riseDp = 0f)
        Theme.pressable(findViewById(R.id.btnPlay), 0.9f)
        Theme.pressable(findViewById(R.id.btnLyricOptions), 0.86f)
        listOf(R.id.btnBack, R.id.btnFloating, R.id.btnShuffle, R.id.btnRepeat)
            .forEach { Theme.pressable(findViewById(it), 0.86f) }
        // The transport panel rises in after the lyric, so the sheet settles.
        val panel = findViewById<View>(R.id.syncView).parent as? android.view.ViewGroup
        findViewById<View>(R.id.seekBar).let { bar ->
            val card = bar.parent as? View
            card?.alpha = 0f
            card?.translationY = 36f * resources.displayMetrics.density
            card?.animate()?.alpha(1f)?.translationY(0f)
                ?.setStartDelay(90L)?.setDuration(320L)
                ?.setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))?.start()
        }
        syncView.scale = prefs.lyricScale
        applyBackdrop()
        renderControls()
        loadForCurrent()
        if (intent?.getBooleanExtra(EXTRA_FIND, false) == true) fetchOnline(manual = true)
        if (intent?.getBooleanExtra(EXTRA_EDIT, false) == true) editFullSheet()
    }

    /** Shows/hides the floating bar that turns a selection into a story card. */
    private fun renderQuoteBar(indexes: List<Int>) {
        val bar = findViewById<View>(R.id.quoteBar) ?: return
        val count = findViewById<TextView>(R.id.quoteCount)
        if (indexes.isEmpty()) {
            bar.animate().alpha(0f).translationY(24f * resources.displayMetrics.density)
                .setDuration(160L)
                .withEndAction { bar.visibility = View.GONE }
                .start()
            return
        }
        count.text = if (indexes.size == 1) "1 line selected" else "${indexes.size} lines selected"
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.translationY = 24f * resources.displayMetrics.density
            bar.animate().alpha(1f).translationY(0f).setDuration(200L).start()
        }
        bar.findViewById<View>(R.id.quoteClear).setOnClickListener { syncView.clearSelection() }
        bar.findViewById<View>(R.id.quoteCreate).setOnClickListener {
            val texts = syncView.selectedTexts()
            if (texts.isEmpty()) {
                toast("Pick at least one lyric line")
            } else {
                com.lyricssync.app.quote.QuoteStudioSheet.show(this, texts, player.current())
            }
        }
    }

    private fun bind() {
        syncView = findViewById(R.id.syncView)
        titleView = findViewById(R.id.syncTitle)
        subtitleView = findViewById(R.id.syncSubtitle)
        playButton = findViewById<ImageButton>(R.id.btnPlay)
        clockView = findViewById(R.id.clockText)
        seekBar = findViewById(R.id.seekBar)
        artView = findViewById(R.id.syncArt)
        durationView = findViewById(R.id.syncDuration)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        playButton.setOnClickListener { player.toggle() }
        findViewById<View>(R.id.btnStamp).setOnClickListener { stampNextLine() }
        // ± buttons become the user's own step, and the labels say so.
        val step = prefs.skipSeconds
        findViewById<Button>(R.id.btnBack100).text = "-${step}s"
        findViewById<Button>(R.id.btnFwd100).text = "+${step}s"
        findViewById<View>(R.id.btnBack100).setOnClickListener { player.nudge(-step * 1000L) }
        findViewById<View>(R.id.btnFwd100).setOnClickListener { player.nudge(step * 1000L) }
        findViewById<View>(R.id.btnEditLyrics).setOnClickListener { editFullSheet() }
        findViewById<View>(R.id.btnImport).setOnClickListener {
            runCatching { startActivityForResult(pickLrc(), REQ_IMPORT) }
                .onFailure { toast("No file manager available") }
        }
        findViewById<View>(R.id.btnExport).setOnClickListener { exportLrc() }
        findViewById<View>(R.id.btnFind).setOnClickListener { fetchOnline(manual = true) }
        findViewById<View>(R.id.btnPrev).setOnClickListener { player.previous() }
        findViewById<View>(R.id.btnNext).setOnClickListener { player.next() }
        findViewById<View>(R.id.btnShuffle).setOnClickListener {
            val on = player.toggleShuffle()
            toast(if (on) "Shuffle on" else "Shuffle off")
            renderControls()
        }
        findViewById<View>(R.id.btnRepeat).setOnClickListener {
            val mode = player.cycleRepeat()
            toast(
                when (mode) {
                    RepeatMode.OFF -> "Repeat off"
                    RepeatMode.ALL -> "Repeat queue"
                    RepeatMode.ONE -> "Repeat song"
                }
            )
            renderControls()
        }
        findViewById<View>(R.id.btnLyricOptions).setOnClickListener { showOptions() }
        findViewById<View>(R.id.btnFloating).setOnClickListener {
            val on = LyricPopupService.toggle(this)
            toast(if (on) "Floating lyrics on" else "Floating lyrics off")
            if (on && !hasOverlayPermission()) askOverlayPermission()
            renderControls()
        }
        findViewById<View>(R.id.btnPopup).setOnClickListener {
            val on = LyricPopupService.toggle(this)
            toast(if (on) "Floating lyrics on" else "Floating lyrics off")
            if (on && !hasOverlayPermission()) askOverlayPermission()
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    player.seekTo(progress.toLong())
                    syncView.jumpTo(Lrc.indexAt(lines, progress.toLong()))
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) { scrubbing = true }
            override fun onStopTrackingTouch(bar: SeekBar) { scrubbing = false }
        })

        // Spotify behaviour: a tap seeks, a long-press edits the line.
        syncView.onSeekTo = seek@{ timeMs ->
            if (timeMs >= 0L) {
                player.seekTo(timeMs)
                syncView.jumpTo(Lrc.indexAt(lines, timeMs))
            }
        }
        // Long-press now starts a quote selection (1–4 lines) instead of
        // re-stamping: the stamp button covers that job, the card does not.
        syncView.accentColor = Theme.colors(this).accent
        syncView.onSelectionChanged = { indexes -> renderQuoteBar(indexes) }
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
        titleView.text = prefs.displayTitle(track.uri, track.title)
        val loaded = loadLyrics(track)
        lines = loaded.first
        source = loaded.second
        activeIndex = -1
        syncView.setLines(lines)
        renderCounts(track)
        Artwork.load(this, track, 240) { bitmap -> if (bitmap != null) artView.setImageBitmap(bitmap) }
        renderControls()
        onTick(player.positionMs, player.durationMs, player.isPlaying)
        // No local lyrics at all: fetch automatically when the user opted in.
        if (lines.isEmpty() && prefs.onlineLyrics) fetchOnline(manual = false)
    }

    /**
     * Lyrics come from a sibling .lrc, the app's store (which also caches online
     * results), the bundled demo text, or an empty sheet. Whatever comes back is
     * made playhead-ready first, and the second value is the provenance label.
     */
    private fun loadLyrics(track: com.lyricssync.app.media.Track): Pair<List<LyricLine>, String> {
        val stored = store.song(idFor(track))
        val loaded: Pair<List<LyricLine>, String> = run {
            MediaRepository.siblingLrc(track.folder)?.let { file ->
                val parsed = runCatching { Lrc.parse(file.readText()).sorted().lines }.getOrNull()
                if (!parsed.isNullOrEmpty()) return@run parsed to "local .lrc"
            }
            if (stored != null && stored.lrc.isNotBlank()) {
                return@run Lrc.parse(stored.lrc).sorted().lines to stored.source
            }
            com.lyricssync.app.demo.DemoLyrics.forTrack(track)?.let { demo ->
                return@run Lrc.parse(demo).sorted().lines to "demo lyrics"
            }
            emptyList<LyricLine>() to ""
        }
        val prepared = LyricsSync.prepare(loaded.first, durationFor(track), prefs.estimateTiming)
        timingsEstimated = prepared.estimated
        return prepared.lines to LyricsSync.label(loaded.second, prepared)
    }

    /** Song length for timing estimates: the live player first, then the library row. */
    private fun durationFor(track: com.lyricssync.app.media.Track?): Long =
        player.durationMs.takeIf { it > 0L } ?: (track?.durationMs ?: 0L)

    // ----------------------------------------------------------------- online

    /**
     * Background: unless the user picked a solid preset, the ambient view gets
     * the blurred cover plus the dominant colour and cross-fades on track change.
     */
    private fun applyBackdrop() {
        val root = findViewById<View>(R.id.syncRootLayout)
        val preset = LyricOptionsSheet.backgroundDrawable(prefs)
        if (preset != null) {
            root.background = preset
            findViewById<View>(R.id.syncWash)?.visibility = View.GONE
            return
        }
        root.setBackgroundColor(Theme.colors(this).background)
        val ambient = findViewById<com.lyricssync.app.ui.AmbientBackdrop>(R.id.syncWash)
        ambient.visibility = View.VISIBLE
        val track = current() ?: return
        val key = Artwork.key(track, 128)
        if (key == backdropKey) return
        backdropKey = key
        // 128 px is plenty: the view blurs it down to 16 px anyway.
        Artwork.load(this, track, 128) { bitmap ->
            if (isFinishing || isDestroyed) return@load
            if (bitmap == null) {
                ambient.setArtwork(null)
            } else if (firstBackdrop) {
                ambient.setArtwork(bitmap)
                firstBackdrop = false
            } else {
                ambient.crossFadeTo(bitmap)
            }
        }
    }

    private fun current() = player.current()

    private fun renderControls() {
        syncView.scale = prefs.lyricScale
        findViewById<ImageButton>(R.id.btnShuffle).setColorFilter(
            if (player.queue.shuffleEnabled) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
        findViewById<ImageButton>(R.id.btnRepeat).setImageResource(
            if (player.queue.repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        findViewById<ImageButton>(R.id.btnRepeat).setColorFilter(
            if (player.queue.repeatMode != RepeatMode.OFF) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
        findViewById<ImageButton>(R.id.btnFloating).setColorFilter(
            if (prefs.lyricPopup) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
    }

    /** The "A" panel: word-by-word, font size, background and shortcuts. */
    private fun showOptions() {
        LyricOptionsSheet.show(
            this,
            prefs,
            onChanged = {
                syncView.scale = prefs.lyricScale
                applyBackdrop()
                renderControls()
            },
            actions = listOf(
                "Queue" to { com.lyricssync.app.ui.QueueSheet.show(this, player) },
                "Add to Favorites" to {
                    current()?.let { track ->
                        val added = prefs.toggleBookmark(track)
                        toast(if (added) "Added to favorites" else "Removed from favorites")
                    }
                },
                "Edit lyrics" to { editFullSheet() },
                "Find lyrics online" to { fetchOnline(manual = true) },
                "Sleep timer" to {
                    com.lyricssync.app.ui.SleepSheet.show(this, com.lyricssync.app.player.SleepTimer { player.pause() }, prefs)
                },
                "Equalizer" to { com.lyricssync.app.ui.Equalizer.show(this) }
            )
        )
    }

    private fun hasOverlayPermission(): Boolean =
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M ||
            android.provider.Settings.canDrawOverlays(this)

    private fun askOverlayPermission() {
        if (hasOverlayPermission()) return
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }.onFailure { toast("Allow display over other apps in Settings") }
    }

    /**
     * Looks the song up online (LRCLIB, then community .lrc mirrors), saves the
     * result next to the audio file and in the app store, and re-renders.
     */
    private fun fetchOnline(manual: Boolean) {
        val track = player.current() ?: return
        if (fetching) return
        if (!prefs.onlineLyrics) {
            if (manual) {
                AlertDialog.Builder(this)
                    .setTitle("Find lyrics online?")
                    .setMessage(
                        "Lyrics Sync can search LRCLIB and public .lrc mirrors for timed lyrics. " +
                            "Only the song title, artist and length leave this device, and results are " +
                            "saved locally for offline use."
                    )
                    .setNegativeButton("Not now", null)
                    .setPositiveButton("Enable and search") { _, _ ->
                        prefs.onlineLyrics = true
                        fetchOnline(manual = true)
                    }
                    .show()
            }
            return
        }
        fetching = true
        subtitleView.text = "Searching online for timed lyrics…"
        val duration = if (player.durationMs > 0) player.durationMs else track.durationMs
        Thread {
            val found = LyricsFinder.lookup(track.title, track.subtitle, duration, prefs.estimateTiming)
            runOnUiThread {
                fetching = false
                val stillSame = player.current()?.id == track.id
                when {
                    found == null -> {
                        toast("No lyrics found for this song")
                        if (stillSame) renderCounts(track)
                    }
                    !stillSame -> Unit
                    else -> {
                        val parsed = Lrc.parse(found.text).sorted().lines
                        if (parsed.isEmpty()) {
                            toast("No lyrics found for this song")
                            renderCounts(track)
                            return@runOnUiThread
                        }
                        lines = parsed
                        source = found.source
                        timingsEstimated = false
                        syncView.setLines(lines)
                        activeIndex = Lrc.indexAt(lines, player.positionMs)
                        syncView.jumpTo(activeIndex)
                        saveAll(quiet = true)
                        renderCounts(track)
                        toast("Lyrics found · ${found.source}")
                    }
                }
            }
        }.start()
    }

    private fun renderCounts(track: com.lyricssync.app.media.Track) {
        val stamped = lines.count { it.isTimed }
        subtitleView.text = buildString {
            append(track.subtitle)
            append("  ·  ")
            append("$stamped/${lines.size} lines")
            if (source.isNotBlank()) append("  ·  ").append(source)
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
        val stepMs = prefs.nudgeMs.toLong()
        val content = LayoutInflater.from(this).inflate(R.layout.sheet_line_editor, null)
        val title = content.findViewById<TextView>(R.id.lineEdTitle)
        val text = content.findViewById<TextView>(R.id.lineEdText)
        val stamp = content.findViewById<TextView>(R.id.lineEdStamp)
        title.text = "Line ${index + 1}"
        fun render() {
            val line = lines.getOrNull(index) ?: return
            text.text = line.text
            stamp.text = if (line.isTimed) {
                "Starts at ${Lrc.clockFine(line.startMs)} · tap ±${stepMs} ms to nudge"
            } else {
                "Not stamped yet"
            }
        }
        render()
        content.findViewById<View>(R.id.lineEdMinus).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = (updated[index].startMs - stepMs).coerceAtLeast(0))
            persist(updated)
            render()
        }
        content.findViewById<View>(R.id.lineEdPlus).setOnClickListener {
            val updated = lines.toMutableList()
            updated[index] = updated[index].copy(startMs = updated[index].startMs + stepMs)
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
        lyrics.setText(Lrc.format(LrcDocument().apply { lines.addAll(lines) }))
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
                // Pasted plain lines are synced here too, so the sheet moves
                // straight away instead of waiting for a manual stamp.
                val prepared = LyricsSync.prepare(parsed, durationFor(track), prefs.estimateTiming)
                timingsEstimated = prepared.estimated
                lines = prepared.lines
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
        syncView.jumpTo(activeIndex)
        saveAll(quiet = true)
    }

    /** Writes the .lrc beside the audio file when possible, plus the app store copy. */
    private fun saveAll(quiet: Boolean = false) {
        val track = player.current() ?: return
        val doc = LrcDocument()
        doc.lines.addAll(lines)
        doc.tags["ti"] = track.title
        doc.tags["ar"] = track.subtitle
        doc.tags["by"] = "Lyrics Sync"
        val text = Lrc.format(doc)

        store.song(idFor(track))?.let { store.save(it.copy(lrc = text, source = source)) }
            ?: store.save(
                Song(
                    id = idFor(track),
                    title = track.title,
                    artist = track.subtitle,
                    audioName = track.title,
                    lrc = text,
                    source = source,
                    durationMs = player.durationMs
                )
            )

        // Estimated timings stay in the app's own store: a real `.lrc` the user
        // wrote (or downloaded) must not be overwritten with guesses.
        val neighbour = siblingPath(track.folder)
        if (neighbour != null && !timingsEstimated) {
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
        val doc = LrcDocument()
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
                val current = player.current()
                val prepared = LyricsSync.prepare(
                    Lrc.parse(text).sorted().lines,
                    durationFor(current),
                    prefs.estimateTiming
                )
                timingsEstimated = prepared.estimated
                lines = prepared.lines
                syncView.setLines(lines)
                saveAll()
                current?.let { renderCounts(it) }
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
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    override fun onProgress(positionMs: Long, durationMs: Long) = onTick(positionMs, durationMs, player.isPlaying)

    private fun onTick(positionMs: Long, durationMs: Long, playing: Boolean) {
        if (scrubbing) return
        // Seconds only: the millisecond clock read like a debug readout.
        clockView.text = Lrc.clockReadable(positionMs)
        durationView.text = if (durationMs > 0) Lrc.clockReadable(durationMs) else "--:--"
        // The view owns the binary-search lookup and the row springs.
        syncView.setPosition(positionMs)
        seekBar.max = durationMs.toInt().coerceAtLeast(1)
        seekBar.progress = positionMs.toInt()
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        player.removeListener(this)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_FIND = "find_lyrics"

        /** Opened straight into the lyric editor (used by Song info → Edit tags). */
        const val EXTRA_EDIT = "edit_lyrics"
        private const val REQ_IMPORT = 3001
        private const val REQ_EXPORT = 3002
    }
}
