package com.lyricssync.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import com.lyricssync.app.lrc.ActiveLine
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.WordTiming
import kotlin.math.abs
import kotlin.math.sin

/**
 * The floating card's lyric surface.
 *
 * Text layouts and all shaders are built outside [onDraw]. A draw only uses the
 * cached layouts, paints and primitive animation values. In particular, wrapping,
 * ellipsizing, tokenizing and gradient creation never happen while drawing.
 *
 * LRC has line timestamps, not word timestamps. When word timing is needed, the
 * rendered width of each word is its weight; wrapped rows therefore do not receive
 * equal time slices just because they happen to be on separate rows.
 */
class PopupLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Token(
        val text: String,
        val start: Int,
        val end: Int,
        val width: Float
    )

    private class WordLayout(
        val text: String,
        val layout: StaticLayout,
        val paint: TextPaint,
        val dx: Float,
        val top: Float,
        val layoutLeft: Float,
        val layoutRight: Float,
        val baseline: Float,
        val direction: Int,
        val fillLogicalWidth: Float,
        var logicalWidth: Float,
        var logicalStart: Float = 0f,
        var startMs: Long = 0L,
        var endMs: Long = 0L
    )

    private class RowLayout(
        val text: String,
        val layout: StaticLayout,
        val paint: TextPaint,
        val words: Array<WordLayout>,
        val direction: Int,
        val visualLeft: Float,
        val visualRight: Float,
        val baseline: Float,
        val canDrawWords: Boolean
    ) {
        var top = 0f
        var height = layout.height.toFloat()
        var visualWidth = layout.getLineWidth(0).coerceAtLeast(1f)
        var logicalStart = 0f
        var logicalWidth = visualWidth
    }

    private class LineLayout(
        val rows: Array<RowLayout>,
        val paint: TextPaint,
        val height: Float,
        val logicalWidth: Float,
        val lineIndex: Int
    )

    private class Snapshot(
        val past: LineLayout?,
        val current: LineLayout?,
        val next: LineLayout?,
        val pastTop: Float,
        val currentTop: Float,
        val nextTop: Float
    )

    private class Transition(
        val outgoing: Snapshot?,
        val incoming: Snapshot,
        val startMs: Long,
        val durationMs: Long,
        val settling: Boolean
    )

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1
    private var displayIndex = -1

    private var currentSnapshot = Snapshot(null, null, null, 0f, 0f, 0f)
    private var transition: Transition? = null

    private var lineStartMs = -1L
    private var lineEndMs = -1L
    private var gapStartMs = -1L
    private var gapEndMs = -1L

    /** Last position reported by the service, and the anchor for smooth frames. */
    private var playheadMs = 0L
    private var lastReportedPlayheadMs = Long.MIN_VALUE
    private var playheadAnchorMs = 0L
    private var playheadAnchorUptimeMs = 0L
    private var playing = false
    private var seekPending = false
    private var lastSeekMs = Long.MIN_VALUE
    private var lastLineChangeMs = 0L

    private var energy = 0f
    private var bloom = 0f
    private var animationsEnabled = true
    private var running = false
    private var lastFrameMs = 0L

    private val density = resources.displayMetrics.density
    private val horizontalMargin = dp(20f)
    private val rowGap = dp(2f)
    private val glintWidth = dp(14f)
    private val wordLiftDistance = dp(3f)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private fun dp(value: Float) = value * density

    // Every paint and shader is reused. Color and alpha changes are cheap.
    private val currentPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val contextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }
    private val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val scrim = CardScrim()
    private var transparency = CardTransparency.CLEAR
    private var accent = 0xFF7C5CFF.toInt()
    private var style: CardStyle.Style = CardStyle.STYLES.first()
    /** The island can show one line without changing the user's saved card style. */
    private var contextVisible: Boolean? = null
    private var contextAlpha = 1f

    private val moteSeeds = FloatArray(MOTES) { index -> index * 0.618034f + 0.17f }
    private val moteSpeeds = FloatArray(MOTES) { index -> 8f + (index % 3) * 4f }

    /** Type scale from the existing text-options preference. */
    var scale = 1f
        set(value) {
            val next = value.coerceIn(0.7f, 1.6f)
            if (field == next) return
            field = next
            transition = null
            seekPending = false
            rebuildLayout()
            invalidate()
            ensureFrames()
        }

    /** Sing-along fill on the active line. Off leaves it plain white. */
    var wordByWord = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
            ensureFrames()
        }

    init {
        setWillNotDraw(false)
        rebuildShaders()
    }

    // --------------------------------------------------------------- public API

    fun setTransparency(level: Int) {
        transparency = CardTransparency.clamp(level)
        scrim.setScrimAlpha(CardTransparency.scrimAlpha(transparency))
        scrim.setCentre(0.5f)
        invalidate()
        ensureFrames()
    }

    val transparencyLevel: Int get() = transparency

    /** Applies the existing type family, line-count and word-fill style. */
    fun setStyle(style: CardStyle.Style) {
        this.style = style
        val family = Typeface.create(CardStyle.typefaceName(style.type), Typeface.NORMAL)
        val heavy = Typeface.create(CardStyle.typefaceName(style.type), Typeface.BOLD)
        currentPaint.typeface = heavy
        contextPaint.typeface = family
        emptyPaint.typeface = family
        scrim.setScrimAlpha(style.scrimAlpha)
        wordByWord = style.wordFill
        transition = null
        seekPending = false
        rebuildLayout()
        rebuildShaders()
        invalidate()
        ensureFrames()
    }

    fun setAccent(color: Int) {
        if (accent == color) return
        accent = color
        rebuildShaders()
        invalidate()
        ensureFrames()
    }

    /** Overrides the style's previous/next-line choice for the line and pill sizes. */
    fun setContextVisible(visible: Boolean) {
        if (contextVisible == visible) return
        contextVisible = visible
        transition = null
        rebuildLayout()
        invalidate()
        ensureFrames()
    }

    /** Fades only previous/next context; the current line keeps its own alpha. */
    fun setContextAlpha(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (contextAlpha == next) return
        contextAlpha = next
        invalidate()
    }

    /**
     * Sets the lines and active index. Forward changes roll; seeks, backward jumps
     * and very fast changes settle instead of replaying the roll.
     */
    fun setContent(newLines: List<LyricLine>, index: Int) {
        val now = SystemClock.uptimeMillis()
        val oldDisplay = displayIndex
        val oldSnapshot = currentSnapshot
        val positionBeforeUpdate = currentPlayhead(now)
        val wasInstrumental = isInstrumentalVisible(positionBeforeUpdate) ||
            (gapStartMs >= 0L && positionBeforeUpdate >= gapStartMs &&
                positionBeforeUpdate <= gapEndMs)

        lines = newLines
        activeIndex = index
        displayIndex = resolveDisplayIndex()
        deriveLineWindow()
        rebuildLayout()

        val newSnapshot = currentSnapshot
        val displayChanged = displayIndex != oldDisplay
        val position = currentPlayhead(now)
        val backward = displayChanged && oldDisplay >= 0 && displayIndex < oldDisplay
        val fast = displayChanged && oldDisplay >= 0 && now - lastLineChangeMs < 180L
        val seek = seekPending || backward || fast || wasInstrumental || isInstrumentalVisible(position)
        val sameLine = oldSnapshot.current != null && newSnapshot.current != null &&
            oldSnapshot.current.lineIndex == newSnapshot.current.lineIndex
        if (displayChanged) lastLineChangeMs = now

        if (!animationsEnabled || !playing || !canDraw() || width <= 0 || height <= 0 ||
            lines.isEmpty() || seek
        ) {
            transition = if (animationsEnabled && playing && canDraw() &&
                width > 0 && height > 0 && newSnapshot.current != null && lines.isNotEmpty()
            ) {
                Transition(null, newSnapshot, now, SEEK_SETTLE_MS, true)
            } else null
            if (seek) lastSeekMs = now
            seekPending = false
        } else if (!displayChanged || sameLine) {
            // A refresh or the intro-to-first-line update must not replay a line.
            transition = null
            seekPending = false
        } else if (oldSnapshot.current != null) {
            // Single-line styles have no visible next preview, but still get the
            // same upward roll; the incoming line simply starts from below.
            transition = Transition(oldSnapshot, newSnapshot, now, ROLL_MS, false)
            seekPending = false
        } else if (newSnapshot.current != null) {
            transition = Transition(null, newSnapshot, now, ROLL_MS, false)
            seekPending = false
        } else {
            transition = Transition(null, newSnapshot, now, SEEK_SETTLE_MS, true)
            seekPending = false
        }
        if (canDraw()) invalidate()
        ensureFrames()
    }

    /** Called on every progress tick; also drives the width-weighted fill. */
    fun setPlayhead(positionMs: Long) {
        val now = SystemClock.uptimeMillis()
        val previous = lastReportedPlayheadMs
        val backward = previous != Long.MIN_VALUE && positionMs < previous - 40L
        val jump = previous != Long.MIN_VALUE && positionMs - previous > 250L
        val seek = backward || jump
        if (seek) {
            seekPending = true
            lastSeekMs = now
            transition = if (animationsEnabled && playing && canDraw()) {
                Transition(null, currentSnapshot, now, SEEK_SETTLE_MS, true)
            } else null
        }

        playheadMs = positionMs
        playheadAnchorMs = positionMs
        playheadAnchorUptimeMs = now
        lastReportedPlayheadMs = positionMs

        val position = currentPlayhead(now)
        val timedFill = wordByWord && currentSnapshot.current != null && lineStartMs >= 0L &&
            position >= lineStartMs && position < lineEndMs
        val moving = transition != null || shouldDrawMotes() ||
            isInstrumentalVisible(position) || timedFill
        if (canDraw() &&
            (seek || moving || previous == Long.MIN_VALUE || (!playing && positionMs != previous))
        ) {
            invalidate()
        }
        ensureFrames()
    }

    fun setEnergy(value: Float) {
        val next = value.coerceIn(0f, 1f)
        if (energy == next) return
        energy = next
        if (!playing || !animationsEnabled) bloom = next
        if (canDraw()) invalidate()
        ensureFrames()
    }

    /** Playback state is supplied by the popup service so paused cards go idle. */
    fun setPlaying(value: Boolean) {
        if (playing == value) {
            ensureFrames()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (!value) {
            playheadMs = currentPlayhead(now)
            playing = false
            transition = null
            seekPending = false
            bloom = energy
            stopFrames()
        } else {
            playing = true
            playheadAnchorMs = playheadMs
            playheadAnchorUptimeMs = now
            lastFrameMs = 0L
        }
        if (canDraw()) invalidate()
        ensureFrames()
    }

    // Compatibility hooks the service still calls.
    fun setProgress(fraction: Float) = Unit

    fun setBadge(text: String) = Unit

    // ------------------------------------------------------------------ frames

    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!canDraw()) return
            if (stepNow()) ensureFrames()
        }
    }

    private fun canDraw(): Boolean =
        isAttachedToWindow && isShown && visibility == VISIBLE &&
            powerManager?.isInteractive != false

    private fun refreshAnimationSetting() {
        animationsEnabled = runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) != 0f && android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
                1f
            ) != 0f
        }.getOrDefault(true)
        if (!animationsEnabled) {
            transition = null
            seekPending = false
            bloom = energy
        }
    }

    private fun ensureFrames() {
        refreshAnimationSetting()
        if (running || !canDraw() || !needsFrames(SystemClock.uptimeMillis())) return
        running = true
        postOnAnimation(tick)
    }

    private fun stopFrames() {
        running = false
        removeCallbacks(tick)
    }

    private fun currentPlayhead(now: Long): Long {
        if (!playing || !animationsEnabled || playheadAnchorUptimeMs == 0L) return playheadMs
        return playheadAnchorMs + (now - playheadAnchorUptimeMs).coerceIn(0L, 250L)
    }

    private fun needsFrames(now: Long): Boolean {
        if (!animationsEnabled || !canDraw()) return false
        if (transition != null) return true
        if (!playing) return false
        val position = currentPlayhead(now)
        if (isInstrumentalVisible(position)) return true
        if (wordByWord && currentSnapshot.current != null && lineStartMs >= 0L &&
            position >= lineStartMs && position < lineEndMs
        ) return true
        if (abs(bloom - energy) > 0.004f) return true
        return shouldDrawMotes()
    }

    private fun stepNow(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (!canDraw()) {
            running = false
            return false
        }
        val last = lastFrameMs
        lastFrameMs = now
        val current = transition
        if (current != null && now - current.startMs >= current.durationMs) {
            transition = null
            seekPending = false
            lastFrameMs = 0L
        }
        if (playing && animationsEnabled) {
            val dt = if (last == 0L) 0.016f else ((now - last).coerceIn(0L, 64L)) / 1000f
            val rate = if (energy > bloom) 16f else 3.4f
            bloom += (energy - bloom) * (1f - kotlin.math.exp(-rate * dt))
        } else {
            bloom = energy
        }
        invalidate()
        return needsFrames(now)
    }

    private fun transitionProgress(now: Long): Float {
        val current = transition ?: return 1f
        if (current.durationMs <= 0L) return 1f
        return ((now - current.startMs).toFloat() / current.durationMs).coerceIn(0f, 1f)
    }

    private fun easeOut(fraction: Float): Float {
        val value = fraction.coerceIn(0f, 1f)
        val inverse = 1f - value
        return 1f - inverse * inverse * inverse
    }

    // -------------------------------------------------------------------- draw

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (transparency != CardTransparency.SOLID) scrim.draw(canvas)
        drawBloom(canvas, w, h)
        drawMotes(canvas, w, h)

        val now = SystemClock.uptimeMillis()
        val position = currentPlayhead(now)
        val current = transition
        if (current == null) {
            drawSnapshot(canvas, w, h, currentSnapshot, 0f, 1f, position, now)
        } else if (current.settling) {
            val progress = easeOut(transitionProgress(now))
            drawSnapshot(
                canvas, w, h, current.incoming,
                (1f - progress) * dp(4f),
                0.98f + 0.02f * progress,
                position, now
            )
        } else {
            drawRollTransition(canvas, w, h, current, position, now)
        }
    }

    private fun drawSnapshot(
        canvas: Canvas,
        w: Float,
        h: Float,
        snapshot: Snapshot,
        offsetY: Float,
        scale: Float,
        position: Long,
        now: Long
    ) {
        if (lines.isEmpty()) {
            drawEmpty(canvas, w, h)
            return
        }
        val instrumental = isInstrumentalVisible(position)
        if (snapshot.past != null) {
            drawPlainLayout(
                canvas, snapshot.past, horizontalMargin, snapshot.pastTop + offsetY,
                alphaForPast(), scale
            )
        }
        if (instrumental) {
            val currentHeight = snapshot.current?.height ?: dp(40f)
            drawInstrumentalDots(
                canvas, w, snapshot.currentTop + offsetY + currentHeight * 0.5f,
                position, now
            )
        } else if (snapshot.current != null) {
            drawCurrentLayout(
                canvas, snapshot.current, horizontalMargin, snapshot.currentTop + offsetY,
                1f, scale, position, now
            )
        } else if (snapshot.next != null) {
            // An untimed/blank current row must not duplicate the following row.
            drawPlainLayout(
                canvas, snapshot.next, horizontalMargin, snapshot.currentTop + offsetY,
                alphaForNext(), scale
            )
            return
        } else {
            drawNote(canvas, w, snapshot.currentTop + offsetY)
        }
        if (snapshot.next != null && snapshot.current != null && !instrumental) {
            drawPlainLayout(
                canvas, snapshot.next, horizontalMargin, snapshot.nextTop + offsetY,
                alphaForNext(), scale
            )
        }
    }

    /**
     * The old current line drifts up and shrinks to 0.9. The old next line is not
     * drawn separately: the incoming current layout starts at that exact position,
     * so the same text travels and grows instead of fading out and reappearing.
     */
    private fun drawRollTransition(
        canvas: Canvas,
        w: Float,
        h: Float,
        current: Transition,
        position: Long,
        now: Long
    ) {
        if (isInstrumentalVisible(position) || current.incoming.current == null) {
            drawSnapshot(canvas, w, h, current.incoming, 0f, 1f, position, now)
            return
        }
        val progress = easeOut(transitionProgress(now))
        val old = current.outgoing
        val newWindow = current.incoming

        if (old != null) {
            if (old.past != null) {
                drawPlainLayout(
                    canvas, old.past, horizontalMargin, old.pastTop - progress * dp(12f),
                    alphaForPast() * (1f - progress), 1f - 0.05f * progress
                )
            }
            if (old.current != null) {
                drawPlainLayout(
                    canvas, old.current, horizontalMargin,
                    old.currentTop - progress * dp(24f),
                    1f - progress, lerp(1f, 0.9f, progress)
                )
            }
        }

        // The past row crossfades independently; the outgoing current line itself
        // always reaches zero alpha and 0.9 scale rather than lingering as a ghost.
        if (newWindow.past != null) {
            drawPlainLayout(
                canvas, newWindow.past, horizontalMargin, newWindow.pastTop,
                alphaForPast() * progress, 1f
            )
        }

        val incoming = newWindow.current
        val continuous = old != null && old.next != null &&
            old.next.lineIndex == incoming.lineIndex
        val startY = if (continuous) old.nextTop else newWindow.currentTop + dp(20f)
        val startScale = if (continuous) 0.80f else 0.90f
        val startAlpha = if (continuous) alphaForNext() else 1f
        drawCurrentLayout(
            canvas, incoming, horizontalMargin, lerp(startY, newWindow.currentTop, progress),
            lerp(startAlpha, 1f, progress), lerp(startScale, 1f, progress), position, now
        )

        if (newWindow.next != null) {
            drawPlainLayout(
                canvas, newWindow.next, horizontalMargin,
                lerp(newWindow.nextTop + dp(20f), newWindow.nextTop, progress),
                alphaForNext() * progress, 0.96f + 0.04f * progress
            )
        }
    }

    /** Draws one cached line without changing its text or creating a layout. */
    private fun drawPlainLayout(
        canvas: Canvas,
        layout: LineLayout,
        left: Float,
        top: Float,
        alpha: Float,
        scale: Float
    ) {
        if (alpha <= 0.001f) return
        val paint = layout.paint
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255f * alpha.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.scale(scale, scale, left, top + layout.height / 2f)
        var index = 0
        while (index < layout.rows.size) {
            val row = layout.rows[index]
            canvas.save()
            canvas.translate(left, top + row.top)
            row.layout.draw(canvas)
            canvas.restore()
            index++
        }
        canvas.restore()
    }

    private fun drawCurrentLayout(
        canvas: Canvas,
        layout: LineLayout,
        left: Float,
        top: Float,
        alpha: Float,
        scale: Float,
        position: Long,
        now: Long
    ) {
        val fillWidth = if (wordByWord) fillProgress(position) * layout.logicalWidth else 0f
        canvas.save()
        canvas.scale(scale, scale, left, top + layout.height / 2f)
        var index = 0
        while (index < layout.rows.size) {
            val row = layout.rows[index]
            drawFillLine(canvas, row, left, top + row.top, fillWidth, position, now, alpha)
            index++
        }
        canvas.restore()
    }

    /**
     * One wrapped row. Its share of the fill is its rendered width, not 1/rowCount.
     * Word spans use the same width-weighted coordinate system.
     */
    private fun drawFillLine(
        canvas: Canvas,
        row: RowLayout,
        left: Float,
        top: Float,
        fillWidth: Float,
        position: Long,
        now: Long,
        alpha: Float
    ) {
        if (row.canDrawWords && row.words.isNotEmpty()) {
            var index = 0
            while (index < row.words.size) {
                val word = row.words[index]
                val progress = ((fillWidth - word.logicalStart) / word.fillLogicalWidth)
                    .coerceIn(0f, 1f)
                drawWord(canvas, word, left, top, progress, position, now, alpha)
                index++
            }
        } else {
            val progress = ((fillWidth - row.logicalStart) / row.visualWidth)
                .coerceIn(0f, 1f)
            drawRowWithFill(canvas, row, left, top, progress, alpha)
        }
    }

    private fun drawRowWithFill(
        canvas: Canvas,
        row: RowLayout,
        left: Float,
        top: Float,
        progress: Float,
        alpha: Float
    ) {
        val paint = row.paint
        canvas.save()
        canvas.translate(left, top)
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255f * alpha * 0.92f).toInt().coerceIn(0, 255)
        row.layout.draw(canvas)
        if (wordByWord && progress > 0f) {
            val width = row.visualRight - row.visualLeft
            val cut = if (row.direction == Layout.DIR_RIGHT_TO_LEFT) {
                row.visualRight - width * progress
            } else row.visualLeft + width * progress
            canvas.save()
            if (row.direction == Layout.DIR_RIGHT_TO_LEFT) {
                canvas.clipRect(cut, 0f, row.visualRight + 1f, row.layout.height.toFloat())
            } else {
                canvas.clipRect(row.visualLeft, 0f, cut, row.layout.height.toFloat())
            }
            paint.color = accent
            paint.alpha = (255f * alpha).toInt().coerceIn(0, 255)
            row.layout.draw(canvas)
            canvas.restore()
            if (progress < 0.999f) drawGlint(canvas, cut, row.baseline, alpha)
        }
        canvas.restore()
    }

    private fun drawWord(
        canvas: Canvas,
        word: WordLayout,
        left: Float,
        top: Float,
        progress: Float,
        position: Long,
        now: Long,
        alpha: Float
    ) {
        val lift = wordLift(word, position, now)
        val pulse = if (wordLiftDistance > 0f) (lift / wordLiftDistance).coerceIn(0f, 1f) else 0f
        val paint = word.paint
        canvas.save()
        canvas.translate(left + word.dx, top + word.top - lift)
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255f * alpha * (0.82f + 0.18f * pulse)).toInt().coerceIn(0, 255)
        word.layout.draw(canvas)

        if (wordByWord && progress > 0f) {
            val width = word.layoutRight - word.layoutLeft
            val cut = if (word.direction == Layout.DIR_RIGHT_TO_LEFT) {
                word.layoutRight - width * progress
            } else word.layoutLeft + width * progress
            canvas.save()
            if (word.direction == Layout.DIR_RIGHT_TO_LEFT) {
                canvas.clipRect(cut, 0f, word.layoutRight + 1f, word.layout.height.toFloat())
            } else {
                canvas.clipRect(word.layoutLeft, 0f, cut, word.layout.height.toFloat())
            }
            paint.color = mixWhite(accent, pulse * 0.45f)
            paint.alpha = (255f * alpha).toInt().coerceIn(0, 255)
            word.layout.draw(canvas)
            canvas.restore()
            if (progress < 0.999f) drawGlint(canvas, cut, word.baseline, alpha)
        }
        canvas.restore()
    }

    /** A cached transparent-to-accent shader makes a soft moving fill edge. */
    private fun drawGlint(canvas: Canvas, cut: Float, baseline: Float, alpha: Float) {
        if (glintPaint.shader == null) return
        canvas.save()
        canvas.translate(cut, 0f)
        glintPaint.alpha = (190f * alpha).toInt().coerceIn(0, 255)
        canvas.drawRect(
            -glintWidth,
            baseline - currentPaint.textSize * 1.05f,
            glintWidth * 0.4f,
            baseline + currentPaint.textSize * 0.3f,
            glintPaint
        )
        canvas.restore()
    }

    private fun wordLift(word: WordLayout, position: Long, now: Long): Float {
        if (!animationsEnabled || !playing || transition?.settling == true) return 0f
        if (lastSeekMs != Long.MIN_VALUE && now - lastSeekMs < 220L) return 0f
        val age = position - word.startMs
        if (age < 0L || age > WORD_LIFT_MS) return 0f
        val fraction = age.toFloat() / WORD_LIFT_MS
        return wordLiftDistance * sin(fraction * Math.PI).toFloat()
    }

    // -------------------------------------------------------------- decorations

    private fun drawBloom(canvas: Canvas, w: Float, h: Float) {
        if (bloomPaint.shader == null || style.fillAlpha == 0) return
        bloomPaint.alpha = (255f * (0.10f + 0.22f * bloom)).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, bloomPaint)
    }

    /** Three quiet motes, rather than a particle field competing with the words. */
    private fun drawMotes(canvas: Canvas, w: Float, h: Float) {
        if (!shouldDrawMotes()) return
        val now = SystemClock.uptimeMillis() / 1000f
        val span = h + dp(40f)
        var index = 0
        while (index < MOTES) {
            val seed = moteSeeds[index]
            val speed = moteSpeeds[index]
            val x = ((seed * 3.7f) % 1f) * w
            val travel = (now * speed + seed * h * 2f) % span
            val y = h + dp(20f) - travel
            val fade = sin((travel / span) * Math.PI).toFloat().coerceIn(0f, 1f)
            if (fade > 0.05f) {
                motePaint.alpha = ((24f + 46f * bloom) * fade).toInt().coerceIn(0, 255)
                canvas.drawCircle(x, y, dp(1.1f) + dp(0.8f) * (seed % 0.7f), motePaint)
            }
            index++
        }
    }

    private fun shouldDrawMotes(): Boolean =
        playing && animationsEnabled && currentSnapshot.current != null &&
            style.border == CardStyle.Border.AURORA && MOTES > 0

    /** Three breathing dots count down through a long instrumental gap. */
    private fun drawInstrumentalDots(canvas: Canvas, w: Float, y: Float, position: Long, now: Long) {
        if (gapEndMs <= gapStartMs) return
        val progress = ((position - gapStartMs).toFloat() / (gapEndMs - gapStartMs))
            .coerceIn(0f, 1f)
        val remaining = 3f * (1f - progress)
        var index = 0
        while (index < 3) {
            val strength = (remaining - index).coerceIn(0f, 1f)
            val pulse = if (playing && animationsEnabled) {
                0.72f + 0.28f * sin(now / 260.0 + index * 0.9).toFloat()
            } else 1f
            dotPaint.alpha = ((35f + 180f * strength) * pulse).toInt().coerceIn(0, 255)
            val radius = dp(3f) * (0.85f + 0.15f * pulse)
            canvas.drawCircle(w * 0.5f + (index - 1) * dp(14f), y, radius, dotPaint)
            index++
        }
    }

    private fun drawEmpty(canvas: Canvas, w: Float, h: Float) {
        emptyPaint.color = 0x99FFFFFF.toInt()
        canvas.drawText(NO_LYRICS, horizontalMargin, h * 0.5f, emptyPaint)
    }

    private fun drawNote(canvas: Canvas, w: Float, y: Float) {
        emptyPaint.color = 0x99FFFFFF.toInt()
        canvas.drawText(NOTE, w * 0.5f, y + emptyPaint.textSize, emptyPaint)
    }

    // ---------------------------------------------------------------- layout

    private fun rebuildLayout() {
        val available = width.toFloat() - horizontalMargin * 2f
        emptyPaint.textSize = dp(16f) * scale
        if (available <= 0f || lines.isEmpty()) {
            currentSnapshot = Snapshot(null, null, null, 0f, 0f, 0f)
            return
        }
        val textSizeSp = when {
            height < dp(140f) -> 18f
            height < dp(200f) -> 21f
            height < dp(270f) -> 24f
            else -> 27f
        }
        val baseSize = dp(textSizeSp) * scale
        currentPaint.textSize = baseSize
        contextPaint.textSize = baseSize * 0.8f

        val currentLine = lines.getOrNull(displayIndex)
        val current = if (currentLine != null && currentLine.text.isNotBlank()) {
            buildLineSafely(
                currentLine.text, currentPaint, available, 2, currentLine.isTimed,
                displayIndex, lineStartMs, lineEndMs
            )
        } else null
        val showContext = (contextVisible ?: (style.lines == CardStyle.Lines.CONTEXT)) && displayIndex >= 0
        val pastIndex = if (showContext) previousContextIndex(displayIndex) else -1
        val nextIndex = if (showContext) nextContextIndex(displayIndex) else -1
        val past = lines.getOrNull(pastIndex)?.let {
            if (it.text.isBlank()) null else buildLineSafely(
                it.text, contextPaint, available, 1, false, pastIndex, 0L, 0L
            )
        }
        val next = lines.getOrNull(nextIndex)?.let {
            if (it.text.isBlank()) null else buildLineSafely(
                it.text, contextPaint, available, 1, false, nextIndex, 0L, 0L
            )
        }
        currentSnapshot = makeSnapshot(past, current, next)
    }

    private fun buildLineSafely(
        rawText: String,
        paint: TextPaint,
        available: Float,
        maxRows: Int,
        timed: Boolean,
        lineIndex: Int,
        startMs: Long,
        endMs: Long
    ): LineLayout? = runCatching {
        buildLine(rawText, paint, available, maxRows, timed, lineIndex, startMs, endMs)
    }.getOrNull()

    private fun buildLine(
        rawText: String,
        paint: TextPaint,
        available: Float,
        maxRows: Int,
        timed: Boolean,
        lineIndex: Int,
        startMs: Long,
        endMs: Long
    ): LineLayout? {
        if (rawText.isBlank() || available <= 0f || maxRows <= 0) return null
        val text = rawText.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return null
        val full = makeLayout(text, paint, available, maxRows, true) ?: return null
        val rows = ArrayList<RowLayout>()
        val spaceWidth = paint.measureText(" ").coerceAtLeast(1f)
        var line = 0
        while (line < full.lineCount && rows.size < maxRows) {
            val start = full.getLineStart(line).coerceIn(0, text.length)
            var end = full.getLineEnd(line).coerceIn(start, text.length)
            if (end <= start) end = full.getLineVisibleEnd(line).coerceIn(start, text.length)
            val rawRow = text.substring(start, end).trim()
            if (rawRow.isNotEmpty()) {
                // Ellipsize once here, never in onDraw. This also handles one very
                // long unbroken word without allowing it to spill off the card.
                val fitted = TextUtils.ellipsize(
                    rawRow, paint, available, TextUtils.TruncateAt.END
                ).toString().trim()
                if (fitted.isNotEmpty()) {
                    val rowLayout = makeLayout(fitted, paint, available, 1, true)
                    if (rowLayout != null && rowLayout.lineCount > 0) {
                        val tokens = tokenize(fitted, paint)
                        val words = ArrayList<WordLayout>()
                        var canDrawWords = timed && tokens.isNotEmpty()
                        if (timed) {
                            var tokenIndex = 0
                            while (tokenIndex < tokens.size) {
                                val token = tokens[tokenIndex]
                                if (token.end > rowLayout.getLineVisibleEnd(0)) {
                                    canDrawWords = false
                                    break
                                }
                                val first = rowLayout.getPrimaryHorizontal(token.start)
                                val last = rowLayout.getPrimaryHorizontal(token.end)
                                if (!first.isFinite() || !last.isFinite()) {
                                    canDrawWords = false
                                    break
                                }
                                val targetLeft = minOf(first, last)
                                val targetRight = maxOf(first, last)
                                if (targetRight - targetLeft <= 0f) {
                                    canDrawWords = false
                                    break
                                }
                                val wordLayout = makeLayout(token.text, paint, available, 1, false)
                                if (wordLayout == null || wordLayout.lineCount != 1 ||
                                    wordLayout.getLineVisibleEnd(0) < token.text.length
                                ) {
                                    canDrawWords = false
                                    break
                                }
                                val wordFirst = wordLayout.getPrimaryHorizontal(0)
                                val wordLast = wordLayout.getPrimaryHorizontal(token.text.length)
                                if (!wordFirst.isFinite() || !wordLast.isFinite()) {
                                    canDrawWords = false
                                    break
                                }
                                val layoutLeft = minOf(wordFirst, wordLast)
                                val layoutRight = maxOf(wordFirst, wordLast)
                                if (layoutRight - layoutLeft <= 0f) {
                                    canDrawWords = false
                                    break
                                }
                                words += WordLayout(
                                    token.text,
                                    wordLayout,
                                    paint,
                                    targetLeft - layoutLeft,
                                    (rowLayout.getLineBaseline(0) - wordLayout.getLineBaseline(0)).toFloat(),
                                    layoutLeft,
                                    layoutRight,
                                    wordLayout.getLineBaseline(0).toFloat(),
                                    wordLayout.getParagraphDirection(0),
                                    token.width.coerceAtLeast(1f),
                                    token.width.coerceAtLeast(1f)
                                )
                                tokenIndex++
                            }
                            if (!canDrawWords) words.clear()
                        }
                        val visibleEnd = rowLayout.getLineVisibleEnd(0).coerceIn(0, fitted.length)
                        val rowFirst = rowLayout.getPrimaryHorizontal(0)
                        val rowLast = rowLayout.getPrimaryHorizontal(visibleEnd)
                        val visualLeft = if (rowFirst.isFinite() && rowLast.isFinite()) {
                            minOf(rowFirst, rowLast)
                        } else 0f
                        val visualRight = if (rowFirst.isFinite() && rowLast.isFinite()) {
                            maxOf(rowFirst, rowLast)
                        } else rowLayout.getLineWidth(0).coerceAtLeast(1f)
                        rows += RowLayout(
                            fitted,
                            rowLayout,
                            paint,
                            words.toTypedArray(),
                            rowLayout.getParagraphDirection(0),
                            visualLeft,
                            visualRight,
                            rowLayout.getLineBaseline(0).toFloat(),
                            canDrawWords && words.isNotEmpty()
                        )
                    }
                }
            }
            line++
        }
        if (rows.isEmpty()) return null

        val rowArray = rows.toTypedArray()
        var top = 0f
        var logical = 0f
        var index = 0
        while (index < rowArray.size) {
            val row = rowArray[index]
            row.top = top
            row.height = row.layout.height.toFloat()
            row.logicalStart = logical
            if (row.canDrawWords && row.words.isNotEmpty()) {
                var local = 0f
                var wordIndex = 0
                while (wordIndex < row.words.size) {
                    val word = row.words[wordIndex]
                    // The following space is part of the word's timing weight;
                    // this keeps the fill continuous across a row boundary. The
                    // separate fill width excludes it, so the last word can finish.
                    word.logicalStart = logical + local
                    word.logicalWidth += spaceWidth
                    local += word.logicalWidth
                    wordIndex++
                }
                row.logicalWidth = local.coerceAtLeast(1f)
            } else {
                row.logicalWidth = (row.visualWidth + spaceWidth).coerceAtLeast(1f)
            }
            logical += row.logicalWidth
            top += row.height + rowGap
            index++
        }
        val totalLogical = logical.coerceAtLeast(1f)

        if (timed && endMs > startMs) {
            index = 0
            while (index < rowArray.size) {
                val row = rowArray[index]
                if (row.canDrawWords && row.words.isNotEmpty()) {
                    val weights = FloatArray(row.words.size) { wordIndex ->
                        row.words[wordIndex].logicalWidth
                    }
                    val rowStart = startMs +
                        ((endMs - startMs) * row.logicalStart / totalLogical).toLong()
                    val rowEnd = startMs +
                        ((endMs - startMs) * (row.logicalStart + row.logicalWidth) / totalLogical).toLong()
                    val timedWords = WordTiming.wordsByWidth(row.text, rowStart, rowEnd, weights)
                    if (timedWords.size == row.words.size) {
                        var wordIndex = 0
                        while (wordIndex < row.words.size) {
                            row.words[wordIndex].startMs = timedWords[wordIndex].startMs
                            row.words[wordIndex].endMs = timedWords[wordIndex].endMs
                            wordIndex++
                        }
                    } else {
                        assignWidthTimes(row, startMs, endMs, totalLogical)
                    }
                }
                index++
            }
        }
        return LineLayout(rowArray, paint, top - rowGap, totalLogical, lineIndex)
    }

    private fun assignWidthTimes(row: RowLayout, startMs: Long, endMs: Long, totalWidth: Float) {
        var index = 0
        while (index < row.words.size) {
            val word = row.words[index]
            word.startMs = startMs +
                ((endMs - startMs) * word.logicalStart / totalWidth).toLong()
            word.endMs = startMs +
                ((endMs - startMs) * (word.logicalStart + word.logicalWidth) / totalWidth).toLong()
            index++
        }
    }

    private fun makeLayout(
        text: String,
        paint: TextPaint,
        width: Float,
        maxRows: Int,
        ellipsize: Boolean
    ): StaticLayout? {
        if (text.isEmpty() || width <= 0f) return null
        return runCatching {
            val builder = StaticLayout.Builder.obtain(
                text, 0, text.length, paint, width.toInt().coerceAtLeast(1)
            )
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setLineSpacing(0f, 1f)
                .setIncludePad(false)
                .setMaxLines(maxRows)
            if (ellipsize) builder.setEllipsize(TextUtils.TruncateAt.END)
            builder.build()
        }.getOrNull()
    }

    private fun tokenize(text: String, paint: TextPaint): Array<Token> {
        val tokens = ArrayList<Token>()
        var index = 0
        while (index < text.length) {
            var codePoint = Character.codePointAt(text, index)
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                index += Character.charCount(codePoint)
                continue
            }
            val start = index
            while (index < text.length) {
                codePoint = Character.codePointAt(text, index)
                if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) break
                index += Character.charCount(codePoint)
            }
            val end = index
            val word = text.substring(start, end)
            tokens += Token(word, start, end, paint.measureText(word))
        }
        return tokens.toTypedArray()
    }

    private fun rebuildShaders() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w > 0f && h > 0f) {
            bloomPaint.shader = RadialGradient(
                w * 0.5f, h * 0.52f, w * 0.78f,
                intArrayOf(withAlpha(accent, 255), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        } else {
            bloomPaint.shader = null
        }
        glintPaint.shader = LinearGradient(
            -glintWidth, 0f, glintWidth * 0.4f, 0f,
            intArrayOf(Color.TRANSPARENT, mixWhite(accent, 0.75f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        dotPaint.color = accent
        motePaint.color = withAlpha(accent, 70)
    }

    // ---------------------------------------------------------------- timing

    private fun fillProgress(position: Long): Float {
        if (lineEndMs <= lineStartMs || lineStartMs < 0L) return 0f
        if (position <= lineStartMs) return 0f
        if (position >= lineEndMs) return 1f
        return (position - lineStartMs).toFloat() / (lineEndMs - lineStartMs)
    }

    private fun deriveLineWindow() {
        val line = lines.getOrNull(displayIndex)
        gapStartMs = -1L
        gapEndMs = -1L
        if (line == null) {
            lineStartMs = -1L
            lineEndMs = -1L
            return
        }
        lineStartMs = if (line.isTimed) line.startMs else -1L
        if (!line.isTimed) {
            lineEndMs = -1L
            return
        }

        val nextSungIndex = ActiveLine.nextAfter(lines, displayIndex)
        val nextSung = lines.getOrNull(nextSungIndex)
        val nextStart = if (nextSung != null && nextSung.isTimed) nextSung.startMs else -1L

        if (line.text.isBlank()) {
            gapStartMs = lineStartMs
            gapEndMs = if (nextStart > lineStartMs) nextStart else lineStartMs + 4_200L
            lineEndMs = lineStartMs
            return
        }

        var blankStart = -1L
        var index = displayIndex + 1
        while (index < lines.size) {
            val candidate = lines[index]
            if (!candidate.isTimed) break
            if (candidate.text.isBlank()) {
                blankStart = candidate.startMs
                break
            }
            if (candidate.text.isNotBlank()) break
            index++
        }

        if (blankStart > lineStartMs) {
            gapStartMs = blankStart
            gapEndMs = if (nextStart > blankStart) nextStart else blankStart + 4_200L
            lineEndMs = blankStart
        } else {
            val naturalEnd = if (nextStart > lineStartMs) nextStart else lineStartMs + 4_200L
            val span = naturalEnd - lineStartMs
            if (nextStart > lineStartMs && span >= 6_000L) {
                // With no blank marker, reserve the tail of a long gap for the
                // instrumental cue instead of filling the current line for it.
                val latestSungDuration = (span - INSTRUMENTAL_GAP_MS)
                    .coerceIn(1_500L, 4_200L)
                val sungDuration = (span * 0.65f).toLong()
                    .coerceIn(1_500L, latestSungDuration)
                gapStartMs = lineStartMs + sungDuration
                gapEndMs = nextStart
                lineEndMs = gapStartMs
            } else {
                lineEndMs = naturalEnd
            }
        }
        if (lineEndMs <= lineStartMs) lineEndMs = lineStartMs + 1L
    }

    private fun isInstrumentalVisible(position: Long): Boolean =
        gapStartMs >= 0L && gapEndMs > gapStartMs &&
            gapEndMs - gapStartMs >= INSTRUMENTAL_GAP_MS &&
            position >= gapStartMs && position < gapEndMs

    // ---------------------------------------------------------------- geometry

    private fun makeSnapshot(
        past: LineLayout?,
        current: LineLayout?,
        next: LineLayout?
    ): Snapshot {
        val gap = dp(6f)
        val pastHeight = past?.height ?: 0f
        val currentHeight = current?.height ?: 0f
        val nextHeight = next?.height ?: 0f
        val total = pastHeight + currentHeight + nextHeight +
            (if (past != null) gap else 0f) +
            (if (current != null && next != null) gap else 0f)
        val start = (height - total) * 0.5f
        val pastTop = start
        val currentTop = start + pastHeight + if (past != null) gap else 0f
        val nextTop = currentTop + currentHeight +
            (if (current != null && next != null) gap else 0f)
        return Snapshot(past, current, next, pastTop, currentTop, nextTop)
    }

    private fun resolveDisplayIndex(): Int {
        if (activeIndex >= 0 && lines.getOrNull(activeIndex) != null) return activeIndex
        val sung = ActiveLine.nextAfter(lines, -1)
        if (sung >= 0) return sung
        var index = 0
        while (index < lines.size) {
            if (lines[index].text.isNotBlank()) return index
            index++
        }
        return -1
    }

    private fun previousContextIndex(index: Int): Int {
        var i = index - 1
        while (i >= 0) {
            if (lines[i].text.isNotBlank()) return i
            i--
        }
        return -1
    }

    private fun nextContextIndex(index: Int): Int {
        var i = index + 1
        while (i < lines.size) {
            if (lines[i].text.isNotBlank()) return i
            i++
        }
        return -1
    }

    private fun alphaForPast(): Float =
        CardTransparency.pastAlpha(transparency).toFloat() / 255f * contextAlpha

    private fun alphaForNext(): Float =
        CardTransparency.nextAlpha(transparency).toFloat() / 255f * contextAlpha

    private fun lerp(from: Float, to: Float, fraction: Float): Float =
        from + (to - from) * fraction

    private fun withAlpha(color: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

    private fun mixWhite(color: Int, amount: Float): Int {
        val value = amount.coerceIn(0f, 1f)
        val red = (Color.red(color) + (255 - Color.red(color)) * value).toInt().coerceIn(0, 255)
        val green = (Color.green(color) + (255 - Color.green(color)) * value).toInt().coerceIn(0, 255)
        val blue = (Color.blue(color) + (255 - Color.blue(color)) * value).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    }

    // --------------------------------------------------------------- lifecycle

    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    stopFrames()
                    lastFrameMs = 0L
                }
                Intent.ACTION_SCREEN_ON -> {
                    lastFrameMs = 0L
                    ensureFrames()
                    if (canDraw()) invalidate()
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter()
        filter.addAction(Intent.ACTION_SCREEN_OFF)
        filter.addAction(Intent.ACTION_SCREEN_ON)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(screenReceiver, filter)
            }
            screenReceiverRegistered = true
        }
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { context.unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        scrim.setBounds(0, 0, w, h)
        transition = null
        seekPending = false
        lastFrameMs = 0L
        rebuildLayout()
        rebuildShaders()
        invalidate()
        ensureFrames()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = 0L
        registerScreenReceiver()
        scrim.setBounds(0, 0, width, height)
        rebuildLayout()
        rebuildShaders()
        ensureFrames()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        unregisterScreenReceiver()
        lastFrameMs = 0L
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            stopFrames()
        } else {
            lastFrameMs = 0L
            ensureFrames()
            if (canDraw()) invalidate()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            stopFrames()
        } else {
            lastFrameMs = 0L
            ensureFrames()
            if (canDraw()) invalidate()
        }
    }

    private companion object {
        const val MOTES = 3
        const val WORD_LIFT_MS = 360L
        const val INSTRUMENTAL_GAP_MS = 3_000L
        const val ROLL_MS = 420L
        const val SEEK_SETTLE_MS = 160L
        const val NO_LYRICS = "No lyrics for this song"
        const val NOTE = "♪"
    }
}
