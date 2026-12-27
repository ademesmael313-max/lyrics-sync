package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * A temporary cover copy above [host]. The real list is still the only list in
 * the host; this class owns only the non-list overlay and its bitmap.
 */
class AlbumCoverTransition(private val host: FrameLayout) {

    data class Snapshot(val bitmap: Bitmap, val bounds: RectF)

    private class Running(
        val snapshot: Snapshot,
        val overlay: ImageView,
        val target: ImageView?,
        var animator: ValueAnimator? = null,
        var finished: Boolean = false
    )

    private var running: Running? = null
    private var waitingTarget: ImageView? = null
    private var waitingSnapshot: Snapshot? = null
    private var waitingObserver: ViewTreeObserver? = null
    private var waitingListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var requestSerial = 0L

    fun animationsEnabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            host.context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            host.context.contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    fun isRunning(): Boolean = running != null || waitingSnapshot != null

    /** Draws a private copy before the old ListView is detached by mount(). */
    fun capture(source: View?): Snapshot? {
        val view = source ?: return null
        if (view.width <= 0 || view.height <= 0 ||
            !view.isShown || !view.getGlobalVisibleRect(Rect())
        ) return null
        if (view is ImageView && view.drawable == null) return null
        val bounds = boundsRelativeToHost(view) ?: return null
        val bitmap = try {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                view.draw(Canvas(it))
            }
        } catch (_: RuntimeException) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        }
        return Snapshot(bitmap, bounds)
    }

    /** Flies [snapshot] into [target], or simply reveals the target when motion is off. */
    fun start(snapshot: Snapshot, target: ImageView?) {
        cancel()
        val serial = ++requestSerial
        if (!animationsEnabled()) {
            target?.alpha = 1f
            recycle(snapshot)
            return
        }
        val destination = target ?: run {
            recycle(snapshot)
            return
        }

        // Hide the real image before the first possible draw. If layout is pending,
        // cancel() also knows how to restore this waiting target.
        waitingTarget = destination
        waitingSnapshot = snapshot
        destination.alpha = 0f
        if (destination.width <= 0 || destination.height <= 0) {
            val observer = destination.viewTreeObserver
            if (!observer.isAlive) {
                clearWaiting(snapshot)
                destination.alpha = 1f
                recycle(snapshot)
                return
            }
            val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (serial != requestSerial || waitingSnapshot !== snapshot) {
                        observer.removeOnGlobalLayoutListener(this)
                        return
                    }
                    if (!destination.isAttachedToWindow) {
                        clearWaiting(snapshot)
                        destination.alpha = 1f
                        recycle(snapshot)
                        return
                    }
                    if (destination.width > 0 && destination.height > 0) {
                        startNow(snapshot, destination)
                    }
                }
            }
            waitingObserver = observer
            waitingListener = listener
            observer.addOnGlobalLayoutListener(listener)
            destination.requestLayout()
            return
        }
        startNow(snapshot, destination)
    }

    /** Fades a cover when its original row cannot be shown after a rescan. */
    fun fade(snapshot: Snapshot?) {
        cancel()
        if (snapshot == null || !animationsEnabled()) {
            if (snapshot != null) recycle(snapshot)
            return
        }
        if (snapshot.bounds.width() <= 0f || snapshot.bounds.height() <= 0f) {
            recycle(snapshot)
            return
        }
        val overlay = ImageView(host.context).apply {
            setImageBitmap(snapshot.bitmap)
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 1f
        }
        val running = Running(snapshot, overlay, null)
        this.running = running
        host.addView(overlay, frameParams(snapshot.bounds))
        val animator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 200L
            addUpdateListener { value -> overlay.alpha = value.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    finish(running)
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    finish(running)
                }
            })
        }
        running.animator = animator
        animator.start()
    }

    /** Cancels flight/fade and restores both active and layout-waiting targets. */
    fun cancel() {
        requestSerial++
        removeWaitingListener()
        val current = running
        val waiting = waitingSnapshot
        val waitingView = waitingTarget
        waitingSnapshot = null
        waitingTarget = null
        waitingView?.alpha = 1f
        if (waiting != null) recycle(waiting)
        current?.animator?.cancel()
        if (current != null) finish(current)
    }

    private fun startNow(snapshot: Snapshot, target: ImageView) {
        clearWaiting(snapshot)
        val end = boundsRelativeToHost(target) ?: run {
            target.alpha = 1f
            recycle(snapshot)
            return
        }
        val start = snapshot.bounds
        if (start.width() <= 0f || start.height() <= 0f || end.width() <= 0f || end.height() <= 0f) {
            target.alpha = 1f
            recycle(snapshot)
            return
        }

        target.alpha = 0f
        val overlay = ImageView(host.context).apply {
            setImageBitmap(snapshot.bitmap)
            scaleType = ImageView.ScaleType.CENTER_CROP
            pivotX = 0f
            pivotY = 0f
        }
        val running = Running(snapshot, overlay, target)
        this.running = running
        host.addView(overlay, frameParams(start))

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350L
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { value ->
                val fraction = value.animatedValue as Float
                overlay.translationX = (end.left - start.left) * fraction
                overlay.translationY = (end.top - start.top) * fraction
                overlay.scaleX = 1f + (end.width() / start.width() - 1f) * fraction
                overlay.scaleY = 1f + (end.height() / start.height() - 1f) * fraction
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    finish(running)
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    finish(running)
                }
            })
        }
        running.animator = animator
        animator.start()
    }

    private fun clearWaiting(snapshot: Snapshot) {
        if (waitingSnapshot !== snapshot) return
        waitingSnapshot = null
        waitingTarget = null
        removeWaitingListener()
    }

    private fun removeWaitingListener() {
        val observer = waitingObserver
        val listener = waitingListener
        waitingObserver = null
        waitingListener = null
        if (observer != null && listener != null && observer.isAlive) {
            observer.removeOnGlobalLayoutListener(listener)
        }
    }

    private fun frameParams(bounds: RectF) = FrameLayout.LayoutParams(
        bounds.width().toInt().coerceAtLeast(1),
        bounds.height().toInt().coerceAtLeast(1)
    ).apply {
        leftMargin = bounds.left.toInt()
        topMargin = bounds.top.toInt()
    }

    private fun boundsRelativeToHost(view: View): RectF? {
        if (view.width <= 0 || view.height <= 0 || !view.isShown) return null
        val viewPosition = IntArray(2)
        val hostPosition = IntArray(2)
        view.getLocationOnScreen(viewPosition)
        host.getLocationOnScreen(hostPosition)
        return RectF(
            (viewPosition[0] - hostPosition[0] - host.paddingLeft).toFloat(),
            (viewPosition[1] - hostPosition[1] - host.paddingTop).toFloat(),
            (viewPosition[0] - hostPosition[0] - host.paddingLeft + view.width).toFloat(),
            (viewPosition[1] - hostPosition[1] - host.paddingTop + view.height).toFloat()
        )
    }

    private fun finish(running: Running) {
        if (running.finished) return
        running.finished = true
        running.target?.alpha = 1f
        (running.overlay.parent as? ViewGroup)?.removeView(running.overlay)
        running.overlay.setImageDrawable(null)
        recycle(running.snapshot)
        if (this.running === running) this.running = null
    }

    private fun recycle(snapshot: Snapshot) {
        if (!snapshot.bitmap.isRecycled) snapshot.bitmap.recycle()
    }
}
