package com.lyricssync.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.VelocityTracker
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * A container for the album cover that turns a vertical drag on the cover into a
 * track change without stealing the page's scroll.
 *
 * **Why it exists.** The cover sits inside a `ScrollView`, and putting an
 * `OnTouchListener` on the image is not enough: the listener only sees events no
 * child consumed, and — more importantly — the `ScrollView` above is free to treat
 * the same vertical drag as a scroll. `onInterceptTouchEvent` is the only place a
 * parent is *offered* the gesture before its children, so the gesture has to be
 * claimed here.
 *
 * **Late claim, no steal.** A press is allowed through to the cover (so the cover's
 * existing tap and long-press still work). Only when the finger has moved past the
 * touch slop *and* is clearly vertical does this layout claim the drag, and it then
 * asks the `ScrollView` to stop intercepting, so one gesture is never split between
 * "the page scrolled a bit" and "the song changed".
 *
 * Horizontal drags are deliberately ignored: they belong to whatever gesture the
 * page grows later (and today, to nothing at all).
 */
class CoverSwipeLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** Called once when a vertical drag is claimed, before any travel is reported. */
    var onSwipeStart: (() -> Unit)? = null

    /** Travel in pixels from where the finger went down. Up is negative. */
    var onSwipeProgress: ((dy: Float) -> Unit)? = null

    /** Finger up, with final travel and vertical velocity in pixels/second. */
    var onSwipeEnd: ((dy: Float, velocityY: Float) -> Unit)? = null

    /** A cancelled touch is never a committed song skip. */
    var onSwipeCancel: ((dy: Float) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var downX = 0f
    private var claimed = false
    private var velocityTracker: VelocityTracker? = null
    private var lastVelocityEventTime = Long.MIN_VALUE

    private fun startVelocityTracking(event: MotionEvent) {
        velocityTracker?.recycle()
        velocityTracker = VelocityTracker.obtain()
        lastVelocityEventTime = Long.MIN_VALUE
        trackVelocity(event)
    }

    private fun trackVelocity(event: MotionEvent) {
        if (lastVelocityEventTime != event.eventTime) {
            velocityTracker?.addMovement(event)
            lastVelocityEventTime = event.eventTime
        }
    }

    private fun finishVelocityTracking(): Float {
        val tracker = velocityTracker ?: return 0f
        tracker.computeCurrentVelocity(1000)
        val velocity = tracker.yVelocity
        tracker.recycle()
        velocityTracker = null
        lastVelocityEventTime = Long.MIN_VALUE
        return velocity
    }

    private fun clearVelocityTracking() {
        velocityTracker?.recycle()
        velocityTracker = null
        lastVelocityEventTime = Long.MIN_VALUE
    }

    companion object {
        /** A drag has to be at least this much more vertical than horizontal. */
        private const val VERTICAL_TOLERANCE = 1.2f
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = ev.rawY
                downX = ev.rawX
                claimed = false
                startVelocityTracking(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                trackVelocity(ev)
                if (claimed) return true
                val dy = ev.rawY - downY
                val dx = ev.rawX - downX
                if (abs(dy) > touchSlop && abs(dy) > abs(dx) * VERTICAL_TOLERANCE) {
                    claimed = true
                    // The page must not scroll underneath a song-swipe.
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onSwipeStart?.invoke()
                    onSwipeProgress?.invoke(dy)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (!claimed) clearVelocityTracking()
        }
        return false
    }

    /** Once claimed, events arrive here instead of being intercepted again. */
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!claimed) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                trackVelocity(ev)
                onSwipeProgress?.invoke(ev.rawY - downY)
            }
            MotionEvent.ACTION_UP -> {
                trackVelocity(ev)
                val dy = ev.rawY - downY
                val velocityY = finishVelocityTracking()
                claimed = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onSwipeEnd?.invoke(dy, velocityY)
            }
            MotionEvent.ACTION_CANCEL -> {
                val dy = ev.rawY - downY
                clearVelocityTracking()
                claimed = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onSwipeCancel?.invoke(dy)
            }
        }
        return true
    }
}
