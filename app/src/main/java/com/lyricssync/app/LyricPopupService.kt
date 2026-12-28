package com.lyricssync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricTiming
import com.lyricssync.app.lrc.LyricsFinder
import com.lyricssync.app.lrc.LyricsSync
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import java.io.File
import kotlin.math.abs

/**
 * The Musixmatch-style floating lyric card.
 *
 * A `TYPE_APPLICATION_OVERLAY` window that stays on top of whatever app is in
 * front, follows the real player second by second, and can be dragged
 * anywhere. Lyrics come from the sibling `.lrc`, the app store, or - when the
 * user turned online lyrics on - from [LyricsFinder].
 */
class LyricPopupService : Service(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private lateinit var card: View
    private lateinit var linesView: com.lyricssync.app.ui.PopupLyricsView
    private lateinit var shell: com.lyricssync.app.ui.PopupCardShell
    private lateinit var liveDot: com.lyricssync.app.ui.PulseDot

    /** The card's accent: the cover's colour, so the overlay belongs to the song. */
    private var accent = 0xFF7C5CFF.toInt()

    /**
     * Energy source for the bloom. The mood engine only exists where the living UI
     * is switched on, so the card can own one quietly: no listener, no UI of its
     * own, just the band energy the bloom needs.
     */
    private var moodEngine: com.lyricssync.app.mood.MoodEngine? = null

    /** Which track the accent was derived from, so the cover loads once. */
    private var lastAccentKey: String? = null

    /** Set when the lyrics loaded before the player knew the track length. */
    private var timingRetryPending = false
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var cardRoot: View
    private lateinit var params: WindowManager.LayoutParams

    private val main = Handler(Looper.getMainLooper())
    private var shown = false
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var dragging = false
    private var touchDownX = 0f
    private var touchDownY = 0f

    private var trackKey: String? = null
    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -2
    private var fetching = false
    private var closing = false
    private var minContentHeight = 0
    private lateinit var bubbleView: ImageView
    private lateinit var menuView: View
    private lateinit var menuRows: android.widget.LinearLayout
    private var bubbleDownX = 0f
    private var bubbleDownY = 0f
    private var bubbleMoved = false

    private var maxContentHeight = 0

    /** Set when a fully faded card should accept a tap anywhere to come back. */
    private var ghosted = false
    private var lastPlaying = false
    private var lastLevel = -1

    /**
     * Watches for the transparency preferences changing while the card is up, so a
     * change in Settings or the full lyric sheet applies without a restart.
     */
    private val prefsWatcher = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Prefs.ACTION_CARD_STYLE || !shown) return
            applyTransparency(animate = true)
        }
    }

    private var removeOffsetListener: (() -> Unit)? = null

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            main.postDelayed(this, 160L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = PlayerController.get(this)
        prefs = Prefs(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createChannel()
        player.addListener(this)
        removeOffsetListener = prefs.addLyricOffsetListener { uri, _ ->
            if (shown && uri == player.current()?.uri) {
                main.post { if (shown) tick() }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(prefsWatcher, android.content.IntentFilter(Prefs.ACTION_CARD_STYLE),
                    Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(prefsWatcher, android.content.IntentFilter(Prefs.ACTION_CARD_STYLE))
            }
        }
        main.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification())
        if (!showCard()) {
            stopSelf()
            return START_NOT_STICKY
        }
        refreshLyrics()
        return START_STICKY
    }

    // ----------------------------------------------------------------- window

    private fun showCard(): Boolean {
        if (shown) return true
        if (!canDrawOverlays()) {
            Toast.makeText(this, "Allow display over other apps to use the lyric card", Toast.LENGTH_LONG).show()
            return false
        }
        cardRoot = LayoutInflater.from(this).inflate(R.layout.view_lyric_popup, null)
        card = cardRoot.findViewById(R.id.popupCard)
        linesView = card.findViewById(R.id.popupLines)
        shell = cardRoot.findViewById(R.id.popupShell)
        liveDot = cardRoot.findViewById(R.id.popupState)
        titleView = card.findViewById(R.id.popupTitle)
        artistView = card.findViewById(R.id.popupArtist)
        spinner = card.findViewById(R.id.popupProgress)
        menuView = cardRoot.findViewById(R.id.popupMenu)
        menuRows = cardRoot.findViewById(R.id.popupMenuRows)
        linesView.wordByWord = prefs.lyricWordByWord
        linesView.scale = prefs.lyricScale
        linesView.setPlaying(player.isPlaying)
        startEnergyEngine()
        cardRoot.findViewById<ImageButton>(R.id.popupClose).setOnClickListener { closeWithAnimation() }
        cardRoot.findViewById<ImageButton>(R.id.popupAdd).setOnClickListener { refreshLyrics(manual = true) }
        cardRoot.findViewById<ImageButton>(R.id.popupMore).setOnClickListener { showMore() }
        cardRoot.findViewById<ImageButton>(R.id.popupTextOptions).setOnClickListener { cycleTextSize() }
        // Musixmatch gestures: tap the words (or the header) to expand into the full
        // sheet, drag the card down past a threshold to minimise to a bubble.
        linesView.setOnClickListener {
            // An open menu swallows the first tap; then a faded card restores; then
            // a plain tap opens the sheet.
            if (menuView.visibility == View.VISIBLE) {
                hideMenu()
            } else if (!restoreIfDimmed()) {
                openLyrics()
            }
        }

        // The bubble under the card is 56 dp plus an 8 dp gap plus 4 dp of margin.
        val bubbleArea = BUBBLE_AREA_DP
        minContentHeight = dp(150)
        maxContentHeight = (resources.displayMetrics.heightPixels * 0.80f).toInt() - dp(bubbleArea)
        val contentHeight = (if (prefs.cardHeight > 0) prefs.cardHeight else dp(216))
            .coerceIn(minContentHeight, maxContentHeight)
        prefs.cardHeight = contentHeight
        val cardHeight = contentHeight + dp(bubbleArea)
        val width = (resources.displayMetrics.widthPixels * 0.94f).toInt()
        val margin = (resources.displayMetrics.widthPixels * 0.03f).toInt()
        params = WindowManager.LayoutParams(
            width,
            cardHeight,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = margin
            y = if (prefs.cardY > 0) prefs.cardY else (resources.displayMetrics.heightPixels * 0.06f).toInt()
            // Never park the card (plus its × bubble) off the bottom of the screen.
            if (y + cardHeight > resources.displayMetrics.heightPixels) {
                y = (resources.displayMetrics.heightPixels - cardHeight).coerceAtLeast(0)
            }
        }

        val drag = object : View.OnTouchListener {
            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragging = false
                        touchDownX = event.rawX
                        touchDownY = event.rawY
                        dragOffsetX = params.x
                        dragOffsetY = params.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchDownX).toInt()
                        val dy = (event.rawY - touchDownY).toInt()
                        if (abs(dx) > 12 || abs(dy) > 12) dragging = true
                        if (dragging) {
                            params.x = (dragOffsetX + dx).coerceAtLeast(0)
                            params.y = (dragOffsetY + dy).coerceAtLeast(0)
                            runCatching { windowManager.updateViewLayout(cardRoot, params) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val dropped = (event.rawY - touchDownY)
                        if (!dragging) {
                            openLyrics()
                        } else if (dropped > dp(MINIMISE_DRAG_DP)) {
                            // Dragged well down: shrink to a bubble instead of parking
                            // the card over whatever is underneath.
                            minimise()
                        } else {
                            prefs.cardY = params.y
                        }
                        dragging = false
                        return true
                    }
                }
                return false
            }
        }
        card.findViewById<View>(R.id.popupHeader).setOnTouchListener(drag)
        // Long-press the card body anywhere to cycle the transparency in place.
        card.setOnLongClickListener {
            cycleTransparency()
            true
        }

        // The middle grip of the bottom strip: drag up/down to resize, or tap to
        // jump between the short (three-line) and tall (five-line) shapes.
        var resizeStartY = 0f
        var resizeStartHeight = 0
        var resizing = false
        cardRoot.findViewById<View>(R.id.popupResize).setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeStartY = event.rawY
                    resizeStartHeight = params.height
                    resizing = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val delta = (event.rawY - resizeStartY).toInt()
                    if (abs(delta) > 8) resizing = true
                    if (resizing) {
                        params.height = (resizeStartHeight + delta)
                            .coerceIn(minContentHeight + dp(bubbleArea), maxContentHeight + dp(bubbleArea))
                        runCatching { windowManager.updateViewLayout(cardRoot, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (resizing) {
                        prefs.cardHeight = params.height - dp(bubbleArea)
                    } else {
                        toggleCardHeight()
                    }
                    resizing = false
                    true
                }
                else -> false
            }
        }

        // One-time hint: the card is see-through now, and a double-tap fades it.
        if (!prefs.cardGestureHint) {
            prefs.cardGestureHint = true
            Toast.makeText(
                this,
                "Tap and hold the card to cycle solid · clear · ghost",
                Toast.LENGTH_LONG
            ).show()
        }
        // See-through lyrics: the fill fades, the words do not. `shown` must be true
        // here or the first paint would skip the level and open as solid glass.
        shown = true
        applyTransparency(animate = false)

        // Small scale-in so the card arrives rather than appearing. A card that is
        // meant to start faded keeps its (possibly low) target alpha.
        val startAlpha = if (prefs.cardAutoFade && player.isPlaying) prefs.cardFadedAlpha / 255f else 1f
        cardRoot.scaleX = 0.92f
        cardRoot.scaleY = 0.92f
        cardRoot.alpha = 0f
        runCatching { windowManager.addView(cardRoot, params) }
            .onSuccess {
                cardRoot.animate().alpha(startAlpha).scaleX(1f).scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
                    .start()
            }
            .onFailure {
                stopSelf()
                return false
            }
        return true
    }

    // --------------------------------------------------------- transparency

    /**
     * Applies the stored transparency level and the auto-fade state to the card.
     *
     * The level drives the *fill* (via [CardTransparency]) and the scrim behind the
     * words; the auto-fade drives the *window* alpha, so the lyrics dim toward a
     * watermark while a song plays and come back the moment it pauses.
     */
    private fun applyTransparency(animate: Boolean) {
        if (!shown) return
        val level = com.lyricssync.app.ui.CardTransparency.clamp(prefs.cardTransparency)
        // The style goes on first, then the transparency level on top of it: the
        // level is a modifier, and applying it last is what lets a style keep its
        // own identity while the level lightens it.
        val style = com.lyricssync.app.ui.CardStyle.of(prefs.cardStyle)
        runCatching { shell.setStyle(style) }
        runCatching { linesView.setStyle(style) }
        com.lyricssync.app.ui.CardTransparency.apply(card, linesView, level, shell)
        com.lyricssync.app.ui.CardTransparency.tintActions(cardRoot, tintFor(level))
        lastLevel = level
        updateWindowAlpha(animate)
    }

    /** Actions stay white-ish; on ghost they sit directly on the page. */
    private fun tintFor(level: Int): Int =
        if (level == com.lyricssync.app.ui.CardTransparency.GHOST) 0xE6FFFFFF.toInt()
        else 0xFFFFFFFF.toInt()

    /**
     * Fades the whole card while playing when auto-fade is on. Never below the
     * point where the words stop being readable — [CardTransparency]'s scrim is what
     * allows that floor to be as low as it is.
     */
    private fun updateWindowAlpha(animate: Boolean) {
        if (!shown) return
        val playing = player.isPlaying
        val shouldFade = prefs.cardAutoFade && playing
        if (shouldFade == ghosted && !animate) {
            // Nothing to do, but keep the alpha in sync after a rebuild.
            cardRoot.alpha = if (shouldFade) prefs.cardFadedAlpha / 255f else 1f
            return
        }
        ghosted = shouldFade
        val target = if (shouldFade) prefs.cardFadedAlpha / 255f else 1f
        if (animate && shown) {
            cardRoot.animate().cancel()
            cardRoot.animate().alpha(target).setDuration(if (shouldFade) 420L else 260L).start()
        } else {
            cardRoot.alpha = target
        }
        // At the faded level a stray tap should bring the card back, not open lyrics.
        cardRoot.tag = if (shouldFade) "dimmed" else "card"
    }

    /** A tap on a fully dimmed card restores it instead of navigating away. */
    private fun restoreIfDimmed(): Boolean {
        if (!ghosted) return false
        ghosted = false
        cardRoot.animate().cancel()
        cardRoot.animate().alpha(1f).setDuration(220L).start()
        main.postDelayed({ if (shown) updateWindowAlpha(animate = true) }, 2600L)
        return true
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this)

    private fun openLyrics() {
        val intent = Intent(this, LyricsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(intent) }
    }

    // ----------------------------------------------------------------- lyrics

    private fun tick() {
        val track = player.current()
        val key = track?.let { "${it.id}:${it.uri}" }
        if (key != trackKey) {
            trackKey = key
            refreshLyrics()
        }
        if (track == null) {
            linesView.setPlaying(false)
            linesView.setContent(emptyList(), -1)
            linesView.setBadge("")
            linesView.setProgress(0f)
            return
        }
        if (prefs.cardTransparency != lastLevel) applyTransparency(animate = true)
        if (player.isPlaying != lastPlaying) {
            lastPlaying = player.isPlaying
            updateWindowAlpha(animate = true)
        }
        // The view owns its frame clock; the service only supplies playback state.
        linesView.setPlaying(player.isPlaying)
        titleView.text = prefs.displayTitle(track.uri, track.title)
        artistView.text = prefs.displayArtist(track.uri, track.subtitle)
        // The song changed: the card's accent comes from the new cover, and the
        // energy engine re-attaches to the new audio session.
        if (key != lastAccentKey) {
            lastAccentKey = key
            startEnergyEngine()
            com.lyricssync.app.ui.Artwork.load(this, track, 96) { bitmap ->
                if (bitmap == null) return@load
                val palette = com.lyricssync.app.ui.ColorPalette.from(bitmap)
                // The cover's own colour is often very dark; lift it enough to glow.
                applyAccent(com.lyricssync.app.ui.ColorPalette.mix(palette.primary, -0x1, 0.42f) or 0xFF000000.toInt())
            }
        }
        // Same look-ahead from the floating card, which is often the only surface
        // running while the app is in the background.
        com.lyricssync.app.lrc.LyricPrefetcher.prefetchNext(this, player)
        val position = player.positionMs
        val duration = player.durationMs
        if (timingRetryPending && duration > 5_000L) {
            timingRetryPending = false
            refreshLyrics()
            return
        }
        // Same per-song correction the lyrics sheet applies, so the floating card
        // and the sheet never disagree about where a line starts.
        val offset = prefs.lyricOffset(track.uri)
        val corrected = LyricTiming.correctedPosition(position, offset)
        linesView.setPlayhead(corrected)
        // The bloom and the live dot follow the music. Cheap: a float each.
        val energy = if (prefs.moodEngine) (moodEngine?.energy ?: computedEnergy()) else computedEnergy()
        linesView.setEnergy(energy)
        shell.setEnergy(energy)
        liveDot.setEnergy(energy)
        liveDot.setPlaying(player.isPlaying)
        // Same rules as the sheet: the bold belongs to a sung line, and a stamp
        // that is replaced within a second is not a line change.
        val index = com.lyricssync.app.lrc.ActiveLine.activeAt(lines, corrected)
        if (index != activeIndex) {
            activeIndex = index
            linesView.setContent(lines, index)
        }
        // Untimed and no length to estimate from (yet): say so on the card rather
        // than leaving the first line pinned while the song plays on.
        if (index < 0 && lines.isNotEmpty() && lines.none { it.isTimed }) {
            linesView.setBadge("untimed")
        }
    }

    /**
     * Starts the card's own mood engine when the living UI is on. It is the same
     * class the lyric sheet uses, with no listener attached: all the card wants is
     * [com.lyricssync.app.mood.MoodEngine.energy] for the bloom.
     */
    private fun startEnergyEngine() {
        if (!prefs.moodEngine) return
        if (moodEngine == null) {
            moodEngine = com.lyricssync.app.mood.MoodEngine(this).apply {
                listenerEnergy = null
            }
        }
        moodEngine?.stop()
        val started = moodEngine?.start(player.audioSessionId, object : com.lyricssync.app.mood.MoodEngine.Listener {
            override fun onMood(mood: com.lyricssync.app.mood.Mood, energy: Float, live: Boolean) = Unit
        }) ?: false
        if (!started) moodEngine?.stop()
    }

    /**
     * Energy when no visualizer is available (no capture permission, or a device
     * that refuses one). A slow synthetic swell keeps the card breathing instead of
     * leaving it perfectly still, which is what "not working" looked like.
     */
    private fun computedEnergy(): Float {
        if (!player.isPlaying) return 0.05f
        val t = (android.os.SystemClock.uptimeMillis() % 2400L) / 2400f
        val wave = kotlin.math.sin(t * (2 * Math.PI).toFloat()).toFloat()
        return (0.16f + 0.14f * wave).coerceIn(0f, 1f)
    }

    /** Paints the accent derived from the album cover onto every live element. */
    private fun applyAccent(color: Int) {
        accent = color
        linesView.setAccent(color)
        shell.setAccent(color)
        liveDot.setAccent(color)
    }

    /** Loads local lyrics first; the network is only used when enabled. */
    private fun refreshLyrics(manual: Boolean = false) {
        val track = player.current()
        if (track == null) {
            lines = emptyList()
            linesView.setContent(emptyList(), -1)
            linesView.setBadge("")
            return
        }
        val local = loadLocal(track)
        lines = local.first
        activeIndex = -2
        if (local.first.isNotEmpty()) {
            linesView.setContent(
                lines,
                com.lyricssync.app.lrc.ActiveLine.activeAt(
                    lines,
                    LyricTiming.correctedPosition(player.positionMs, prefs.lyricOffset(track.uri))
                )
            )
            linesView.setBadge(local.second.tag())
            if (!manual) return
        }
        if (!prefs.onlineLyrics) {
            if (manual) {
                linesView.setBadge("online lyrics are off")
                Toast.makeText(this, "Online lyrics are off — turn on Settings → Lyrics", Toast.LENGTH_LONG).show()
            } else {
                linesView.setContent(emptyList(), -1)
                linesView.setBadge("no lyrics")
            }
            return
        }
        fetchOnline(track)
    }

    /**
     * Local `.lrc` beside the audio first, then the app's saved copy, then the
     * bundled demo text. Plain lyrics are given estimated timings so the card
     * still rolls with the song instead of freezing on the first line.
     */
    private fun loadLocal(track: Track): Pair<List<LyricLine>, String> {
        val loaded: Pair<List<LyricLine>, String> = run {
            MediaRepository.siblingLrc(track.folder)?.let { file ->
                val parsed = runCatching { Lrc.parse(file.readText()).sorted().lines }.getOrNull()
                if (!parsed.isNullOrEmpty()) return@run parsed to "synced"
            }
            val stored = LyricsStore.library(filesDir).song(idFor(track))
            if (stored != null && stored.lrc.isNotBlank()) {
                return@run Lrc.parse(stored.lrc).sorted().lines to stored.source
            }
            com.lyricssync.app.demo.DemoLyrics.forTrack(track)?.let { demo ->
                return@run Lrc.parse(demo).sorted().lines to "demo lyrics"
            }
            emptyList<LyricLine>() to ""
        }
        val duration = player.durationMs.takeIf { it > 0L } ?: track.durationMs
        val prepared = LyricsSync.prepare(loaded.first, duration, prefs.estimateTiming)
        // Same retry as the sheet: no length yet means the estimate was skipped.
        timingRetryPending = duration <= 0L && loaded.first.isNotEmpty() &&
            prepared.lines.any { !it.isTimed }
        return prepared.lines to LyricsSync.label(loaded.second, prepared)
    }

    private fun idFor(track: Track): String = "track-" + track.uri.hashCode().toUInt().toString(16)

    private fun String.tag(): String = when {
        isBlank() -> ""
        contains("estimated", ignoreCase = true) -> "estimated timing"
        contains("sync", ignoreCase = true) -> "synced"
        length > 20 -> take(20)
        else -> this
    }

    private fun fetchOnline(track: Track) {
        if (fetching) return
        fetching = true
        linesView.setBadge("searching…")
        spinner.visibility = View.VISIBLE
        val duration = track.durationMs.takeIf { it > 0 } ?: player.durationMs
        Thread {
            val found = LyricsFinder.lookup(track.title, track.subtitle, duration, prefs.estimateTiming)
            main.post {
                fetching = false
                spinner.visibility = View.GONE
                if (player.current()?.id != track.id) return@post
                if (found == null) {
                    linesView.setBadge("no match found")
                    return@post
                }
                val parsed = Lrc.parse(found.text).sorted().lines
                lines = parsed
                activeIndex = -2
                linesView.setBadge(found.source.tag())
                linesView.setContent(
                    lines,
                    com.lyricssync.app.lrc.ActiveLine.activeAt(
                        lines,
                        LyricTiming.correctedPosition(player.positionMs, prefs.lyricOffset(track.uri))
                    )
                )
                Toast.makeText(this, "Lyrics found · ${found.source}", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** Overflow menu of the card: everything the sheet offers, without leaving. */
    /**
     * The ⋮ menu, drawn **inside the overlay card**.
     *
     * This used to be an `AlertDialog` built on the Service context, which can never
     * find a window token — the dialog either throws `BadTokenException` or silently
     * never appears, so the button read as dead. A menu row that lives in the same
     * window as the card always works.
     */
    private fun showMore() {
        val level = com.lyricssync.app.ui.CardTransparency.label(prefs.cardTransparency)
        showMenu(
            "Lyric card",
            listOf(
                "Open the lyric sheet" to { openLyrics(); hideMenu() },
                "Text options" to { showTextOptions() },
                "See-through: $level" to { cycleTransparency() },
                "Fade while playing: " + (if (prefs.cardAutoFade) "on" else "off") to {
                    toggleAutoFade()
                },
                "Favourite" to { toggleFavourite(); hideMenu() },
                "Find lyrics again" to { refreshLyrics(manual = true); hideMenu() },
                "Close the card" to { hideMenu(); closeWithAnimation() }
            )
        )
    }

    /** Builds and shows the in-card menu with [rows]; a back row closes it. */
    private fun showMenu(title: String, rows: List<Pair<String, () -> Unit>>) {
        val colors = com.lyricssync.app.ui.Theme.colors(this)
        menuRows.removeAllViews()
        menuRows.addView(android.widget.TextView(this).apply {
            text = title
            setTextColor(colors.textSecondary)
            textSize = 12f
            letterSpacing = 0.08f
            setPadding(dp(12), dp(6), dp(12), dp(10))
        })
        rows.forEach { (label, action) ->
            menuRows.addView(android.widget.TextView(this).apply {
                text = label
                setTextColor(colors.textPrimary)
                textSize = 15f
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = com.lyricssync.app.ui.Theme.rounded(0x1FFFFFFF, dp(14).toFloat())
                isClickable = true
                setOnClickListener { runCatching { action() } }
            }, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }
        menuView.visibility = View.VISIBLE
        menuView.alpha = 0f
        menuView.animate().alpha(1f).setDuration(140L).start()
    }

    private fun hideMenu() {
        if (!::menuView.isInitialized || menuView.visibility != View.VISIBLE) return
        menuView.animate().alpha(0f).setDuration(120L)
            .withEndAction { menuView.visibility = View.GONE }
            .start()
    }

    private fun toggleFavourite() {
        val track = player.current() ?: return
        val added = prefs.toggleBookmark(track)
        Toast.makeText(this, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
    }

    /**
     * The reference card has a single "A" in its bottom-left: tapping it steps
     * the lyric type Small → Normal → Large and says which one you landed on.
     * Nothing is opened on screen, so it also works over the lock screen.
     */
    private fun cycleTextSize() {
        prefs.lyricFontStep = (prefs.lyricFontStep + 1) % 3
        linesView.scale = prefs.lyricScale
        val label = listOf("Small", "Normal", "Large").getOrElse(prefs.lyricFontStep) { "Normal" }
        Toast.makeText(this, "Lyric text: $label", Toast.LENGTH_SHORT).show()
    }

    /** Quick text options, also inside the card: word-by-word, size, transparency. */
    private fun showTextOptions() {
        val font = listOf("Small", "Normal", "Large").getOrElse(prefs.lyricFontStep) { "Normal" }
        val level = com.lyricssync.app.ui.CardTransparency.label(prefs.cardTransparency)
        showMenu(
            "Text options",
            listOf(
                (if (prefs.lyricWordByWord) "✓ " else "") + "Word by word" to {
                    prefs.lyricWordByWord = !prefs.lyricWordByWord
                    linesView.wordByWord = prefs.lyricWordByWord
                    showTextOptions()
                },
                "Font: $font" to {
                    prefs.lyricFontStep = (prefs.lyricFontStep + 1) % 3
                    linesView.scale = prefs.lyricScale
                    showTextOptions()
                },
                "Style: ${com.lyricssync.app.ui.CardStyle.of(prefs.cardStyle).label}" to {
                    cycleStyle()
                    showTextOptions()
                },
                "See-through: $level" to {
                    cycleTransparency()
                    showTextOptions()
                },
                "Fade while playing: " + (if (prefs.cardAutoFade) "on" else "off") to {
                    toggleAutoFade()
                    showTextOptions()
                },
                "Full lyric options" to { openLyrics(); hideMenu() },
                "Close the card" to { hideMenu(); closeWithAnimation() }
            )
        )
    }

    /** Steps Solid → Clear → Ghost → Solid, with a toast naming the new level. */
    private fun cycleTransparency() {
        val next = (prefs.cardTransparency + 1) % 3
        prefs.cardTransparency = next
        applyTransparency(animate = true)
        Toast.makeText(
            this,
            when (next) {
                com.lyricssync.app.ui.CardTransparency.SOLID -> "Lyrics card: solid glass"
                com.lyricssync.app.ui.CardTransparency.GHOST -> "Lyrics card: ghost — text only"
                else -> "Lyrics card: clear — glass fades, lyrics stay"
            },
            Toast.LENGTH_SHORT
        ).show()
    }

    /**
     * Steps to the next card style, naming the one it landed on.
     *
     * The style is the interesting choice now, so it is one tap from the card rather
     * than three taps into Settings — the card is where you notice you want a
     * different one.
     */
    private fun cycleStyle() {
        val styles = com.lyricssync.app.ui.CardStyle.STYLES
        val index = (com.lyricssync.app.ui.CardStyle.indexOf(prefs.cardStyle) + 1) % styles.size
        prefs.cardStyle = styles[index].key
        applyTransparency(animate = true)
        Toast.makeText(this, "Card style: ${styles[index].label}", Toast.LENGTH_SHORT).show()
    }

    /** Turns the playing-time fade on or off; the words dim, they never vanish. */
    private fun toggleAutoFade() {
        prefs.cardAutoFade = !prefs.cardAutoFade
        applyTransparency(animate = true)
        Toast.makeText(
            this,
            if (prefs.cardAutoFade) "The card now fades while a song plays — tap it to bring it back"
            else "The card stays fully visible",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** True while the card is parked as a small bubble at its last position. */
    private var minimised = false

    /**
     * Shrinks the card into a 56 dp bubble at the same spot. Tapping the bubble
     * restores the card; the bubble itself is draggable.
     */
    private fun minimise() {
        if (minimised) return
        hideMenu()
        minimised = true
        val metrics = resources.displayMetrics
        val bubble = dp(BUBBLE_DP)
        params.width = bubble
        params.height = bubble
        params.x = (params.x + dp(BUBBLE_AREA_DP) / 2).coerceIn(0, metrics.widthPixels - bubble)
        params.y = (params.y + dp(BUBBLE_AREA_DP) / 2).coerceIn(0, metrics.heightPixels - bubble)
        cardRoot.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(140L)
            .withEndAction {
                cardRoot.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                    .start()
            }
            .start()
        card.visibility = View.GONE
        bubbleView.visibility = View.VISIBLE
        runCatching { windowManager.updateViewLayout(cardRoot, params) }
        Toast.makeText(this, "Tap the bubble to bring the lyrics back", Toast.LENGTH_SHORT).show()
    }

    /** Restores the card from the bubble with the same spring it arrived with. */
    private fun expand() {
        if (!minimised) return
        minimised = false
        val content = if (prefs.cardHeight > 0) prefs.cardHeight else dp(216)
        params.width = (resources.displayMetrics.widthPixels * 0.94f).toInt()
        params.height = content + dp(BUBBLE_AREA_DP)
        params.x = (resources.displayMetrics.widthPixels * 0.03f).toInt()
        params.y = prefs.cardY.coerceIn(0, resources.displayMetrics.heightPixels - params.height)
        card.visibility = View.VISIBLE
        bubbleView.visibility = View.GONE
        cardRoot.scaleX = 0.8f
        cardRoot.scaleY = 0.8f
        cardRoot.animate().scaleX(1f).scaleY(1f).setDuration(200L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
        runCatching { windowManager.updateViewLayout(cardRoot, params) }
    }

    /**
     * Animated jump between the two shapes in the screenshots: a short card that
     * shows about three lines, and a tall one that shows five or more.
     */
    private fun toggleCardHeight() {
        if (!shown) return
        val short = dp(216)
        val tall = (maxContentHeight * 0.72f).toInt()
        val isShort = (params.height - dp(BUBBLE_AREA_DP)) <= (short + tall) / 2
        animateHeight(if (isShort) tall else short)
    }

    /** Slides the window's height to [contentHeight] with a short eased tween. */
    private fun animateHeight(contentHeight: Int) {
        val from = params.height
        val to = (contentHeight + dp(BUBBLE_AREA_DP)).coerceIn(minContentHeight + dp(BUBBLE_AREA_DP), maxContentHeight + dp(BUBBLE_AREA_DP))
        if (from == to) return
        prefs.cardHeight = to - dp(BUBBLE_AREA_DP)
        val animator = android.animation.ValueAnimator.ofInt(from, to).apply {
            duration = 220L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { value ->
                params.height = value.animatedValue as Int
                // Keep the card inside the screen: growing downwards could push
                // the × bubble past the bottom edge.
                val screen = resources.displayMetrics.heightPixels
                if (params.y + params.height > screen) {
                    params.y = (screen - params.height).coerceAtLeast(0)
                }
                runCatching { windowManager.updateViewLayout(cardRoot, params) }
            }
            start()
        }
        runCatching { animator.start() }
    }

    /**
     * Shrinks the card toward the corner and fades it before the service stops,
     * so tapping × never leaves a hard cut on screen.
     */
    private fun closeWithAnimation() {
        if (closing) return
        hideMenu()
        closing = true
        runCatching {
            cardRoot.animate()
                .alpha(0f)
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(160L)
                .withEndAction { stopSelf() }
                .start()
        }.onFailure { stopSelf() }
    }

    // --------------------------------------------------------------- lifecycle

    override fun onTrackChanged(track: Track?) {
        trackKey = null
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        // The ticker drives the card; nothing to do here.
    }

    override fun onDestroy() {
        super.onDestroy()
        moodEngine?.release()
        moodEngine = null
        main.removeCallbacks(ticker)
        removeOffsetListener?.invoke()
        removeOffsetListener = null
        runCatching { unregisterReceiver(prefsWatcher) }
        player.removeListener(this)
        if (shown) {
            runCatching { windowManager.removeView(cardRoot) }
            shown = false
        }
        if (prefs.lyricPopup) prefs.lyricPopup = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ----------------------------------------------------------- notification

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Floating lyrics", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps the lyric card running over other apps"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
        )
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val close = PendingIntent.getService(
            this, 1,
            Intent(this, LyricPopupService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification_music)
            .setContentTitle("Floating lyrics")
            .setContentText("Following the playing song")
            .setContentIntent(open)
            .addAction(0, "Stop", close)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "lyric_popup"
        const val NOTIFICATION_ID = 4202
        const val ACTION_STOP = "com.lyricssync.app.action.STOP_POPUP"

        /** Height reserved under the card for the round × bubble, in dp. */
        private const val BUBBLE_AREA_DP = 68

        /** Diameter of the minimised bubble. */
        private const val BUBBLE_DP = 56

        /** How far the card must be dragged down before it minimises. */
        private const val MINIMISE_DRAG_DP = 90

        fun start(context: Context) {
            val intent = Intent(context, LyricPopupService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LyricPopupService::class.java))
        }

        fun toggle(context: Context): Boolean {
            val prefs = Prefs(context)
            val enable = !prefs.lyricPopup
            prefs.lyricPopup = enable
            if (enable) start(context) else stop(context)
            return enable
        }
    }
}
