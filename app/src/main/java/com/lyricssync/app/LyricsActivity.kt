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
import com.lyricssync.app.lrc.LyricTiming
import com.lyricssync.app.lrc.LyricsFinder
import com.lyricssync.app.lrc.LyricsSync
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.LyricOptionsSheet
import com.lyricssync.app.ui.TimingWheelView
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.Motion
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

    /**
     * Remembered lyric offset for the playing song, mirrored from Prefs so the clock
     * lambda (called every frame) never touches SharedPreferences.
     */
    private var songOffsetMs = 0L

    /** Transactional state for the whole-song Timing sheet. */
    private var timingDialog: AlertDialog? = null
    private var timingPanelOpen = false
    private var timingTrackUri: String? = null
    private var timingOriginalOffsetMs = 0L
    private var timingDraftOffsetMs = 0L
    private var timingWheel: TimingWheelView? = null
    private var timingLabel: TextView? = null

    private lateinit var syncView: com.lyricssync.app.ui.SpotifyLyricsView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var playButton: ImageButton
    private lateinit var clockView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var artView: ImageView
    private lateinit var durationView: TextView

    private var mood: com.lyricssync.app.mood.MoodShell? = null
    private var memories: com.lyricssync.app.player.LyricMemory? = null
    private var memoryUri: String = ""
    private var memoryIndex = -1
    private var memoryChip: com.lyricssync.app.ui.MemoryChip? = null
    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var scrubbing = false
    private var loopBarVisible = false

    /**
     * Interpolates the 250 ms progress tick into a smooth playhead. The sheet
     * follows this rather than the raw tick, so a line change lands on the beat
     * instead of up to a quarter of a second late.
     */
    private val smooth = com.lyricssync.app.player.PlayheadSmoother()

    /** Widget reads are debounced so a fling does not perform disk I/O per step. */
    private val timingHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val widgetPreviewRefresh = Runnable {
        com.lyricssync.app.widget.LyricsWidgetProvider.refresh(this)
    }

    /**
     * True when the sheet has untimed lines and no duration was available to
     * estimate them from — the player had not reported its length yet. The tick
     * retries once a duration arrives, instead of leaving a sheet that never moves.
     */
    private var timingRetryPending = false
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
        memories = com.lyricssync.app.player.LyricMemory(this)
        Theme.apply(this)
        Theme.watch(this)
        bind()
        Theme.enter(this, findViewById(R.id.syncRootLayout), delayMs = 0L, riseDp = 0f)
        Theme.pressable(findViewById(R.id.btnPlay), 0.9f)
        Theme.pressable(findViewById(R.id.btnLyricOptions), 0.86f)
        listOf(R.id.btnBack, R.id.btnShuffle, R.id.btnRepeat, R.id.loopButton)
            .forEach { Theme.pressable(findViewById(it), 0.86f) }
        // "Float" in the action row and "Floating" inside the timing panel are
        // the same switch, kept as two entry points for the two places a user
        // looks: the surface, and the timing tools.
        listOf(R.id.btnFloatingNow, R.id.btnPopup).forEach { id ->
            findViewById<View>(id)?.setOnClickListener { toggleFloating() }
        }
        // The timing tools fold away, so the sheet's foot stays as quiet as the
        // reference: a seek line, the clocks and one transport row.
        findViewById<View>(R.id.btnSync).setOnClickListener {
            val panel = findViewById<View>(R.id.syncTimingPanel)
            val open = panel.visibility != View.VISIBLE
            if (open) {
                panel.visibility = View.VISIBLE
                panel.alpha = 0f
                panel.animate().alpha(1f).setDuration(160L).start()
            } else {
                panel.animate().alpha(0f).setDuration(120L)
                    .withEndAction { panel.visibility = View.GONE }.start()
            }
            Motion.pop(findViewById(R.id.btnSync), 0.96f)
        }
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
        syncView.plainStyle = prefs.plainLyrics
        syncView.wordByWord = prefs.lyricWordByWord
        bindMood()
        bindMemoryChip()
        applyBackdrop()
        renderControls()
        loadForCurrent()
        restoreTimingState(savedInstanceState)
        // The smoother used to start at 0 and stay there until the first progress
        // tick — and a paused song never sends one — so the lyrics always ran from
        // the top of the song. Seed it from where the audio actually is, and retry
        // on the next frames until the sheet has measured itself.
        seedPlayhead()
        if (intent?.getBooleanExtra(EXTRA_FIND, false) == true) fetchOnline(manual = true)
        if (intent?.getBooleanExtra(EXTRA_EDIT, false) == true) editFullSheet()
        // Arrived from a lyric search: jump to the line that matched, once the rows
        // have been measured. Same retry idea as seedPlayhead(), for the same reason.
        intent?.getIntExtra(EXTRA_HIGHLIGHT, -1)?.takeIf { it >= 0 }?.let { line ->
            highlightLine(line, attempts = SEED_RETRIES)
        }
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
        val hook = syncView.hookWord()
        count.text = when {
            indexes.size == 1 && hook != null -> "1 line · hook: \"$hook\""
            indexes.size == 1 -> "1 line selected"
            else -> "${indexes.size} lines selected"
        }
        if (bar.visibility != View.VISIBLE) {
            bar.visibility = View.VISIBLE
            bar.alpha = 0f
            bar.translationY = 24f * resources.displayMetrics.density
            bar.animate().alpha(1f).translationY(0f).setDuration(200L).start()
        }
        bar.findViewById<View>(R.id.quoteClear).setOnClickListener { syncView.clearSelection() }
        // One tap straight to the share sheet with the story-card defaults.
        bar.findViewById<View>(R.id.quoteShare).setOnClickListener {
            val texts = syncView.selectedTexts()
            if (texts.isEmpty()) {
                toast("Pick at least one lyric line")
            } else {
                com.lyricssync.app.quote.QuoteStudioSheet.shareNow(
                    this, texts, player.current(), syncView.hookWord()
                )
            }
        }
        bar.findViewById<View>(R.id.quoteCreate).setOnClickListener {
            val texts = syncView.selectedTexts()
            if (texts.isEmpty()) {
                toast("Pick at least one lyric line")
            } else {
                com.lyricssync.app.quote.QuoteStudioSheet.show(
                    this, texts, player.current(), syncView.hookWord()
                )
            }
        }
    }

    /**
     * The memory photo chip: a small feathered thumbnail that peeks in from the
     * margin when the current track has a photo pinned to it. Tapping it opens the
     * photo; long-pressing replaces or clears it.
     */
    private fun bindMemoryChip() {
        // Called from renderControls() (every track change): only build it once,
        // otherwise a new chip is added to the root on every song.
        if (memoryChip != null) return
        val root = findViewById<android.view.ViewGroup>(R.id.syncRootLayout)
        val chip = com.lyricssync.app.ui.MemoryChip(this)
        chip.visibility = View.GONE
        val lp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or android.view.Gravity.END
        )
        // Sits under the "Mood detected" badge, still peeking in from the margin.
        lp.topMargin = (128 * resources.displayMetrics.density).toInt()
        lp.rightMargin = (18 * resources.displayMetrics.density).toInt()
        root.addView(chip, lp)
        chip.setOnClickListener { openMemoryPhoto() }
        chip.setOnLongClickListener {
            pickMemoryPhoto()
            true
        }
        memoryChip = chip
    }

    /** Reloads the pill/photo for the track that is playing now. */
    private fun refreshMemory() {
        val track = player.current() ?: return
        val store = memories ?: return
        if (track.uri != memoryUri) {
            memoryUri = track.uri
            memoryIndex = -1
            // Counts come from the store, the photo from the same file.
            syncView.setMemories(store.counts(track.uri))
        }
        val chip = memoryChip ?: return
        val photo = store.photo(track.uri)
        val bitmap = photo?.let { loadThumb(it) }
        chip.setPhoto(bitmap)
        chip.setMemory(memoryIndex.takeIf { it >= 0 }?.let { store.countFor(track.uri, it) } ?: 0)
        chip.visibility = if (chip.hasContent) View.VISIBLE else View.GONE
    }

    /**
     * Counts the line the song just moved into. Called when the active row changes,
     * not on every tick, so a line is remembered once per pass.
     */
    private fun rememberLine(index: Int) {
        val track = player.current() ?: return
        val store = memories ?: return
        if (index < 0 || index == memoryIndex) return
        memoryIndex = index
        store.remember(track.uri, index)
        // Re-read so the pill's count is the one just written.
        syncView.setMemories(store.counts(track.uri))
        val chip = memoryChip ?: return
        chip.setMemory(store.countFor(track.uri, index))
        chip.visibility = if (chip.hasContent) View.VISIBLE else View.GONE
    }

    private fun loadThumb(uriString: String): android.graphics.Bitmap? = runCatching {
        contentResolver.openInputStream(android.net.Uri.parse(uriString))?.use { stream ->
            android.graphics.BitmapFactory.decodeStream(stream)
        }
    }.getOrNull()

    private fun openMemoryPhoto() {
        val uri = memories?.photo(memoryUri) ?: return
        runCatching {
            startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(android.net.Uri.parse(uri), "image/*")
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }.onFailure { toast("No app can open that photo") }
    }

    /** Attaches or replaces the photo pinned to the current track. */
    private fun pickMemoryPhoto() {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        runCatching { startActivityForResult(intent, REQ_MEMORY_PHOTO) }
            .onFailure { toast("No file manager available") }
    }

    /**
     * Living UI: the backdrop breathes with the song's mood, the active lyric line
     * wears the mood's colour and a small legend says which mode is showing.
     */
    private fun bindMood() {
        // Wrapped: this is a decorative layer, and a crash here used to take the
        // in-process player down with it (tapping Lyrics stopped the music).
        runCatching {
        val backdrop = findViewById<com.lyricssync.app.mood.MoodBackdrop>(R.id.syncMood)
        val badge = findViewById<com.lyricssync.app.mood.MoodBadge>(R.id.syncMoodBadge)
        val legend = findViewById<android.widget.LinearLayout>(R.id.syncMoodLegend)
        // The flat sheet has no living layer to drive: a mood glow behind plain
        // text, and a tinted active line, is exactly the decoration the style
        // removed. The setting is left alone so switching back restores it.
        val on = prefs.moodEngine && !prefs.plainLyrics
        backdrop.visibility = if (on) View.VISIBLE else View.GONE
        badge.visibility = if (on) View.VISIBLE else View.GONE
        legend.visibility = if (on) View.VISIBLE else View.GONE
        // The mood layer replaces the static wash; two washes would fight.
        findViewById<View>(R.id.syncWash).alpha = if (on) 0.35f else 1f
        if (!on) {
            // Switching the engine off must stop its ticker, and the wash has to
            // come back to full strength.
            mood?.release()
            mood = null
            return
        }
        // renderControls() calls this on every track change: reuse the running
        // shell instead of stacking a new ticking engine each time.
        if (mood != null) return
        mood = com.lyricssync.app.mood.MoodShell(this, prefs, backdrop, syncView, badge, legend).also {
            it.start()
        }
        }.onFailure {
        // If anything in the living UI fails, the sheet opens plain with the lyrics
        // intact, instead of throwing out of onCreate.
        android.util.Log.w("LyricsActivity", "Mood layer unavailable", it)
        findViewById<View>(R.id.syncMood)?.visibility = View.GONE
        findViewById<View>(R.id.syncMoodBadge)?.visibility = View.GONE
        findViewById<View>(R.id.syncMoodLegend)?.visibility = View.GONE
        findViewById<View>(R.id.syncWash)?.alpha = 1f
        mood = null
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
        findViewById<View>(R.id.btnTiming).setOnClickListener { showTimingPanel() }
        playButton.setOnClickListener { player.toggle() }
        findViewById<View>(R.id.btnStamp).setOnClickListener { stampNextLine() }
        // ± buttons become the user's own step, and the labels say so.
        // Offsets are fine-grained; ±1000 ms per tap would be unusable for a
        // half-second drift, so the buttons use the lyric nudge step instead.
        val step = prefs.nudgeMs.toLong()
        findViewById<Button>(R.id.btnBack100).text = "-${step} ms"
        findViewById<Button>(R.id.btnFwd100).text = "+${step} ms"
        // ± now *corrects the lyrics* for this song instead of seeking the audio.
        // Seeking moved the music under a sheet that stayed where it was, which is
        // not what "the timing is off" means. The step is the user's own (Settings →
        // Lyrics, 10–250 ms), long-press clears the correction entirely.
        findViewById<View>(R.id.btnBack100).setOnClickListener { shiftLyrics(-step) }
        findViewById<View>(R.id.btnFwd100).setOnClickListener { shiftLyrics(step) }
        findViewById<View>(R.id.btnBack100).setOnLongClickListener { resetLyricOffset(); true }
        findViewById<View>(R.id.btnFwd100).setOnLongClickListener { resetLyricOffset(); true }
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


        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    player.seekTo(progress.toLong())
                    // The smoother has to hear about the jump too, or its
                    // interpolation keeps running from the old position until the
                    // next tick — which is exactly the "it does not sync" symptom.
                    smooth.reset(progress.toLong())
                    val corrected = LyricTiming.correctedPosition(progress.toLong(), songOffsetMs)
                    syncView.setPosition(corrected)
                    // The sheet's own clock follows the smoother, so it has to be told
                    // about the jump even when the frame loop is not running — a seek
                    // while paused used to leave the words where they were.
                    syncView.clockNow(corrected)
                    syncView.jumpTo(Lrc.indexAt(lines, corrected))
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) { scrubbing = true }
            override fun onStopTrackingTouch(bar: SeekBar) { scrubbing = false }
        })

        // Spotify behaviour: a tap seeks, a long-press edits the line.
        syncView.onSeekTo = seek@{ timeMs ->
            // The view reports an original LRC timestamp. Convert it to the
            // corresponding audio position before seeking, then convert back once
            // for the lyric view so the selected line remains active.
            if (timeMs >= 0L) {
                val audioPosition = LyricTiming.audioStart(timeMs, songOffsetMs)
                player.seekTo(audioPosition)
                smooth.reset(audioPosition)
                val corrected = LyricTiming.correctedPosition(audioPosition, songOffsetMs)
                syncView.setPosition(corrected)
                syncView.clockNow(corrected)
                syncView.jumpTo(Lrc.indexAt(lines, corrected))
            }
        }
        syncView.onLineTapped = tap@{ index ->
            if (!player.loopMode) return@tap false
            val result = player.selectLoopLine(index)
            if (result.result != com.lyricssync.app.player.LineLoop.TapResult.IGNORED) {
                syncView.clearSelection()
            }
            when (result.result) {
                com.lyricssync.app.player.LineLoop.TapResult.STARTED -> toast("Loop started")
                com.lyricssync.app.player.LineLoop.TapResult.EXTENDED -> toast("Loop extended")
                com.lyricssync.app.player.LineLoop.TapResult.ENDED -> toast("Loop ended")
                com.lyricssync.app.player.LineLoop.TapResult.IGNORED ->
                    toast("Choose a timed line with words")
            }
            true
        }
        // Long-press now starts a quote selection (1–4 lines) instead of
        // re-stamping: the stamp button covers that job, the card does not.
        syncView.accentColor = Theme.colors(this).accent
        // The remembered per-song correction is applied *here*, at the clock, not
        // by rewriting the lines: one number keeps the highlight, the scroll and the
        // word fill together, and it survives a reload of the same lyrics.
        syncView.clock = { LyricTiming.correctedPosition(smooth.advance(), songOffsetMs) }
        syncView.onSelectionChanged = { indexes -> renderQuoteBar(indexes) }
        syncView.onSelectionDismissed = { renderQuoteBar(emptyList()) }
        syncView.onLineLongPressed = press@ { index ->
            val line = lines.getOrNull(index) ?: return@press
            if (!line.isTimed) {
                val updated = lines.toMutableList()
                updated[index] = line.copy(
                    startMs = LyricTiming.correctedPosition(player.positionMs, songOffsetMs).coerceAtLeast(0L)
                )
                persist(updated)
                toast("Stamped line ${index + 1}")
            } else {
                showLineEditor(index)
            }
        }
        bindLoopControls()
    }

    private fun bindLoopControls() {
        findViewById<View>(R.id.loopButton).setOnClickListener {
            val enabled = player.toggleLoopMode()
            if (!enabled) syncView.clearSelection()
            toast(if (enabled) "Loop mode on · tap a timed line" else "Loop mode off")
            renderLoopState(animate = false)
        }
        findViewById<View>(R.id.loopClose).setOnClickListener {
            player.endLoop()
            toast("Loop ended")
        }
        listOf(
            R.id.loopSpeed05 to 0.5f,
            R.id.loopSpeed075 to 0.75f,
            R.id.loopSpeed1 to 1f
        ).forEach { (id, speed) ->
            findViewById<View>(id).setOnClickListener { player.setLoopSpeed(speed) }
        }
        renderLoopState(animate = false)
    }

    /** Re-renders player-owned state; no playback decision is made here. */
    private fun renderLoopState(animate: Boolean = true) {
        if (!::syncView.isInitialized) return
        val range = player.loopRange
        if (range == null) syncView.clearLoopRange()
        else syncView.setLoopRange(range.firstLine, range.lastLine, animate = animate)

        val button = findViewById<ImageButton>(R.id.loopButton)
        button.setImageResource(if (player.loopMode) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
        button.setColorFilter(
            if (player.loopMode) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
        button.contentDescription = if (player.loopMode) "Line loop mode on" else "Line loop mode off"
        renderLoopBar(animate)
        renderLoopSpeedChoices()
    }

    private fun renderLoopBar(animate: Boolean) {
        val bar = findViewById<View>(R.id.loopBar) ?: return
        val range = player.loopRange
        if (range == null) {
            loopBarVisible = false
            bar.animate().cancel()
            bar.visibility = View.GONE
            bar.alpha = 1f
            bar.translationY = 0f
            return
        }
        findViewById<TextView>(R.id.loopRange).text =
            if (range.firstLine == range.lastLine) "Line ${range.firstLine + 1}"
            else "Lines ${range.firstLine + 1}–${range.lastLine + 1}"
        findViewById<TextView>(R.id.loopCount).text = "Repeats ${player.loopRepeatCount}"

        if (!loopBarVisible) {
            bar.visibility = View.VISIBLE
            if (animate && systemAnimationsEnabled()) {
                bar.alpha = 0f
                bar.translationY = 32f * resources.displayMetrics.density
                bar.animate().alpha(1f).translationY(0f).setDuration(280L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
            } else {
                bar.alpha = 1f
                bar.translationY = 0f
            }
            loopBarVisible = true
        } else if (!animate) {
            bar.animate().cancel()
            bar.alpha = 1f
            bar.translationY = 0f
        }
    }

    private fun renderLoopSpeedChoices() {
        val colors = Theme.colors(this)
        listOf(
            R.id.loopSpeed05 to 0.5f,
            R.id.loopSpeed075 to 0.75f,
            R.id.loopSpeed1 to 1f
        ).forEach { (id, speed) ->
            val button = findViewById<Button>(id)
            val selected = kotlin.math.abs(player.loopSpeed - speed) < 0.001f
            button.setTextColor(if (selected) colors.accent else colors.textSecondary)
            button.alpha = if (selected) 1f else 0.65f
        }
    }

    private fun syncLoopLyrics() {
        val track = player.current()
        if (track == null) player.setLoopLyrics(emptyList(), 0L, 0L)
        else player.setLoopLyrics(lines, songOffsetMs, durationFor(track))
    }

    private fun systemAnimationsEnabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    // ---------------------------------------------------------------- content

    private fun loadForCurrent() {
        val track = player.current()
        if (timingPanelOpen && timingTrackUri != track?.uri) {
            finishTimingSheet(save = false)
        }
        if (track == null) {
            titleView.text = "No song playing"
            subtitleView.text = "Play a song to sync its lyrics"
            lines = emptyList()
            songOffsetMs = 0L
            syncView.setLines(emptyList())
            syncLoopLyrics()
            renderLoopState(animate = false)
            return
        }
        syncView.plainStyle = prefs.plainLyrics
        syncView.wordByWord = prefs.lyricWordByWord
        titleView.text = prefs.displayTitle(track.uri, track.title)
        // Pick up whatever correction this song earned on a previous listen. An
        // open Timing sheet keeps its draft across a lyrics/duration reload.
        songOffsetMs = if (timingPanelOpen && timingTrackUri == track.uri) {
            timingDraftOffsetMs
        } else {
            prefs.lyricOffset(track.uri)
        }
        val loaded = loadLyrics(track)
        lines = loaded.first
        source = loaded.second
        activeIndex = -1
        syncView.setLines(lines)
        syncLoopLyrics()
        renderLoopState(animate = false)
        refreshMemory()
        renderCounts(track)
        if (songOffsetMs != 0L) {
            // Say it out loud in the subtitle: a sheet that is deliberately shifted
            // must not look like a bug, and the number is the undo.
            subtitleView.text = "${subtitleView.text} \u00b7 ${LyricTiming.label(songOffsetMs)}"
        }
        Artwork.load(this, track, 240) { bitmap -> if (bitmap != null) artView.setImageBitmap(bitmap) }
        renderControls()
        onTick(player.positionMs, player.durationMs, player.isPlaying)
        seedPlayhead()
        // No local lyrics at all: fetch automatically when the user opted in.
        if (lines.isEmpty() && prefs.onlineLyrics) fetchOnline(manual = false)
    }

    /**
     * Lyrics come from a sibling .lrc, the app's store (which also caches online
     * results), the bundled demo text, or an empty sheet. Whatever comes back is
     * made playhead-ready first, and the second value is the provenance label.
     */
    /**
     * Shifts the lyrics for the playing song by [deltaMs] and remembers it.
     *
     * Positive moves the lyrics *later* (later start = line appears later), which is
     * what "+" should do when a line runs ahead of the vocal. The sheet redraws via
     * the clock on the next frame, so no reload is needed.
     */
    private fun shiftLyrics(deltaMs: Long) {
        val uri = player.current()?.uri ?: return
        songOffsetMs = LyricTiming.clamp(songOffsetMs + deltaMs)
        prefs.setLyricOffset(uri, songOffsetMs)
        smooth.reset(player.positionMs)
        val corrected = LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
        syncView.setPosition(corrected)
        syncView.clockNow(corrected)
        syncView.jumpTo(Lrc.indexAt(lines, corrected))
        syncLoopLyrics()
        renderLoopState(animate = false)
        refreshWidgetNow()
        toast(
            when {
                songOffsetMs == 0L -> "Lyrics back in step"
                else -> "${LyricTiming.label(songOffsetMs)} \u00b7 remembered for this song"
            }
        )
    }

    private fun resetLyricOffset() {
        val uri = player.current()?.uri ?: return
        songOffsetMs = 0L
        prefs.clearLyricOffset(uri)
        smooth.reset(player.positionMs)
        val corrected = LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
        syncView.setPosition(corrected)
        syncView.clockNow(corrected)
        syncView.jumpTo(Lrc.indexAt(lines, corrected))
        syncLoopLyrics()
        renderLoopState(animate = false)
        refreshWidgetNow()
        toast("Lyric offset cleared")
    }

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
        val duration = durationFor(track)
        val prepared = LyricsSync.prepare(loaded.first, duration, prefs.estimateTiming)
        timingsEstimated = prepared.estimated
        // Nothing could be timed and the player still owes us a length: ask again
        // on the first tick that has one.
        timingRetryPending = duration <= 0L && loaded.first.isNotEmpty() &&
            prepared.lines.any { !it.isTimed }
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
        if (prefs.plainLyrics) {
            // Flat sheet: one solid surface colour. No blurred cover, no palette
            // blooms behind the words, no scrim needed on top of them.
            root.setBackgroundColor(Theme.colors(this).background)
            findViewById<View>(R.id.syncWash)?.visibility = View.GONE
            findViewById<View>(R.id.syncScrim)?.visibility = View.GONE
            return
        }
        findViewById<View>(R.id.syncScrim)?.visibility = View.VISIBLE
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
        bindMood()
        bindMemoryChip()
        findViewById<ImageButton>(R.id.btnShuffle).setColorFilter(
            if (player.queue.shuffleEnabled) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
        findViewById<ImageButton>(R.id.btnRepeat).setImageResource(
            if (player.queue.repeatMode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        findViewById<ImageButton>(R.id.btnRepeat).setColorFilter(
            if (player.queue.repeatMode != RepeatMode.OFF) Theme.colors(this).accent else Theme.colors(this).textSecondary
        )
        val floating = Theme.colors(this)
        findViewById<View>(R.id.btnFloatingNow)?.let {
            if (it is android.widget.TextView) {
                it.setTextColor(if (prefs.lyricPopup) floating.accent else floating.textPrimary)
            }
        }
    }

    /** Turns the floating card on or off from either of the sheet's buttons. */
    private fun toggleFloating() {
        val on = LyricPopupService.toggle(this)
        toast(if (on) "Floating lyrics on" else "Floating lyrics off")
        if (on && !hasOverlayPermission()) askOverlayPermission()
        renderControls()
    }

    /** The "A" panel: word-by-word, font size, background and shortcuts. */
    private fun showOptions() {
        LyricOptionsSheet.show(
            this,
            prefs,
            onChanged = {
                syncView.scale = prefs.lyricScale
                syncView.plainStyle = prefs.plainLyrics
                syncView.wordByWord = prefs.lyricWordByWord
                applyBackdrop()
                bindMood()
                bindMemoryChip()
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
                    com.lyricssync.app.ui.SleepSheet.show(this, player.sleepTimer, prefs)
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
                        syncLoopLyrics()
                        renderLoopState(animate = false)
                        activeIndex = Lrc.indexAt(
                            lines,
                            LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
                        )
                        syncView.jumpTo(activeIndex)
                        saveAll(quiet = true)
                        renderCounts(track)
                        toast("Lyrics found · ${found.source}")
                    }
                }
            }
        }.start()
    }

    /**
     * Header subline: "Artist · source" like a streaming player, and only when
     * the timing is incomplete does the line say so — a completed sheet does not
     * need "42/42 lines" under the song.
     */
    private fun renderCounts(track: com.lyricssync.app.media.Track) {
        val stamped = lines.count { it.isTimed }
        subtitleView.text = buildString {
            append(track.subtitle)
            if (source.isNotBlank()) append(" · ").append(source)
            if (lines.isNotEmpty() && stamped < lines.size) {
                append(" · ").append(stamped).append("/").append(lines.size).append(" timed")
            }
        }
    }

    /**
     * Points the sheet at the audio's real position. Called when the screen opens,
     * on a track change, and from the first real tick, so a sheet opened mid-song
     * lands on the right line instead of line one.
     */
    private fun seedPlayhead(attempt: Int = 0) {
        val position = player.positionMs
        smooth.sync(position, player.isPlaying)
        val corrected = LyricTiming.correctedPosition(position, songOffsetMs)
        val index = Lrc.indexAt(lines, corrected)
        if (lines.isNotEmpty() && index >= 0) {
            syncView.setPosition(corrected)
            syncView.clockNow(corrected)
            syncView.jumpTo(index)
        }
        // The rows may not be measured on the very first pass; try again next frame
        // rather than giving up and letting the sheet sit at the top.
        if (attempt < SEED_RETRIES && (lines.isEmpty() || position == 0L)) {
            syncView.postDelayed({ seedPlayhead(attempt + 1) }, 90L)
        }
    }

    private fun idFor(track: com.lyricssync.app.media.Track): String =
        "track-" + track.uri.hashCode().toUInt().toString(16)

    // ---------------------------------------------------------------- timing sheet

    private fun showTimingPanel() {
        if (timingPanelOpen) return
        val track = player.current() ?: run {
            toast("Play a song first")
            return
        }
        val content = LayoutInflater.from(this).inflate(R.layout.sheet_timing, null)
        val wheel = content.findViewById<TimingWheelView>(R.id.timingWheel)
        val label = content.findViewById<TextView>(R.id.timingOffsetLabel)

        // A sheet always starts from the persisted value; any stale process-local
        // draft belongs to a previous transaction, not to this opening.
        prefs.clearLyricOffsetPreview(track.uri)
        player.setLoopPreview(true)
        timingPanelOpen = true
        timingTrackUri = track.uri
        timingOriginalOffsetMs = prefs.savedLyricOffset(track.uri)
        timingDraftOffsetMs = timingOriginalOffsetMs
        timingWheel = wheel
        timingLabel = label
        songOffsetMs = timingDraftOffsetMs

        wheel.setOffsetMs(timingDraftOffsetMs)
        label.text = LyricTiming.label(timingDraftOffsetMs)
        wheel.onOffsetChanged = { value -> updateTimingDraft(value, updateWheel = false) }
        content.findViewById<View>(R.id.timingTap).setOnClickListener { tapTimingLine() }
        content.findViewById<View>(R.id.timingReset).setOnClickListener {
            updateTimingDraft(0L, updateWheel = true)
        }
        content.findViewById<View>(R.id.timingStamp).setOnClickListener { stampNextLine() }
        content.findViewById<View>(R.id.timingCancel).setOnClickListener {
            finishTimingSheet(save = false)
        }
        content.findViewById<View>(R.id.timingSave).setOnClickListener {
            finishTimingSheet(save = true)
        }

        timingDialog = Sheets.show(
            this,
            content,
            0.78f,
            onDismiss = { onTimingSheetDismissed() },
            animate = systemAnimationsEnabled(),
            spring = true
        )
    }

    private fun onTimingSheetDismissed() {
        if (!timingPanelOpen) return
        finishTimingSheet(save = false, dismiss = false)
    }

    /**
     * Finish the transaction. Cancel/back clears only the in-memory preview;
     * Save writes the existing per-song preference and never rewrites lyrics.
     */
    private fun finishTimingSheet(save: Boolean, restore: Boolean = true, dismiss: Boolean = true) {
        if (!timingPanelOpen) {
            if (dismiss) timingDialog?.dismiss()
            return
        }
        val uri = timingTrackUri
        val original = timingOriginalOffsetMs
        val draft = timingDraftOffsetMs
        val dialog = timingDialog

        timingPanelOpen = false
        player.setLoopPreview(false)
        timingDialog = null
        timingWheel?.onOffsetChanged = null
        timingWheel = null
        timingLabel = null

        if (uri != null) {
            if (save) prefs.setLyricOffset(uri, draft)
            else prefs.clearLyricOffsetPreview(uri)
        }
        if (restore && uri == player.current()?.uri) {
            songOffsetMs = if (save) draft else original
            refreshTimingPreview()
        }
        refreshWidgetNow()

        timingTrackUri = null
        timingOriginalOffsetMs = 0L
        timingDraftOffsetMs = 0L
        if (dismiss) dialog?.dismiss()
    }

    private fun updateTimingDraft(value: Long, updateWheel: Boolean) {
        val uri = timingTrackUri ?: return
        if (player.current()?.uri != uri) return
        val clamped = LyricTiming.clamp(value)
        timingDraftOffsetMs = clamped
        songOffsetMs = clamped
        if (updateWheel) timingWheel?.setOffsetMs(clamped)
        timingLabel?.text = LyricTiming.label(clamped)
        prefs.previewLyricOffset(uri, clamped)
        refreshTimingPreview()
    }

    /** Update every visible timing consumer without waiting for another audio tick. */
    private fun refreshTimingPreview() {
        if (::syncView.isInitialized) {
            val corrected = LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
            syncView.setPosition(corrected)
            syncView.clockNow(corrected)
        }
        syncLoopLyrics()
        updateTimingBoundary()
        timingHandler.removeCallbacks(widgetPreviewRefresh)
        timingHandler.postDelayed(widgetPreviewRefresh, 250L)
    }

    private fun refreshWidgetNow() {
        timingHandler.removeCallbacks(widgetPreviewRefresh)
        com.lyricssync.app.widget.LyricsWidgetProvider.refresh(this)
    }

    private fun updateTimingBoundary() {
        val corrected = LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
        val next = lines.getOrNull(Lrc.indexAt(lines, corrected) + 1)
        player.lineBoundaryMs = next?.let { LyricTiming.audioStart(it.startMs, songOffsetMs) } ?: -1L
    }

    /** The button is the tap: use the line currently being sung at this instant. */
    private fun tapTimingLine() {
        if (player.current() == null) return
        if (lines.none { it.isTimed }) {
            toast("Untimed lyrics need timestamps first")
            return
        }
        val corrected = LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
        val index = com.lyricssync.app.lrc.ActiveLine.activeAt(lines, corrected)
        val line = lines.getOrNull(index)?.takeIf { it.isTimed && it.text.isNotBlank() }
            ?: lines.lastOrNull { it.isTimed && it.text.isNotBlank() && it.startMs <= corrected }
        if (line == null) {
            toast("Wait for a timed lyric line")
            return
        }
        val offset = LyricTiming.offsetForTap(line.startMs, player.positionMs) ?: return
        updateTimingDraft(offset, updateWheel = true)
        toast(LyricTiming.label(offset))
    }

    private fun restoreTimingState(state: Bundle?) {
        if (state == null || !state.getBoolean(STATE_TIMING_OPEN, false)) return
        val uri = state.getString(STATE_TIMING_URI) ?: return
        if (player.current()?.uri != uri) return
        val original = state.getLong(STATE_TIMING_ORIGINAL, prefs.savedLyricOffset(uri))
        val draft = LyricTiming.clamp(state.getLong(STATE_TIMING_DRAFT, original))
        showTimingPanel()
        if (!timingPanelOpen) return
        timingOriginalOffsetMs = original
        updateTimingDraft(draft, updateWheel = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (timingPanelOpen) {
            outState.putBoolean(STATE_TIMING_OPEN, true)
            outState.putString(STATE_TIMING_URI, timingTrackUri)
            outState.putLong(STATE_TIMING_ORIGINAL, timingOriginalOffsetMs)
            outState.putLong(STATE_TIMING_DRAFT, timingDraftOffsetMs)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        timingWheel?.setOffsetMs(timingDraftOffsetMs)
    }

    // ---------------------------------------------------------------- editing

    private fun stampNextLine() {
        val track = player.current() ?: return
        if (lines.isEmpty()) {
            toast("Add lyrics first")
            if (!timingPanelOpen) editFullSheet()
            return
        }
        val index = lines.indexOfFirst { !it.isTimed }
        if (index < 0) {
            toast("Every line is already stamped")
            return
        }
        val updated = lines.toMutableList()
        updated[index] = updated[index].copy(
            startMs = LyricTiming.correctedPosition(player.positionMs, songOffsetMs).coerceAtLeast(0L)
        )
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
            updated[index] = updated[index].copy(
                startMs = LyricTiming.correctedPosition(player.positionMs, songOffsetMs).coerceAtLeast(0L)
            )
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
                syncLoopLyrics()
                renderLoopState(animate = false)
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
        syncLoopLyrics()
        renderLoopState(animate = false)
        activeIndex = Lrc.indexAt(
            lines,
            LyricTiming.correctedPosition(player.positionMs, songOffsetMs)
        )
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
        val message = if (songOffsetMs == 0L) {
            "Export the original timestamps, or include the saved timing offset."
        } else {
            "Include ${LyricTiming.label(songOffsetMs)} in this export copy? " +
                "The original lyrics file will not be changed."
        }
        AlertDialog.Builder(this)
            .setTitle("Export lyrics")
            .setMessage(message)
            .setNegativeButton("Original") { _, _ -> exportLrc(includeOffset = false) }
            .setPositiveButton("Include offset") { _, _ -> exportLrc(includeOffset = true) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun exportLrc(includeOffset: Boolean) {
        val track = player.current() ?: return
        val doc = LrcDocument()
        // Shift a copy only. saveAll() and the sibling/source LRC stay untouched.
        doc.lines.addAll(
            if (includeOffset) LyricTiming.shiftedLines(lines, songOffsetMs) else lines
        )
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
        if (requestCode == REQ_MEMORY_PHOTO) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                // Persist the grant so the chip still works after a reboot.
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                memories?.setPhoto(memoryUri, uri.toString())
                refreshMemory()
                toast("Memory photo attached")
            }
            return
        }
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
                syncLoopLyrics()
                renderLoopState(animate = false)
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

    /**
     * Reading lyrics means not touching the phone, which is exactly when the screen
     * dims. Hold it awake while this screen is in front, and let go in onPause so
     * the flag never outlives the screen.
     */
    override fun onResume() {
        super.onResume()
        if (prefs.keepScreenOnLyrics) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        syncLoopLyrics()
        renderLoopState(animate = false)
    }

    override fun onPause() {
        // Leaving the screen abandons an unsaved wheel draft, just like Cancel/back.
        if (timingPanelOpen) finishTimingSheet(save = false)
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onTrackChanged(track: com.lyricssync.app.media.Track?) {
        // A draft belongs to the old song; never apply it to the new track.
        if (timingPanelOpen) finishTimingSheet(save = false)
        // A new song starts a new timeline: never carry the old playhead across.
        smooth.reset(0L)
        // Warm the next song's lyrics while this one plays, so the sheet does not
        // have to wait on a network round trip at the changeover.
        com.lyricssync.app.lrc.LyricPrefetcher.prefetchNext(this, player)
        loadForCurrent()
        // A new song means a new cover and possibly a new session.
        mood?.attach()
    }

    override fun onStateChanged(playing: Boolean) {
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    override fun onLoopChanged() {
        if (!::syncView.isInitialized || isDestroyed) return
        runOnUiThread { renderLoopState(animate = true) }
    }

    override fun onLoopRestarted() {
        if (!::syncView.isInitialized || isDestroyed) return
        runOnUiThread {
            // A restart can arrive just as a recreated screen is loading its rows.
            // Render the player-owned range first so the pulse has a capsule to
            // travel along instead of being dropped with an empty view.
            renderLoopState(animate = false)
            syncView.pulseLoop()
        }
    }

    override fun onProgress(positionMs: Long, durationMs: Long) = onTick(positionMs, durationMs, player.isPlaying)

    private fun onTick(positionMs: Long, durationMs: Long, playing: Boolean) {
        player.setLoopDuration(durationMs)
        mood?.tick()
        // Tell the player when the *next* line starts, so the sleep timer's fade can
        // end on a line instead of mid-word. Cheap: the array is already sorted.
        val corrected = LyricTiming.correctedPosition(positionMs, songOffsetMs)
        player.lineBoundaryMs = lines.getOrNull(Lrc.indexAt(lines, corrected) + 1)
            ?.let { LyricTiming.audioStart(it.startMs, songOffsetMs) } ?: -1L
        // The seek bar is held while the user drags it; the lyrics are not. They
        // used to be skipped along with the bar, so the sheet froze mid-drag and
        // stayed frozen if the drag ended without a stop event (an accidental
        // back gesture, a stray touch) — the sheet then looked out of sync with
        // the music for good. Only the bar is guarded now.
        if (!scrubbing) {
            seekBar.max = durationMs.toInt().coerceAtLeast(1)
            seekBar.progress = positionMs.toInt()
        }
        // Seconds only: the millisecond clock read like a debug readout.
        clockView.text = Lrc.clockReadable(positionMs)
        durationView.text = if (durationMs > 0) Lrc.clockReadable(durationMs) else "--:--"
        // A sheet that could not be timed when it loaded gets one retry, now that
        // the player knows how long the track is.
        if (timingRetryPending && durationMs > 5_000L) {
            timingRetryPending = false
            loadForCurrent()
            return
        }
        // Interpolate the tick, then let the view binary-search and spring from it.
        smooth.onTick(positionMs, playing)
        syncView.setPosition(corrected)
        // Lyric memories: count each line once, when it becomes the active one.
        val current = Lrc.indexAt(lines, corrected)
        if (current >= 0 && current != memoryIndex) rememberLine(current)
        findViewById<ImageButton>(R.id.btnPlay).setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    override fun onDestroy() {
        if (timingPanelOpen) finishTimingSheet(save = false)
        timingHandler.removeCallbacks(widgetPreviewRefresh)
        super.onDestroy()
        mood?.release()
        player.removeListener(this)
    }

    /**
     * Scrolls the lyric sheet to [index] and marks it, so arriving from a search
     * lands on the remembered line rather than the top of the song.
     *
     * The view has no rows until it has been measured, and [syncView.jumpTo] leaves a
     * pending request in that case — so this retries for a few frames instead of
     * guessing at a delay.
     */
    private fun highlightLine(index: Int, attempts: Int) {
        if (attempts <= 0) return
        if (lines.isEmpty()) {
            syncView.postDelayed({ highlightLine(index, attempts - 1) }, 40L)
            return
        }
        val target = index.coerceIn(0, lines.lastIndex)
        syncView.jumpTo(target)
        syncView.flashLine(target)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        const val EXTRA_FIND = "find_lyrics"
        private const val REQ_MEMORY_PHOTO = 0x51

        /** Opened straight into the lyric editor (used by Song info → Edit tags). */
        const val EXTRA_EDIT = "edit_lyrics"

        /** Lyric line to scroll to and flash, used by search-by-lyric. */
        const val EXTRA_HIGHLIGHT = "highlight_line"

        /** How many frames to keep trying to seed the playhead before the rows exist. */
        private const val SEED_RETRIES = 6
        private const val REQ_IMPORT = 3001
        private const val REQ_EXPORT = 3002
        private const val STATE_TIMING_OPEN = "timing_open"
        private const val STATE_TIMING_URI = "timing_uri"
        private const val STATE_TIMING_ORIGINAL = "timing_original"
        private const val STATE_TIMING_DRAFT = "timing_draft"
    }
}
