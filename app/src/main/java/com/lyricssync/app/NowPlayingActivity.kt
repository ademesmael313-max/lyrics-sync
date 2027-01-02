package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.GradientDrawable
import android.transition.ChangeBounds
import android.transition.ChangeImageTransform
import android.transition.Fade
import android.transition.Transition
import android.transition.TransitionSet
import android.view.animation.PathInterpolator
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.PlaybackService
import com.lyricssync.app.player.RepeatMode
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.ArtworkSheet
import com.lyricssync.app.ui.ColorPalette
import com.lyricssync.app.ui.DragLayout
import com.lyricssync.app.ui.Equalizer
import com.lyricssync.app.ui.LiquidHeartView
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.QueueSheet
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.ui.TrackSheet

/** Full screen player: artwork, palette-tinted background, transport, shortcuts. */
class NowPlayingActivity : Activity(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var colors: Theme.Colors

    private lateinit var wash: View
    private lateinit var art: ImageView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var album: TextView
    private lateinit var seek: com.lyricssync.app.ui.HeatmapSeekBar
    private lateinit var heatmap: com.lyricssync.app.player.ReplayHeatmap
    private lateinit var position: TextView
    private lateinit var duration: TextView
    private lateinit var playButton: ImageButton
    private lateinit var shuffle: ImageButton
    private lateinit var like: LiquidHeartView
    private lateinit var origin: TextView
    private lateinit var artFrame: View
    private lateinit var barArt: ImageView
    private lateinit var barTitle: TextView
    private lateinit var barArtist: TextView
    private lateinit var barSeek: SeekBar
    private lateinit var barPlay: ImageButton
    private lateinit var repeatButton: ImageButton
    private lateinit var preview: com.lyricssync.app.ui.LyricsPreview
    private lateinit var originCaption: TextView
    private lateinit var bottomBar: View
    private lateinit var bottomBarGradient: GradientDrawable

    /** Set once, after the entrance animation, so the sheet is not touched mid-rise. */
    private var mood: com.lyricssync.app.mood.MoodShell? = null
    private var moodLayer: com.lyricssync.app.mood.MoodBackdrop? = null
    private var moodBadge: com.lyricssync.app.mood.MoodBadge? = null
    private var scrubbing = false
    private var lastHeatRefresh = 0L
    private var lastTrackKey: String? = null
    private var removeBookmarkListener: (() -> Unit)? = null
    private var artworkRequest = 0L
    private var lastPlayPauseState: Boolean? = null
    private var hasResumedOnce = false
    private val activePlayPauseDrawables = ArrayList<AnimatedVectorDrawable>(2)
    private var paletteAnimator: ValueAnimator? = null
    private var activePaletteFrame: PaletteFrame? = null
    private var targetPaletteFrame: PaletteFrame? = null
    private var paletteInitialized = false
    private var paletteScreenVisible = true
    private var paletteResumeImmediate = false
    private var currentArtwork: android.graphics.Bitmap? = null
    private var paletteArtworkReady = false
    private var paletteArtworkApplied = false
    private val animatedWashStops = IntArray(3)
    private val transitionHandler = Handler(Looper.getMainLooper())
    private var enterTransitionPending = false
    private val enterTransitionTimeout = Runnable { releasePostponedEnterTransition() }

    /** True when this screen was reached by swiping the mini player up. */
    private var openedBySwipe = false

    /** True once a downward drag has started closing the sheet. */
    private var dismissByDrag = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openedBySwipe = intent?.getBooleanExtra(EXTRA_SWIPED, false) == true
        val animationsEnabled = android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f
        ) != 0f
        configurePlayerTransitions()
        enterTransitionPending = animationsEnabled
        if (enterTransitionPending) {
            postponeEnterTransition()
            transitionHandler.postDelayed(enterTransitionTimeout, ENTER_ART_TIMEOUT_MS)
        }
        setContentView(R.layout.activity_now_playing)
        player = PlayerController.get(this)
        prefs = Prefs(this)
        colors = Theme.colors(this)
        player.addListener(this)
        Theme.apply(this)
        bind()
        watchBookmarks()
        Theme.watch(this)
        render(forceArt = true)
        // Populate the preview and the related shelf on first open; later updates
        // arrive through onTrackChanged.
        current()?.let { track ->
            preview.load(track)
            // The library query is a MediaStore scan, so it waits for the first
            // frame: the player must draw before the shelf is filled in.
            window.decorView.postDelayed({ showRelatedFor(track) }, 260L)
        }
    }

    private fun configurePlayerTransitions() {
        if (android.provider.Settings.Global.getFloat(
                contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            ) == 0f || android.provider.Settings.Global.getFloat(
                contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f
            ) == 0f
        ) return
        val curve = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        val sharedIn = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(ChangeBounds())
            addTransition(ChangeImageTransform())
            addTransition(com.lyricssync.app.ui.AlbumArtRadiusTransition())
            duration = OPEN_TRANSITION_MS
            interpolator = curve
        }
        val sharedOut = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(ChangeBounds())
            addTransition(ChangeImageTransform())
            addTransition(com.lyricssync.app.ui.AlbumArtRadiusTransition())
            duration = CLOSE_TRANSITION_MS
            interpolator = curve
        }
        window.sharedElementEnterTransition = sharedIn
        window.sharedElementReturnTransition = sharedOut
        window.enterTransition = TransitionSet().apply {
            addTransition(Fade(Fade.IN).apply { duration = OPEN_TRANSITION_MS; startDelay = 70L })
            addTransition(android.transition.Slide(android.view.Gravity.BOTTOM).apply {
                duration = OPEN_TRANSITION_MS
                startDelay = 70L
                interpolator = curve
                excludeTarget(R.id.npArt, true)
            })
        }
        window.returnTransition = TransitionSet().apply {
            addTransition(Fade(Fade.OUT).apply { duration = CLOSE_TRANSITION_MS })
            addTransition(android.transition.Slide(android.view.Gravity.BOTTOM).apply {
                duration = CLOSE_TRANSITION_MS
                interpolator = curve
                excludeTarget(R.id.npArt, true)
            })
        }
    }

    private fun releasePostponedEnterTransition() {
        if (!enterTransitionPending) return
        enterTransitionPending = false
        transitionHandler.removeCallbacks(enterTransitionTimeout)
        startPostponedEnterTransition()
    }

    private fun bind() {
        wash = findViewById(R.id.nowPlayingWash)
        // Paint an opaque theme wash immediately; the first artwork frame reuses
        // this drawable and snaps to its palette without an entrance animation.
        wash.background = Theme.wash(colors.surface, colors.surfaceAlt, colors.background)
        wash.alpha = 1f
        art = findViewById(R.id.npArt)
        art.setTag(R.id.album_art_corner_radius, 20f * resources.displayMetrics.density)
        art.clipToOutline = true
        art.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height,
                    (view.getTag(R.id.album_art_corner_radius) as Float))
            }
        }
        title = findViewById(R.id.npTitle)
        artist = findViewById(R.id.npArtist)
        album = findViewById(R.id.npAlbum)
        seek = findViewById(R.id.npSeek)
        heatmap = com.lyricssync.app.player.ReplayHeatmap(this)
        position = findViewById(R.id.npPosition)
        duration = findViewById(R.id.npDuration)
        playButton = findViewById(R.id.npPlay)
        shuffle = findViewById(R.id.npShuffleSmall)
        like = findViewById(R.id.npLike)
        origin = findViewById(R.id.npOrigin)
        artFrame = findViewById(R.id.npArtFrame)
        barArt = findViewById(R.id.npBarArt)
        barTitle = findViewById(R.id.npBarTitle)
        barArtist = findViewById(R.id.npBarArtist)
        barSeek = findViewById(R.id.npBarSeek)
        barPlay = findViewById(R.id.npBarPlay)
        repeatButton = findViewById(R.id.npRepeat)
        originCaption = findViewById(R.id.npOriginCaption)
        styleBar()
        // Establish readable theme colors immediately, even while artwork is
        // decoding. The first artwork palette is still a snap, not a morph.
        applyStaticWash(immediate = true)

        // The wash is a vertical gradient, so scrolling or the first layout can
        // change the colour behind the title. Re-resolve only the current frame;
        // this does not start a second animator or replace the gradient.
        wash.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            activePaletteFrame?.let { applyPaletteFrame(it) }
        }
        title.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            activePaletteFrame?.let { applyPaletteFrame(it) }
        }
        artist.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            activePaletteFrame?.let { applyPaletteFrame(it) }
        }
        findViewById<android.widget.ScrollView>(R.id.npScroll).setOnScrollChangeListener {
                _, _, _, _, _ -> activePaletteFrame?.let { applyPaletteFrame(it) }
            }

        // Glass lyric pill on the artwork plus a large tap target on the cover.
        preview = com.lyricssync.app.ui.LyricsPreview(this)
        preview.attach { openLyrics() }
        findViewById<View>(R.id.npLyricPill).setOnClickListener { openLyrics() }
        findViewById<View>(R.id.npLyricPill).setOnLongClickListener {
            startActivity(Intent(this, LyricsActivity::class.java).putExtra(LyricsActivity.EXTRA_FIND, true))
            true
        }
        Theme.pressable(findViewById(R.id.npLyricPill), 0.86f)
        Theme.pressable(findViewById(R.id.npPlay), 0.92f)
        Theme.pressable(findViewById(R.id.npRepeat), 0.8f)
        Theme.pressable(findViewById(R.id.npShuffleSmall), 0.8f)
        listOf(R.id.npAddQueue, R.id.npMore, R.id.npInfo, R.id.npVolume, R.id.npEqualizerBtn)
            .forEach { Theme.pressable(findViewById(it), 0.8f) }
        // Window transitions now own the screen/content reveal; a per-view alpha/slide
        // here would race the shared-element bounds and clip animation.
        // Mood layer goes in after the artwork has landed.
        findViewById<View>(R.id.nowPlayingRoot).postDelayed({ bindMood() }, 80L)

        findViewById<View>(R.id.npCollapse).setOnClickListener { finish() }
        // Song info has its own button again: it is the one thing people look for
        // here and it does not belong two taps deep inside an options menu.
        findViewById<View>(R.id.npInfo).setOnClickListener { current()?.let { showSongInfo(it) } }
        attachSheetSwipe()
        attachCoverSwipe()
        findViewById<View>(R.id.npArt).setOnClickListener { current()?.let { showCoverActions(it) } }
        findViewById<View>(R.id.npArt).setOnLongClickListener {
            openLyrics()
            true
        }
        playButton.setOnClickListener { PlaybackService.start(this); player.toggle() }
        barPlay.setOnClickListener { PlaybackService.start(this); player.toggle() }
        findViewById<View>(R.id.npRepeat).setOnClickListener {
            toast(
                when (player.cycleRepeat()) {
                    RepeatMode.OFF -> "Repeat off"
                    RepeatMode.ALL -> "Repeat queue"
                    RepeatMode.ONE -> "Repeat song"
                }
            )
            renderRepeat()
        }
        barSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) {
                    seek.setProgress(value.toLong())
                    seek.invalidate()
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) { scrubbing = true }

            override fun onStopTrackingTouch(bar: SeekBar) {
                scrubbing = false
                player.seekTo(bar.progress.toLong())
            }
        })
        Theme.pressable(barPlay, 0.88f)
        Theme.pressable(findViewById(R.id.npRepeat), 0.8f)
        findViewById<View>(R.id.npNext).setOnClickListener { player.next() }
        findViewById<View>(R.id.npPrevious).setOnClickListener { player.previous() }
        shuffle.setOnClickListener {
            val on = player.toggleShuffle()
            toast(if (on) "Shuffle on" else "Shuffle off")
            Motion.pop(shuffle, 1.15f)
            shuffle.setColorFilter(if (on) colors.accent else colors.textSecondary)
        }
        // Repeat lives in the action row next to shuffle, like the reference.
        findViewById<View>(R.id.npRepeat).setOnLongClickListener {
            player.cycleRepeat()
            renderRepeat()
            true
        }
        findViewById<View>(R.id.npAddQueue).setOnClickListener {
            current()?.let {
                player.append(listOf(it))
                toast("Added to queue")
            }
        }
        findViewById<View>(R.id.npMore).setOnClickListener { current()?.let { showOptions(it) } }
        findViewById<View>(R.id.npVolume).setOnClickListener { showVolume() }
        findViewById<View>(R.id.npEqualizerBtn).setOnClickListener { Equalizer.show(this) }
        like.onFavoriteToggle = {
            val track = current()
            if (track == null) {
                null
            } else {
                // Keep the existing storage API as the only favorite source of truth.
                val added = prefs.toggleBookmark(track, this)
                toast(if (added) "Bookmarked" else "Bookmark removed")
                added
            }
        }
        findViewById<View>(R.id.npQueue).setOnClickListener { QueueSheet.show(this, player) }

        seek.listener = object : com.lyricssync.app.ui.HeatmapSeekBar.OnSeekListener {
            override fun onStartTracking() {
                scrubbing = true
            }

            override fun onProgressChanged(progressMs: Long, fromUser: Boolean) {
                if (fromUser) position.text = Lrc.clock(progressMs)
            }

            override fun onStopTracking(progressMs: Long) {
                scrubbing = false
                player.seekTo(progressMs)
                // The service records the jump; reload the bars so the peak is fresh.
                current()?.uri?.let { seek.setHeat(heatmap.buckets(it)) }
            }
        }

        // Artwork is a plain square the width of the content column. It used to be
        // clamped to half the screen height, which letterboxed the cover and left
        // the striped, mis-scaled look on tall phones.
        artFrame.post {
            val width = artFrame.width
            if (width <= 0) return@post
            artFrame.layoutParams.height = width
            artFrame.requestLayout()
            attachCoverParallax(width)
        }
    }

    /**
     * Cover parallax.
     *
     * Two small movements read as depth:
     *  - **Scroll parallax.** The cover drifts against the scroll (slower than the
     *    page, and slightly larger as it goes), so it feels like it sits behind the
     *    text rather than on the same sheet of paper.
     *  - **Tilt.** Finger movement on the cover itself shifts the artwork inside its
     *    frame by a few dp, like a lenticular card. It springs back on release, so
     *    the cover settles instead of staying skewed.
     *
     * The parallax is only attached to [art] inside the frame, not the frame itself:
     * moving the frame would fight the measured square layout.
     */
    private fun attachCoverParallax(coverSize: Int) {
        if (coverSize <= 0) return
        if (art.getTag(R.id.npArt) == "parallax") return
        art.setTag(R.id.npArt, "parallax")
        // Room for the artwork to shift without exposing the frame behind it.
        val overflow = (coverSize * PARALLAX_SCALE - coverSize) / 2f
        art.scaleX = PARALLAX_SCALE
        art.scaleY = PARALLAX_SCALE
        art.translationY = 0f

        val scroll = findViewById<android.widget.ScrollView>(R.id.npScroll)
        scroll.setOnScrollChangeListener { _, _, top, _, _ ->
            // 0 → cover still at the top of the page; grows into a slow drift.
            val drift = (-top * PARALLAX_DRIFT).coerceIn(-overflow, overflow)
            // A swipe is moving the cover on purpose; a scroll-set translation in the
            // middle of it would snap the artwork back under the finger.
            if (!coverSwipeActive) art.translationY = drift
            // The cover also eases out of focus as it leaves, which sells the depth.
            val fade = (1f - (-top / (coverSize * 1.6f)).coerceIn(0f, 0.28f))
            art.alpha = fade
            // This listener replaces the fallback one installed in bind().
            activePaletteFrame?.let { applyPaletteFrame(it) }
        }

        art.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (coverSwipeActive) return@setOnTouchListener true
                    val dx = ((event.x / coverSize) - 0.5f) * 2f
                    val dy = ((event.y / coverSize) - 0.5f) * 2f
                    view.translationX = (-dx * overflow * 0.55f)
                    view.translationY = (-dy * overflow * 0.55f)
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    view.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(420L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.6f))
                        .start()
                    false
                }
                else -> false
            }
        }
    }

    /**
     * Drag the sheet down to close it.
     *
     * The screen had no downward gesture at all: it could be entered by swiping the
     * mini player up, but the only way back was the small collapse chevron, which is
     * what made the whole page feel stuck. This is attached to the [DragLayout] host
     * rather than to the ScrollView, so the drag is only claimed once the page is
     * already scrolled to the top — otherwise the gesture is the page scrolling,
     * which is what a finger moving down on the middle of a scrolled page means.
     *
     * Past [SHEET_DISMISS_DP] it closes; short of that it springs back, with the
     * sheet dimming as it descends so the gesture shows where it is going. Closing
     * this way always plays the collapse animation, since the user has just dragged
     * downwards and the transition should continue in that direction.
     */
    private fun attachSheetSwipe() {
        val density = resources.displayMetrics.density
        val threshold = SHEET_DISMISS_DP * density
        val scroll = findViewById<android.widget.ScrollView>(R.id.npScroll)
        val root = findViewById<View>(R.id.nowPlayingRoot)
        val host = findViewById<DragLayout>(R.id.npDragHost)
        host.direction = DragLayout.DOWN
        host.canStart = { !scroll.canScrollVertically(-1) }
        // A downward press that starts on the cover means "previous song", not
        // "close the sheet". Without this the close-drag claims it first, because it
        // is higher in the tree and both gestures are downward.
        host.excludeStart = { x, y -> inside(artFrame, x, y) }
        host.onDrag = { dy ->
            val traveled = dy.coerceAtLeast(0f)
            root.translationY = traveled
            root.alpha = 1f - 0.35f * (traveled / threshold).coerceIn(0f, 1f)
        }
        host.onRelease = { dy ->
            if (dy > threshold) {
                dismissByDrag = true
                root.translationY = 0f
                root.alpha = 1f
                finish()
            } else {
                root.animate().translationY(0f).alpha(1f)
                    .setDuration(240L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
                    .start()
            }
        }
    }

    /** True when a raw screen point lands inside [view]. */
    private fun inside(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width == 0) return false
        val point = IntArray(2)
        view.getLocationOnScreen(point)
        return rawX >= point[0] && rawX <= point[0] + view.width &&
            rawY >= point[1] && rawY <= point[1] + view.height
    }

    /** Set while a cover swipe is animating, so parallax does not fight the drag. */
    private var coverSwipeActive = false

    /**
     * Swipe up on the cover for the next song, down for the previous one.
     *
     * The gesture lives on the artwork, not on the page: the page already has a
     * downward drag for closing, and a vertical swipe anywhere else would be asking
     * to be confused with scrolling. On the sleeve it is unambiguous — nothing else
     * there uses a vertical drag.
     *
     * Behaviour while the finger is down (`ui/SwipePicker` holds the arithmetic):
     * the cover lifts with the drag, damped, fading a little, and a small pill on
     * top names the song the swipe is pointing at, with a chevron for the direction.
     * On release the jump is clamped to what the queue actually has, so pulling
     * past the last song simply lands on it instead of doing nothing.
     */
    private fun attachCoverSwipe() {
        val host = findViewById<com.lyricssync.app.ui.CoverSwipeLayout>(R.id.npArtFrame)
        val pill = findViewById<View>(R.id.npSwipePreview)
        val label = findViewById<TextView>(R.id.npSwipeLabel)
        val arrow = findViewById<ImageView>(R.id.npSwipeArrow)
        val cover = { artFrame.height.toFloat().coerceAtLeast(1f) }

        host.onSwipeStart = {
            coverSwipeActive = true
            // Kill any in-flight parallax animation so the drag owns the cover.
            art.animate().cancel()
            pill.visibility = View.VISIBLE
            pill.alpha = 0f
            pill.animate().alpha(1f).setDuration(120L).start()
        }
        host.onSwipeProgress = { dy ->
            val fraction = com.lyricssync.app.ui.SwipePicker.offsetFraction(dy, cover())
            art.translationY = fraction * cover() * 0.55f
            art.alpha = com.lyricssync.app.ui.SwipePicker.offsetAlpha(fraction)
            // Which song this would land on, named before the finger lifts.
            val wanted = com.lyricssync.app.ui.SwipePicker.clamp(
                com.lyricssync.app.ui.SwipePicker.songsAway(dy, cover()),
                next = player.queue.nextCount(),
                previous = player.queue.previousCount()
            )
            val target = if (wanted == 0) null else player.queue.peek(wanted)
            if (wanted == 0 || target == null) {
                label.text = "Release to stay"
                arrow.visibility = View.GONE
                pill.alpha = 0.72f
            } else {
                arrow.visibility = View.VISIBLE
                // Down for "previous", up for "next": the chevron turns to match.
                arrow.rotation = if (wanted > 0) 180f else 0f
                val count = kotlin.math.abs(wanted)
                label.text = if (count == 1) target.title else "\u00d7$count · ${target.title}"
                pill.alpha = 1f
            }
        }
        host.onSwipeEnd = { dy ->
            val wanted = com.lyricssync.app.ui.SwipePicker.clamp(
                com.lyricssync.app.ui.SwipePicker.songsAway(dy, cover()),
                next = player.queue.nextCount(),
                previous = player.queue.previousCount()
            )
            val leaving = resources.displayMetrics.heightPixels * 0.6f * if (wanted >= 0) -1f else 1f
            val settle: () -> Unit = {
                coverSwipeActive = false
                // The new song is in place by now (skip() loads it synchronously), so
                // bring the fresh cover back from the opposite edge and let render()
                // fade it in. A song change also fires onTrackChanged, which does its
                // own cross-fade; this only puts the artwork back where it belongs.
                art.translationY = -leaving * 0.5f
                art.alpha = 0f
                art.animate().translationY(0f).alpha(1f)
                    .setDuration(260L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                    .start()
                pill.animate().alpha(0f).setDuration(140L)
                    .withEndAction { pill.visibility = View.GONE }.start()
            }
            if (wanted == 0) {
                settle()
            } else {
                art.animate().translationY(leaving).alpha(0f).setDuration(130L)
                    .withEndAction {
                        player.skip(wanted)
                        settle()
                    }.start()
            }
        }
    }

    /**
     * Themes the pinned bottom bar. Its colours used to be baked into the layout
     * (near-black panel, cream seek), which looked broken on the light theme and
     * made the titles invisible there.
     */
    private fun styleBar() {
        bottomBar = findViewById(R.id.npBottomBar)
        if (!::bottomBarGradient.isInitialized) {
            val radius = 20f * resources.displayMetrics.density
            bottomBarGradient = Theme.roundedTop(colors.surface, radius, colors.divider)
        } else {
            // The fill is palette-animated; only the theme divider is refreshed here.
            bottomBarGradient.setStroke(1, colors.divider)
        }
        // Keep the same drawable for the whole screen. Palette frames update its
        // fill; styleBar must not replace it while a colour morph is running.
        bottomBar.background = bottomBarGradient
        bottomBar.elevation = 12f * resources.displayMetrics.density
    }

    private fun current(): Track? = player.current()

    /** Fills the related shelf off the critical path. */
    private fun showRelatedFor(track: Track) {
        if (isFinishing) return
        preview.showRelated(
            track,
            findViewById(R.id.npRelatedRow),
            findViewById(R.id.npRelatedTitle)
        ) { pick -> player.playTrack(pick, from = listOf(pick), origin = "Related") }
    }

    /** Long-press/tap on the artwork offers to replace it for the whole album. */
    /**
     * Living UI on Now Playing: a breathing mood layer behind the artwork wash and a
     * small badge above the title. Inserted after the first frame so the entrance
     * animation is not fighting a full-screen view appearing underneath it.
     */
    private fun bindMood() {
        if (!prefs.moodEngine) return
        val root = findViewById<android.view.ViewGroup>(R.id.nowPlayingRoot)
        val layer = com.lyricssync.app.mood.MoodBackdrop(this).apply { alpha = 0f }
        root.addView(layer, 0, android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ))
        layer.animate().alpha(1f).setDuration(520L).start()
        moodLayer = layer

        // The badge is part of the scrolling column (R.id.npMoodBadge in the
        // layout), not a floating overlay. It used to be added to the root frame at
        // TOP|CENTER_HORIZONTAL with a 26 dp top margin, which placed it directly
        // over the header's "Playing from / Songs" block - the two drew on top of
        // each other. In the flow it cannot collide with anything.
        val badge = findViewById<com.lyricssync.app.mood.MoodBadge>(R.id.npMoodBadge)
        moodBadge = badge

        // The palette animator owns title colour. The mood engine still owns the
        // backdrop and badge, but must not recolor the title independently.
        mood = com.lyricssync.app.mood.MoodShell(this, prefs, layer, null, badge, null, null).also {
            it.start()
            badge.visibility = android.view.View.VISIBLE
        }
    }

    /**
     * Memories on the player: a "12× through the lyrics" suffix on the origin chip,
     * and a long-press on the artwork that opens the photo pinned to this track.
     */
    private fun syncMemories(track: Track) {
        val store = com.lyricssync.app.player.LyricMemory(this)
        val total = store.total(track.uri)
        val base = origin.text.toString().substringBefore(" · ")
        if (total > 0) {
            origin.text = "$base · $total× through"
            // The chip is a single line by design; keep the count visible.
            origin.maxLines = 1
        }
        val photoUri = store.photo(track.uri)
        if (photoUri != null) {
            // The memory photo lives on the cover now: a long-press opens it.
            art.setOnLongClickListener {
                runCatching {
                    startActivity(
                        android.content.Intent(android.content.Intent.ACTION_VIEW)
                            .setDataAndType(android.net.Uri.parse(photoUri), "image/*")
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                }
                true
            }
        }
    }

    private fun showCoverActions(track: Track) {
        android.app.AlertDialog.Builder(this)
            .setTitle(track.album)
            .setItems(
                arrayOf("Choose album cover…", "Clear cover", "Use art from the audio file")
            ) { _, index ->
                when (index) {
                    0 -> ArtworkSheet.pickCover(this, track.albumKey, listOf(track)) { refreshArt() }
                    1 -> {
                        com.lyricssync.app.art.ArtStore.clear(this, track.albumKey)
                        Artwork.clearMemory()
                        refreshArt()
                    }
                    2 -> {
                        val embedded = com.lyricssync.app.art.ArtStore.embeddedPicture(this, track)
                        if (embedded == null) {
                            toast("No picture inside this file")
                        } else {
                            com.lyricssync.app.art.ArtStore.store(this, track.albumKey, embedded)
                            Artwork.clearMemory()
                            refreshArt()
                        }
                    }
                }
            }
            .show()
    }

    private fun refreshArt() {
        lastTrackKey = null
        render(forceArt = true)
    }

    /** Opens the compact horizontal player-volume sheet from the volume shortcut. */
    private fun showVolume() {
        com.lyricssync.app.ui.VolumeSheet.show(
            this,
            runCatching { prefs.volume }.getOrDefault(1f),
            onChanged = { level -> player.setVolume(level) },
            onCommitted = { level -> prefs.volume = level }
        )
    }

    /** Song details: file, album, length, artwork source and lyric state. */
    /** Full metadata sheet: MediaStore columns, ID3 tags, audio format, library dates. */
    private fun showSongInfo(track: Track) {
        com.lyricssync.app.ui.SongInfoSheet.show(this, track) {
            startActivity(Intent(this, LyricsActivity::class.java).putExtra(LyricsActivity.EXTRA_EDIT, true))
        }
    }


    /**
     * The screen's only options menu.
     *
     * The row above has single-purpose buttons now - queue, volume, info,
     * equalizer - so this menu is not a second way to reach those. It is what its
     * glyph says: the less common actions. "Song info" stays at the top anyway,
     * because a three-dot button is where people look for it first.
     */
    private fun showOptions(track: Track) {
        val entries = listOf(
            "Song info" to R.drawable.ic_info,
            "Add to queue" to R.drawable.ic_plus,
            "Driving mode" to R.drawable.ic_play,
            "More actions" to R.drawable.ic_more
        )
        com.lyricssync.app.ui.GlassMenu.show(this, findViewById(R.id.npMore), null, entries) { index ->
            when (index) {
                0 -> showSongInfo(track)
                1 -> {
                    player.append(listOf(track))
                    toast("Added to queue")
                }
                2 -> startActivity(Intent(this, DrivingModeActivity::class.java))
                else -> TrackSheet.show(this, track, player, player.sleepTimer)
            }
        }
    }

    private fun render(forceArt: Boolean = false) {
        val playing = player.isPlaying
        renderPlayPauseState(playing, animate = false)
        Motion.breathe(artFrame, playing, animate = false)
        val track = current()
        if (track == null) {
            // Reset everything: the seek bar, platter and bar used to keep the
            // last song's state after the queue was cleared.
            artworkRequest++
            cancelPaletteAnimation()
            targetPaletteFrame = null
            lastTrackKey = null
            currentArtwork = null
            paletteArtworkReady = true
            Motion.swapText(title, "Nothing playing")
            Motion.swapText(artist, "Pick a song from your library")
            album.text = ""
            barTitle.text = title.text
            barArtist.text = artist.text
            seek.durationMs = 0
            seek.setProgress(0)
            seek.setHeat(IntArray(0))
            position.text = Lrc.clock(0)
            duration.text = "--:--"
            barSeek.max = 1
            barSeek.progress = 0
            preview.load(null)
            renderLike()
            applyStaticWash()
            return
        }
        Motion.swapText(title, prefs.displayTitle(track.uri, track.title))
        Motion.swapText(artist, prefs.displayArtist(track.uri, track.subtitle))
        Motion.swapText(album, track.album)
        album.visibility = if (prefs.showAlbumLine) View.VISIBLE else View.GONE
        // "Playing from playlist" above the queue name, like the reference.
        val originName = player.queue.origin.ifBlank { "Your library" }
        originCaption.text = when {
            originName.startsWith("Playlist", true) -> "Playing from playlist"
            originName.startsWith("Album", true) -> "Playing from album"
            originName.startsWith("Artist", true) -> "Playing from artist"
            originName.equals("Shuffle", true) -> "Playing from shuffle"
            else -> "Playing from"
        }
        origin.text = originName
        // Memory count for this track, appended once the origin label exists.
        syncMemories(track)
        barTitle.text = title.text
        barArtist.text = artist.text
        shuffle.setColorFilter(if (player.queue.shuffleEnabled) colors.accent else colors.textSecondary)
        renderRepeat()
        renderLike()

        val key = Artwork.key(track, 1024)
        val keyChanged = key != lastTrackKey
        if (forceArt || keyChanged) {
            // An actual skip cancels the old colour timeline immediately. The last
            // painted frame remains the starting point when the new cover arrives.
            if (keyChanged) {
                cancelPaletteAnimation()
                targetPaletteFrame = null
            }
            lastTrackKey = key
            currentArtwork = null
            paletteArtworkReady = false
            val request = ++artworkRequest
            Artwork.load(this, track, 1024) { bitmap ->
                if (isFinishing || isDestroyed || request != artworkRequest || key != lastTrackKey) return@load
                currentArtwork = bitmap
                paletteArtworkReady = true
                // Cross-fade + slight zoom so a track change feels like a transition.
                art.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(110L).start()
                art.postDelayed({
                    if (isFinishing || isDestroyed || request != artworkRequest || key != lastTrackKey) {
                        return@postDelayed
                    }
                    art.setImageBitmap(bitmap)
                    releasePostponedEnterTransition()
                    art.animate().alpha(if (bitmap == null) 0f else 1f)
                        .scaleX(1f).scaleY(1f).setDuration(240L).start()
                }, 90L)
                barArt.setImageBitmap(bitmap)
                val immediate = paletteResumeImmediate
                if (prefs.dynamicColors) applyPalette(bitmap, immediate) else applyStaticWash(immediate)
            }
        } else {
            refreshPalette()
        }
        updateProgress()
    }

    private fun openLyrics() {
        startActivity(Intent(this, LyricsActivity::class.java))
    }

    /** Repeat has three states; the reference shows the "1" variant when looping one. */
    private fun renderRepeat() {
        val mode = player.queue.repeatMode
        repeatButton.setImageResource(
            if (mode == RepeatMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        )
        repeatButton.setColorFilter(if (mode == RepeatMode.OFF) colors.textSecondary else colors.accent)
    }

    private fun renderLike() {
        if (!::like.isInitialized) return
        like.setOutlineColor(colors.textPrimary)
        val track = current()
        if (track == null) {
            like.setFavorite(false, animate = false)
            return
        }
        like.setFavorite(prefs.isBookmarked(track), animate = false)
    }

    /** Watches the same process-local bookmark store used by every toggle. */
    private fun watchBookmarks() {
        removeBookmarkListener?.invoke()
        removeBookmarkListener = prefs.addBookmarkListener { uri, _, source ->
            // The heart's own tap is already animating; every other surface is
            // an external change and should be reflected immediately.
            if (source !== this && uri == current()?.uri) {
                runOnUiThread { syncLikeFromStorage() }
            }
        }
    }

    private fun syncLikeFromStorage() {
        if (!::like.isInitialized || isFinishing || isDestroyed) return
        renderLike()
    }

    private data class PaletteFrame(
        val stops: IntArray,
        val titleText: Int,
        val artistText: Int,
        val barTitleText: Int,
        val barArtistText: Int,
        val status: Int,
        val navigation: Int,
        val bottomBar: Int,
        val seekAccent: Int,
        val seekIdle: Int,
        val seekTrack: Int
    )

    private fun applyPalette(bitmap: android.graphics.Bitmap?, immediate: Boolean = false) {
        val palette = ColorPalette.from(bitmap)
        applyColorFrame(
            intArrayOf(palette.primary, palette.middle, colors.background),
            bottomBarColor = palette.primary,
            immediate = immediate
        )
        if (!isFinishing && !isDestroyed) paletteArtworkApplied = true
    }

    private fun applyStaticWash(immediate: Boolean = false) {
        applyColorFrame(
            intArrayOf(colors.surface, colors.surfaceAlt, colors.background),
            bottomBarColor = colors.surface,
            immediate = immediate
        )
    }

    /** Reuse the loaded cover when returning from Settings or another screen. */
    private fun refreshPalette(immediate: Boolean = false) {
        if (isFinishing || isDestroyed) return
        if (!prefs.dynamicColors) {
            applyStaticWash(immediate || paletteResumeImmediate)
        } else if (paletteArtworkReady) {
            applyPalette(currentArtwork, immediate || paletteResumeImmediate)
        } else {
            // Theme.apply() also paints the system bars. Restore the last visible
            // palette while a new cover is pending, without clearing the
            // immediate-on-resume flag for the eventual cover callback.
            if (paletteAnimator == null) activePaletteFrame?.let { applyPaletteFrame(it) }
        }
        // With artwork still loading, paletteResumeImmediate stays set so the
        // eventual callback also snaps instead of animating after a resume.
    }

    private fun newPaletteFrame(rawStops: IntArray, bottomBarColor: Int): PaletteFrame {
        val stops = IntArray(3) { index -> opaque(rawStops[index]) }
        return PaletteFrame(
            stops = stops,
            titleText = colors.textPrimary,
            artistText = colors.textSecondary,
            barTitleText = colors.textPrimary,
            barArtistText = colors.textSecondary,
            status = stops[0],
            navigation = opaque(colors.background),
            bottomBar = opaque(bottomBarColor),
            seekAccent = colors.accent,
            seekIdle = Theme.withAlpha(colors.textPrimary, 0x66),
            seekTrack = Theme.withAlpha(colors.textPrimary, 0x33)
        )
    }

    /** All Now Playing color changes share one timeline, including every gradient stop. */
    private fun applyColorFrame(rawStops: IntArray, bottomBarColor: Int, immediate: Boolean = false) {
        if (isFinishing || isDestroyed) return
        val requested = newPaletteFrame(rawStops, bottomBarColor)
        val target = resolvePaletteFrame(requested)
        val from = activePaletteFrame
        val snap = immediate || paletteResumeImmediate || !paletteScreenVisible
        if (snap) paletteResumeImmediate = false
        val running = paletteAnimator
        val animationsEnabled = systemAnimationsEnabled()

        // If the same destination is already running, do not restart its clock.
        if (!snap && running != null && animationsEnabled &&
            targetPaletteFrame?.let { sameFrame(it, requested) } == true
        ) return
        // A genuinely identical settled frame is a no-op.
        if (!snap && running == null && from != null && sameFrame(from, target)) {
            targetPaletteFrame = requested
            return
        }

        // Cancel before replacing the animator. Its last update is the visible
        // starting frame, even when this is a rapid sequence of track skips.
        cancelPaletteAnimation()
        val firstArtworkFrame = paletteArtworkReady && prefs.dynamicColors && !paletteArtworkApplied
        if (snap || !paletteInitialized || firstArtworkFrame || from == null || !animationsEnabled) {
            applyPaletteFrame(target)
            targetPaletteFrame = requested
            paletteInitialized = true
            return
        }
        targetPaletteFrame = requested

        val start = from.copy(stops = from.stops.copyOf())
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = COLOR_MORPH_DURATION_MS
        animator.interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
        animator.addUpdateListener { changed ->
            // A cancelled animator must never paint over a newer track's frame.
            if (paletteAnimator !== animator) return@addUpdateListener
            val fraction = changed.animatedValue as Float
            applyPaletteFrame(interpolatePaletteFrame(start, target, fraction))
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) {
                if (paletteAnimator === animator) paletteAnimator = null
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (paletteAnimator !== animator) return
                paletteAnimator = null
                applyPaletteFrame(target)
                targetPaletteFrame = requested
            }
        })
        paletteAnimator = animator
        animator.start()
        paletteInitialized = true
    }

    private fun cancelPaletteAnimation() {
        val running = paletteAnimator
        // Clear the identity first so cancel callbacks cannot affect a new frame.
        paletteAnimator = null
        running?.cancel()
    }

    private fun stopPaletteForExit() {
        paletteScreenVisible = false
        paletteResumeImmediate = false
        cancelPaletteAnimation()
        targetPaletteFrame = null
    }

    private fun interpolatePaletteFrame(from: PaletteFrame, to: PaletteFrame, fraction: Float): PaletteFrame =
        PaletteFrame(
            stops = IntArray(3) { index -> mixArgb(from.stops[index], to.stops[index], fraction) },
            titleText = mixArgb(from.titleText, to.titleText, fraction),
            artistText = mixArgb(from.artistText, to.artistText, fraction),
            barTitleText = mixArgb(from.barTitleText, to.barTitleText, fraction),
            barArtistText = mixArgb(from.barArtistText, to.barArtistText, fraction),
            status = mixArgb(from.status, to.status, fraction),
            navigation = mixArgb(from.navigation, to.navigation, fraction),
            bottomBar = mixArgb(from.bottomBar, to.bottomBar, fraction),
            seekAccent = mixArgb(from.seekAccent, to.seekAccent, fraction),
            seekIdle = mixArgb(from.seekIdle, to.seekIdle, fraction),
            seekTrack = mixArgb(from.seekTrack, to.seekTrack, fraction)
        )

    /** Resolve text against the colours actually visible behind each view. */
    private fun resolvePaletteFrame(frame: PaletteFrame): PaletteFrame {
        val stops = IntArray(3) { index -> opaque(frame.stops[index]) }
        val bottomBar = opaque(frame.bottomBar)
        return frame.copy(
            stops = stops,
            titleText = legibleText(backgroundBehind(title, stops), frame.titleText),
            artistText = legibleText(backgroundBehind(artist, stops), frame.artistText),
            barTitleText = legibleText(bottomBar, frame.barTitleText),
            barArtistText = legibleText(bottomBar, frame.barArtistText),
            status = stops[0],
            navigation = opaque(frame.navigation),
            bottomBar = bottomBar
        )
    }

    private fun applyPaletteFrame(frame: PaletteFrame) {
        val resolved = resolvePaletteFrame(frame)
        for (i in animatedWashStops.indices) animatedWashStops[i] = resolved.stops[i]
        var gradient = wash.background as? GradientDrawable
        if (gradient == null) {
            gradient = Theme.wash(animatedWashStops[0], animatedWashStops[1], animatedWashStops[2])
            wash.background = gradient
        } else {
            // Keep one GradientDrawable for the whole morph; only replace its stops.
            gradient.setColors(animatedWashStops)
        }
        // Both the drawable and the view stay fully opaque throughout the morph.
        gradient.setAlpha(255)
        wash.alpha = 1f
        wash.invalidate()

        title.setTextColor(resolved.titleText)
        artist.setTextColor(resolved.artistText)
        barTitle.setTextColor(resolved.barTitleText)
        barArtist.setTextColor(resolved.barArtistText)
        bottomBarGradient.setColor(resolved.bottomBar)
        bottomBar.invalidate()
        seek.setColors(resolved.seekAccent, resolved.seekIdle, resolved.seekTrack)
        barSeek.progressTintList = ColorStateList.valueOf(resolved.seekAccent)
        barSeek.thumbTintList = ColorStateList.valueOf(resolved.seekAccent)
        barSeek.progressBackgroundTintList = ColorStateList.valueOf(resolved.seekTrack)
        window.statusBarColor = resolved.status
        window.navigationBarColor = resolved.navigation

        // Choose status icons from the animated status-bar colour, not just the
        // theme endpoint, so a light artwork stop does not get white icons.
        val lightStatusIcons = contrastRatio(resolved.status, Color.BLACK) >=
            contrastRatio(resolved.status, Color.WHITE)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                if (lightStatusIcons) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                if (lightStatusIcons) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        }

        // Never retain the mutable animator buffer. A cancelled animation must
        // resume from exactly the colors painted on its last visible frame.
        activePaletteFrame = resolved.copy(stops = resolved.stops.copyOf())
    }

    private fun sameFrame(a: PaletteFrame, b: PaletteFrame): Boolean =
        a.stops.contentEquals(b.stops) && a.titleText == b.titleText &&
            a.artistText == b.artistText && a.barTitleText == b.barTitleText &&
            a.barArtistText == b.barArtistText && a.status == b.status &&
            a.navigation == b.navigation && a.bottomBar == b.bottomBar &&
            a.seekAccent == b.seekAccent && a.seekIdle == b.seekIdle && a.seekTrack == b.seekTrack

    private fun systemAnimationsEnabled(): Boolean =
        android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f
        ) != 0f

    /** Colour at the centre of [view] in the opaque three-stop wash. */
    private fun backgroundBehind(view: View, stops: IntArray): Int {
        if (!wash.isAttachedToWindow || !view.isAttachedToWindow ||
            wash.height <= 0 || view.height <= 0
        ) return stops[1]
        val washPosition = IntArray(2)
        val viewPosition = IntArray(2)
        wash.getLocationOnScreen(washPosition)
        view.getLocationOnScreen(viewPosition)
        val centerY = viewPosition[1] + view.height * 0.5f - washPosition[1]
        return gradientColorAt(stops, centerY / wash.height)
    }

    /** GradientDrawable's three colours are distributed at 0, 0.5 and 1. */
    private fun gradientColorAt(stops: IntArray, fraction: Float): Int {
        val position = fraction.coerceIn(0f, 1f)
        return if (position <= 0.5f) {
            mixArgb(stops[0], stops[1], position * 2f)
        } else {
            mixArgb(stops[1], stops[2], (position - 0.5f) * 2f)
        }
    }

    /**
     * Keep the preferred theme colour when possible. If an interpolated colour
     * is unreadable, move only toward the safer black/white endpoint and verify
     * the resulting frame; the endpoint fallback guarantees WCAG AA contrast.
     */
    private fun legibleText(background: Int, preferred: Int): Int {
        val color = opaque(preferred)
        if (contrastRatio(background, color) >= MIN_TEXT_CONTRAST) return color
        val whiteRatio = contrastRatio(background, Color.WHITE)
        val blackRatio = contrastRatio(background, Color.BLACK)
        val target = if (whiteRatio >= blackRatio) Color.WHITE else Color.BLACK
        var low = 0f
        var high = 1f
        repeat(12) {
            val mid = (low + high) * 0.5f
            if (contrastRatio(background, mixArgb(color, target, mid)) >= MIN_TEXT_CONTRAST) {
                high = mid
            } else {
                low = mid
            }
        }
        val adjusted = mixArgb(color, target, high)
        // The binary search is only an optimisation; never return an unverified
        // colour if a platform color-rounding edge case defeats it.
        return if (contrastRatio(background, adjusted) >= MIN_TEXT_CONTRAST) adjusted else target
    }

    private fun opaque(color: Int): Int = color or 0xFF000000.toInt()

    private fun contrastRatio(background: Int, foreground: Int): Double {
        val a = relativeLuminance(background)
        val b = relativeLuminance(foreground)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun linear(channel: Int): Double {
            val value = channel / 255.0
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) +
            0.0722 * linear(Color.blue(color))
    }

    private fun mixArgb(from: Int, to: Int, fraction: Float): Int {
        fun channel(shift: Int): Int {
            val a = from ushr shift and 0xFF
            val b = to ushr shift and 0xFF
            return (a + (b - a) * fraction).toInt().coerceIn(0, 255)
        }
        return Color.argb(channel(24), channel(16), channel(8), channel(0))
    }

    private fun updateProgress() {
        mood?.tick()
        preview.update(player.positionMs, player.isPlaying)
        val total = player.durationMs
        if (!scrubbing) {
            val pos = player.positionMs
            seek.durationMs = total
            seek.setProgress(pos)
            seek.invalidate()
            position.text = Lrc.clock(pos)
            // The service records replay hits; pick them up a few times a minute.
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastHeatRefresh > 3_000L) {
                lastHeatRefresh = now
                current()?.uri?.let { seek.setHeat(heatmap.buckets(it)) }
            }
        }
        duration.text = if (total > 0) Lrc.clock(total) else "--:--"
        barSeek.max = total.toInt().coerceAtLeast(1)
        if (!scrubbing) barSeek.progress = player.positionMs.toInt()
    }

    override fun onTrackChanged(track: Track?) {
        render(forceArt = true)
        preview.load(track)
        if (track != null) window.decorView.postDelayed({ showRelatedFor(track) }, 260L)
        mood?.attach()
        val uri = track?.uri
        if (uri != null) seek.setHeat(heatmap.buckets(uri)) else seek.setHeat(IntArray(0))
        seek.durationMs = player.durationMs
        seek.setProgress(0)
        seek.dismissPill()
    }

    private fun renderPlayPauseState(playing: Boolean, animate: Boolean, force: Boolean = false): Boolean {
        if (!force && lastPlayPauseState == playing) return false
        val hadState = lastPlayPauseState != null
        val morphWasRunning = activePlayPauseDrawables.any { it.isRunning }
        lastPlayPauseState = playing
        activePlayPauseDrawables.forEach { it.stop() }
        activePlayPauseDrawables.clear()

        // If a second toggle interrupts a morph, snap to its new endpoint instead
        // of restarting an AVD from the wrong endpoint and visibly jumping backward.
        val useAnimatedVector = animate && hadState && !morphWasRunning && systemAnimationsEnabled()
        if (useAnimatedVector) {
            val drawableRes = if (playing) R.drawable.avd_play_to_pause else R.drawable.avd_pause_to_play
            listOf(playButton, barPlay).forEach { button ->
                val drawable = getDrawable(drawableRes) as? AnimatedVectorDrawable
                if (drawable == null) {
                    button.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
                } else {
                    button.setImageDrawable(drawable)
                    activePlayPauseDrawables += drawable
                    drawable.start()
                }
            }
        } else {
            val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
            playButton.setImageResource(icon)
            barPlay.setImageResource(icon)
        }
        return true
    }

    override fun onStateChanged(playing: Boolean) {
        if (isFinishing || !renderPlayPauseState(playing, animate = true)) return
        Motion.breathe(artFrame, playing, animate = true)
        Motion.pop(playButton, 1.08f)
    }

    override fun onProgress(positionMs: Long, durationMs: Long) = updateProgress()

    override fun onQueueChanged() = render()

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ArtworkSheet.REQ_PICK && resultCode == RESULT_OK) {
            ArtworkSheet.handlePicked(this, data)
            refreshArt()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::like.isInitialized) {
            colors = Theme.colors(this)
            like.stopAnimation()
            renderLike()
            like.requestLayout()
        }
    }

    override fun onPause() {
        if (::like.isInitialized) {
            // Leaving the screen must not leave a heart animator running hidden.
            renderLike()
        }
        stopPaletteForExit()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        val resumeImmediate = hasResumedOnce
        // Render while hidden so a cached cover cannot start a second timeline
        // during resume. A pending cover inherits the same immediate flag.
        cancelPaletteAnimation()
        targetPaletteFrame = null
        paletteScreenVisible = false
        paletteResumeImmediate = resumeImmediate
        colors = Theme.colors(this)
        Theme.apply(this)
        styleBar()
        renderPlayPauseState(player.isPlaying, animate = false, force = true)
        val forceCoverSync = hasResumedOnce
        hasResumedOnce = true
        Motion.breathe(artFrame, player.isPlaying, animate = false, force = forceCoverSync)
        render(forceArt = false)
        refreshPalette(immediate = resumeImmediate)
        paletteScreenVisible = true
    }

    override fun onDestroy() {
        // Invalidate pending artwork as well as stopping the color animator.
        artworkRequest++
        removeBookmarkListener?.invoke()
        removeBookmarkListener = null
        if (::like.isInitialized) like.stopAnimation()
        // Stop the endless animations so a closed screen is not redrawn forever.
        Motion.stop(artFrame)
        stopPlayPauseAnimations()
        stopPaletteForExit()
        transitionHandler.removeCallbacks(enterTransitionTimeout)
        super.onDestroy()
        player.removeListener(this)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * Leaving the player drops back towards the mini player it grew out of, so the
     * swipe-up/down pair reads as one gesture in two directions. Only used when the
     * screen was reached by swiping, not by a tap on the cover.
     */
    private fun stopPlayPauseAnimations() {
        activePlayPauseDrawables.forEach { it.stop() }
        activePlayPauseDrawables.clear()
    }

    override fun finish() {
        // Do not let a playback, artwork, or palette callback draw during exit.
        artworkRequest++
        if (::like.isInitialized) like.stopAnimation()
        stopPaletteForExit()
        Motion.stop(artFrame)
        stopPlayPauseAnimations()
        // Framework shared-element return handles back, collapse-button and drag close.
        super.finish()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        private const val OPEN_TRANSITION_MS = 350L
        private const val CLOSE_TRANSITION_MS = 280L
        private const val ENTER_ART_TIMEOUT_MS = 500L
        private const val COLOR_MORPH_DURATION_MS = 600L
        private const val MIN_TEXT_CONTRAST = 4.5

        /** Set when the screen is opened by swiping the mini player up. */
        const val EXTRA_SWIPED = "swiped"

        /** How far a downward drag must travel before the sheet closes. */
        private const val SHEET_DISMISS_DP = 110f

        /** How much larger than its frame the cover is drawn, to allow a drift. */
        private const val PARALLAX_SCALE = 1.06f

        /** Fraction of the scroll distance the artwork lags behind by. */
        private const val PARALLAX_DRIFT = 0.16f

        fun intent(activity: Activity) = Intent(activity, NowPlayingActivity::class.java)
    }
}
