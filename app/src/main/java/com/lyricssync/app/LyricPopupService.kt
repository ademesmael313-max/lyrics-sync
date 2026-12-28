package com.lyricssync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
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
import com.lyricssync.app.ui.LyricIslandTiming
import com.lyricssync.app.ui.LyricIslandView
import kotlin.math.abs

/**
 * Owns the overlay window and playback data for the single [LyricIslandView].
 * Lyrics still come from the sibling `.lrc`, the app store, or the optional online
 * lookup. The island owns all internal motion; this service never animates the
 * WindowManager bounds frame by frame.
 */
class LyricPopupService : Service(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private lateinit var island: LyricIslandView
    private lateinit var linesView: com.lyricssync.app.ui.PopupLyricsView
    private lateinit var shell: com.lyricssync.app.ui.PopupCardShell
    private lateinit var liveDot: com.lyricssync.app.ui.PulseDot
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var cardRoot: FrameLayout
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var menuView: View
    private lateinit var menuRows: LinearLayout

    private var accent = 0xFF7C5CFF.toInt()
    private var moodEngine: com.lyricssync.app.mood.MoodEngine? = null
    private var lastAccentKey: String? = null
    private var timingRetryPending = false

    private val main = Handler(Looper.getMainLooper())
    private var shown = false
    private var windowAdded = false
    private var closing = false
    private var fetching = false

    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var dragging = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchSlop = 0
    private var longPressFired = false
    private var longPressCancelled = false

    private var trackKey: String? = null
    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -2
    private var ghosted = false
    private var lastPlaying = false
    private var lastLevel = -1

    private var minContentHeight = 0
    private var maxContentHeight = 0

    // During a morph the window is temporarily the safe screen area. These values
    // let the island travel inside it without another WindowManager update per frame.
    private var morphWindowActive = false
    private var morphStartX = 0
    private var morphStartY = 0
    private var morphEndX = 0
    private var morphEndY = 0
    private var currentMorphX = 0
    private var currentMorphY = 0
    private var fittingWindow = false
    private val safeInsets = Rect()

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

    private val longPressRunnable = Runnable {
        if (shown && !dragging && !longPressCancelled && !longPressFired) {
            longPressFired = true
            island.performLongClick()
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = PlayerController.get(this)
        prefs = Prefs(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        createChannel()
        player.addListener(this)
        removeOffsetListener = prefs.addLyricOffsetListener { uri, _ ->
            if (shown && uri == player.current()?.uri) main.post { if (shown) tick() }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(
                    prefsWatcher,
                    android.content.IntentFilter(Prefs.ACTION_CARD_STYLE),
                    Context.RECEIVER_NOT_EXPORTED
                )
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
        cardRoot = LayoutInflater.from(this).inflate(R.layout.view_lyric_popup, null) as FrameLayout
        island = cardRoot.findViewById(R.id.popupCard)
        linesView = island.lyricView
        shell = island.shellView
        liveDot = cardRoot.findViewById(R.id.popupState)
        titleView = cardRoot.findViewById(R.id.popupTitle)
        artistView = cardRoot.findViewById(R.id.popupArtist)
        spinner = cardRoot.findViewById(R.id.popupProgress)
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
        island.setOnClickListener { onIslandTap() }
        // Stage 1 keeps the existing long-press transparency action. Stage 2 will
        // replace it with playback controls and a different gesture hint.
        island.setOnLongClickListener {
            cycleTransparency()
            true
        }
        island.setOnTouchListener(dragListener)

        island.onMorphStarted = { beginMorphWindow(it) }
        island.onMorphProgress = { updateMorphPosition(it) }
        island.onMorphFinished = { fitSettledWindow(it) }
        island.onManualSizeSelected = { selected -> prefs.islandSize = selected.name }

        val maxHeight = (resources.displayMetrics.heightPixels * 0.82f).toInt()
            .coerceAtLeast(dp(220))
        minContentHeight = dp(280).coerceAtMost(maxHeight)
        maxContentHeight = maxHeight
        val contentHeight = (if (prefs.cardHeight > 0) prefs.cardHeight else dp(320))
            .coerceIn(minContentHeight, maxContentHeight)
        prefs.cardHeight = contentHeight
        island.cardHeightPx = contentHeight
        val initialSize = LyricIslandView.Size.fromKey(prefs.islandSize)
        island.setInitialSize(initialSize)
        // Register the track that produced the restored layout. Otherwise the first
        // ticker pass would mistake it for a song change and discard that layout.
        trackKey = player.current()?.let { "${it.id}:${it.uri}" }

        val bounds = safeBounds()
        island.setAvailableBounds(bounds.width(), bounds.height())
        val (width, height) = island.windowSize(initialSize)
        val defaultX = bounds.left + ((bounds.width() - width) / 2).coerceAtLeast(0)
        val defaultY = bounds.top + (resources.displayMetrics.heightPixels * 0.06f).toInt()
        val savedPosition = prefs.cardX >= 0
        val initialX = if (savedPosition) prefs.cardX else defaultX
        // Older installs only have cardY. Keep that position when upgrading;
        // cardX == -1 means no saved horizontal position, not no saved Y.
        val initialY = if (savedPosition || prefs.cardY > 0) prefs.cardY else defaultY
        params = WindowManager.LayoutParams(
            width,
            height,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX.coerceIn(bounds.left, (bounds.right - width).coerceAtLeast(bounds.left))
            y = initialY.coerceIn(bounds.top, (bounds.bottom - height).coerceAtLeast(bounds.top))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }
        cardRoot.findViewById<View>(R.id.popupClose).visibility =
            if (initialSize == LyricIslandView.Size.CARD) View.VISIBLE else View.GONE

        cardRoot.setOnApplyWindowInsetsListener { _, insets ->
            updateSafeInsets(insets)
            if (windowAdded && !morphWindowActive && !fittingWindow && ::params.isInitialized) {
                fitSettledWindow(island.currentSize)
            }
            insets
        }

        if (!prefs.cardGestureHint) {
            prefs.cardGestureHint = true
            Toast.makeText(
                this,
                "Tap to cycle pill · line · card. Tap and hold for card options.",
                Toast.LENGTH_LONG
            ).show()
        }

        shown = true
        applyTransparency(animate = false)
        val startAlpha = if (prefs.cardAutoFade && player.isPlaying) prefs.cardFadedAlpha / 255f else 1f
        cardRoot.alpha = 0f
        cardRoot.scaleX = 0.96f
        cardRoot.scaleY = 0.96f
        runCatching { windowManager.addView(cardRoot, params) }
            .onSuccess {
                windowAdded = true
                updateSafeInsets()
                fitSettledWindow(initialSize)
                if (animationsEnabled()) {
                    cardRoot.animate().alpha(startAlpha).scaleX(1f).scaleY(1f)
                        .setDuration(200L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
                        .start()
                } else {
                    cardRoot.alpha = startAlpha
                    cardRoot.scaleX = 1f
                    cardRoot.scaleY = 1f
                }
            }
            .onFailure {
                shown = false
                windowAdded = false
                stopSelf()
                return false
            }
        return true
    }

    private val dragListener = object : View.OnTouchListener {
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // A new touch takes over cleanly instead of fighting a running morph.
                    if (island.isMorphing) island.completeMorph()
                    dragging = false
                    longPressFired = false
                    longPressCancelled = false
                    touchDownX = event.rawX
                    touchDownY = event.rawY
                    dragOffsetX = params.x
                    dragOffsetY = params.y
                    main.removeCallbacks(longPressRunnable)
                    main.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchDownX).toInt()
                    val dy = (event.rawY - touchDownY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        dragging = true
                        longPressCancelled = true
                        main.removeCallbacks(longPressRunnable)
                    }
                    if (dragging) {
                        val bounds = safeBounds()
                        params.x = (dragOffsetX + dx).coerceIn(
                            bounds.left, (bounds.right - params.width).coerceAtLeast(bounds.left)
                        )
                        params.y = (dragOffsetY + dy).coerceIn(
                            bounds.top, (bounds.bottom - params.height).coerceAtLeast(bounds.top)
                        )
                        updateWindowLayout()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPressRunnable)
                    if (!dragging && !longPressFired && !longPressCancelled) view.performClick()
                    if (dragging) savePosition()
                    dragging = false
                    longPressCancelled = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPressRunnable)
                    dragging = false
                    longPressCancelled = false
                    return true
                }
            }
            return true
        }
    }

    private fun onIslandTap() {
        if (!shown) return
        if (menuView.visibility == View.VISIBLE) {
            hideMenu()
        } else if (!restoreIfDimmed()) {
            island.cycleSize()
        }
    }

    private fun savePosition() {
        prefs.cardX = params.x
        prefs.cardY = params.y
    }

    /** Enlarge once at morph start; internal animation happens inside this window. */
    private fun beginMorphWindow(size: LyricIslandView.Size) {
        if (!shown || !windowAdded || closing) return
        val bounds = safeBounds()
        if (!morphWindowActive) {
            morphStartX = params.x
            morphStartY = params.y
            morphWindowActive = true
            params.x = bounds.left
            params.y = bounds.top
            params.width = bounds.width()
            params.height = bounds.height()
            updateWindowLayout()
        } else {
            morphStartX = currentMorphX
            morphStartY = currentMorphY
        }
        val (targetWidth, targetHeight) = island.windowSize(size)
        morphEndX = morphStartX.coerceIn(
            bounds.left, (bounds.right - targetWidth).coerceAtLeast(bounds.left)
        )
        morphEndY = morphStartY.coerceIn(
            bounds.top, (bounds.bottom - targetHeight).coerceAtLeast(bounds.top)
        )
        currentMorphX = morphStartX
        currentMorphY = morphStartY
        island.translationX = (morphStartX - bounds.left).toFloat()
        island.translationY = (morphStartY - bounds.top).toFloat()
        cardRoot.findViewById<View>(R.id.popupClose).visibility = View.GONE
    }

    private fun updateMorphPosition(fraction: Float) {
        if (!morphWindowActive) return
        val bounds = safeBounds()
        val x = morphStartX + (morphEndX - morphStartX) * fraction
        val y = morphStartY + (morphEndY - morphStartY) * fraction
        currentMorphX = x.toInt()
        currentMorphY = y.toInt()
        island.translationX = (x - bounds.left).toFloat()
        island.translationY = (y - bounds.top).toFloat()
    }

    /** Fit the final shape once, leaving no invisible close/resize strip behind. */
    private fun fitSettledWindow(size: LyricIslandView.Size) {
        if (!shown || !windowAdded || !::params.isInitialized || fittingWindow) return
        fittingWindow = true
        try {
            val bounds = safeBounds()
            island.setAvailableBounds(bounds.width(), bounds.height())
            val (requestedWidth, requestedHeight) = island.windowSize(size)
            params.width = requestedWidth.coerceAtMost(bounds.width())
            params.height = requestedHeight.coerceAtMost(bounds.height())
            val desiredX = if (morphWindowActive) morphEndX else params.x
            val desiredY = if (morphWindowActive) morphEndY else params.y
            params.x = desiredX.coerceIn(
                bounds.left, (bounds.right - params.width).coerceAtLeast(bounds.left)
            )
            params.y = desiredY.coerceIn(
                bounds.top, (bounds.bottom - params.height).coerceAtLeast(bounds.top)
            )
            if (morphWindowActive) {
                island.translationX = 0f
                island.translationY = 0f
                morphWindowActive = false
            }
            cardRoot.findViewById<View>(R.id.popupClose).visibility =
                if (size == LyricIslandView.Size.CARD) View.VISIBLE else View.GONE
            if (size != LyricIslandView.Size.CARD) hideMenu()
            updateWindowLayout()
        } finally {
            fittingWindow = false
        }
    }

    private fun updateWindowLayout() {
        if (!windowAdded) return
        runCatching { windowManager.updateViewLayout(cardRoot, params) }
    }

    private fun updateSafeInsets(insets: android.view.WindowInsets? = cardRoot.rootWindowInsets) {
        if (insets == null) return
        safeInsets.set(
            insets.stableInsetLeft,
            insets.stableInsetTop,
            insets.stableInsetRight,
            insets.stableInsetBottom
        )
    }

    private fun safeBounds(): Rect {
        val metrics = resources.displayMetrics
        val left = safeInsets.left.coerceIn(0, metrics.widthPixels / 2)
        val top = safeInsets.top.coerceIn(0, metrics.heightPixels / 2)
        val right = (metrics.widthPixels - safeInsets.right.coerceIn(0, metrics.widthPixels / 2))
            .coerceAtLeast(left + 1)
        val bottom = (metrics.heightPixels - safeInsets.bottom.coerceIn(0, metrics.heightPixels / 2))
            .coerceAtLeast(top + 1)
        return Rect(left, top, right, bottom)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!shown || !windowAdded || !::island.isInitialized) return
        updateSafeInsets()
        val wasMorphing = morphWindowActive
        val x = currentMorphX
        val y = currentMorphY
        island.refreshMetrics()
        if (wasMorphing) {
            morphWindowActive = false
            params.x = x
            params.y = y
            island.translationX = 0f
            island.translationY = 0f
        }
        fitSettledWindow(island.currentSize)
    }

    // --------------------------------------------------------- transparency

    private fun applyTransparency(animate: Boolean) {
        if (!shown) return
        val level = com.lyricssync.app.ui.CardTransparency.clamp(prefs.cardTransparency)
        val style = com.lyricssync.app.ui.CardStyle.of(prefs.cardStyle)
        island.setStyle(style)
        island.setTransparency(level)
        com.lyricssync.app.ui.CardTransparency.apply(island, linesView, level, shell)
        com.lyricssync.app.ui.CardTransparency.tintActions(cardRoot, tintFor(level))
        lastLevel = level
        updateWindowAlpha(animate)
    }

    private fun tintFor(level: Int): Int =
        if (level == com.lyricssync.app.ui.CardTransparency.GHOST) 0xE6FFFFFF.toInt()
        else 0xFFFFFFFF.toInt()

    private fun updateWindowAlpha(animate: Boolean) {
        if (!shown) return
        val shouldFade = prefs.cardAutoFade && player.isPlaying
        if (shouldFade == ghosted && !animate) {
            cardRoot.alpha = if (shouldFade) prefs.cardFadedAlpha / 255f else 1f
            return
        }
        ghosted = shouldFade
        val target = if (shouldFade) prefs.cardFadedAlpha / 255f else 1f
        if (animate && shown && animationsEnabled()) {
            cardRoot.animate().cancel()
            cardRoot.animate().alpha(target).setDuration(if (shouldFade) 420L else 260L).start()
        } else {
            cardRoot.animate().cancel()
            cardRoot.alpha = target
        }
        cardRoot.tag = if (shouldFade) "dimmed" else "card"
    }

    private fun restoreIfDimmed(): Boolean {
        if (!ghosted) return false
        ghosted = false
        cardRoot.animate().cancel()
        if (animationsEnabled()) {
            cardRoot.animate().alpha(1f).setDuration(220L).start()
        } else {
            cardRoot.alpha = 1f
        }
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

    private fun animationsEnabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            this.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            this.contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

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
            if (::island.isInitialized) {
                // The saved size is restored when the overlay is launched. A manual
                // choice is a per-song override; a real song change returns to the
                // automatic card behavior instead of carrying that override forward.
                island.resetForTrack(LyricIslandView.Size.CARD)
            }
            refreshLyrics()
        }
        if (track == null) {
            island.setPlaying(false)
            island.setContent(emptyList(), -1)
            island.setPlayback(0L, null, false)
            linesView.setBadge("")
            linesView.setProgress(0f)
            titleView.text = "Nothing playing"
            artistView.text = ""
            return
        }
        if (prefs.cardTransparency != lastLevel) applyTransparency(animate = true)
        if (player.isPlaying != lastPlaying) {
            lastPlaying = player.isPlaying
            updateWindowAlpha(animate = true)
        }
        island.setPlaying(player.isPlaying)
        titleView.text = prefs.displayTitle(track.uri, track.title)
        artistView.text = prefs.displayArtist(track.uri, track.subtitle)
        if (key != lastAccentKey) {
            lastAccentKey = key
            startEnergyEngine()
            val requestKey = key
            com.lyricssync.app.ui.Artwork.load(this, track, 256) { bitmap ->
                if (trackKey != requestKey) return@load
                island.setCover(bitmap)
                if (bitmap == null) {
                    applyAccent(0xFF7C5CFF.toInt())
                } else {
                    val palette = com.lyricssync.app.ui.ColorPalette.from(bitmap)
                    applyAccent(
                        com.lyricssync.app.ui.ColorPalette.mix(palette.primary, -0x1, 0.42f) or
                            0xFF000000.toInt()
                    )
                }
            }
        }
        com.lyricssync.app.lrc.LyricPrefetcher.prefetchNext(this, player)
        val position = player.positionMs
        val duration = player.durationMs
        if (timingRetryPending && duration > 5_000L) {
            timingRetryPending = false
            refreshLyrics()
            return
        }
        val corrected = LyricTiming.correctedPosition(position, prefs.lyricOffset(track.uri))
        linesView.setPlayhead(corrected)
        val energy = if (prefs.moodEngine) (moodEngine?.energy ?: computedEnergy()) else computedEnergy()
        island.setEnergy(energy)
        shell.setEnergy(energy)
        liveDot.setEnergy(energy)
        liveDot.setPlaying(player.isPlaying)
        val index = com.lyricssync.app.lrc.ActiveLine.activeAt(lines, corrected)
        if (index != activeIndex) {
            activeIndex = index
            linesView.setContent(lines, index)
        }
        if (index < 0 && lines.isNotEmpty() && lines.none { it.isTimed }) {
            linesView.setBadge("untimed")
        }
        if (!dragging) {
            val gap = LyricIslandTiming.longGap(lines, index, corrected)
            island.setPlayback(corrected, gap, player.isPlaying)
        }
    }

    private fun startEnergyEngine() {
        if (!prefs.moodEngine) return
        if (moodEngine == null) {
            moodEngine = com.lyricssync.app.mood.MoodEngine(this).apply { listenerEnergy = null }
        }
        moodEngine?.stop()
        val started = moodEngine?.start(player.audioSessionId, object : com.lyricssync.app.mood.MoodEngine.Listener {
            override fun onMood(mood: com.lyricssync.app.mood.Mood, energy: Float, live: Boolean) = Unit
        }) ?: false
        if (!started) moodEngine?.stop()
    }

    private fun computedEnergy(): Float {
        if (!player.isPlaying) return 0.05f
        val t = (android.os.SystemClock.uptimeMillis() % 2400L) / 2400f
        val wave = kotlin.math.sin(t * (2 * Math.PI).toFloat()).toFloat()
        return (0.16f + 0.14f * wave).coerceIn(0f, 1f)
    }

    private fun applyAccent(color: Int) {
        accent = color
        island.setAccent(color)
        liveDot.setAccent(color)
    }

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

    // --------------------------------------------------------------- menu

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
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }
        menuView.animate().cancel()
        menuView.visibility = View.VISIBLE
        if (animationsEnabled()) {
            menuView.alpha = 0f
            menuView.animate().alpha(1f).setDuration(140L).start()
        } else {
            menuView.alpha = 1f
        }
    }

    private fun hideMenu() {
        if (!::menuView.isInitialized || menuView.visibility != View.VISIBLE) return
        menuView.animate().cancel()
        if (!animationsEnabled()) {
            menuView.alpha = 1f
            menuView.visibility = View.GONE
            return
        }
        menuView.animate().alpha(0f).setDuration(120L)
            .withEndAction { menuView.visibility = View.GONE }.start()
    }

    private fun toggleFavourite() {
        val track = player.current() ?: return
        val added = prefs.toggleBookmark(track)
        Toast.makeText(this, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
    }

    private fun cycleTextSize() {
        prefs.lyricFontStep = (prefs.lyricFontStep + 1) % 3
        linesView.scale = prefs.lyricScale
        val label = listOf("Small", "Normal", "Large").getOrElse(prefs.lyricFontStep) { "Normal" }
        Toast.makeText(this, "Lyric text: $label", Toast.LENGTH_SHORT).show()
    }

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

    private fun cycleStyle() {
        val styles = com.lyricssync.app.ui.CardStyle.STYLES
        val index = (com.lyricssync.app.ui.CardStyle.indexOf(prefs.cardStyle) + 1) % styles.size
        prefs.cardStyle = styles[index].key
        applyTransparency(animate = true)
        Toast.makeText(this, "Card style: ${styles[index].label}", Toast.LENGTH_SHORT).show()
    }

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

    private fun closeWithAnimation() {
        if (closing) return
        closing = true
        hideMenu()
        if (island.isMorphing) island.completeMorph()
        cardRoot.animate().cancel()
        if (!animationsEnabled()) {
            stopSelf()
            return
        }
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
        val newKey = track?.let { "${it.id}:${it.uri}" }
        // Queue notifications can report the same track; only a real song change
        // ends the current song's manual-size override.
        if (newKey != trackKey) trackKey = null
    }

    override fun onProgress(positionMs: Long, durationMs: Long) = Unit

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        main.removeCallbacks(longPressRunnable)
        if (::island.isInitialized) island.cancelMorph()
        moodEngine?.release()
        moodEngine = null
        removeOffsetListener?.invoke()
        removeOffsetListener = null
        runCatching { unregisterReceiver(prefsWatcher) }
        player.removeListener(this)
        if (windowAdded) runCatching { windowManager.removeView(cardRoot) }
        windowAdded = false
        shown = false
        if (prefs.lyricPopup) prefs.lyricPopup = false
        super.onDestroy()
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
