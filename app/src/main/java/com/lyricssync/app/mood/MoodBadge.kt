package com.lyricssync.app.mood

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.provider.Settings
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.ui.Theme

/**
 * The small "Mood detected" badge: a dot, a label, and the mood's colour.
 *
 * It has a **`(Context, AttributeSet)` constructor** because it is inflated from
 * `screen_sync.xml`. A view that is only constructible from code cannot be inflated:
 * `LayoutInflater` throws `InflateException`, and since the player runs in the same
 * process, that took playback down with it. Both constructors are kept, and the
 * XML one honours `android:visibility` through the normal `View` lifecycle.
 *
 * The badge also owns a restrained neon halo. Its pulse is deliberately slow and
 * lifecycle-bound: hiding or detaching the badge stops the animator instead of
 * leaving work running in the background.
 */
class MoodBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density

    private val dot = TextView(context).apply {
        text = "●"
        textSize = 11f
    }

    private val title = TextView(context).apply {
        textSize = 11f
        letterSpacing = 0.06f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(dp(5f), BlurMaskFilter.Blur.NORMAL)
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val badgeBounds = RectF()

    private var accent = 0xFF9FE3EA.toInt()
    private var glowPhase = 0.35f
    private var pulseDurationMs = 5_000L
    private var glowAnimator: ValueAnimator? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(5), dp(12), dp(5))
        addView(dot)
        addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        background = Theme.rounded(0x33FFFFFF, dp(999).toFloat(), 0x22FFFFFF)
        // BlurMaskFilter is not supported by Android's hardware renderer. This
        // badge is small, so a software layer keeps the glow visible without
        // disabling hardware acceleration for the rest of the player.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        setWillNotDraw(false)
        clipToPadding = false
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dp(v: Float): Float = v * density

    fun bind(mood: Mood, live: Boolean, energy: Float) {
        val colour = mood.badge
        // Calm and melancholy already have long breaths. Keep even energetic
        // badges calm enough that the halo reads as light, not a strobe.
        val duration = maxOf(3_200L, (mood.breathSeconds * 1000f).toLong())
        val moodChanged = accent != colour || pulseDurationMs != duration
        accent = colour
        pulseDurationMs = duration

        dot.setTextColor(colour)
        title.text = if (live) "Mood detected · ${mood.label}" else "Mood · ${mood.label}"
        title.setTextColor(colour)
        val safeEnergy = if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0.35f
        // Keep the label bright on quiet passages while retaining a little
        // energy-responsive brightness.
        alpha = 0.86f + 0.14f * safeEnergy

        if (moodChanged) {
            stopGlow()
            glowPhase = 0.35f
        }
        // Also covers the first Calm bind, whose colour and duration match the
        // defaults; startGlow() is a no-op while an animator is already running.
        startGlow()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        // The inset leaves room for the blurred halo inside the badge's own
        // bounds. Children are drawn after onDraw, so the label stays crisp.
        val inset = dp(2f)
        badgeBounds.set(inset, inset, width - inset, height - inset)
        if (badgeBounds.width() <= 0f || badgeBounds.height() <= 0f) return
        val radius = badgeBounds.height() / 2f
        val phase = glowPhase.coerceIn(0f, 1f)

        glowPaint.color = withAlpha(accent, (35 + 75 * phase).toInt())
        canvas.drawRoundRect(badgeBounds, radius, radius, glowPaint)

        // A fine bright edge makes the halo read as neon rather than a shadow.
        edgePaint.color = withAlpha(accent, (65 + 95 * phase).toInt())
        canvas.drawRoundRect(badgeBounds, radius, radius, edgePaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startGlow()
    }

    override fun onDetachedFromWindow() {
        stopGlow()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) startGlow() else stopGlow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startGlow() else stopGlow()
    }

    private fun startGlow() {
        if (glowAnimator?.isRunning == true || !isAttachedToWindow ||
            visibility != VISIBLE || !animationsEnabled()
        ) return

        val animator = ValueAnimator.ofFloat(0.2f, 1f).apply {
            duration = pulseDurationMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                glowPhase = it.animatedValue as Float
                invalidate()
            }
        }
        glowAnimator = animator
        animator.start()
    }

    private fun stopGlow() {
        glowAnimator?.cancel()
        glowAnimator = null
    }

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

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
}
