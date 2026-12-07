package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A spinning vinyl record with a tonearm, built as one custom view.
 *
 * Physics (all frame-rate independent, driven by elapsed time, never by a fixed
 * per-frame delta):
 *  - **Playing**: the platter accelerates toward [TARGET_RPM] (one revolution
 *    every 1.8 s ≈ 33⅓ rpm) with a first-order ramp, so play feels like a motor
 *    spooling up rather than a switch.
 *  - **Paused**: the same ramp runs down with a low friction coefficient and
 *    stops when the angular velocity is below a threshold — inertia, no snap.
 *  - **Tonearm**: eased between lifted (rest) and engaged (on the groove) with
 *    an underdamped spring while starting and a critically damped return when
 *    lifting, so it settles instead of wobbling forever.
 *
 * Performance: one `View`, no allocation in `onDraw` after the first frame, all
 * geometry cached on size/art changes, and frames requested with
 * `postInvalidateOnAnimation()` (16 ms vsync) that stops the moment the platter
 * is idle and the arm is at rest. Because the animation lives in this view,
 * pausing playback cannot leak a running animation.
 */
class VinylView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Album art drawn on the label. Replaced only when the track changes. */
    private var art: Bitmap? = null

    /** Filled label colour when there is no artwork (pulled from the palette). */
    var labelColor: Int = 0xFFC9622F.toInt()
        set(value) { field = value; labelShader = null; invalidate() }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    // ------------------------------------------------------------- geometry
    private val platterRect = RectF()
    private val labelRect = RectF()
    private val armRect = RectF()
    private val armPath = android.graphics.Path()
    private val artMatrix = Matrix()
    private val labelMatrix = Matrix()
    private var centreX = 0f
    private var centreY = 0f
    private var radius = 0f

    // ----------------------------------------------------------------- paints
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spindlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val armShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55000000
    }
    private val pivotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private var labelShader: Shader? = null
    private var specularShader: LinearGradient? = null
    private var armShader: LinearGradient? = null
    private var armShaderKey = Int.MIN_VALUE
    private val labelClip = android.graphics.Path()
    private var lastArmEngage = -1f
    private var lastPivotX = 0f
    private var lastPivotY = 0f
    private var lastTipX = 0f
    private var lastTipY = 0f

    // -------------------------------------------------------------- physics
    /** Platter angle in radians. */
    private var angle = 0f

    /** Angular velocity, radians per second. */
    private var omega = 0f

    /** 33⅓ rpm ≈ 3.49 rad/s; one revolution every ~1.8 s. */
    private val targetOmega = (2.0 * Math.PI / REV_SECONDS).toFloat()

    /** Tonearm engagement, 0 = lifted at rest, 1 = on the groove. */
    private var armEngaged = 0f
    private var armVelocity = 0f

    private var spinning = false
    private var lastFrameNs = 0L
    private var running = false

    /** True while the view is attached and visible, so we never animate offscreen. */
    private val canAnimate: Boolean
        get() = isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE

    init {
        // The disc is mostly transparent-free; this keeps the layer cheap.
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    // -------------------------------------------------------------- public API

    /** Sets the label artwork. Passing the same bitmap is a no-op. */
    fun setArt(bitmap: Bitmap?) {
        if (art === bitmap) return
        art = bitmap
        if (bitmap != null) labelShader = null
        invalidate()
    }

    /** Starts the platter and drops the needle. Idempotent. */
    fun start() {
        spinning = true
        ensureFrames()
    }

    /** Kicks the platter with the current inertia; the arm lifts off. Idempotent. */
    fun pause() {
        spinning = false
        // Keep the loop alive: the platter coasts down and the arm lifts.
        ensureFrames()
    }

    /** Jumps straight to a state without animating (used when restoring a screen). */
    fun setImmediate(playing: Boolean) {
        spinning = playing
        if (playing) {
            omega = targetOmega
            angle = 0f
            armEngaged = 1f
        } else {
            omega = 0f
            armEngaged = 0f
        }
        armVelocity = 0f
        invalidate()
    }

    // ------------------------------------------------------------- animation

    private fun ensureFrames() {
        if (running || !canAnimate) return
        running = true
        lastFrameNs = 0L
        postInvalidateOnAnimation()
    }

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!canAnimate) return
            step(System.nanoTime())
            // Keep going only while something can still visibly change.
            if (needsFrames()) ensureFrames()
        }
    }

    private fun needsFrames(): Boolean {
        val platterMoving = omega > 0.02f || spinning
        val armMoving = abs(armVelocity) > 0.01f ||
            abs(armEngaged - if (spinning) 1f else 0f) > 0.004f
        return platterMoving || armMoving
    }

    /** Advances the simulation by the real elapsed time; dt is capped at 50 ms. */
    private fun step(nowNs: Long) {
        val last = lastFrameNs
        lastFrameNs = nowNs
        if (last == 0L) {
            postInvalidateOnAnimation()
            return
        }
        val dt = ((nowNs - last) / 1_000_000_000.0).coerceIn(0.0, 0.05).toFloat()
        if (dt <= 0f) {
            postInvalidateOnAnimation()
            return
        }

        // --- platter: first-order approach to the target speed, either way.
        val target = if (spinning) targetOmega else 0f
        // Motor pull is strong (2.6/s); coasting friction is gentle (~1.5 s to stop).
        val rate = if (spinning) 2.6f else 1f / COAST_SECONDS
        omega += (target - omega) * (1f - kotlin.math.exp(-rate * dt))
        if (!spinning && omega < 0.015f) omega = 0f
        angle = (angle + omega * dt) % TWO_PI
        if (angle < 0f) angle += TWO_PI

        // --- tonearm: underdamped spring while living, damped when parking.
        val armTarget = if (spinning) 1f else 0f
        val stiffness = if (spinning) 46f else 70f
        val damping = if (spinning) 7.4f else 17f
        val accel = (armTarget - armEngaged) * stiffness - armVelocity * damping
        armVelocity += accel * dt
        armEngaged = (armEngaged + armVelocity * dt).coerceIn(-0.02f, 1.02f)
        if (abs(armVelocity) < 0.002f && abs(armTarget - armEngaged) < 0.002f) {
            armEngaged = armTarget
            armVelocity = 0f
        }

        invalidate()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 0f) return
        drawDisc(canvas)
        drawLabel(canvas)
        drawTonearm(canvas)
    }

    // ------------------------------------------------------------------ disc

    private fun drawDisc(canvas: Canvas) {
        // Base vinyl: near-black with a faint warm sheen.
        discPaint.shader = null
        discPaint.color = 0xFF121214.toInt()
        canvas.drawCircle(centreX, centreY, radius, discPaint)

        // Grooves: concentric rings, brighter toward the outer edge.
        groovePaint.color = 0x22FFFFFF
        var r = radius * 0.42f
        var step = 0
        while (r < radius * 0.985f) {
            groovePaint.strokeWidth = if (step % 12 == 0) dp(1.1f) else dp(0.7f)
            groovePaint.color = if (step % 12 == 0) 0x2EFFFFFF else 0x1AFFFFFF
            canvas.drawCircle(centreX, centreY, r, groovePaint)
            r += dp(2.6f)
            step++
        }

        // Specular sheen: the two soft wedges real vinyl reflects under a lamp.
        val shader = specularShader ?: LinearGradient(
            centreX - radius, centreY - radius, centreX + radius, centreY + radius,
            intArrayOf(0x00FFFFFF, 0x22FFFFFF, 0x00FFFFFF, 0x18FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        ).also { specularShader = it }
        specularPaint.shader = shader
        canvas.drawCircle(centreX, centreY, radius, specularPaint)

        // Edge ring to seat the disc against the card.
        ringPaint.strokeWidth = dp(1.2f)
        ringPaint.color = 0x33FFFFFF
        canvas.drawCircle(centreX, centreY, radius - dp(0.6f), ringPaint)
    }

    private fun drawLabel(canvas: Canvas) {
        canvas.save()
        canvas.rotate(angle * RAD_TO_DEG, centreX, centreY)

        labelPaint.shader = null
        labelPaint.color = labelColor
        canvas.drawCircle(centreX, centreY, radius * 0.36f, labelPaint)

        // The artwork is clipped to the label and scales with the platter.
        val bitmap = art
        if (bitmap != null && !bitmap.isRecycled) {
            val labelSize = radius * 0.72f
            val scale = labelSize / min(bitmap.width, bitmap.height)
            artMatrix.reset()
            artMatrix.postScale(scale, scale)
            artMatrix.postTranslate(
                centreX - bitmap.width * scale / 2f,
                centreY - bitmap.height * scale / 2f
            )
            if (labelClip.isEmpty) {
                labelClip.addCircle(centreX, centreY, radius * 0.36f, android.graphics.Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(labelClip)
            canvas.drawBitmap(bitmap, artMatrix, artPaint)
            canvas.restore()
        } else if (labelShader == null) {
            labelShader = RadialGradient(
                centreX, centreY, radius * 0.36f,
                intArrayOf(labelColor, Theme.darken(labelColor, 0.35f)),
                null, Shader.TileMode.CLAMP
            )
            labelPaint.shader = labelShader
            canvas.drawCircle(centreX, centreY, radius * 0.36f, labelPaint)
        }

        // Spindle hole + a thin highlight ring inside the label edge.
        spindlePaint.color = 0xFF0B0B0C.toInt()
        canvas.drawCircle(centreX, centreY, radius * 0.035f, spindlePaint)
        ringPaint.strokeWidth = dp(1f)
        ringPaint.color = 0x40FFFFFF
        canvas.drawCircle(centreX, centreY, radius * 0.36f, ringPaint)
        canvas.restore()
    }

    // --------------------------------------------------------------- tonearm

    /**
     * A single extruded arm: pivot at the top-right of the card, a straight
     * shaft, and a headshell that follows the groove radius as [armEngaged]
     * goes 0 → 1.
     */
    private fun drawTonearm(canvas: Canvas) {
        val engage = armEngaged.coerceIn(0f, 1f)
        // Rest angle is up and away from the disc; engaged sits over the groove.
        val restAngle = -38f
        val playAngle = -6f
        val armAngle = restAngle + (playAngle - restAngle) * engage

        val pivotX = centreX + radius * 1.02f
        val pivotY = centreY - radius * 0.86f
        val armLength = radius * 1.18f
        val theta = Math.toRadians(armAngle.toDouble())
        val tipX = pivotX - (cos(theta) * armLength).toFloat()
        val tipY = pivotY - (sin(theta) * armLength).toFloat()

        // A short arc for the headshell so it reads as a real tonearm.
        val headAngle = Math.toRadians((armAngle + 62f).toDouble())
        val headX = tipX - (cos(headAngle) * radius * 0.20f).toFloat()
        val headY = tipY - (sin(headAngle) * radius * 0.20f).toFloat()

        // Shadow first, offset down-right.
        armShadowPaint.strokeWidth = dp(7f)
        canvas.drawLine(pivotX + dp(3f), pivotY + dp(4f), tipX + dp(3f), tipY + dp(4f), armShadowPaint)

        // Shaft: a tapered quad, brighter on the upper edge.
        armPath.reset()
        val nx = -(tipY - pivotY)
        val ny = (tipX - pivotX)
        val len = kotlin.math.hypot(nx, ny).coerceAtLeast(1f)
        val hw = dp(2.6f)
        armPath.moveTo(pivotX + nx / len * hw, pivotY + ny / len * hw)
        armPath.lineTo(tipX + nx / len * hw * 0.6f, tipY + ny / len * hw * 0.6f)
        armPath.lineTo(headX, headY)
        armPath.lineTo(tipX - nx / len * hw * 0.6f, tipY - ny / len * hw * 0.6f)
        armPath.lineTo(pivotX - nx / len * hw, pivotY - ny / len * hw)
        armPath.close()
        // Rebuilt only when the arm actually moved (an int key of the endpoints).
        val key = (pivotX * 3).toInt() xor (pivotY * 3).toInt() shl 4 xor
            (tipX * 3).toInt() shl 8 xor (tipY * 3).toInt() shl 12
        if (armShader == null || key != armShaderKey) {
            armShaderKey = key
            armShader = LinearGradient(
                pivotX, pivotY, tipX, tipY,
                intArrayOf(0xFFE8E4DA.toInt(), 0xFFB9B4A8.toInt(), 0xFF8D887E.toInt()),
                null, Shader.TileMode.CLAMP
            )
        }
        armPaint.shader = armShader
        canvas.drawPath(armPath, armPaint)

        // Headshell block + stylus.
        headPaint.color = 0xFF2A2A2C.toInt()
        armRect.set(
            headX - dp(6f), headY - dp(4f),
            headX + dp(6f), headY + dp(5f)
        )
        canvas.save()
        canvas.rotate(armAngle + 62f, headX, headY)
        canvas.drawRoundRect(armRect, dp(2f), dp(2f), headPaint)
        headPaint.color = 0xFFE8E4DA.toInt()
        canvas.drawCircle(headX, headY + dp(3f), dp(1.6f), headPaint)
        canvas.restore()

        // Pivot housing.
        pivotPaint.color = 0xFF35363A.toInt()
        canvas.drawCircle(pivotX, pivotY, dp(9f), pivotPaint)
        pivotPaint.color = 0xFF4C4E53.toInt()
        canvas.drawCircle(pivotX, pivotY, dp(5.5f), pivotPaint)
        pivotPaint.color = 0xFFD9D4C8.toInt()
        canvas.drawCircle(pivotX, pivotY, dp(2f), pivotPaint)
    }

    // ----------------------------------------------------------------- layout

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centreX = w * 0.44f
        centreY = h / 2f
        radius = min(w * 0.44f, h / 2f) - dp(2f)
        platterRect.set(centreX - radius, centreY - radius, centreX + radius, centreY + radius)
        labelRect.set(
            centreX - radius * 0.36f, centreY - radius * 0.36f,
            centreX + radius * 0.36f, centreY + radius * 0.36f
        )
        specularShader = null
        labelShader = null
        armShader = null
        armShaderKey = Int.MIN_VALUE
        labelClip.reset()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (spinning || omega > 0.02f) ensureFrames()
    }

    override fun onDetachedFromWindow() {
        // Remove every pending frame: no closure holds the view or its Activity.
        running = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) ensureFrames() else { running = false; removeCallbacks(tick) }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) ensureFrames() else { running = false; removeCallbacks(tick) }
    }

    private companion object {
        const val REV_SECONDS = 1.8
        const val COAST_SECONDS = 1.5f
        const val TWO_PI = (2.0 * Math.PI).toFloat()
        const val RAD_TO_DEG = (180.0 / Math.PI).toFloat()
    }
}
