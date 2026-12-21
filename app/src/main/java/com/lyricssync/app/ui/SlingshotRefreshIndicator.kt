package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max

/** Canvas pull-to-refresh cue: elastic tether, slingshot launch and spin-to-settle. */
class SlingshotRefreshIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tether = Path()
    private val bounds = RectF()
    private val mint = 0xFF00E676.toInt()
    private val cyan = 0xFF00B0FF.toInt()
    private var pullPx = 0f
    private var spin = 0f
    private var launchY = 0f
    private var active = false
    private var finishing = false
    private var cancelling = false
    private var spinAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null
    private var finishAnimator: ValueAnimator? = null

    init {
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        alpha = 0f
    }

    fun setPull(distance: Float) {
        pullPx = distance.coerceAtLeast(0f)
        active = pullPx > dp(2f)
        if (!finishing) alpha = if (active) 1f else 0f
        invalidate()
    }

    fun launch() {
        finishing = false
        cancelling = false
        active = true
        launchY = pullPx
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                val t = it.animatedValue as Float
                launchY = pullPx * (1f - t) * (1f - t)
                invalidate()
            }
            start()
        }
        spinAnimator?.cancel()
        spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 700L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                spin = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        animate().alpha(1f).setDuration(100L).start()
    }

    fun finish() {
        if (!active && alpha == 0f) return
        finishing = true
        snapAnimator?.cancel()
        spinAnimator?.cancel()
        val startY = launchY
        finishAnimator?.cancel()
        finishAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = DecelerateInterpolator(1.7f)
            addUpdateListener {
                val t = it.animatedValue as Float
                launchY = startY * (1f - t) + dp(3f) * t
                spin = spin * (1f - t)
                invalidate()
                this@SlingshotRefreshIndicator.alpha = 1f - t
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    active = false
                    finishing = false
                    cancelling = false
                    pullPx = 0f
                    launchY = 0f
                    alpha = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    fun cancelPull() {
        finishing = true
        cancelling = true
        spinAnimator?.cancel()
        snapAnimator?.cancel()
        val startPull = pullPx
        finishAnimator?.cancel()
        finishAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 170L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val t = it.animatedValue as Float
                pullPx = startPull * (1f - t)
                this@SlingshotRefreshIndicator.alpha = 1f - t
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    active = false
                    finishing = false
                    cancelling = false
                    pullPx = 0f
                    alpha = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active && pullPx <= dp(1f)) return
        val cx = width / 2f
        val top = dp(1f)
        val restY = dp(30f)
        val pullY = restY + pullPx * 0.62f
        val buttonY = if ((finishing && !cancelling) || spinAnimator?.isRunning == true) {
            restY + launchY
        } else pullY
        val radius = dp(16f)
        val stretch = (pullPx / dp(112f)).coerceIn(0f, 1f)
        val tint = blend(cyan, mint, stretch)

        // Tapered Bezier tether widens gently at the bezel and tightens at the button.
        if ((!finishing || cancelling) && spinAnimator?.isRunning != true && buttonY > restY + dp(2f)) {
            val neck = dp(2f + 2.5f * stretch)
            tether.reset()
            tether.moveTo(cx - dp(5f), top)
            tether.cubicTo(cx - dp(4f), top + (buttonY - top) * 0.38f,
                cx - neck, buttonY - radius * 0.8f, cx - neck * 0.72f, buttonY - radius * 0.68f)
            tether.lineTo(cx + neck * 0.72f, buttonY - radius * 0.68f)
            tether.cubicTo(cx + neck, buttonY - radius * 0.8f,
                cx + dp(4f), top + (buttonY - top) * 0.38f, cx + dp(5f), top)
            tether.close()
            paint.color = tint.withAlpha(0.25f + stretch * 0.34f)
            canvas.drawPath(tether, paint)
        }

        // Energy halo around the refresh disk; grows as the user reaches threshold.
        val halo = 0.12f + stretch * 0.28f
        paint.color = tint.withAlpha(halo)
        canvas.drawCircle(cx, buttonY, radius * (1.65f + stretch * 0.25f), paint)
        paint.color = 0xFF252D37.toInt().withAlpha(0.94f)
        canvas.drawCircle(cx, buttonY, radius, paint)
        paint.color = tint.withAlpha(0.42f + stretch * 0.5f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.4f + stretch)
        canvas.drawCircle(cx, buttonY, radius - dp(0.7f), paint)
        paint.style = Paint.Style.FILL

        // Refresh arrow, spun rapidly while data is loading and springing to zero after.
        canvas.save()
        canvas.rotate(spin, cx, buttonY)
        paint.color = 0xFFF3F8FC.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(2.1f)
        bounds.set(cx - dp(7f), buttonY - dp(7f), cx + dp(7f), buttonY + dp(7f))
        canvas.drawArc(bounds, -95f, 285f, false, paint)
        paint.style = Paint.Style.FILL
        val arrow = Path().apply {
            moveTo(cx + dp(5f), buttonY - dp(8f))
            lineTo(cx + dp(10f), buttonY - dp(7f))
            lineTo(cx + dp(7f), buttonY - dp(3f))
            close()
        }
        canvas.drawPath(arrow, paint)
        canvas.restore()
        paint.style = Paint.Style.FILL

        // Two whisper-light rings mark the launch/settle momentum.
        if (finishing || spinAnimator?.isRunning == true) {
            val pulse = ((spin % 360f) / 360f)
            paint.color = tint.withAlpha(0.15f * (1f - pulse))
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1f)
            canvas.drawCircle(cx, buttonY, radius + dp(7f + pulse * 9f), paint)
            paint.style = Paint.Style.FILL
        }
    }

    private fun dp(value: Float) = value * density
    private fun blend(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        fun channel(shift: Int): Int = (((a ushr shift) and 255) + ((((b ushr shift) and 255) - ((a ushr shift) and 255)) * f).toInt()) and 255
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
    private fun Int.withAlpha(f: Float): Int = (this and 0x00FFFFFF) or (((((this ushr 24) and 255) * f.coerceIn(0f, 1f)).toInt() and 255) shl 24)
}
