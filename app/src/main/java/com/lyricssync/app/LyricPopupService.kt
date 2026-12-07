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
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricsFinder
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
    private lateinit var linesView: LyricPopupView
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
        titleView = card.findViewById(R.id.popupTitle)
        artistView = card.findViewById(R.id.popupArtist)
        spinner = card.findViewById(R.id.popupProgress)
        linesView.wordByWord = prefs.lyricWordByWord
        linesView.scale = prefs.lyricScale
        cardRoot.findViewById<ImageButton>(R.id.popupClose).setOnClickListener { closeWithAnimation() }
        cardRoot.findViewById<ImageButton>(R.id.popupAdd).setOnClickListener { refreshLyrics(manual = true) }
        cardRoot.findViewById<ImageButton>(R.id.popupMore).setOnClickListener { showMore() }
        cardRoot.findViewById<ImageButton>(R.id.popupTextOptions).setOnClickListener { showTextOptions() }
        linesView.setOnClickListener { openLyrics() }
        card.findViewById<View>(R.id.popupHeader).setOnClickListener { openLyrics() }

        val width = (resources.displayMetrics.widthPixels * 0.94f).toInt()
        val margin = (resources.displayMetrics.widthPixels * 0.03f).toInt()
        val minHeight = (resources.displayMetrics.heightPixels * 0.16f).toInt()
        val maxHeight = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val cardHeight = prefs.cardHeight.coerceIn(minHeight, maxHeight)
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
            y = if (prefs.cardY > 0) prefs.cardY else (resources.displayMetrics.heightPixels * 0.12f).toInt()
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
                        if (!dragging) view.performClick()
                        prefs.cardY = params.y
                        return true
                    }
                }
                return false
            }
        }
        cardRoot.findViewById<View>(R.id.popupDrag).setOnTouchListener(drag)

        // Corner grip: vertical drag changes the card height (Musixmatch-style).
        var resizeStartY = 0f
        var resizeStartHeight = 0
        cardRoot.findViewById<View>(R.id.popupResize).setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeStartY = event.rawY
                    resizeStartHeight = params.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val delta = (event.rawY - resizeStartY).toInt()
                    params.height = (resizeStartHeight + delta).coerceIn(minHeight, maxHeight)
                    runCatching { windowManager.updateViewLayout(cardRoot, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs.cardHeight = params.height
                    view.performClick()
                    true
                }
                else -> false
            }
        }

        // Small scale-in so the card arrives rather than appearing.
        cardRoot.scaleX = 0.92f
        cardRoot.scaleY = 0.92f
        cardRoot.alpha = 0f
        runCatching { windowManager.addView(cardRoot, params) }
            .onSuccess {
                cardRoot.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
                    .start()
            }
            .onFailure {
                stopSelf()
                return false
            }
        shown = true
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
            linesView.setContent(emptyList(), -1)
            linesView.setBadge("")
            linesView.setProgress(0f)
            return
        }
        titleView.text = prefs.displayTitle(track.uri, track.title)
        artistView.text = prefs.displayArtist(track.uri, track.subtitle)
        val position = player.positionMs
        val duration = player.durationMs
        linesView.setPlayhead(position)
        val index = Lrc.indexAt(lines, position)
        if (index != activeIndex) {
            activeIndex = index
            linesView.setContent(lines, index)
        }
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
            linesView.setContent(lines, Lrc.indexAt(lines, player.positionMs))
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

    /** Local `.lrc` beside the audio first, then the app's saved copy. */
    private fun loadLocal(track: Track): Pair<List<LyricLine>, String> {
        MediaRepository.siblingLrc(track.folder)?.let { file ->
            val parsed = runCatching { Lrc.parse(file.readText()).sorted().lines }.getOrNull()
            if (!parsed.isNullOrEmpty()) return parsed to "synced"
        }
        val stored = LyricsStore.library(filesDir).song(idFor(track))
        val source = stored?.source.orEmpty()
        if (stored != null && stored.lrc.isNotBlank()) {
            return Lrc.parse(stored.lrc).sorted().lines to source
        }
        return emptyList<LyricLine>() to ""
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
                linesView.setContent(lines, Lrc.indexAt(lines, player.positionMs))
                Toast.makeText(this, "Lyrics found · ${found.source}", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** Overflow menu of the card: everything the sheet offers, without leaving. */
    private fun showMore() {
        val items = arrayOf("Floating card", "Lyrics options", "Queue", "Favourite", "Edit lyrics", "Find lyrics", "Close card")
        runCatching {
            android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                .setTitle("Lyric card")
                .setItems(items) { _, index ->
                    when (index) {
                        0 -> openLyrics()
                        1 -> showTextOptions()
                        2 -> {
                            openLyrics()
                            Toast.makeText(this, "Queue is on the Now Playing screen", Toast.LENGTH_SHORT).show()
                        }
                        3 -> toggleFavourite()
                        4 -> openLyrics()
                        5 -> refreshLyrics(manual = true)
                        6 -> closeWithAnimation()
                    }
                }
                .show()
        }
    }

    private fun toggleFavourite() {
        val track = player.current() ?: return
        val added = prefs.toggleBookmark(track)
        Toast.makeText(this, if (added) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
    }

    /** Quick text options: word-by-word, font size and close. */
    private fun showTextOptions() {
        val options = arrayOf(
            (if (prefs.lyricWordByWord) "✓ " else "") + "Word by word",
            "Font: " + listOf("Small", "Normal", "Large").getOrElse(prefs.lyricFontStep) { "Normal" } + " (tap to change)",
            "Open full lyric options",
            "Close card"
        )
        runCatching {
            android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
                .setTitle("Text options")
                .setItems(options) { _, index ->
                    when (index) {
                        0 -> {
                            prefs.lyricWordByWord = !prefs.lyricWordByWord
                            linesView.wordByWord = prefs.lyricWordByWord
                            showTextOptions()
                        }
                        1 -> {
                            prefs.lyricFontStep = (prefs.lyricFontStep + 1) % 3
                            linesView.scale = prefs.lyricScale
                            showTextOptions()
                        }
                        2 -> {
                            openLyrics()
                            stopSelf()
                        }
                        3 -> closeWithAnimation()
                    }
                }
                .show()
        }
    }

    /**
     * Shrinks the card toward the corner and fades it before the service stops,
     * so tapping × never leaves a hard cut on screen.
     */
    private fun closeWithAnimation() {
        if (closing) return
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
        main.removeCallbacks(ticker)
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
