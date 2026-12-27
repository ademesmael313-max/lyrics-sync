package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.atan2
import kotlin.math.min

/** Canvas-rendered vinyl record with playback rotation and circular scrub gesture. */
class VinylRecordView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    interface SeekListener {
        fun beginSeek(): Pair<Long, Long>?
        fun previewSeek(positionMs: Long)
        fun commitSeek(positionMs: Long)
        fun cancelSeek()
    }
    var seekListener: SeekListener? = null
    var onTap: (() -> Unit)? = null
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val groove = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 42f; textAlign = Paint.Align.CENTER }
    private val rect = RectF()
    private var artwork: Bitmap? = null
    private var playing = false
    private var visibleHost = true
    private var allowMotion = true
    private var rotation = 0f
    private var lastFrame = 0L
    private var animator: ValueAnimator? = null
    private var seeking = false
    private var moved = false
    private var startAngle = 0f
    private var lastAngle = 0f
    private var accumulated = 0f
    private var startPosition = 0L
    private var duration = 0L
    private var target = 0L
    private var targetTimeText: String? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    init { isClickable = true; startAnimation() }
    fun setArtwork(bitmap: Bitmap?) { artwork = bitmap; invalidate() }
    fun setTargetTimeText(text: String?) { targetTimeText = text; invalidate() }
    fun setPlaying(value: Boolean) { playing = value; invalidate() }
    fun setAnimationHostVisible(visible: Boolean, allowMotion: Boolean) {
        visibleHost = visible; this.allowMotion = allowMotion
        if (visible && allowMotion) startAnimation() else stopAnimation()
        invalidate()
    }
    fun cancelSeek() {
        if (seeking) seekListener?.cancelSeek()
        seeking = false; targetTimeText = null; invalidate()
    }
    private fun startAnimation() {
        if (animator != null || !visibleHost || !allowMotion) return
        lastFrame = 0L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener {
                val now = android.os.SystemClock.uptimeMillis()
                if (lastFrame != 0L && playing && !seeking) rotation = (rotation + (now - lastFrame) * 0.198f) % 360f
                lastFrame = now; invalidate()
            }
            start()
        }
    }
    private fun stopAnimation() { animator?.cancel(); animator = null; lastFrame = 0L }
    override fun onDetachedFromWindow() { stopAnimation(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat(); if (size <= 0f) return
        val cx = width / 2f; val cy = height / 2f; val r = size * .48f
        canvas.save(); canvas.rotate(rotation, cx, cy)
        disc.color = Color.rgb(17, 18, 21); canvas.drawCircle(cx, cy, r, disc)
        for (i in 1..19) {
            groove.color = if (i % 3 == 0) 0x665e6168 else 0x443c3e43
            groove.strokeWidth = if (i % 3 == 0) 1.8f else 1f
            val rr = r * (0.36f + i * 0.031f); canvas.drawCircle(cx, cy, rr, groove)
        }
        disc.color = Color.rgb(27, 28, 32); canvas.drawCircle(cx, cy, r * .34f, disc)
        artwork?.let { bmp ->
            canvas.save(); rect.set(cx-r*.31f, cy-r*.31f, cx+r*.31f, cy+r*.31f)
            val path = Path().apply { addCircle(cx, cy, r*.31f, Path.Direction.CW) }
            canvas.clipPath(path); canvas.drawBitmap(bmp, null, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)); canvas.restore()
        } ?: run { disc.color = 0xffc34c56.toInt(); canvas.drawCircle(cx, cy, r*.31f, disc) }
        disc.color = Color.LTGRAY; canvas.drawCircle(cx, cy, r*.035f, disc)
        canvas.restore()
        targetTimeText?.let { canvas.drawText(it, cx, cy + r + textPaint.textSize, textPaint) }
    }
    private fun angle(x: Float, y: Float): Float = Math.toDegrees(atan2((y-height/2f).toDouble(), (x-width/2f).toDouble())).toFloat()
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX=event.x; downY=event.y; moved=false
                val initial=seekListener?.beginSeek()
                if (initial != null && initial.second > 0L) {
                    seeking=true; startPosition=initial.first.coerceIn(0L, initial.second); duration=initial.second
                    target=startPosition; startAngle=angle(event.x,event.y); lastAngle=startAngle; accumulated=0f
                    seekListener?.previewSeek(target)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> if (seeking) {
                var delta=angle(event.x,event.y)-lastAngle
                if (delta > 180f) delta-=360f else if (delta < -180f) delta+=360f
                accumulated+=delta; lastAngle=angle(event.x,event.y)
                if (kotlin.math.hypot((event.x-downX).toDouble(),(event.y-downY).toDouble())>slop) moved=true
                target=(startPosition+(accumulated/360f*10_000L).toLong()).coerceIn(0L,duration)
                targetTimeText="%d:%02d".format(target/60000,(target/1000)%60)
                seekListener?.previewSeek(target); invalidate(); return true
            }
            MotionEvent.ACTION_UP -> {
                if (seeking) { if (moved) seekListener?.commitSeek(target) else seekListener?.cancelSeek() }
                else performClick()
                seeking=false; targetTimeText=null; invalidate(); return true
            }
            MotionEvent.ACTION_CANCEL -> { if(seeking) seekListener?.cancelSeek(); seeking=false; targetTimeText=null; invalidate(); return true }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); onTap?.invoke(); return true }
}
