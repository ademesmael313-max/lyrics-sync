package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.RectF
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.lyricssync.app.R
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.min

/**
 * The single visual object used by the floating lyric window.
 *
 * There is exactly one shell, cover and [PopupLyricsView]. Size changes interpolate
 * their rectangles inside this view; they do not create a second card or resize the
 * WindowManager window on every frame. The service enlarges its window at the start
 * of a morph and fits it to [windowSize] when the morph settles.
 */
class LyricIslandView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    enum class Size {
        PILL, LINE, CARD;

        companion object {
            fun fromKey(key: String?): Size = when (key?.uppercase()) {
                "PILL" -> PILL
                "LINE" -> LINE
                else -> CARD
            }
        }
    }

    private data class State(
        val width: Float,
        val height: Float,
        val radius: Float,
        val cover: RectF,
        val lines: RectF,
        val header: RectF,
        val divider: RectF,
        val bottom: RectF,
        val equalizer: RectF,
        val coverRadius: Float,
        val linesAlpha: Float,
        val chromeAlpha: Float,
        val equalizerAlpha: Float,
        val contextVisible: Boolean,
        val contextAlpha: Float
    )

    private lateinit var shell: PopupCardShell
    private lateinit var cover: ImageView
    private lateinit var equalizer: IslandEqualizerView
    private lateinit var linesView: PopupLyricsView
    private lateinit var header: LinearLayout
    private lateinit var divider: View
    private lateinit var bottom: LinearLayout

    val lyricView: PopupLyricsView get() = linesView
    val shellView: PopupCardShell get() = shell
    val currentSize: Size get() = targetSize
    val isMorphing: Boolean get() = morphing
    val hasMorphAnimation: Boolean get() = morphing || animator != null
    val currentWindowSize: Pair<Int, Int>
        get() {
            val state = displayedState ?: stateFor(targetSize)
            return state.width.toInt().coerceAtLeast(1) to state.height.toInt().coerceAtLeast(1)
        }

    var onGestureDown: ((MotionEvent) -> Unit)? = null
    var onDragStarted: ((MotionEvent) -> Unit)? = null
    var onDragMoved: ((MotionEvent) -> Unit)? = null
    var onDragEnded: ((MotionEvent, Boolean) -> Unit)? = null
    var onGestureEnded: ((MotionEvent) -> Unit)? = null

    private var gestureDownX = 0f
    private var gestureDownY = 0f
    private var gestureDragging = false
    private val gestureTouchSlop = ViewConfiguration.get(context).scaledTouchSlop

    var cardHeightPx: Int = 0

    private var availableWidthPx = 0
    private var availableHeightPx = 0

    /** Limits geometry to the usable window area, excluding bars and a notch. */
    fun setAvailableBounds(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || (width == availableWidthPx && height == availableHeightPx)) return
        availableWidthPx = width
        availableHeightPx = height
        if (::shell.isInitialized && !morphing && animator == null) refreshMetrics()
    }

    var onMorphStarted: ((Size) -> Unit)? = null
    var onMorphProgress: ((fraction: Float) -> Unit)? = null
    var onMorphFinished: ((Size) -> Unit)? = null
    var onManualSizeSelected: ((Size) -> Unit)? = null

    private var targetSize = Size.CARD
    private var displayedState: State? = null
    private var linesBaseBox = RectF()
    private var laidOutLinesBase: RectF? = null
    private var currentCoverRadius = 0f
    private var animator: ValueAnimator? = null
    private var animationGeneration = 0L
    private var morphing = false

    private var manualSizeLocked = false
    private var autoReturnSize: Size? = null
    private var autoGapEndMs = -1L

    private val density = resources.displayMetrics.density
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private fun dp(value: Float) = value * density

    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Do not leave a full-screen morph window or a running animator
                    // behind while the display is off.
                    if (morphing || animator != null) completeMorph()
                }
                Intent.ACTION_SCREEN_ON -> {
                    displayedState?.let { applyState(it) } ?: invalidate()
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter()
        filter.addAction(Intent.ACTION_SCREEN_OFF)
        filter.addAction(Intent.ACTION_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { context.unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        shell = findViewById(R.id.popupShell)
        cover = findViewById(R.id.popupCover)
        equalizer = findViewById(R.id.popupEqualizer)
        linesView = findViewById(R.id.popupLines)
        header = findViewById(R.id.popupHeader)
        divider = findViewById(R.id.popupDivider)
        bottom = findViewById(R.id.popupBottom)
        cover.clipToOutline = true
        cover.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radius = currentCoverRadius.coerceIn(
                    0f, min(view.width, view.height).toFloat() / 2f
                )
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        setInitialSize(targetSize)
    }

    /** Sets the restored size without starting an entrance animation. */
    fun setInitialSize(size: Size) {
        cancelMorph()
        clearEdgeSquash()
        targetSize = size
        manualSizeLocked = false
        autoReturnSize = null
        autoGapEndMs = -1L
        val state = stateFor(size)
        displayedState = state
        linesBaseBox = linesBaseFor(state)
        laidOutLinesBase = null
        linesView.setContextVisible(state.contextVisible)
        applyState(state)
        requestLayout()
    }

    /** Sets a settled size without changing the manual/automatic size policy. */
    fun setSizeImmediate(size: Size) {
        cancelMorph()
        clearEdgeSquash()
        targetSize = size
        val state = stateFor(size)
        displayedState = state
        linesBaseBox = linesBaseFor(state)
        laidOutLinesBase = null
        linesView.setContextVisible(state.contextVisible)
        applyState(state)
        requestLayout()
    }

    /** Tap action: PILL → LINE → CARD → PILL. */
    fun cycleSize(): Size {
        manualSizeLocked = true
        autoReturnSize = null
        autoGapEndMs = -1L
        val next = Size.values()[(targetSize.ordinal + 1) % Size.values().size]
        morphTo(next, animate = true)
        onManualSizeSelected?.invoke(next)
        return next
    }

    /** Used by the service for a non-manual size change. */
    fun setSize(size: Size, animate: Boolean = true) = morphTo(size, animate)

    /** A song change ends the current song's manual-size override. */
    fun resetForTrack(preferred: Size) {
        manualSizeLocked = false
        autoReturnSize = null
        autoGapEndMs = -1L
        morphTo(preferred, animate = true)
    }

    /** Finishes the current morph at its target, without starting another one. */
    fun completeMorph() {
        if (!morphing && animator == null) return
        animationGeneration++
        animator?.cancel()
        animator = null
        morphing = false
        val end = displayedState?.let { stateFor(targetSize) } ?: stateFor(targetSize)
        displayedState = end
        linesBaseBox = linesBaseFor(end)
        laidOutLinesBase = null
        linesView.setContextVisible(end.contextVisible)
        applyState(end)
        onMorphFinished?.invoke(targetSize)
    }

    /**
     * Stops a size morph at its current visual state. Unlike [completeMorph],
     * this does not jump to the destination or notify the window-fitting callback.
     */
    fun interruptMorph(): Boolean {
        if (!hasMorphAnimation) return false
        animationGeneration++
        animator?.cancel()
        animator = null
        morphing = false
        val current = displayedState ?: stateFor(targetSize)
        displayedState = current
        linesView.setContextVisible(current.contextVisible)
        applyState(current)
        return true
    }

    /** Stops callbacks during teardown; the window is about to be removed. */
    fun cancelMorph() {
        animationGeneration++
        animator?.cancel()
        animator = null
        morphing = false
    }

    /** Recomputes dp geometry after rotation or a display-metrics change. */
    fun refreshMetrics() {
        if (!::shell.isInitialized) return
        cancelMorph()
        clearEdgeSquash()
        val end = stateFor(targetSize)
        displayedState = end
        linesBaseBox = linesBaseFor(end)
        laidOutLinesBase = null
        linesView.setContextVisible(end.contextVisible)
        applyState(end)
        requestLayout()
    }

    /** Keep enough room for text to remain laid out while a pill is the visual target. */
    private fun linesBaseFor(state: State): RectF {
        if (state.lines.width() >= dp(120f) && state.lines.height() >= dp(36f)) {
            return RectF(state.lines)
        }
        return RectF(stateFor(Size.LINE).lines)
    }

    /** Final window dimensions, excluding any service-owned decoration. */
    fun windowSize(size: Size): Pair<Int, Int> {
        val state = stateFor(size)
        return state.width.toInt().coerceAtLeast(1) to state.height.toInt().coerceAtLeast(1)
    }

    fun setCover(bitmap: Bitmap?) {
        if (bitmap == null) cover.setImageResource(R.drawable.ic_music_note)
        else cover.setImageBitmap(bitmap)
        cover.invalidate()
    }

    fun setPlaying(value: Boolean) {
        linesView.setPlaying(value)
        equalizer.setPlaying(value)
    }

    fun setEnergy(value: Float) {
        linesView.setEnergy(value)
        equalizer.setEnergy(value)
    }

    fun setAccent(color: Int) {
        shell.setAccent(color)
        linesView.setAccent(color)
        equalizer.setAccent(color)
    }

    fun setStyle(style: CardStyle.Style) {
        shell.setStyle(style)
        linesView.setStyle(style)
    }

    fun setTransparency(level: Int) {
        shell.setCardLevel(level)
        linesView.setTransparency(level)
    }

    fun setContent(lines: List<LyricLine>, index: Int) = linesView.setContent(lines, index)
    fun setPlayhead(positionMs: Long) = linesView.setPlayhead(positionMs)

    /** A small visual contact squash; it never changes the saved size geometry. */
    fun setEdgeSquash(side: MagneticEdgeMath.Side?, amount: Float) {
        if (!::shell.isInitialized) return
        val value = amount.coerceIn(0f, 1f)
        if (side == null || value <= 0.001f) {
            scaleX = 1f
            scaleY = 1f
        } else {
            pivotX = if (side == MagneticEdgeMath.Side.LEFT) 0f else width.toFloat()
            pivotY = height * 0.5f
            scaleX = 1f - value * 0.08f
            scaleY = 1f + value * 0.04f
        }
        invalidate()
    }

    fun clearEdgeSquash() = setEdgeSquash(null, 0f)

    /**
     * Automatic gap behavior. A manual tap sets [manualSizeLocked], so automatic
     * shrinking cannot take that choice away until the next song.
     */
    fun setPlayback(positionMs: Long, gap: LyricIslandTiming.Gap?, playing: Boolean) {
        if (!playing || manualSizeLocked) return
        val returning = autoReturnSize
        if (returning != null) {
            if (gap != null) autoGapEndMs = gap.endMs
            if (positionMs >= autoGapEndMs - REOPEN_BEFORE_NEXT_MS) {
                autoReturnSize = null
                autoGapEndMs = -1L
                morphTo(returning, animate = true)
            }
            return
        }
        if (gap == null || targetSize == Size.PILL) return
        if (positionMs >= gap.startMs + SHRINK_AFTER_GAP_START_MS) {
            autoReturnSize = targetSize
            autoGapEndMs = gap.endMs
            morphTo(Size.PILL, animate = true)
        }
    }

    private fun morphTo(size: Size, animate: Boolean) {
        if (!::shell.isInitialized) {
            targetSize = size
            return
        }
        clearEdgeSquash()
        val end = stateFor(size)
        val start = displayedState ?: end
        if (targetSize == size && !morphing && animator == null) {
            displayedState = end
            linesBaseBox = linesBaseFor(end)
            laidOutLinesBase = null
            linesView.setContextVisible(end.contextVisible)
            applyState(end)
            return
        }

        val generation = ++animationGeneration
        animator?.cancel()
        targetSize = size
        linesBaseBox = linesBaseFor(end)
        laidOutLinesBase = null
        linesView.setContextVisible(start.contextVisible || end.contextVisible)
        displayedState = start

        if (!animate || !animationsEnabled()) {
            morphing = false
            displayedState = end
            linesView.setContextVisible(end.contextVisible)
            applyState(end)
            onMorphFinished?.invoke(size)
            return
        }

        morphing = true
        // Let the service make room for the internal animation before changing the
        // lyric renderer's base layout.
        onMorphStarted?.invoke(size)
        applyState(start)

        val animation = ValueAnimator.ofFloat(0f, 1f)
        animator = animation
        animation.duration = MORPH_DURATION_MS
        animation.interpolator = OvershootInterpolator(1.15f)
        animation.addUpdateListener { value ->
            if (generation != animationGeneration) return@addUpdateListener
            if (powerManager?.isInteractive == false || !animationsEnabled()) {
                // Settle at the destination rather than drawing an interrupted
                // shape while the display is off or animations are disabled.
                completeMorph()
                return@addUpdateListener
            }
            val raw = (value.animatedValue as Float).coerceIn(-0.05f, 1.05f)
            displayedState = interpolate(start, end, raw)
            applyState(displayedState!!)
            onMorphProgress?.invoke(raw.coerceIn(0f, 1f))
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (cancelled || generation != animationGeneration) return
                animator = null
                morphing = false
                displayedState = end
                linesView.setContextVisible(end.contextVisible)
                applyState(end)
                onMorphFinished?.invoke(targetSize)
            }
        })
        animation.start()
    }

    private fun interpolate(from: State, to: State, raw: Float): State {
        val p = raw.coerceIn(-0.05f, 1.05f)
        val linear = p.coerceIn(0f, 1f)
        val chromeAlpha = when {
            from.chromeAlpha < 0.01f && to.chromeAlpha > 0.99f ->
                if (linear < 0.55f) 0f else (linear - 0.55f) / 0.45f
            from.chromeAlpha > 0.99f && to.chromeAlpha < 0.01f ->
                (1f - linear / 0.45f).coerceIn(0f, 1f)
            else -> lerp(from.chromeAlpha, to.chromeAlpha, linear)
        }
        val contextAlpha = when {
            from.contextAlpha < 0.01f && to.contextAlpha > 0.99f ->
                if (linear < 0.55f) 0f else (linear - 0.55f) / 0.45f
            from.contextAlpha > 0.99f && to.contextAlpha < 0.01f ->
                (1f - linear / 0.45f).coerceIn(0f, 1f)
            else -> lerp(from.contextAlpha, to.contextAlpha, linear)
        }
        return State(
            width = lerp(from.width, to.width, p),
            height = lerp(from.height, to.height, p),
            radius = lerp(from.radius, to.radius, p),
            cover = lerpBox(from.cover, to.cover, p),
            lines = lerpBox(from.lines, to.lines, p),
            header = lerpBox(from.header, to.header, p),
            divider = lerpBox(from.divider, to.divider, p),
            bottom = lerpBox(from.bottom, to.bottom, p),
            equalizer = lerpBox(from.equalizer, to.equalizer, p),
            coverRadius = lerp(from.coverRadius, to.coverRadius, p),
            linesAlpha = lerp(from.linesAlpha, to.linesAlpha, linear),
            chromeAlpha = chromeAlpha.coerceIn(0f, 1f),
            equalizerAlpha = lerp(from.equalizerAlpha, to.equalizerAlpha, linear),
            contextVisible = from.contextVisible || to.contextVisible,
            contextAlpha = contextAlpha.coerceIn(0f, 1f)
        )
    }

    private fun applyState(state: State) {
        displayedState = state
        shell.setCornerRadius(state.radius)
        layoutChild(shell, RectF(0f, 0f, state.width, state.height))
        layoutChild(cover, state.cover)
        currentCoverRadius = state.coverRadius
        cover.invalidateOutline()
        layoutChild(header, state.header)
        layoutChild(divider, state.divider)
        layoutChild(bottom, state.bottom)
        layoutChild(equalizer, state.equalizer)
        layoutLines(state)

        shell.alpha = 1f
        cover.alpha = 1f
        fade(header, state.chromeAlpha)
        fade(divider, state.chromeAlpha)
        fade(bottom, state.chromeAlpha)
        fade(equalizer, state.equalizerAlpha)
        linesView.alpha = state.linesAlpha.coerceIn(0f, 1f)
        linesView.visibility = if (state.linesAlpha > 0.001f) VISIBLE else INVISIBLE
        linesView.setContextAlpha(state.contextAlpha)
        invalidate()
    }

    /** Lays out the lyric renderer once at the destination, then transforms it. */
    private fun layoutLines(state: State) {
        if (laidOutLinesBase != linesBaseBox) {
            layoutChild(linesView, linesBaseBox)
            linesView.pivotX = 0f
            linesView.pivotY = 0f
            laidOutLinesBase = RectF(linesBaseBox)
        }
        val base = linesBaseBox
        val visual = state.lines
        val baseWidth = base.width().coerceAtLeast(1f)
        val baseHeight = base.height().coerceAtLeast(1f)
        linesView.scaleX = (visual.width() / baseWidth).coerceAtLeast(0.001f)
        linesView.scaleY = (visual.height() / baseHeight).coerceAtLeast(0.001f)
        linesView.translationX = visual.left - base.left
        linesView.translationY = visual.top - base.top
    }

    private fun layoutChild(child: View, box: RectF) {
        val left = box.left.toInt()
        val top = box.top.toInt()
        val right = box.right.toInt().coerceAtLeast(left + 1)
        val bottom = box.bottom.toInt().coerceAtLeast(top + 1)
        child.measure(
            MeasureSpec.makeMeasureSpec(right - left, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY)
        )
        child.layout(left, top, right, bottom)
    }

    private fun fade(view: View, alpha: Float) {
        val value = alpha.coerceIn(0f, 1f)
        view.alpha = value
        // An invisible button must not intercept a tap during a morph.
        view.visibility = if (value > 0.001f) VISIBLE else INVISIBLE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val state = displayedState
        if (state == null || !::shell.isInitialized) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        setMeasuredDimension(
            resolveSize(state.width.toInt(), widthMeasureSpec),
            resolveSize(state.height.toInt(), heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val state = displayedState
        if (state != null && ::shell.isInitialized) applyState(state)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            gestureDragging = false
            onGestureEnded?.invoke(event)
        }
        return handled
    }

    /**
     * Observe every press, but claim a drag only after the system slop. This is
     * important when a button owns the initial DOWN: the parent still sees MOVE
     * and can cancel that child without stealing an ordinary tap.
     */
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureDownX = event.rawX
                gestureDownY = event.rawY
                gestureDragging = false
                onGestureDown?.invoke(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureDragging) {
                    val dx = event.rawX - gestureDownX
                    val dy = event.rawY - gestureDownY
                    if (dx * dx + dy * dy >= gestureTouchSlop * gestureTouchSlop) {
                        gestureDragging = true
                        // The parent may own the DOWN rather than a child. Cancel
                        // its pending long press before taking over the stream.
                        cancelLongPress()
                        onDragStarted?.invoke(event)
                    }
                }
            }
        }
        return gestureDragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!gestureDragging) {
            // With no child touch target Android may bypass
            // onInterceptTouchEvent after DOWN. Claim the drag here as well.
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                val dx = event.rawX - gestureDownX
                val dy = event.rawY - gestureDownY
                if (dx * dx + dy * dy >= gestureTouchSlop * gestureTouchSlop) {
                    gestureDragging = true
                    cancelLongPress()
                    onDragStarted?.invoke(event)
                }
            }
            if (!gestureDragging) return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> onDragMoved?.invoke(event)
            MotionEvent.ACTION_UP -> {
                gestureDragging = false
                onDragEnded?.invoke(event, false)
            }
            MotionEvent.ACTION_CANCEL -> {
                gestureDragging = false
                onDragEnded?.invoke(event, true)
            }
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registerScreenReceiver()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && (morphing || animator != null)) completeMorph()
    }

    override fun onDetachedFromWindow() {
        cancelMorph()
        unregisterScreenReceiver()
        super.onDetachedFromWindow()
    }

    private fun stateFor(size: Size): State {
        val metrics = resources.displayMetrics
        val usableWidth = if (availableWidthPx > 0) availableWidthPx else metrics.widthPixels
        val usableHeight = if (availableHeightPx > 0) availableHeightPx else metrics.heightPixels
        val availableWidth = (usableWidth - dp(24f)).coerceAtLeast(1f)
        val cardWidth = availableWidth
        val lineWidth = dp(420f).coerceAtMost(availableWidth)
            .coerceAtLeast(dp(240f).coerceAtMost(availableWidth))
        val maxHeight = (usableHeight * 0.82f).toInt().coerceIn(1, usableHeight)
        val minHeight = dp(280f).toInt().coerceAtMost(maxHeight)
        val requestedHeight = if (cardHeightPx > 0) cardHeightPx else dp(320f).toInt()
        val cardHeight = requestedHeight.coerceIn(minHeight, maxHeight)

        fun box(left: Float, top: Float, right: Float, bottom: Float) =
            RectF(dp(left), dp(top), dp(right), dp(bottom))
        fun hidden() = RectF(0f, 0f, 1f, 1f)

        return when (size) {
            Size.PILL -> State(
                width = dp(96f), height = dp(64f), radius = dp(32f),
                cover = box(10f, 10f, 54f, 54f),
                lines = box(54f, 20f, 56f, 22f),
                header = hidden(), divider = hidden(), bottom = hidden(),
                equalizer = box(62f, 20f, 88f, 44f), coverRadius = dp(22f),
                linesAlpha = 0f, chromeAlpha = 0f, equalizerAlpha = 1f,
                contextVisible = false, contextAlpha = 0f
            )
            Size.LINE -> State(
                width = lineWidth, height = dp(88f), radius = dp(26f),
                cover = box(12f, 20f, 60f, 68f),
                lines = RectF(dp(72f), dp(8f), lineWidth - dp(12f), dp(80f)),
                header = hidden(), divider = hidden(), bottom = hidden(), equalizer = hidden(),
                coverRadius = dp(12f), linesAlpha = 1f, chromeAlpha = 0f,
                equalizerAlpha = 0f, contextVisible = false, contextAlpha = 0f
            )
            Size.CARD -> State(
                width = cardWidth, height = cardHeight.toFloat(), radius = dp(26f),
                cover = box(16f, 16f, 72f, 72f),
                lines = RectF(dp(16f), dp(88f), cardWidth - dp(16f), cardHeight - dp(64f)),
                header = RectF(dp(84f), dp(12f), cardWidth - dp(12f), dp(64f)),
                divider = RectF(dp(16f), dp(76f), cardWidth - dp(16f), dp(77f)),
                bottom = RectF(dp(10f), cardHeight - dp(56f), cardWidth - dp(10f), cardHeight - dp(4f)),
                equalizer = hidden(), coverRadius = dp(14f),
                linesAlpha = 1f, chromeAlpha = 1f, equalizerAlpha = 0f,
                contextVisible = true, contextAlpha = 1f
            )
        }
    }

    private fun lerpBox(from: RectF, to: RectF, fraction: Float): RectF {
        val left = lerp(from.left, to.left, fraction).coerceAtLeast(0f)
        val top = lerp(from.top, to.top, fraction).coerceAtLeast(0f)
        val right = lerp(from.right, to.right, fraction).coerceAtLeast(left + 1f)
        val bottom = lerp(from.bottom, to.bottom, fraction).coerceAtLeast(top + 1f)
        return RectF(left, top, right, bottom)
    }

    private fun lerp(from: Float, to: Float, fraction: Float) = from + (to - from) * fraction

    private fun animationsEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    private companion object {
        const val MORPH_DURATION_MS = 400L
        const val SHRINK_AFTER_GAP_START_MS = 500L
        const val REOPEN_BEFORE_NEXT_MS = 700L
    }
}
