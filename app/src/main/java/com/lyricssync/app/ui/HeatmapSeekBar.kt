package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.lyricssync.app.player.ReplayHeatmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * YouTube-style "most replayed" seek bar.
 *
 * The track is a 100-bucket heatmap: bucket heights follow replay counts (with a
 * floor so an unplayed song still shows a waveform), normal segments are
 * translucent grey and the hottest segment is drawn in the accent with a glow.
 *
 * Interaction:
 *  - drag anywhere to scrub, with the thumb scaling up on touch;
 *  - a **floating timestamp pill** follows the finger while dragging;
 *  - tapping the **climax marker** (the small diamond over the hottest bucket)
 *    jumps straight to it.
 *
 * `OnSeekListener` replaces the platform `SeekBar` API so screens can swap this
 * in without touching their logic.
 */
class HeatmapSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface OnSeekListener {
        fun onStartTracking() {}
        fun onProgressChanged(progressMs: Long, fromUser: Boolean) {}
        fun onStopTracking(progressMs: Long) {}
    }

    var listener: OnSeekListener? = null

    /** Song length in ms; 0 means "not ready". */
    var durationMs: Long = 0L
        set(value) {
            field = value.coerceAtLeast(0L)
            invalidate()
        }

    var progressMs: Long = 0L
        private set(value) {
            field = value.coerceIn(0L, if (durationMs > 0) durationMs else value)
            invalidate()
        }

    /** Replay counts, one per bucket. */
    private var heat: IntArray = IntArray(ReplayHeatmap.BUCKETS)
    private var peak: Int = 0
    private var climaxBucket: Int = -1

    /** Normalised 0..1 per bucket, smoothed for the bar heights. */
    private var bars: FloatArray = FloatArray(ReplayHeatmap.BUCKETS)

    private var accent = 0xFFE8547C.toInt()
    private var trackColor = 0x33FFFFFF
    private var idleColor = 0x66FFFFFF

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFF10131A.toInt()
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPath = Path()
    private val glowRect = RectF()

    private var dragging = false
    private var dragProgressMs = 0L
    private var thumbScale = 1f
    private var lastFrameMs = 0L
    private var animating = false

    /** Left/right padding inside which bars are drawn. */
    private val inset get() = dp(14f)

    // -------------------------------------------------------------------- API

    fun setHeat(counts: IntArray) {
        heat = if (counts.size == ReplayHeatmap.BUCKETS) counts else counts.copyOf(ReplayHeatmap.BUCKETS)
        peak = heat.maxOrNull() ?: 0
        climaxBucket = heat.indices.maxByOrNull { heat[it] }?.takeIf { peak > 0 } ?: -1
        computeBars()
        invalidate()
    }

    /** Updates the thumb without notifying the listener (external playback ticks). */
    fun setProgress(ms: Long) {
        if (dragging) return
        progressMs = ms
    }

    fun setColors(accentColor: Int, idle: Int, track: Int) {
        accent = accentColor
        idleColor = idle
        trackColor = track
        invalidate()
    }

    /** Smoothed heights: peaks are exaggerated so a drop reads as a spike. */
    private fun computeBars() {
        if (peak <= 0) {
            // No history yet: a gentle sine so the bar still reads as a waveform.
            bars = FloatArray(ReplayHeatmap.BUCKETS) { index ->
                0.28f + 0.10f * kotlin.math.sin(index * 0.55f).toFloat()
            }
            return
        }
        val raw = FloatArray(ReplayHeatmap.BUCKETS) { index ->
            val normalised = heat[index].toFloat() / peak
            // sqrt keeps quiet sections visible while the chorus still towers.
            (0.16f + 0.84f * kotlin.math.sqrt(normalised)).coerceIn(0f, 1f)
        }
        // Three-tap smoothing so the spline does not look like a barcode.
        bars = FloatArray(ReplayHeatmap.BUCKETS) { index ->
            val a = raw.getOrElse(index - 1) { raw[index] }
            val b = raw[index]
            val c = raw.getOrElse(index + 1) { raw[index] }
            (a * 0.25f + b * 0.5f + c * 0.25f).coerceIn(0.05f, 1f)
        }
    }

    // ------------------------------------------------------------------- draw

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val desired = dp(72f).toInt()
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val height = if (mode == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            desired
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = inset
        val right = width - inset
        val trackY = height - dp(14f)
        val barArea = height - dp(22f)

        // Baseline track.
        barPaint.color = trackColor
        canvas.drawRoundRect(
            RectF(left, trackY - dp(2f), right, trackY), dp(2f), dp(2f), barPaint
        )

        val bucketWidth = (right - left) / ReplayHeatmap.BUCKETS
        val gap = max(dp(1f), bucketWidth * 0.26f)
        val progressFraction = if (durationMs > 0) {
            (if (dragging) dragProgressMs else progressMs).toFloat() / durationMs
        } else {
            0f
        }

        for (index in 0 until ReplayHeatmap.BUCKETS) {
            val x = left + index * bucketWidth
            val barHeight = max(dp(3f), bars[index] * barArea)
            val top = trackY - barHeight
            val played = (index + 0.5f) / ReplayHeatmap.BUCKETS <= progressFraction

            val paint = if (index == climaxBucket) hotPaint else barPaint
            if (index == climaxBucket) {
                hotPaint.color = accent
                hotPaint.shader = LinearGradient(
                    0f, top, 0f, trackY,
                    intArrayOf(accent, Theme.withAlpha(accent, 0x66)),
                    null, Shader.TileMode.CLAMP
                )
                // Glow under the peak.
                glowPaint.color = Theme.withAlpha(accent, 0x3A)
                glowRect.set(x - gap, top - dp(3f), x + bucketWidth - gap, trackY)
                canvas.drawRoundRect(glowRect, dp(4f), dp(4f), glowPaint)
            } else {
                paint.color = if (played) Theme.withAlpha(idleColor, 0xCC) else Theme.withAlpha(idleColor, 0x55)
                paint.shader = null
            }
            canvas.drawRoundRect(
                RectF(x, top, x + bucketWidth - gap, trackY),
                dp(2f), dp(2f), paint
            )
        }

        // Played portion of the baseline, so progress is unambiguous.
        playedPaint.color = Theme.withAlpha(accent, 0xC0)
        val playedX = left + (right - left) * progressFraction.coerceIn(0f, 1f)
        canvas.drawRoundRect(
            RectF(left, trackY - dp(2f), playedX, trackY), dp(2f), dp(2f), playedPaint
        )

        // Climax diamond marker.
        if (climaxBucket >= 0) {
            val cx = left + (climaxBucket + 0.5f) * bucketWidth
            markerPath.reset()
            val size = dp(4.5f)
            markerPath.moveTo(cx, trackY - dp(6f) - size)
            markerPath.lineTo(cx + size, trackY - dp(6f))
            markerPath.lineTo(cx, trackY - dp(6f) + size)
            markerPath.lineTo(cx - size, trackY - dp(6f))
            markerPath.close()
            markerPaint.color = accent
            markerPaint.style = Paint.Style.FILL
            canvas.drawPath(markerPath, markerPaint)
            markerPaint.style = Paint.Style.STROKE
            markerPaint.strokeWidth = dp(1.2f)
            markerPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawPath(markerPath, markerPaint)
        }

        // Thumb.
        val thumbX = left + (right - left) * progressFraction.coerceIn(0f, 1f)
        val radius = dp(6.5f) * thumbScale
        thumbPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(thumbX, trackY - dp(2f) - radius * 0.2f, radius, thumbPaint)
        thumbPaint.color = Theme.withAlpha(accent, 0x66)
        canvas.drawCircle(thumbX, trackY - dp(2f) - radius * 0.2f, radius * 1.9f, thumbPaint)

        // Floating timestamp pill while dragging.
        if (dragging) {
            drawPill(canvas, thumbX, trackY - dp(30f))
        }
    }

    private fun drawPill(canvas: Canvas, x: Float, centreY: Float) {
        val label = com.lyricssync.app.lrc.Lrc.clockReadable(dragProgressMs)
        pillText.textSize = dp(12f)
        val textWidth = pillText.measureText(label)
        val w = textWidth + dp(20f)
        val h = dp(24f)
        val left = (x - w / 2f).coerceIn(dp(2f), (width - w - dp(2f)).coerceAtLeast(dp(2f)))
        val rect = RectF(left, centreY - h / 2f, left + w, centreY + h / 2f)
        pillPaint.color = 0xFFF2F4F8.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, pillPaint)
        val baseline = rect.centerY() - (pillText.descent() + pillText.ascent()) / 2f
        canvas.drawText(label, rect.centerX(), baseline, pillText)
    }

    // ------------------------------------------------------------------ touch

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val left = inset
        val right = width - inset
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (durationMs <= 0L) return false
                // Tap on the climax marker jumps straight to the drop.
                climaxBucket.let { bucket ->
                    if (bucket >= 0 && isOnMarker(event.x, event.y, bucket)) {
                        val target = ((bucket + 0.5f) / ReplayHeatmap.BUCKETS * durationMs).toLong()
                        progressMs = target
                        listener?.onProgressChanged(target, true)
                        listener?.onStopTracking(target)
                        animateThumb(1.18f)
                        return true
                    }
                }
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                listener?.onStartTracking()
                // Lift off the track: the thumb grows, the halo widens and the
                // whole bar rises slightly, so touching it feels like picking
                // something up rather than clicking a line.
                animateThumb(1.32f)
                animate().translationY(-dp(1.5f)).setDuration(120L).start()
                updateDrag(event.x, left, right)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return true
                updateDrag(event.x, left, right)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    animateThumb(1f)
                    return true
                }
                dragging = false
                animateThumb(1f)
                animate().translationY(0f).setDuration(180L).start()
                progressMs = dragProgressMs
                listener?.onStopTracking(dragProgressMs)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateDrag(x: Float, left: Float, right: Float) {
        val fraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
        dragProgressMs = (fraction * durationMs).toLong().coerceIn(0L, durationMs)
        listener?.onProgressChanged(dragProgressMs, true)
        invalidate()
    }

    private fun isOnMarker(x: Float, y: Float, bucket: Int): Boolean {
        val left = inset
        val right = width - inset
        val bucketWidth = (right - left) / ReplayHeatmap.BUCKETS
        val cx = left + (bucket + 0.5f) * bucketWidth
        val markY = height - dp(14f) - dp(6f)
        return abs(x - cx) < dp(16f) && abs(y - markY) < dp(18f)
    }

    /** Small spring on the thumb so a touch is felt visually. */
    private fun animateThumb(target: Float) {
        if (animating) return
        animating = true
        lastFrameMs = 0L
        postOnAnimation(object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val dt = if (lastFrameMs == 0L) 0f else ((now - lastFrameMs) / 1000f)
                lastFrameMs = now
                val diff = target - thumbScale
                thumbScale += diff * min(1f, 18f * dt)
                if (abs(target - thumbScale) < 0.01f) {
                    thumbScale = target
                    animating = false
                } else {
                    postOnAnimationDelayed(this, 16L)
                }
                invalidate()
            }
        })
    }

    fun dismissPill() {
        dragging = false
        invalidate()
    }
}
