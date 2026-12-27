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
    private lateinit var like: ImageButton
    private lateinit var origin: TextView
    private lateinit var artFrame: View
    private lateinit var nextCover: ImageView
    private lateinit var swipePill: View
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
    private var lastPlayPauseState: Boolean? = null
    private var hasResumedOnce = false
    private val activePlayPauseDrawables = ArrayList<AnimatedVectorDrawable>(2)
    private var paletteAnimator: ValueAnimator? = null
    private var activePaletteFrame: PaletteFrame? = null
    private var targetPaletteFrame: PaletteFrame? = null
    private var paletteInitialized = false
    private val animatedWashStops = IntArray(3)
    private val transitionHandler = Handler(Looper.getMainLooper())
    private var enterTransitionPending = false
    private val enterTransitionTimeout = Runnable { releasePostponedEnterTransition() }
    private var coverMotionAnimator: ValueAnimator? = null
    private var coverMotionOwned = false
    private var coverGestureActive = false
    private var coverGestureTrackUri: String? = null
    private var coverGestureInvalidated = false
    private var coverStartTranslationX = 0f
    private var coverStartTranslationY = 0f
    private var coverStartScaleX = 1f
    private var coverStartScaleY = 1f
    private var coverStartAlpha = 1f
    private var coverStartRotationX = 0f
    private var coverPreviewUri: String? = null
    private var pendingCoverCommitUri: String? = null
    private var parallaxTranslationY = 0f
    private var parallaxAlpha = 1f
    private val coverCommitTimeout = Runnable { finishCommittedCover(pendingCoverCommitUri) }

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
        bind()
        Theme.apply(this)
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
        seek.setColors(Theme.colors(this).accent, 0x66FFFFFF, 0x33FFFFFF)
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
        Theme.pressable(findViewById(R.id.npLike), 0.8f)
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
        like.setOnClickListener {
            val track = current() ?: return@setOnClickListener
            val added = prefs.toggleBookmark(track)
            toast(if (added) "Bookmarked" else "Bookmark removed")
            Motion.pop(like, 1.22f)
            renderLike()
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
            parallaxTranslationY = drift
            // The cover also eases out of focus as it leaves, which sells the depth.
            parallaxAlpha = (1f - (-top / (coverSize * 1.6f)).coerceIn(0f, 0.28f))
            if (!coverGestureActive && !coverMotionOwned) {
                art.translationY = parallaxTranslationY
                art.alpha = parallaxAlpha
            }
        }

        art.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (coverGestureActive || coverMotionOwned) return@setOnTouchListener true
                    val dx = ((event.x / coverSize) - 0.5f) * 2f
                    val dy = ((event.y / coverSize) - 0.5f) * 2f
                    view.translationX = (-dx * overflow * 0.55f)
                    view.translationY = (-dy * overflow * 0.55f)
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    if (coverGestureActive || coverMotionOwned) return@setOnTouchListener true
                    view.animate()
                        .translationX(0f)
                        .translationY(parallaxTranslationY)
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
        swipePill = pill
        val label = findViewById<TextView>(R.id.npSwipeLabel)
        val arrow = findViewById<ImageView>(R.id.npSwipeArrow)
        val cover = { artFrame.height.toFloat().coerceAtLeast(1f) }

        // This image sits behind the real cover. It has no ID: the XML art and
        // gesture-preview IDs remain the owners of their existing controls.
        nextCover = ImageView(this).apply {
            scaleType = art.scaleType
            background = art.background?.constantState?.newDrawable(resources)?.mutate()
            clipToOutline = art.clipToOutline
            outlineProvider = art.outlineProvider
            setTag(R.id.album_art_corner_radius, art.getTag(R.id.album_art_corner_radius))
            visibility = View.GONE
            cameraDistance = art.cameraDistance
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        host.addView(nextCover, 0, android.widget.FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ))
        art.cameraDistance = resources.displayMetrics.density * 8_000f
        nextCover.cameraDistance = art.cameraDistance

        host.onSwipeStart = {
            stopCoverMotion()
            if (pendingCoverCommitUri != null) promotePendingCoverForTakeover()
            coverGestureActive = true
            coverMotionOwned = false
            coverGestureInvalidated = false
            coverGestureTrackUri = current()?.uri
            art.animate().cancel()
            coverStartTranslationX = art.translationX
            coverStartTranslationY = art.translationY
            coverStartScaleX = art.scaleX
            coverStartScaleY = art.scaleY
            coverStartAlpha = art.alpha
            coverStartRotationX = art.rotationX
            pill.animate().cancel()
            pill.visibility = View.VISIBLE
            pill.alpha = 0f
            pill.animate().alpha(1f).setDuration(110L).start()
        }
        host.onSwipeProgress = { dy ->
            if (coverGestureActive && !coverGestureInvalidated &&
                coverGestureTrackUri == current()?.uri
            ) {
                val height = cover()
                val fraction = com.lyricssync.app.ui.SwipePicker.offsetFraction(dy, height)
                val progress = kotlin.math.abs(fraction).coerceIn(0f, 1f)
                art.translationY = coverStartTranslationY + fraction * height * 0.55f
                art.translationX = coverStartTranslationX
                art.scaleX = coverStartScaleX * (1f - 0.04f * progress)
                art.scaleY = coverStartScaleY * (1f - 0.04f * progress)
                art.rotationX = coverStartRotationX - fraction * COVER_MAX_TILT_DEGREES
                art.alpha = (coverStartAlpha * com.lyricssync.app.ui.SwipePicker.offsetAlpha(fraction))
                    .coerceIn(0f, 1f)

                val wanted = com.lyricssync.app.ui.SwipePicker.clamp(
                    com.lyricssync.app.ui.SwipePicker.songsAway(dy, height),
                    next = player.queue.nextCount(),
                    previous = player.queue.previousCount()
                )
                val target = if (wanted == 0) null else player.queue.peek(wanted)
                if (wanted == 0 || target == null) {
                    coverPreviewUri = null
                    if (nextCover.visibility == View.VISIBLE) {
                        nextCover.alpha = (1f - progress * 2f).coerceIn(0f, 1f)
                    }
                    label.text = "Release to stay"
                    arrow.visibility = View.GONE
                    pill.alpha = 0.72f
                } else {
                    updateNextCover(target)
                    nextCover.visibility = View.VISIBLE
                    nextCover.alpha = 1f
                    nextCover.scaleX = NEXT_COVER_MIN_SCALE + (1f - NEXT_COVER_MIN_SCALE) * progress
                    nextCover.scaleY = NEXT_COVER_MIN_SCALE + (1f - NEXT_COVER_MIN_SCALE) * progress
                    val fromBehind = height * NEXT_COVER_LIFT_FRACTION * (1f - progress)
                    nextCover.translationY = if (wanted > 0) fromBehind else -fromBehind
                    arrow.visibility = View.VISIBLE
                    arrow.rotation = if (wanted > 0) 180f else 0f
                    val count = kotlin.math.abs(wanted)
                    label.text = if (count == 1) target.title else "×$count · ${target.title}"
                    pill.alpha = 1f
                }
            }
        }
        host.onSwipeEnd = { dy, velocityY ->
            if (coverGestureActive && !coverGestureInvalidated) {
                if (coverGestureTrackUri != current()?.uri) {
                    abortCoverSwipe()
                } else {
                    val height = cover()
                    val wanted = com.lyricssync.app.ui.SwipePicker.clamp(
                        com.lyricssync.app.ui.SwipePicker.songsAway(dy, height),
                        next = player.queue.nextCount(),
                        previous = player.queue.previousCount()
                    )
                    val target = if (wanted == 0) null else player.queue.peek(wanted)
                    coverGestureActive = false
                    if (target == null) springCoverBack()
                    else commitCoverSwipe(host, pill, wanted, target, dy, velocityY, height)
                }
            }
        }
        host.onSwipeCancel = {
            if (coverGestureActive) springCoverBack()
        }
    }

    private fun updateNextCover(track: Track) {
        if (coverPreviewUri == track.uri) return
        coverPreviewUri = track.uri
        nextCover.setImageDrawable(null)
        Artwork.load(this, track, 1024) { bitmap ->
            val stillPreview = coverPreviewUri == track.uri &&
                ((coverGestureActive && coverGestureTrackUri == current()?.uri) ||
                    pendingCoverCommitUri == track.uri)
            if (!isFinishing && stillPreview) nextCover.setImageBitmap(bitmap)
        }
    }

    private fun commitCoverSwipe(
        host: com.lyricssync.app.ui.CoverSwipeLayout,
        pill: View,
        wanted: Int,
        target: Track,
        dy: Float,
        velocityY: Float,
        height: Float
    ) {
        updateNextCover(target)
        nextCover.visibility = View.VISIBLE
        nextCover.alpha = 1f
        coverMotionOwned = true
        coverGestureTrackUri = current()?.uri
        val direction = if (wanted > 0) -1f else 1f
        val exitDistance = (height - kotlin.math.abs(art.translationY - parallaxTranslationY))
            .coerceAtLeast(height * 0.35f)
        val speed = kotlin.math.abs(velocityY).coerceAtLeast(MIN_RELEASE_SPEED_PX_PER_SEC)
        val duration = if (systemAnimationsEnabled()) {
            (exitDistance / speed * 1000f).toLong().coerceIn(
                MIN_RELEASE_DURATION_MS, MAX_RELEASE_DURATION_MS
            )
        } else 0L
        val artStartY = art.translationY
        val artStartX = art.translationX
        val artStartScaleX = art.scaleX
        val artStartScaleY = art.scaleY
        val artStartAlpha = art.alpha
        val artStartRotation = art.rotationX
        val nextStartY = nextCover.translationY
        val nextStartScaleX = nextCover.scaleX
        val nextStartScaleY = nextCover.scaleY
        val exitY = artStartY + direction * height

        startCoverMotion(duration, android.view.animation.DecelerateInterpolator(1f), { t ->
            art.translationX = artStartX
            art.translationY = lerp(artStartY, exitY, t)
            art.scaleX = lerp(artStartScaleX, PARALLAX_SCALE * COVER_COMMIT_SCALE, t)
            art.scaleY = lerp(artStartScaleY, PARALLAX_SCALE * COVER_COMMIT_SCALE, t)
            art.rotationX = lerp(artStartRotation, -direction * COVER_MAX_TILT_DEGREES, t)
            art.alpha = lerp(artStartAlpha, 0f, t).coerceIn(0f, 1f)
            nextCover.visibility = View.VISIBLE
            nextCover.alpha = 1f
            nextCover.translationY = lerp(nextStartY, 0f, t)
            nextCover.scaleX = lerp(nextStartScaleX, 1f, t)
            nextCover.scaleY = lerp(nextStartScaleY, 1f, t)
        }) {
            if (current()?.uri != coverGestureTrackUri || player.queue.peek(wanted)?.uri != target.uri) {
                coverGestureTrackUri = null
                springCoverBack()
            } else {
                // Keep the preview visible while the selected song's artwork decodes.
                pendingCoverCommitUri = target.uri
                coverGestureTrackUri = null
                art.alpha = 0f
                nextCover.translationY = 0f
                nextCover.scaleX = 1f
                nextCover.scaleY = 1f
                transitionHandler.removeCallbacks(coverCommitTimeout)
                transitionHandler.postDelayed(coverCommitTimeout, COVER_LOAD_FALLBACK_MS)
                player.skip(wanted)
                host.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                pill.animate().alpha(0f).setDuration(PILL_FADE_MS)
                    .withEndAction { pill.visibility = View.GONE }.start()
            }
        }
    }

    private fun springCoverBack() {
        coverGestureActive = false
        coverMotionOwned = true
        coverGestureTrackUri = null
        coverGestureInvalidated = false
        val artX = art.translationX
        val artY = art.translationY
        val artScaleX = art.scaleX
        val artScaleY = art.scaleY
        val artAlpha = art.alpha
        val artRotation = art.rotationX
        val nextY = nextCover.translationY
        val nextScaleX = nextCover.scaleX
        val nextScaleY = nextCover.scaleY
        val nextAlpha = nextCover.alpha
        val duration = if (systemAnimationsEnabled()) SPRING_BACK_DURATION_MS else 0L

        startCoverMotion(duration, android.view.animation.OvershootInterpolator(SPRING_OVERSHOOT), { t ->
            art.translationX = lerp(artX, 0f, t)
            art.translationY = lerp(artY, parallaxTranslationY, t)
            art.scaleX = lerp(artScaleX, PARALLAX_SCALE, t)
            art.scaleY = lerp(artScaleY, PARALLAX_SCALE, t)
            art.alpha = lerp(artAlpha, parallaxAlpha, t).coerceIn(0f, 1f)
            art.rotationX = lerp(artRotation, 0f, t)
            nextCover.translationY = lerp(nextY, 0f, t)
            nextCover.scaleX = lerp(nextScaleX, NEXT_COVER_MIN_SCALE, t)
            nextCover.scaleY = lerp(nextScaleY, NEXT_COVER_MIN_SCALE, t)
            nextCover.alpha = lerp(nextAlpha, 0f, t).coerceIn(0f, 1f)
        }) {
            restoreCoverRestingState()
            nextCover.visibility = View.GONE
            coverPreviewUri = null
            coverMotionOwned = false
            coverGestureInvalidated = false
            swipePill.animate().alpha(0f).setDuration(PILL_FADE_MS)
                .withEndAction { swipePill.visibility = View.GONE }.start()
        }
    }

    private fun abortCoverSwipe() {
        coverGestureInvalidated = true
        coverGestureActive = false
        coverGestureTrackUri = null
        coverPreviewUri = null
        springCoverBack()
    }

    private fun startCoverMotion(
        durationMs: Long,
        interpolator: android.animation.TimeInterpolator,
        update: (Float) -> Unit,
        end: () -> Unit
    ) {
        stopCoverMotion()
        coverMotionOwned = true
        if (durationMs <= 0L) {
            update(1f)
            end()
            return
        }
        val animation = ValueAnimator.ofFloat(0f, 1f)
        animation.duration = durationMs
        animation.interpolator = interpolator
        animation.addUpdateListener { update(it.animatedValue as Float) }
        var cancelled = false
        animation.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled && coverMotionAnimator === animation) {
                    coverMotionAnimator = null
                    end()
                }
            }
        })
        coverMotionAnimator = animation
        animation.start()
    }

    private fun stopCoverMotion() {
        val running = coverMotionAnimator
        coverMotionAnimator = null
        running?.cancel()
    }

    private fun restoreCoverRestingState() {
        art.translationX = 0f
        art.translationY = parallaxTranslationY
        art.scaleX = PARALLAX_SCALE
        art.scaleY = PARALLAX_SCALE
        art.rotationX = 0f
        art.alpha = parallaxAlpha
    }

    private fun promotePendingCoverForTakeover() {
        transitionHandler.removeCallbacks(coverCommitTimeout)
        nextCover.drawable?.let { drawable ->
            art.setImageDrawable(
                drawable.constantState?.newDrawable(resources)?.mutate() ?: drawable
            )
        } ?: art.setImageDrawable(null)
        art.translationX = nextCover.translationX
        art.translationY = nextCover.translationY
        art.scaleX = nextCover.scaleX
        art.scaleY = nextCover.scaleY
        art.rotationX = nextCover.rotationX
        art.alpha = nextCover.alpha
        nextCover.visibility = View.GONE
        pendingCoverCommitUri = null
        coverPreviewUri = null
        coverMotionOwned = false
    }

    private fun finishCommittedCover(uri: String?, bitmap: android.graphics.Bitmap? = null) {
        if (uri == null || pendingCoverCommitUri != uri || !::art.isInitialized) return
        transitionHandler.removeCallbacks(coverCommitTimeout)
        art.setImageBitmap(bitmap)
        restoreCoverRestingState()
        nextCover.visibility = View.GONE
        pendingCoverCommitUri = null
        coverPreviewUri = null
        coverMotionOwned = false
    }

    private fun lerp(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction

    /**
     * Themes the pinned bottom bar. Its colours used to be baked into the layout
     * (near-black panel, cream seek), which looked broken on the light theme and
     * made the titles invisible there.
     */
    private fun styleBar() {
        bottomBar = findViewById(R.id.npBottomBar)
        val radius = 20f * resources.displayMetrics.density
        bottomBarGradient = Theme.roundedTop(colors.surface, radius, colors.divider)
        bottomBar.background = bottomBarGradient
        bottomBar.elevation = 12f * resources.displayMetrics.density
        barTitle.setTextColor(colors.textPrimary)
        barArtist.setTextColor(colors.textSecondary)
        val tint = android.content.res.ColorStateList.valueOf(colors.accent)
        barSeek.progressTintList = tint
        barSeek.thumbTintList = tint
        barSeek.progressBackgroundTintList =
            android.content.res.ColorStateList.valueOf(Theme.withAlpha(colors.textPrimary, 0x30))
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

        // Title colour follows the mood, so the screen reads as one surface.
        mood = com.lyricssync.app.mood.MoodShell(this, prefs, layer, null, badge, null, title).also {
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
            "More actions" to R.drawable.ic_more
        )
        com.lyricssync.app.ui.GlassMenu.show(this, findViewById(R.id.npMore), null, entries) { index ->
            when (index) {
                0 -> showSongInfo(track)
                1 -> {
                    player.append(listOf(track))
                    toast("Added to queue")
                }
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
        if (forceArt || key != lastTrackKey) {
            lastTrackKey = key
            Artwork.load(this, track, 1024) { bitmap ->
                if (isFinishing || key != lastTrackKey) return@load
                barArt.setImageBitmap(bitmap)
                if (pendingCoverCommitUri == track.uri) {
                    finishCommittedCover(track.uri, bitmap)
                } else {
                    // Artwork decoding never animates the cover; gesture/release owns
                    // every cover transform, so an arriving bitmap cannot race it.
                    art.setImageBitmap(bitmap)
                    if (!coverGestureActive && !coverMotionOwned) art.alpha = parallaxAlpha
                }
                releasePostponedEnterTransition()
                if (prefs.dynamicColors) applyPalette(bitmap) else applyStaticWash()
            }
        } else if (!prefs.dynamicColors) {
            applyStaticWash()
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
        val track = current() ?: return
        like.setImageResource(
            if (prefs.isBookmarked(track)) R.drawable.ic_heart else R.drawable.ic_heart_outline
        )
        like.setColorFilter(if (prefs.isBookmarked(track)) colors.accent else colors.textPrimary)
    }

    private data class PaletteFrame(
        val stops: IntArray,
        val text: Int,
        val status: Int,
        val navigation: Int,
        val bottomBar: Int,
        val seekAccent: Int,
        val seekIdle: Int,
        val seekTrack: Int
    )

    private fun applyPalette(bitmap: android.graphics.Bitmap?) {
        val palette = ColorPalette.from(bitmap)
        applyColorFrame(
            intArrayOf(palette.primary, palette.middle, colors.background),
            bottomBarColor = palette.primary
        )
    }

    private fun applyStaticWash() {
        applyColorFrame(
            intArrayOf(colors.surface, colors.surfaceAlt, colors.background),
            bottomBarColor = colors.surface
        )
    }

    /** All Now Playing color changes share one timeline, including every gradient stop. */
    private fun applyColorFrame(rawStops: IntArray, bottomBarColor: Int) {
        val foreground = colors.textPrimary
        val targetStops = IntArray(3) { index -> ensureBackgroundContrast(rawStops[index], foreground) }
        val target = PaletteFrame(
            stops = targetStops,
            text = foreground,
            status = targetStops[0],
            navigation = ensureBackgroundContrast(colors.background, foreground),
            bottomBar = ensureBackgroundContrast(bottomBarColor, foreground),
            seekAccent = colors.accent,
            seekIdle = Theme.withAlpha(foreground, 0x66),
            seekTrack = Theme.withAlpha(foreground, 0x33)
        )

        val from = activePaletteFrame
        if (targetPaletteFrame?.let { sameFrame(it, target) } == true) return
        if (from != null && sameFrame(from, target)) {
            paletteAnimator?.cancel()
            paletteAnimator = null
            targetPaletteFrame = target
            return
        }
        paletteAnimator?.cancel()
        paletteAnimator = null

        if (!paletteInitialized || from == null || !systemAnimationsEnabled()) {
            applyPaletteFrame(target)
            targetPaletteFrame = target
            paletteInitialized = true
            return
        }
        targetPaletteFrame = target

        val startStops = from.stops.copyOf()
        paletteAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLOR_MORPH_DURATION_MS
            interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                for (i in animatedWashStops.indices) {
                    val mixed = mixArgb(startStops[i], target.stops[i], fraction)
                    animatedWashStops[i] = ensureBackgroundContrast(mixed, target.text)
                }
                applyPaletteFrame(
                    target.copy(
                        stops = animatedWashStops,
                        text = mixArgb(from.text, target.text, fraction),
                        status = mixArgb(from.status, target.status, fraction),
                        navigation = mixArgb(from.navigation, target.navigation, fraction),
                        bottomBar = ensureBackgroundContrast(
                            mixArgb(from.bottomBar, target.bottomBar, fraction), target.text
                        ),
                        seekAccent = mixArgb(from.seekAccent, target.seekAccent, fraction),
                        seekIdle = mixArgb(from.seekIdle, target.seekIdle, fraction),
                        seekTrack = mixArgb(from.seekTrack, target.seekTrack, fraction)
                    )
                )
            }
            start()
        }
        paletteInitialized = true
    }

    private fun applyPaletteFrame(frame: PaletteFrame) {
        for (i in animatedWashStops.indices) animatedWashStops[i] = frame.stops[i]
        var gradient = wash.background as? GradientDrawable
        if (gradient == null) {
            gradient = Theme.wash(animatedWashStops[0], animatedWashStops[1], animatedWashStops[2])
            wash.background = gradient
        } else {
            // Keep one GradientDrawable for the whole morph; only replace its stops.
            gradient.setColors(animatedWashStops)
        }
        wash.alpha = 1f
        wash.invalidate()

        title.setTextColor(frame.text)
        artist.setTextColor(frame.text)
        barTitle.setTextColor(frame.text)
        barArtist.setTextColor(frame.text)
        bottomBarGradient.setColor(frame.bottomBar)
        bottomBar.invalidate()
        seek.setColors(frame.seekAccent, frame.seekIdle, frame.seekTrack)
        barSeek.progressTintList = ColorStateList.valueOf(frame.seekAccent)
        barSeek.thumbTintList = ColorStateList.valueOf(frame.seekAccent)
        barSeek.progressBackgroundTintList = ColorStateList.valueOf(frame.seekTrack)
        window.statusBarColor = frame.status
        window.navigationBarColor = frame.navigation
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (colors.isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0

        activePaletteFrame = frame.copy(stops = animatedWashStops)
    }

    private fun sameFrame(a: PaletteFrame, b: PaletteFrame): Boolean =
        a.stops.contentEquals(b.stops) && a.text == b.text && a.status == b.status &&
            a.navigation == b.navigation && a.bottomBar == b.bottomBar &&
            a.seekAccent == b.seekAccent && a.seekIdle == b.seekIdle && a.seekTrack == b.seekTrack

    private fun systemAnimationsEnabled(): Boolean =
        android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f
        ) != 0f

    /** Adjust only as much as necessary toward black/white to keep WCAG AA text contrast. */
    private fun ensureBackgroundContrast(background: Int, foreground: Int): Int {
        if (contrastRatio(background, foreground) >= MIN_TEXT_CONTRAST) return background
        val target = if (relativeLuminance(foreground) < 0.5) Color.WHITE else Color.BLACK
        var low = 0f
        var high = 1f
        repeat(12) {
            val mid = (low + high) * 0.5f
            if (contrastRatio(mixArgb(background, target, mid), foreground) >= MIN_TEXT_CONTRAST) {
                high = mid
            } else {
                low = mid
            }
        }
        return mixArgb(background, target, high)
    }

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
        val changedUri = track?.uri
        val expectedCommit = pendingCoverCommitUri != null && pendingCoverCommitUri == changedUri
        if (coverGestureTrackUri != null && coverGestureTrackUri != changedUri && !expectedCommit) {
            stopCoverMotion()
            abortCoverSwipe()
        }
        if (pendingCoverCommitUri != null && pendingCoverCommitUri != changedUri && !expectedCommit) {
            transitionHandler.removeCallbacks(coverCommitTimeout)
            pendingCoverCommitUri = null
            coverPreviewUri = null
            coverMotionOwned = false
            nextCover.visibility = View.GONE
            restoreCoverRestingState()
        }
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

    override fun onResume() {
        super.onResume()
        colors = Theme.colors(this)
        Theme.apply(this)
        styleBar()
        renderPlayPauseState(player.isPlaying, animate = false, force = true)
        val forceCoverSync = hasResumedOnce
        hasResumedOnce = true
        Motion.breathe(artFrame, player.isPlaying, animate = false, force = forceCoverSync)
        render(forceArt = false)
    }

    override fun onDestroy() {
        // Stop the endless animations so a closed screen is not redrawn forever.
        Motion.stop(artFrame)
        stopPlayPauseAnimations()
        paletteAnimator?.cancel()
        paletteAnimator = null
        stopCoverMotion()
        transitionHandler.removeCallbacks(enterTransitionTimeout)
        transitionHandler.removeCallbacks(coverCommitTimeout)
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
        // Do not let a playback animator keep scaling the screen during its exit.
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
        private const val COVER_MAX_TILT_DEGREES = 4.5f
        private const val COVER_COMMIT_SCALE = 0.96f
        private const val NEXT_COVER_MIN_SCALE = 0.92f
        private const val NEXT_COVER_LIFT_FRACTION = 0.08f
        private const val MIN_RELEASE_SPEED_PX_PER_SEC = 500f
        private const val MIN_RELEASE_DURATION_MS = 90L
        private const val MAX_RELEASE_DURATION_MS = 360L
        private const val SPRING_BACK_DURATION_MS = 230L
        private const val SPRING_OVERSHOOT = 0.14f
        private const val COVER_LOAD_FALLBACK_MS = 1_400L
        private const val PILL_FADE_MS = 120L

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
