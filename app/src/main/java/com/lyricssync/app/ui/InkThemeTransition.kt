package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout

/**
 * Coordinates a theme change without recreating the Settings activity.
 *
 * The old window is captured first. A full-window overlay is then installed above
 * the old content, the new Settings content is applied underneath it, and the
 * animator starts only after that new content has been drawn. A top-level copy of
 * the switch sits above the overlay so it remains visible throughout the wipe.
 */
class InkThemeTransition(
    private val activity: Activity,
    private val sourceSwitch: ThemeModeSwitch,
    private val fromMode: Int,
    private val toMode: Int,
    private val fromColors: Theme.Colors,
    private val toColors: Theme.Colors,
    private val applyTheme: () -> Unit,
    private val onFinished: () -> Unit
) {
    private val decor = activity.window.decorView as ViewGroup
    private val handler = Handler(Looper.getMainLooper())

    private var blocker: View? = null
    private var transitionLayer: FrameLayout? = null
    private var inkView: InkThemeWipe? = null
    private var movingSwitch: ThemeModeSwitch? = null
    private var animator: ValueAnimator? = null
    private var pendingBitmap: Bitmap? = null
    private var drawListener: ViewTreeObserver.OnDrawListener? = null
    private var generation = 0L
    private var running = false
    private var activeDurationMs = durationMs

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            cancel()
        }
    }

    init {
        decor.addOnAttachStateChangeListener(attachListener)
    }

    fun start() {
        if (running) return
        running = true
        activeDurationMs = durationMs
        val token = ++generation
        addBlocker()

        if (!animationsEnabled()) {
            applyTheme()
            Theme.applySystemBars(activity)
            sourceSwitch.setMode(toMode, toColors)
            awaitDraw(token) { finish(token) }
            return
        }
        requestCapture(token)
    }

    private fun addBlocker() {
        val view = View(activity).apply {
            isClickable = true
            isFocusable = true
        }
        blocker = view
        decor.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun requestCapture(token: Long) {
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) {
            showOverlayAndApply(token, null)
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            showOverlayAndApply(token, null)
            return
        }
        pendingBitmap = bitmap
        try {
            PixelCopy.request(activity.window, bitmap, { result ->
                if (token != generation) {
                    if (pendingBitmap === bitmap) pendingBitmap = null
                    recycle(bitmap)
                    return@request
                }
                if (result == PixelCopy.SUCCESS) {
                    showOverlayAndApply(token, bitmap)
                } else {
                    recycle(bitmap)
                    if (pendingBitmap === bitmap) pendingBitmap = null
                    showOverlayAndApply(token, null)
                }
            }, handler)
        } catch (_: Throwable) {
            // The callback may already have transferred ownership to the wipe.
            // Only clean up here if this request still owns the bitmap.
            if (pendingBitmap === bitmap) {
                recycle(bitmap)
                pendingBitmap = null
                if (token == generation) showOverlayAndApply(token, null)
            }
        }
    }

    private fun showOverlayAndApply(token: Long, bitmap: Bitmap?) {
        if (token != generation || !running) {
            recycle(bitmap)
            return
        }
        removeBlocker()

        // PixelCopy can fail on devices or windows it cannot capture. Keep a
        // real old-frame snapshot when possible so the fallback is a crossfade,
        // rather than a sudden disappearance of the old screen.
        val captureFailed = bitmap == null
        val overlayBitmap = if (captureFailed) captureDecor() else bitmap
        activeDurationMs = if (captureFailed) CAPTURE_FALLBACK_DURATION_MS else durationMs

        val switchLocation = IntArray(2)
        val decorLocation = IntArray(2)
        sourceSwitch.getLocationOnScreen(switchLocation)
        decor.getLocationOnScreen(decorLocation)
        val switchWidth = sourceSwitch.width.coerceAtLeast(1)
        val switchHeight = sourceSwitch.height.coerceAtLeast(1)
        val switchX = switchLocation[0] - decorLocation[0]
        val switchY = switchLocation[1] - decorLocation[1]
        val centerX = switchX + switchWidth / 2f
        val centerY = switchY + switchHeight / 2f

        val ink = InkThemeWipe(activity)
        val moving = ThemeModeSwitch(activity).apply {
            isClickable = false
            isFocusable = false
            setTransition(fromMode, toMode, fromColors, toColors, 0f)
        }
        val container = FrameLayout(activity).apply {
            isClickable = true
            isFocusable = true
        }
        container.addView(
            ink,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        container.addView(
            moving,
            FrameLayout.LayoutParams(switchWidth, switchHeight).apply {
                leftMargin = switchX
                topMargin = switchY
            }
        )

        transitionLayer = container
        inkView = ink
        movingSwitch = moving
        decor.addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        sourceSwitch.visibility = View.INVISIBLE
        ink.prepare(
            overlayBitmap,
            centerX,
            centerY,
            toMode == LIGHT_MODE,
            activeDurationMs,
            fromColors.background,
            crossfade = captureFailed
        )
        if (pendingBitmap === bitmap) pendingBitmap = null

        // The overlay is already at progress zero, so rebuilding underneath it
        // cannot expose an unfrozen new-theme frame.
        applyTheme()
        awaitDraw(token) { startAnimator(token) }
    }

    /** Best-effort old-frame snapshot used only after PixelCopy fails. */
    private fun captureDecor(): Bitmap? {
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) return null
        return runCatching {
            val snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                decor.draw(Canvas(snapshot))
                snapshot
            } catch (throwable: Throwable) {
                if (!snapshot.isRecycled) snapshot.recycle()
                throw throwable
            }
        }.getOrNull()
    }

    private fun awaitDraw(token: Long, action: () -> Unit) {
        if (token != generation || !running) return
        val observer = decor.viewTreeObserver
        val listener = object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                if (token != generation || !running) return
                removeDrawListener()
                action()
            }
        }
        drawListener = listener
        observer.addOnDrawListener(listener)
        decor.invalidate()
    }

    private fun startAnimator(token: Long) {
        if (token != generation || !running) return
        val ink = inkView ?: return
        val moving = movingSwitch ?: return
        Theme.applySystemBars(activity)

        val animation = ValueAnimator.ofFloat(0f, 1f)
        val switchDurationMs = SWITCH_MOVE_MS.coerceAtMost(activeDurationMs)
        animation.duration = activeDurationMs
        animation.interpolator = LinearInterpolator()
        animation.addUpdateListener { value ->
            val fraction = value.animatedFraction
            val elapsed = fraction * activeDurationMs
            ink.setFrame(elapsed)
            moving.setProgress((elapsed / switchDurationMs).coerceIn(0f, 1f))
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                if (token == generation) finish(token)
            }
            override fun onAnimationEnd(animation: Animator) {
                if (token == generation) finish(token)
            }
        })
        animator = animation
        animation.start()
    }

    private fun finish(token: Long) {
        if (token != generation || !running) return
        running = false
        removeDrawListener()
        animator = null
        transitionLayer?.let { decor.removeView(it) }
        transitionLayer = null
        removeBlocker()
        sourceSwitch.visibility = View.VISIBLE
        sourceSwitch.setMode(toMode, toColors)
        inkView?.releaseCapture()
        inkView = null
        movingSwitch = null
        recyclePending()
        Theme.applySystemBars(activity)
        decor.removeOnAttachStateChangeListener(attachListener)
        onFinished()
    }

    /** Cancel and release everything. Safe to call from rotation or onDestroy. */
    fun cancel() {
        val wasRunning = running
        generation++
        running = false
        removeDrawListener()
        val currentAnimator = animator
        animator = null
        currentAnimator?.cancel()
        transitionLayer?.let { decor.removeView(it) }
        transitionLayer = null
        removeBlocker()
        sourceSwitch.visibility = View.VISIBLE
        inkView?.releaseCapture()
        inkView = null
        movingSwitch = null
        recyclePending()
        decor.removeOnAttachStateChangeListener(attachListener)
        if (wasRunning) onFinished()
    }

    private fun removeBlocker() {
        blocker?.let { decor.removeView(it) }
        blocker = null
    }

    private fun removeDrawListener() {
        val listener = drawListener
        if (listener != null && decor.viewTreeObserver.isAlive) {
            decor.viewTreeObserver.removeOnDrawListener(listener)
        }
        drawListener = null
    }

    private fun recyclePending() {
        val bitmap = pendingBitmap
        pendingBitmap = null
        recycle(bitmap)
    }

    private fun recycle(bitmap: Bitmap?) {
        if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
    }

    private fun animationsEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    private val durationMs: Long
        get() = if (fromMode == LIGHT_MODE) LIGHT_TO_DARK_DURATION_MS else DARK_TO_LIGHT_DURATION_MS

    private companion object {
        const val LIGHT_MODE = 2
        const val LIGHT_TO_DARK_DURATION_MS = 950L
        const val DARK_TO_LIGHT_DURATION_MS = 800L
        const val CAPTURE_FALLBACK_DURATION_MS = 180L
        const val SWITCH_MOVE_MS = 200L
    }
}
