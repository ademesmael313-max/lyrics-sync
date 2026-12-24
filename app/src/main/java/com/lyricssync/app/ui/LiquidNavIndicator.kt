package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A single moving emerald capsule behind the active bottom-nav icon.
 *
 * The app has nine destinations (rather than the four-item reference), so the
 * liquid bubble wraps the icon while the label stays below it. That preserves
 * readable labels and tap targets on narrow phones while keeping the signature
 * elastic travel, bridge, impact droplets, and overshoot from the storyboard.
 */
class LiquidNavIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val capsule = RectF()
    private val bridge = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liquid = 0xFF00E676.toInt()
    private val cyan = 0xFF00B0FF.toInt()
    private val animator = ValueAnimator.ofFloat(0f, 1f)

    private var targetIcon: View? = null
    private var hasTarget = false
    private var startX = 0f
    private var startY = 0f
    private var endX = 0f
    private var endY = 0f
    private var progress = 1f

    init {
        isClickable = false
        isFocusable = false
        animator.interpolator = LinearInterpolator()
        animator.duration = 480L
        animator.addUpdateListener {
            progress = it.animatedValue as Float
            invalidate()
        }
    }

    /** Moves the bubble to the newly selected icon. First layout is a quiet set. */
    fun moveTo(icon: View) {
        targetIcon = icon
        post {
            if (targetIcon !== icon || width <= 0 || icon.width <= 0) return@post
            val own = IntArray(2)
            val target = IntArray(2)
            getLocationOnScreen(own)
            icon.getLocationOnScreen(target)
            val x = target[0] - own[0] + icon.width / 2f
            val y = target[1] - own[1] + icon.height / 2f
            if (!hasTarget) {
                startX = x
                startY = y
                endX = x
                endY = y
                hasTarget = true
                progress = 1f
                invalidate()
                return@post
            }
            if (abs(endX - x) < dp(1f) && abs(endY - y) < dp(1f)) return@post
            animator.cancel()
            startX = endX
            startY = endY
            endX = x
            endY = y
            progress = 0f
            animator.start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!hasTarget) return
        val p = progress.coerceIn(0f, 1f)
        val dx = endX - startX
        val dy = endY - startY
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        val anticipation = smooth(p / 0.25f)
        val travel = smooth((p - 0.19f) / 0.57f)
        val settle = smooth((p - 0.77f) / 0.23f)

        // Hold briefly to create tension, then surge; a short springy overshoot
        // carries the capsule just past the destination before it settles back.
        val overshoot = sin((p - 0.77f).coerceIn(0f, 0.23f) / 0.23f * Math.PI).toFloat()
        val direction = if (dx >= 0f) 1f else -1f
        val overshootPx = dp(5f) * overshoot * direction
        val holdX = startX + dx * 0.035f * anticipation
        val travelX = lerp(startX, endX, travel)
        val x = lerp(holdX, travelX, smooth((p - 0.15f) / 0.6f)) + overshootPx * (1f - settle)
        val y = lerp(startY, endY, travel)

        val baseW = dp(42f)
        val baseH = dp(30f)
        val stretch = if (distance > dp(1f)) {
            dp(16f) * smooth(p / 0.25f) * (1f - smooth((p - 0.34f) / 0.22f))
        } else 0f
        val impact = smooth((p - 0.72f) / 0.10f) * (1f - settle * 0.82f)
        val width = baseW + stretch + dp(5f) * impact
        val height = baseH + dp(1.5f) * impact

        // Low soft halo beneath the capsule, restrained so it reads as light rather
        // than a neon sign. The cyan is a tiny edge glint from the reference gradient.
        glow.color = liquid.withAlpha(0.19f)
        canvas.drawRoundRect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f,
            height / 2f, height / 2f, glow)
        paint.color = liquid.withAlpha(0.30f)
        canvas.drawRoundRect(x - width / 2f - dp(3f), y - height / 2f - dp(2f),
            x + width / 2f + dp(3f), y + height / 2f + dp(2f), height / 2f + dp(2f), height / 2f + dp(2f), paint)

        // Elastic tether: narrows mid-stretch, then pinches away as the bubble snaps.
        val tetherFade = smooth(p / 0.08f) * (1f - smooth((p - 0.54f) / 0.20f))
        if (distance > baseW * 0.9f && tetherFade > 0.01f) {
            val neck = dp(2.5f) + dp(5f) * (1f - smooth((p - 0.08f) / 0.32f))
            val left = min(startX, x)
            val right = max(startX, x)
            paint.color = blend(cyan, liquid, smooth(p / 0.65f)).withAlpha(0.72f * tetherFade)
            bridge.reset()
            bridge.moveTo(left, y - neck)
            bridge.cubicTo(left + (right - left) * 0.30f, y - neck * 0.28f,
                left + (right - left) * 0.68f, y - neck * 0.28f, right, y - neck)
            bridge.lineTo(right, y + neck)
            bridge.cubicTo(left + (right - left) * 0.68f, y + neck * 0.28f,
                left + (right - left) * 0.30f, y + neck * 0.28f, left, y + neck)
            bridge.close()
            canvas.drawPath(bridge, paint)
            canvas.drawCircle(startX, y, dp(5.5f) * tetherFade, paint)
        }

        // The capsule itself is always drawn last, so the target icon stays centered
        // over a clean hit of emerald while the bridge remains behind it.
        paint.color = liquid.withAlpha(0.88f)
        capsule.set(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
        canvas.drawRoundRect(capsule, height / 2f, height / 2f, paint)
        paint.color = cyan.withAlpha(0.15f * (1f - settle))
        canvas.drawRoundRect(x - width / 2f, y - height / 2f, x + width / 2f,
            y - height / 2f + dp(3f), height / 2f, height / 2f, paint)

        // A few pinprick droplets on impact; they fade out before the spring settles.
        val particles = smooth((p - 0.67f) / 0.08f) * (1f - smooth((p - 0.91f) / 0.09f))
        if (particles > 0.01f) {
            paint.color = cyan.withAlpha(0.68f * particles)
            canvas.drawCircle(x - dp(20f) * particles, y - dp(16f) * particles, dp(1.5f) * particles, paint)
            canvas.drawCircle(x + dp(23f) * particles, y - dp(11f) * particles, dp(1.2f) * particles, paint)
            canvas.drawCircle(x + dp(15f) * particles, y + dp(17f) * particles, dp(1.0f) * particles, paint)
        }
    }

    private fun smooth(v: Float): Float {
        val t = v.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun dp(v: Float) = v * density

    private fun blend(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val x = (a ushr shift) and 255
            val y = (b ushr shift) and 255
            return (x + ((y - x) * f).toInt()) and 255
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun Int.withAlpha(fraction: Float): Int =
        (this and 0x00FFFFFF) or (((((this ushr 24) and 0xFF) * fraction.coerceIn(0f, 1f)).toInt() and 0xFF) shl 24)
}
