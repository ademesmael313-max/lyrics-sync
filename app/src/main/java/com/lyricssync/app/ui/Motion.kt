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
    private val playbackStates = WeakHashMap<View, Boolean>()
    private val restingElevations = WeakHashMap<View, Float>()

    private const val PAUSED_COVER_SCALE = 0.85f
    private const val WAKE_OVERSHOOT_SCALE = 1.018f
    private const val WAKE_OVERSHOOT_END = 0.78f
    private const val PLAYBACK_COVER_DURATION_MS = 350L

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
     * Playback owns the cover's scale from pause through wake and breathing. It
     * always starts from the on-screen value, and duplicate state callbacks are no-ops.
     * `animate = false` is for first render and resume: put the view in the right state
     * without running a pause/play transition.
     */
    fun breathe(
        view: View,
        on: Boolean,
        min: Float = 0.985f,
        max: Float = 1.015f,
        animate: Boolean = true,
        force: Boolean = false
    ) {
        val oldState = playbackStates[view]
        if (!force && oldState == on) return
        playbackStates[view] = on
        if (!restingElevations.containsKey(view)) restingElevations[view] = view.elevation
        val restingElevation = restingElevations[view] ?: 0f
        val lowElevation = restingElevation * 0.4f
        running.remove(view)?.cancel()

        if (!animate || oldState == null || !systemAnimationsEnabled(view)) {
            val scale = if (on) 1f else PAUSED_COVER_SCALE
            view.scaleX = scale
            view.scaleY = scale
            view.elevation = if (on) restingElevation else lowElevation
            if (on && systemAnimationsEnabled(view)) startBreathing(view, min, max)
            return
        }

        val startScale = view.scaleX
        val startElevation = view.elevation
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PLAYBACK_COVER_DURATION_MS
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                val scale = if (on) {
                    // A small lift, then land exactly at 1.0 before the breath begins.
                    if (fraction < WAKE_OVERSHOOT_END) {
                        lerp(startScale, WAKE_OVERSHOOT_SCALE, fraction / WAKE_OVERSHOOT_END)
                    } else {
                        lerp(
                            WAKE_OVERSHOOT_SCALE,
                            1f,
                            (fraction - WAKE_OVERSHOOT_END) / (1f - WAKE_OVERSHOOT_END)
                        )
                    }
                } else {
                    lerp(startScale, PAUSED_COVER_SCALE, fraction)
                }
                view.scaleX = scale
                view.scaleY = scale
                view.elevation = lerp(
                    startElevation,
                    if (on) restingElevation else lowElevation,
                    fraction
                )
            }
        }
        var cancelled = false
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (cancelled || playbackStates[view] != on) return
                if (running[view] === animation) running.remove(view)
                if (on) {
                    view.scaleX = 1f
                    view.scaleY = 1f
                    view.elevation = restingElevation
                    startBreathing(view, min, max)
                } else {
                    view.scaleX = PAUSED_COVER_SCALE
                    view.scaleY = PAUSED_COVER_SCALE
                    view.elevation = lowElevation
                }
            }
        })
        replace(view, animator)
    }

    private fun startBreathing(view: View, min: Float, max: Float) {
        if (playbackStates[view] != true || running[view]?.isRunning == true) return
        val animator = ValueAnimator.ofFloat(1f, max, min, 1f).apply {
            duration = 2_600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                val value = it.animatedValue as Float
                view.scaleX = value
                view.scaleY = value
            }
        }
        replace(view, animator)
    }

    private fun systemAnimationsEnabled(view: View): Boolean =
        android.provider.Settings.Global.getFloat(
            view.context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && android.provider.Settings.Global.getFloat(
            view.context.contentResolver,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f

    private fun lerp(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction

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
        playbackStates.remove(view)
        restingElevations.remove(view)
    }
}
