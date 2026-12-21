package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A compact, accessible switch whose thumb moves like a small fluid blob.
 *
 * One 550 ms timeline covers anticipation, a narrow connecting neck, the rush,
 * impact and the settled ON state. It uses Canvas only; no images or dependencies.
 * The control keeps native switch semantics for screen readers and keyboard users.
 */
class LiquidToggle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    fun interface OnCheckedChangeListener {
        fun onCheckedChanged(button: LiquidToggle, isChecked: Boolean)
    }

    private var checkedValue: Boolean = false
    var isChecked: Boolean
        get() = checkedValue
        set(value) {
            if (checkedValue == value) return
            checkedValue = value
            animateTo(value)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            checkedListener?.onCheckedChanged(this, value)
        }

    /** Binds an initial/recycled state without playing an arrival animation. */
    fun setCheckedImmediately(value: Boolean) {
        animator.cancel()
        checkedValue = value
        phase = if (value) 1f else 0f
        invalidate()
    }

    private var checkedListener: OnCheckedChangeListener? = null
    private val density = resources.displayMetrics.density
    private val track = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bridge = Path()
    private val animator = ValueAnimator()
    // Independent emerald/cyan fluid palette, chosen for the switch interaction
    // rather than the app-wide accent so it reads as luminous liquid in every theme.
    private val liquid = 0xFF31E58B.toInt()
    private val liquidEdge = 0xFF46E4CE.toInt()
    private var phase = 0f
    private var press = 0f
    private var from = 0f
    private var target = 0f
    private var toggledByDrag = false

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Switch"
        minimumWidth = dp(56)
        minimumHeight = dp(40)
        animator.interpolator = LinearInterpolator()
    }

    fun setOnCheckedChangeListener(listener: OnCheckedChangeListener?) {
        checkedListener = listener
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = dp(56) + paddingLeft + paddingRight
        val desiredH = dp(40) + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(max(desiredW, suggestedMinimumWidth), widthMeasureSpec),
            resolveSize(max(desiredH, suggestedMinimumHeight), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val insetX = dp(3f)
        val insetY = (height - dp(28f)) / 2f
        track.set(insetX, insetY, width - insetX, insetY + dp(28f))
        val cx0 = track.left + dp(14f)
        val cx1 = track.right - dp(14f)
        val cy = track.centerY()
        val radius = dp(10.5f)
        val p = phase.coerceIn(0f, 1f)
        val enabledAlpha = if (isEnabled) 1f else 0.42f

        // The left side begins to glow before the blob reaches the far end.
        val fill = smooth((p - 0.28f) / 0.58f)
        val offColor = 0xFF343B44.toInt()
        val onColor = liquid
        trackPaint.color = blend(offColor, onColor, fill).withAlpha(enabledAlpha)
        trackPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(track, track.height() / 2f, track.height() / 2f, trackPaint)

        val x = lerp(cx0, cx1, p)
        val anticipation = smooth((p - 0.10f) / 0.22f) * (1f - smooth((p - 0.35f) / 0.22f))
        val stretch = anticipation * dp(8f)
        val squash = smooth((p - 0.70f) / 0.11f) * (1f - smooth((p - 0.88f) / 0.12f))
        val blobRx = radius + stretch * 0.56f + squash * dp(2.2f)
        val blobRy = radius - stretch * 0.16f - squash * dp(1.0f)

        // A luminous liquid neck briefly connects the old and new positions.
        val bridgeStart = smooth((p - 0.20f) / 0.20f) * (1f - smooth((p - 0.70f) / 0.18f))
        if (bridgeStart > 0.01f) {
            val oldX = lerp(cx0, cx1, from)
            val left = min(oldX, x)
            val right = max(oldX, x)
            val neck = dp(4f) * bridgeStart
            val color = blend(liquidEdge, liquid, fill)
            blobPaint.color = color.withAlpha(enabledAlpha * bridgeStart)
            bridge.reset()
            bridge.moveTo(left, cy - neck)
            bridge.quadTo((left + right) / 2f, cy - neck * 0.35f, right, cy - neck * 0.88f)
            bridge.lineTo(right, cy + neck * 0.88f)
            bridge.quadTo((left + right) / 2f, cy + neck * 0.35f, left, cy + neck)
            bridge.close()
            canvas.drawPath(bridge, blobPaint)
            canvas.drawCircle(oldX, cy, radius * 0.82f, blobPaint)
        }

        // Small impact droplets bloom near the landing point, then retract into the thumb.
        val impact = smooth((p - 0.76f) / 0.09f) * (1f - smooth((p - 0.98f) / 0.08f))
        if (impact > 0.01f) {
            val dx = dp(17f) * impact
            val dy = dp(7f) * impact
            particlePaint.color = liquidEdge.withAlpha(enabledAlpha * impact * 0.82f)
            canvas.drawCircle(x - dx, cy - dy, dp(2f) * impact, particlePaint)
            canvas.drawCircle(x - dx * 0.72f, cy + dy * 1.25f, dp(1.45f) * impact, particlePaint)
            canvas.drawCircle(x + dx * 0.48f, cy - dy * 1.35f, dp(1.3f) * impact, particlePaint)
        }

        // Soft halo follows the moving blob; it settles almost completely at rest.
        val halo = if (p > 0.001f && p < 0.999f) 0.27f else if (isChecked) 0.16f else 0.03f
        glowPaint.color = liquid.withAlpha(halo * enabledAlpha)
        canvas.drawCircle(x, cy, radius * (1.7f + impact * 0.45f), glowPaint)

        val thumbColor = if (isChecked || p > 0.42f) 0xFFF4FFF9.toInt() else 0xFFCAD0D5.toInt()
        blobPaint.color = thumbColor.withAlpha(enabledAlpha)
        canvas.drawOval(x - blobRx, cy - blobRy, x + blobRx, cy + blobRy, blobPaint)
        // A small top glint gives the resting ON blob a clean, glassy finish.
        if (p > 0.96f) {
            blobPaint.color = 0x8FFFFFFF.toInt().withAlpha(enabledAlpha * 0.62f)
            canvas.drawOval(x - radius * 0.45f, cy - radius * 0.62f,
                x + radius * 0.28f, cy - radius * 0.24f, blobPaint)
        }

        if (press > 0f) {
            blobPaint.color = 0x18FFFFFF
            canvas.drawRoundRect(track, track.height() / 2f, track.height() / 2f, blobPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                press = 1f
                toggledByDrag = false
                animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                invalidate()
                isPressed = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val travel = (event.x - width / 2f) / dp(28f)
                if (abs(travel) > 0.52f) {
                    isChecked = if (travel > 0f) true else false
                    toggledByDrag = true
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                isPressed = false
                press = 0f
                animate().scaleX(1f).scaleY(1f).setDuration(180L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.5f)).start()
                if (!toggledByDrag && event.x >= 0 && event.x <= width && event.y >= 0 && event.y <= height) {
                    performClick()
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                press = 0f
                invalidate()
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        isChecked = !isChecked
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isChecked
        val label = contentDescription?.toString()?.takeIf { it.isNotBlank() && it != "Switch" }
        info.contentDescription = listOfNotNull(label, if (isChecked) "On" else "Off").joinToString(", ")
    }

    private fun animateTo(checked: Boolean) {
        animator.cancel()
        from = phase
        target = if (checked) 1f else 0f
        animator.setFloatValues(0f, 1f)
        animator.duration = (550f * abs(target - from)).toLong().coerceAtLeast(180L)
        animator.removeAllUpdateListeners()
        animator.addUpdateListener {
            val t = it.animatedValue as Float
            // Keyframed easing: slow anticipation, a sharp fluid rush, then a soft landing.
            val eased = when {
                t < 0.18f -> 0.12f * smooth(t / 0.18f)
                t < 0.64f -> 0.12f + 0.76f * smooth((t - 0.18f) / 0.46f)
                else -> 0.88f + 0.12f * smooth((t - 0.64f) / 0.36f)
            }
            phase = lerp(from, target, eased)
            invalidate()
        }
        animator.start()
    }

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dp(value: Float): Float = value * density

    private fun smooth(value: Float): Float {
        val x = value.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun blend(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val aa = (a ushr 24) and 0xFF
        val ar = (a ushr 16) and 0xFF
        val ag = (a ushr 8) and 0xFF
        val ab = a and 0xFF
        val ba = (b ushr 24) and 0xFF
        val br = (b ushr 16) and 0xFF
        val bg = (b ushr 8) and 0xFF
        val bb = b and 0xFF
        return (((aa + ((ba - aa) * f).toInt()) and 0xFF) shl 24) or
            (((ar + ((br - ar) * f).toInt()) and 0xFF) shl 16) or
            (((ag + ((bg - ag) * f).toInt()) and 0xFF) shl 8) or
            ((ab + ((bb - ab) * f).toInt()) and 0xFF)
    }

    private fun Int.withAlpha(multiplier: Float): Int =
        (this and 0x00FFFFFF) or (( (((this ushr 24) and 0xFF) * multiplier.coerceIn(0f, 1f)).toInt() and 0xFF) shl 24)
}
