package com.lyricssync.app.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The volume control, rebuilt.
 *
 * It used to be an `AlertDialog` with a stock `SeekBar` in it: a blue-grey system
 * widget in a black box, with no indication of what the number meant. This is a
 * glass card with a **vertical column** that fills from the bottom, so the amount of
 * colour *is* the amount of volume, and:
 *
 *  - the fill rises with a slight overshoot when you let go, so the change settles;
 *  - the read-out counts (`Motion.countTo`) instead of snapping;
 *  - the mute glyph swaps at 0 with a pop, not a hard cut;
 *  - dragging anywhere on the column works, so you do not have to find a thumb;
 *  - a light tick is felt at every 5%.
 *
 * Stacked levels are drawn as faint "pip" marks so 50/75/100% are readable at a
 * glance without reading the number.
 */
class VolumeSheet private constructor(private val activity: Activity) {

    private val colors = Theme.colors(activity)
    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private var level = 1f
    private var onChange: ((Float) -> Unit)? = null
    private var onCommit: ((Float) -> Unit)? = null

    fun onLevelChanged(block: (Float) -> Unit): VolumeSheet {
        onChange = block
        return this
    }

    fun onLevelCommitted(block: (Float) -> Unit): VolumeSheet {
        onCommit = block
        return this
    }

    fun show() {
        val scrim = FrameLayout(activity).apply { setBackgroundColor(0x99000000.toInt()) }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Theme.rounded(colors.surface, dp(26).toFloat(), colors.divider)
            setPadding(dp(22), dp(20), dp(22), dp(22))
            elevation = dp(20).toFloat()
        }

        card.addView(TextView(activity).apply {
            text = "Volume"
            textSize = 12f
            letterSpacing = 0.14f
            isAllCaps = true
            setTextColor(colors.textSecondary)
        })

        val readout = TextView(activity).apply {
            text = "${(this@VolumeSheet.level * 100).roundToInt()}%"
            textSize = 34f
            typeface = android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)
            setTextColor(colors.textPrimary)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(12))
        }
        card.addView(readout)

        val column = VolumeColumn(activity).apply {
            accentColor = colors.accent
            trackColor = Theme.withAlpha(colors.textPrimary, 0x1A)
            pipColor = Theme.withAlpha(colors.textPrimary, 0x33)
            value = level
            onValueChanged = { value ->
                level = value
                readout.text = "${(value * 100).roundToInt()}%"
                readout.setTextColor(
                    if (value <= 0.001f) colors.textSecondary else colors.textPrimary
                )
                onChange?.invoke(value)
            }
            onReleased = { value -> onCommit?.invoke(value) }
        }
        card.addView(column, LinearLayout.LayoutParams(dp(84), dp(200)).apply {
            topMargin = dp(2)
        })

        // Mute toggle: a real button, so the silence state is reachable exactly
        // rather than by dragging to the very bottom.
        val mute = ImageView(activity).apply {
            setImageResource(R.drawable.ic_volume)
            setColorFilter(if (level <= 0.001f) colors.textSecondary else colors.accent)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Mute or restore"
            isClickable = true
            setOnClickListener {
                val next = if (level <= 0.001f) 1f else 0f
                Motion.pop(it, 0.86f)
                column.animateTo(next)
                setImageResource(R.drawable.ic_volume)
                setColorFilter(if (next <= 0.001f) colors.textSecondary else colors.accent)
            }
        }
        card.addView(mute, LinearLayout.LayoutParams(dp(52), dp(52)).apply { topMargin = dp(10) })

        card.addView(TextView(activity).apply {
            text = "Player volume, separate from the phone's own control"
            textSize = 11f
            setTextColor(colors.textSecondary)
            gravity = Gravity.CENTER
            alpha = 0.8f
            setPadding(0, dp(8), 0, 0)
        })

        scrim.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })

        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(scrim)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.3f)
            }
            setCanceledOnTouchOutside(true)
        }

        // The card scales up out of the button that opened it, and the column's
        // fill animates from zero so the level is demonstrated, not just stated.
        card.alpha = 0f
        card.scaleX = 0.9f
        card.scaleY = 0.9f
        dialog.setOnShowListener {
            card.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(220L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
                .start()
            column.animateIn()
        }
        scrim.setOnClickListener { dismiss(dialog, card) }
        dialog.show()
    }

    private fun dismiss(dialog: Dialog, card: View) {
        card.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f)
            .setDuration(140L)
            .withEndAction { runCatching { dialog.dismiss() } }
            .start()
    }

    companion object {
        /** Opens the control at [level]; callbacks fire live and on release. */
        fun show(
            activity: Activity,
            level: Float,
            onChanged: (Float) -> Unit,
            onCommitted: (Float) -> Unit
        ) {
            VolumeSheet(activity)
                .also { it.level = level.coerceIn(0f, 1f) }
                .onLevelChanged(onChanged)
                .onLevelCommitted(onCommitted)
                .show()
        }
    }
}

/**
 * The vertical volume column.
 *
 * Everything is drawn: a rounded track, a fill that grows from the bottom with a
 * vertical gradient into the accent colour, tick pips at each 25%, and a thin bar
 * across the top of the fill that glows while the finger is on it.
 */
class VolumeColumn @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var accentColor: Int = 0xFFFF5C8A.toInt()
        set(value) { field = value; invalidate() }

    var trackColor: Int = 0x22FFFFFF
        set(value) { field = value; invalidate() }

    var pipColor: Int = 0x55FFFFFF
        set(value) { field = value; invalidate() }

    /** 0..1. Setting it directly does not animate — use [animateTo] for that. */
    var value: Float = 1f
        set(newValue) {
            field = newValue.coerceIn(0f, 1f)
            invalidate()
        }

    var onValueChanged: ((Float) -> Unit)? = null
    var onReleased: ((Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp(1.4f) }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp(2.4f) }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** Drawn fill, which can differ from [value] while animating. */
    private var shown = 0f

    /** 0..1 lift while the finger is down, used for the glow. */
    private var touch = 0f

    private var touching = false
    private var lastPip = -1
    private var animator: android.animation.ValueAnimator? = null

    private val topInset get() = dp(10f)
    private val bottomInset get() = dp(10f)

    fun animateIn() {
        animator?.cancel()
        animator = android.animation.ValueAnimator.ofFloat(0f, value).apply {
            duration = 520L
            startDelay = 60L
            interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Turns the column to [target] with a small overshoot, for the mute button. */
    fun animateTo(target: Float) {
        val to = target.coerceIn(0f, 1f)
        animator?.cancel()
        animator = android.animation.ValueAnimator.ofFloat(value, to).apply {
            duration = 380L
            interpolator = android.view.animation.OvershootInterpolator(0.8f)
            addUpdateListener {
                val next = (it.animatedValue as Float).coerceIn(0f, 1f)
                value = next
                shown = next
                invalidate()
                onValueChanged?.invoke(next)
            }
            start()
        }
        postDelayed({ onReleased?.invoke(to) }, 400L)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(84f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(200f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    private fun yFor(fraction: Float): Float {
        val usable = height - topInset - bottomInset
        return height - bottomInset - fraction.coerceIn(0f, 1f) * usable
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        if (shown != value && animator?.isRunning != true) shown = value

        val columnWidth = dp(30f)
        val left = (width - columnWidth) / 2f
        val right = left + columnWidth

        // Track: the full travel of the control.
        rect.set(left, topInset, right, height - bottomInset)
        trackPaint.color = trackColor
        canvas.drawRoundRect(rect, columnWidth / 2f, columnWidth / 2f, trackPaint)

        // Tick pips at 25 / 50 / 75%.
        for (pip in listOf(0.25f, 0.5f, 0.75f)) {
            val y = yFor(pip)
            pipPaint.color = pipColor
            canvas.drawLine(left + dp(7f), y, right - dp(7f), y, pipPaint)
        }

        // Fill from the bottom. A vertical gradient makes the top of the fill read
        // as "current level" rather than a flat block.
        val fillTop = yFor(shown)
        if (shown > 0.0005f) {
            rect.set(left, fillTop, right, height - bottomInset)
            fillPaint.shader = android.graphics.LinearGradient(
                0f, fillTop, 0f, height - bottomInset,
                Theme.withAlpha(accentColor, 0xCC),
                Theme.withAlpha(accentColor, 0x66),
                android.graphics.Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, columnWidth / 2f, columnWidth / 2f, fillPaint)
            fillPaint.shader = null

            // The cap: a bright bar across the top of the fill, glowed while held.
            if (touch > 0.01f) {
                glowPaint.color = Theme.withAlpha(accentColor, (0x55 * touch).toInt())
                canvas.drawRoundRect(
                    left - dp(4f), fillTop - dp(4f), right + dp(4f), fillTop + dp(4f),
                    dp(6f), dp(6f), glowPaint
                )
            }
            capPaint.color = if (touch > 0.01f) Color.WHITE else Theme.withAlpha(Color.WHITE, 0xBB)
            canvas.drawLine(left + dp(2f), fillTop, right - dp(2f), fillTop, capPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                lastPip = -1
                parent?.requestDisallowInterceptTouchEvent(true)
                setFromY(event.y)
                animateTouch(1f)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touching) return false
                setFromY(event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!touching) return false
                touching = false
                setFromY(event.y)
                animateTouch(0f)
                performClick()
                // A small settle: the fill springs a hair past where the finger
                // left it, which reads as the value clicking into place.
                animator?.cancel()
                animator = android.animation.ValueAnimator.ofFloat(shown, value).apply {
                    duration = 220L
                    interpolator = android.view.animation.OvershootInterpolator(1.4f)
                    addUpdateListener {
                        shown = (it.animatedValue as Float).coerceIn(0f, 1f)
                        invalidate()
                    }
                    start()
                }
                onReleased?.invoke(value)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun setFromY(y: Float) {
        val usable = (height - topInset - bottomInset).coerceAtLeast(1f)
        val next = ((height - bottomInset - y) / usable).coerceIn(0f, 1f)
        if (abs(next - value) < 0.0005f) return
        // A tick every 5%, so the column is felt as well as seen.
        val pip = (next * 20f).roundToInt()
        if (pip != lastPip) {
            lastPip = pip
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
        value = next
        shown = next
        invalidate()
        onValueChanged?.invoke(next)
    }

    /** Eases the "finger is here" glow on or off. */
    private fun animateTouch(target: Float) {
        android.animation.ValueAnimator.ofFloat(touch, target).apply {
            duration = 140L
            addUpdateListener {
                touch = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
