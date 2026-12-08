package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import java.util.WeakHashMap

/**
 * The app's motion vocabulary: entrance, feedback and "alive" animation built on
 * the framework animators, so it works without AndroidX/Material.
 *
 * Everything is short (90–420 ms) and uses one shared easing curve, which is
 * what makes a set of screens feel like one app rather than a collection of
 * views that happen to be in the same process.
 */
object Motion {

    /** Standard easing: fast out, soft landing. */
    private fun ease() = DecelerateInterpolator(1.8f)

    /** Overlay easing for press feedback and selection pops. */
    private fun overshoot() = OvershootInterpolator(2.4f)

    /** Animations that must be cancelled when restarted, keyed by their view. */
    private val running = WeakHashMap<View, Animator>()

    private fun replace(view: View, animator: Animator) {
        running.remove(view)?.cancel()
        running[view] = animator
        animator.start()
    }

    // ------------------------------------------------------------- entrances

    /**
     * Fades [view] up from [riseDp] below its resting place.
     * The same move everywhere: lists, cards, headers.
     */
    fun riseIn(view: View, delayMs: Long = 0L, riseDp: Float = 14f, durationMs: Long = 300L) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = riseDp * view.resources.displayMetrics.density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(ease())
            .start()
    }

    /** Cascades [views] in, one [stepMs] after the other. */
    fun riseInAll(views: List<View>, stepMs: Long = 45L, riseDp: Float = 14f) {
        views.forEachIndexed { index, view ->
            riseIn(view, delayMs = index * stepMs, riseDp = riseDp)
        }
    }

    /** Staggers the rows a list shows on its first layout (never on scroll). */
    fun revealList(list: ListView, maxRows: Int = 12, stepMs: Long = 38L) {
        list.post {
            val count = minOf(list.childCount, maxRows)
            if (count <= 0) return@post
            for (index in 0 until count) {
                val row = list.getChildAt(index) ?: continue
                row.alpha = 0f
                row.translationY = 16f * list.resources.displayMetrics.density
                row.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(index * stepMs)
                    .setDuration(300L)
                    .setInterpolator(ease())
                    .start()
            }
        }
    }

    /** Slides [view] in from [fromX] (px, negative = from the left). */
    fun slideIn(view: View, fromX: Float, delayMs: Long = 0L, durationMs: Long = 320L) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationX = fromX
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(ease())
            .start()
    }

    // ------------------------------------------------------------- feedback

    /** A quick bounce, used for a newly selected tab, chip or heart. */
    fun pop(view: View, scale: Float = 1.16f) {
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .setDuration(110L)
            .setInterpolator(overshoot())
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(160L)
                    .setInterpolator(overshoot()).start()
            }
            .start()
    }

    /**
     * Swaps a label with a small fade so a track change does not read as a
     * hard cut. No-op when the text is already the same.
     */
    fun swapText(view: TextView, text: CharSequence, durationMs: Long = 130L) {
        if (view.text == text) return
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(durationMs / 2).withEndAction {
            view.text = text
            view.animate().alpha(1f).setDuration(durationMs).start()
        }.start()
    }

    // --------------------------------------------------------------- living

    /**
     * A slow, endless breath on [view] while [on], so the screen is never
     * completely still during playback. Cancelled and reset when [on] is false.
     */
    fun breathe(view: View, on: Boolean, min: Float = 0.985f, max: Float = 1.015f) {
        if (!on) {
            running.remove(view)?.cancel()
            view.animate().cancel()
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        if (running[view]?.isRunning == true) return
        val animator = ValueAnimator.ofFloat(min, max).apply {
            duration = 2_600L
            startDelay = 220L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                val value = it.animatedValue as Float
                view.scaleX = value
                view.scaleY = value
            }
        }
        replace(view, animator)
    }

    /** Fades a view in when [visible], out when not, instead of a hard cut. */
    fun fade(view: View, visible: Boolean, durationMs: Long = 180L) {
        if (visible && view.visibility == View.VISIBLE) return
        if (!visible && view.visibility != View.VISIBLE) return
        if (visible) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).setDuration(durationMs).start()
        } else {
            view.animate().alpha(0f).setDuration(durationMs).withEndAction {
                view.visibility = View.GONE
            }.start()
        }
    }

    /** Drives a numeric label between two values, e.g. a time or a gain. */
    fun countTo(
        from: Float,
        to: Float,
        durationMs: Long = 320L,
        startDelayMs: Long = 0L,
        onValue: (Float) -> Unit
    ): ValueAnimator {
        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = durationMs
            startDelay = startDelayMs
            interpolator = ease()
            addUpdateListener { onValue(it.animatedValue as Float) }
        }
        animator.start()
        return animator
    }

    /**
     * Eases a progress bar towards [target] instead of jumping, so the mini
     * player's line glides with the music. The bar is the key, so repeated
     * calls retarget the same running animation.
     */
    fun smoothProgress(bar: ProgressBar, target: Int, durationMs: Long = 280L) {
        val clamped = target.coerceIn(0, maxOf(bar.max, 1))
        if (bar.progress == clamped) return
        val from = bar.progress
        val animator = ValueAnimator.ofInt(from, clamped).apply {
            duration = durationMs
            interpolator = ease()
            addUpdateListener { bar.progress = it.animatedValue as Int }
        }
        replace(bar, animator)
    }

    /** Cancels whatever this object is running on [view] (call from onDestroy). */
    fun stop(view: View) {
        running.remove(view)?.cancel()
    }
}
