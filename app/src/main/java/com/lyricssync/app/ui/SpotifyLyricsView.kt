package com.lyricssync.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.lyricssync.app.lrc.ActiveLine
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Spotify-style synchronised lyric sheet.
 *
 * Layout is a **linear list of measured rows** centred in the viewport; the
 * "scroll" is a single long offset animated toward the active row, which keeps
 * the text crisp (no per-row canvas translation, no recycled views to fight).
 *
 * Everything time-based runs off elapsed milliseconds, never off a fixed
 * per-frame step, so it behaves identically at 60 Hz and 120 Hz:
 *
 *  - the active **row springs up in scale and weight**, using a real
 *    spring-damper integration per row rather than a tween that can snap;
 *  - a line **cross-fades** between dim (`#60FFFFFF`) and pure white as it
 *    becomes active, with the fade driven by the same spring's displacement;
 *  - the auto-scroll uses a low-bouncy spring that places the active row's
 *    centre in the upper third, so focus glides instead of jumping;
 *  - drag/flick input takes over instantly and the sheet stays where it was
 *    released; after [RESUME_AFTER_MS] of no touching it springs back to the
 *    active line.
 */
class SpotifyLyricsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    // ------------------------------------------------------------------ model

    /** Called with `line.startMs` when a row is tapped. */
    var onSeekTo: ((Long) -> Unit)? = null

    /**
     * Optional line-index callback. Returning true consumes the tap; returning
     * false follows the original quote-selection and onSeekTo behavior exactly.
     */
    var onLineTapped: ((Int) -> Boolean)? = null

    /** Long-press on a row (the editor uses this to re-stamp a line). */
    var onLineLongPressed: ((Int) -> Unit)? = null

    /** Fired whenever the selected set changes (indices, in tap order). */
    var onSelectionChanged: ((List<Int>) -> Unit)? = null

    /** Long-press starts quote selection instead of the timing editor. */
    var quoteSelection = true

    /** Accent used for the selection highlight. */
    var accentColor: Int = 0xFFE8547C.toInt()

    /** Active player-supplied loop range, in lyric row indices. */
    private var loopFirstLine = -1
    private var loopLastLine = -1
    private var loopCapsuleTop = 0f
    private var loopCapsuleBottom = 0f
    private var loopCapsuleAnimator: ValueAnimator? = null
    private var loopPulseAnimator: ValueAnimator? = null
    private var loopPulseProgress = 0f
    private var loopPulseVisible = false
    private var loopPulsePending = false

    private val loopCapsulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val loopPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /** Mood engine: the active line is tinted toward this colour (null = white). */
    private var emphasisColor: Int? = null


    /** Ends a quote selection when the user taps empty space in the sheet. */
    var onSelectionDismissed: (() -> Unit)? = null

    /**
     * Kept as a no-op so callers do not break: the per-line play counter that used
     * to be drawn over the lyrics was removed on request. The lyric-memory *photo*
     * is a separate feature and still works.
     */
    @Suppress("UNUSED_PARAMETER")
    fun setMemories(counts: Map<Int, Int>) = Unit

    /**
     * Sets the colour the active line is drawn in (mood recolor). Passing null goes
     * back to pure white. The blend is eased by the row's own spring, so a mood
     * change recolours the line as it rises rather than snapping.
     */
    @android.annotation.SuppressLint("SupportAnnotationUsage")
    fun applyEmphasisColor(color: Int?) {
        if (emphasisColor == color) return
        emphasisColor = color
        invalidate()
    }

    /** Up to four lines can go into one story card. */
    private val selection = ArrayList<Int>()

    val selectionIndexes: List<Int> get() = selection.toList()

    val isSelecting: Boolean get() = selection.isNotEmpty()

    /**
     * Spotify's "unsung" marks: an instrumental stretch of at least this long
     * between two sung lines is shown as a row of pulsing dots, so the sheet
     * never looks stuck. The dots fill as the music plays through the gap.
     */
    var instrumentalGapMs = 8_000L

    /** Wall-clock time the last line ended, for the "lyrics are late" cue. */
    private var lastPositionMs = 0L

    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1

    /**
     * Row briefly outlined to show *why* the sheet opened at this line — set when a
     * lyric search lands here. Decays to nothing over [FLASH_MS].
     */
    private var flashIndex = -1
    private var flashStart = 0L
    private var playheadMs = 0L

    /** True while the sheet is showing its "lyrics are late" cue. */
    private var lateCue = false

    /** Per-row animation state: 0 = inactive, 1 = fully active. */
    private var rowAnim = FloatArray(0)
    private var rowVelocity = FloatArray(0)
    private var focusOpacity = FloatArray(0)
    private var opacityVelocity = FloatArray(0)
    private var focusScale = FloatArray(0)
    private var scaleVelocity = FloatArray(0)
    private var focusBlur = FloatArray(0)
    private var blurVelocity = FloatArray(0)

    /** Row geometry, recomputed only when the line list or the width changes. */
    private var rowTop = FloatArray(0)
    private var rowHeight = FloatArray(0)
    private var rowWrapped = ArrayList<List<String>>()

    private val density = resources.displayMetrics.density

    /** How long a search highlight stays visible. */
    private val FLASH_MS = 1600f
    private fun dp(v: Float) = v * density

    // ------------------------------------------------------------------ paints

    private var textSizeSp = 30f

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        color = 0xFFFFFFFF.toInt()
    }
    private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
        color = 0x60FFFFFF
    }

    /**
     * Three weights, not two.
     *
     * The sheet used to pick between `BOLD` and `NORMAL` per row, which made the
     * active line heavier only *after* it had already been the active line for half
     * a spring. A medium weight for the idle rows means the bold one is the only
     * weight in the sheet that is heavier than the rest, which is what makes it read
     * as the current line at a glance — and it is what the flat style needed, where
     * there is no scale and no glow to carry the signal on their own.
     */
    private val REGULAR_FACE: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val MEDIUM_FACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val BOLD_FACE: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    /**
     * Light the sung words of the active line in the accent colour, left to right.
     *
     * The app has had this in the floating card for a while and never in the sheet,
     * which is backwards: the sheet is where you read along. It is off when the
     * sheet is flat only in the sense that it uses the flat accent rather than the
     * mood tint.
     */
    var wordByWord = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** Paint for the sung portion of the active line. */
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x2EFFFFFF
    }
    private val highlightRulePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Dots for an instrumental stretch. */
    private val unsungPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Capsule behind the "lyrics start soon" cue. */
    private val cuePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Type scale from preferences (0.86 / 1 / 1.18). */
    var scale = 1f
        set(value) {
            field = value.coerceIn(0.7f, 1.6f)
            remeasureRows()
            invalidate()
        }

    /**
     * Flat, text-first rendering.
     *
     * With this on the sheet keeps its timing, its scroll, its tap-to-seek and its
     * selection, and drops everything decorative: the rows no longer grow or spring
     * in scale, the distance-from-centre fade goes, the canvas no longer turns the
     * line in the middle, and the two cues (the pulsing "lyrics start in" capsule
     * and the instrumental dots) are not drawn at all. The active row is a single
     * calm accent colour, the rest are the same grey at the same size.
     *
     * It exists because the full-bleed, glowing, springing version reads as a
     * presentation of the lyrics rather than the lyrics. A reader wants the words.
     */
    var plainStyle = false
        set(value) {
            if (field == value) return
            field = value
            remeasureRows()
            invalidate()
        }

    // --------------------------------------------------------------- scrolling

    /** Current vertical scroll offset in px (0 = first row at the anchor). */
    private var scrollY = 0f
    private var scrollVelocity = 0f

    /** True while the user is dragging or the sheet is settling after a drag. */
    private var userHolding = false
    private var lastTouchAt = 0L
    private var flingVelocity = 0f

    /** Auto-scroll is off from the moment the user touches until the quiet period. */
    private val autoFollow: Boolean
        get() = !userHolding && SystemClock.uptimeMillis() - lastTouchAt > RESUME_AFTER_MS

    private var lastFrameMs = 0L
    private var running = false

    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            stopAutoScroll()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val index = indexAtScreenY(e.y)
            if (index !in lines.indices && isSelecting) {
                clearSelection()
                onSelectionDismissed?.invoke()
                return true
            }
            val line = lines.getOrNull(index) ?: return true
            // The activity consumes this only while loop mode is armed. A false
            // result deliberately falls through to the pre-loop behavior below.
            if (onLineTapped?.invoke(index) == true) return true
            // While selecting, a tap toggles the row instead of seeking.
            if (isSelecting) {
                toggleSelection(index)
                return true
            }
            onSeekTo?.invoke(line.startMs)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val index = indexAtScreenY(e.y)
            if (index !in lines.indices) return
            if (quoteSelection && lines[index].text.isNotBlank()) {
                if (isSelecting) {
                    toggleSelection(index)
                } else {
                    selection.clear()
                    selection.add(index)
                    notifySelection()
                }
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                invalidate()
                return
            }
            onLineLongPressed?.invoke(index)
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            scrollY -= dy
            clampScroll()
            userHolding = true
            lastTouchAt = SystemClock.uptimeMillis()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            flingVelocity = -vy.coerceIn(-MAX_FLING, MAX_FLING)
            lastTouchAt = SystemClock.uptimeMillis()
            userHolding = true
            ensureFrames()
            return true
        }
    })

    // -------------------------------------------------------------------- API

    /** Replaces the lyric list. Resets animation state and re-centres. */
    fun setLines(newLines: List<LyricLine>) {
        lines = newLines
        // A restart can arrive while new rows are being loaded. Keep its pending
        // pulse so setLoopRange can deliver it once the new capsule exists.
        clearLoopRange(preservePulse = true)
        selection.clear()
        onSelectionChanged?.invoke(emptyList())
        rowAnim = FloatArray(newLines.size)
        rowVelocity = FloatArray(newLines.size)
        val unfocused = ActiveLyricFocus.target(Int.MAX_VALUE)
        focusOpacity = FloatArray(newLines.size) { unfocused.opacity }
        opacityVelocity = FloatArray(newLines.size)
        focusScale = FloatArray(newLines.size) { unfocused.scale }
        scaleVelocity = FloatArray(newLines.size)
        focusBlur = FloatArray(newLines.size) { unfocused.blurDp }
        blurVelocity = FloatArray(newLines.size)
        activeIndex = -1
        remeasureRows()
        scrollY = 0f
        scrollVelocity = 0f
        userHolding = false
        invalidate()
    }

    /** Shows one soft capsule around the player-supplied inclusive row range. */
    @JvmOverloads
    fun setLoopRange(firstLine: Int, lastLine: Int, animate: Boolean = true) {
        if (firstLine !in lines.indices || lastLine !in lines.indices) {
            // The rows may simply not be loaded yet; do not lose a restart pulse
            // that is waiting for this range to become drawable.
            clearLoopRange(preservePulse = true)
            return
        }
        val first = minOf(firstLine, lastLine)
        val last = maxOf(firstLine, lastLine)
        val changed = first != loopFirstLine || last != loopLastLine
        loopFirstLine = first
        loopLastLine = last
        if (!changed) {
            // A reopen or a non-animated refresh must also settle an in-flight
            // extension; otherwise the old animator can keep moving the capsule.
            if (!animate) animateLoopCapsule(animate = false)
            invalidate()
            if (loopPulsePending) pulseLoop()
            return
        }
        animateLoopCapsule(animate = animate)
        invalidate()
        if (loopPulsePending) pulseLoop()
    }

    @JvmOverloads
    fun clearLoopRange(preservePulse: Boolean = false) {
        if (preservePulse && loopPulseVisible) loopPulsePending = true
        loopFirstLine = -1
        loopLastLine = -1
        loopCapsuleAnimator?.cancel()
        loopCapsuleAnimator = null
        loopPulseAnimator?.cancel()
        loopPulseAnimator = null
        loopPulseVisible = false
        if (!preservePulse) loopPulsePending = false
        loopCapsuleTop = 0f
        loopCapsuleBottom = 0f
        invalidate()
    }

    /** Runs a short highlight along the capsule after each player restart. */
    fun pulseLoop() {
        if (!loopRangeActive) {
            loopPulsePending = true
            return
        }
        loopPulsePending = false
        if (!systemAnimationsEnabled()) return
        loopPulseAnimator?.cancel()
        loopPulseProgress = 0f
        loopPulseVisible = true
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = 420L
        animator.interpolator = android.view.animation.DecelerateInterpolator()
        animator.addUpdateListener {
            loopPulseProgress = it.animatedFraction
            loopPulseVisible = it.animatedFraction < 1f
            invalidate()
        }
        loopPulseAnimator = animator
        animator.start()
    }

    private val loopRangeActive: Boolean
        get() = loopFirstLine in lines.indices && loopLastLine in lines.indices &&
            loopFirstLine <= loopLastLine

    private fun animateLoopCapsule(animate: Boolean) {
        loopCapsuleAnimator?.cancel()
        loopCapsuleAnimator = null
        if (!loopRangeActive || rowTop.size != lines.size || width == 0) {
            loopCapsuleTop = 0f
            loopCapsuleBottom = 0f
            return
        }
        val targetTop = rowTop[loopFirstLine]
        val targetBottom = rowTop[loopLastLine] + rowHeight[loopLastLine]
        val hadCapsule = loopCapsuleBottom > loopCapsuleTop
        val fromTop = if (hadCapsule) loopCapsuleTop else targetTop
        val fromBottom = if (hadCapsule) loopCapsuleBottom else targetTop
        loopCapsuleTop = fromTop
        loopCapsuleBottom = fromBottom
        if (!animate || !systemAnimationsEnabled()) {
            loopCapsuleTop = targetTop
            loopCapsuleBottom = targetBottom
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = 220L
        animator.interpolator = android.view.animation.DecelerateInterpolator()
        animator.addUpdateListener {
            val fraction = it.animatedFraction
            loopCapsuleTop = fromTop + (targetTop - fromTop) * fraction
            loopCapsuleBottom = fromBottom + (targetBottom - fromBottom) * fraction
            invalidate()
        }
        loopCapsuleAnimator = animator
        animator.start()
    }

    private fun systemAnimationsEnabled(): Boolean = runCatching {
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

    /**
     * Updates the playhead. Cheap: a binary search over the line start times,
     * and the row springs are only re-targeted when the active index changes.
     * Safe to call on every progress tick.
     */
    fun setPosition(positionMs: Long) {
        // A tick from the player is the truth. If the animated playhead has drifted
        // far from it (a stale clock, a screen opened mid-song), take the reported
        // value so the sheet cannot lag behind the audio.
        val jump = abs(positionMs - playheadMs) > STALE_JUMP_MS
        if (jump) playheadMs = positionMs
        if (lines.isEmpty()) return
        val index = activeIndexAt(playheadMs)
        if (index != activeIndex) {
            // A big jump is a seek or a fresh screen: land on the line instead of
            // gliding through twenty rows to reach it. A normal step just re-targets
            // the row spring, which is what makes the bold *travel* between lines
            // rather than appear.
            val wasSeek = jump
            activeIndex = index
            if (wasSeek && autoFollow) jumpTo(index)
            ensureFrames()
        }
        if (needsFrames()) ensureFrames()
    }

    /**
     * Optional smoothed clock. When set, the sheet follows *this* rather than the
     * 250 ms tick: the line change then lands on the beat instead of up to a
     * quarter-second late, and anything drawn from the playhead runs smoothly.
     */
    var clock: ((Long) -> Long)? = null

    /** A line index requested before the view had a chance to measure its rows. */
    private var pendingJump: Int? = null

    /** Advances the sheet by the smooth clock; called from the frame loop. */
    private fun stepPlayhead() {
        val smooth = clock ?: return
        val now = smooth(SystemClock.uptimeMillis())
        if (now == playheadMs) return
        playheadMs = now
        if (lines.isEmpty()) return
        val index = activeIndexAt(now)
        if (index != activeIndex) {
            activeIndex = index
            ensureFrames()
        }
    }

    /** Enters selection mode with [index] already picked. */
    fun startSelection(index: Int) {
        selection.clear()
        if (index in lines.indices) selection.add(index)
        notifySelection()
        invalidate()
    }

    /** Leaves selection mode. */
    fun clearSelection() {
        if (selection.isEmpty()) return
        selection.clear()
        notifySelection()
        invalidate()
    }

    /** Toggles [index], refusing to grow past the 4-line card limit. */
    fun toggleSelection(index: Int) {
        if (index !in lines.indices) return
        if (selection.contains(index)) {
            selection.remove(index)
        } else {
            if (selection.size >= MAX_QUOTE_LINES) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                return
            }
            selection.add(index)
            // Keep the picks in lyric order regardless of tap order.
            selection.sort()
        }
        notifySelection()
        invalidate()
    }

    /**
     * The most repeated word across the picked lines, offered to the quote studio as
     * the hook to highlight. Ties break on the later word, which is usually the one
     * that carries the line. Null when nothing repeats (a one-word pick, say).
     */
    fun hookWord(): String? {
        val words = selectedTexts()
            .flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}']+")) }
            .map { it.trim() }
            .filter { it.length in 3..18 && it !in STOPWORDS }
        if (words.isEmpty()) return null
        val counts = words.groupingBy { it }.eachCount()
        val best = counts.maxByOrNull { it.value } ?: return null
        return if (best.value >= 2) best.key else null
    }

    /** Text of the picked rows, in lyric order, blank lines dropped. */
    fun selectedTexts(): List<String> =
        selection.sorted().mapNotNull { lines.getOrNull(it)?.text?.trim() }.filter { it.isNotEmpty() }

    private fun notifySelection() = onSelectionChanged?.invoke(selection.toList())

    /** Jumps the sheet to [index] without animating (used after a seek). */
    fun jumpTo(index: Int) {
        if (index !in lines.indices) return
        // Nothing is measured yet on a freshly inflated view; leave the request
        // pending so onSizeChanged can honour it once the rows exist.
        pendingJump = index
        if (rowTop.size != lines.size || width == 0 || height == 0) return
        pendingJump = null
        activeIndex = index
        scrollY = focalScrollTarget(index)
        scrollVelocity = 0f
        scrollY = clamp(scrollY, minScroll(), maxScroll())
        ensureFrames()
        invalidate()
    }

    /**
     * Sets the sheet's playhead from a clock reading *now*, without waiting for the
     * player's next tick.
     *
     * The frame loop advances the playhead by itself while it is running, but a seek
     * is a discontinuity the loop cannot infer — and when the song is paused the loop
     * is not running at all, so the words would stay on the line you seeked away from.
     * Callers that move the audio deliberately (a seek bar drag, a tap on a line) call
     * this with the smoother's new value.
     */
    fun clockNow(timeMs: Long) {
        if (lines.isEmpty()) return
        playheadMs = timeMs
        val index = activeIndexAt(timeMs)
        val changed = index != activeIndex
        activeIndex = index
        // A deliberate seek reclaims auto-follow and lets the focal spring carry the
        // active row into the upper third rather than jumping it to the viewport edge.
        if (changed) {
            scrollVelocity = 0f
            userHolding = false
            lastTouchAt = SystemClock.uptimeMillis() - RESUME_AFTER_MS - 1L
        }
        ensureFrames()
        invalidate()
    }

    /**
     * Outlines one row for a moment, then fades it.
     *
     * Used when the sheet opens from a lyric search: jumping to a line explains
     * *where* you are, but not *why*, and a highlight answers that without a
     * message. Re-draws itself until it has faded out.
     */
    fun flashLine(index: Int) {
        if (index !in lines.indices) return
        flashIndex = index
        flashStart = android.os.SystemClock.uptimeMillis()
        invalidate()
        postDelayed({ if (flashIndex >= 0) invalidate() }, 60L)
    }

    // ------------------------------------------------------------------ index

    /**
     * Which row is bold at [timeMs].
     *
     * Delegated to [ActiveLine], which owns the two rules this view kept getting
     * wrong on its own: a blank or unstamped row is never bold (its stamp belongs to
     * the line that follows it), and a line that is replaced within a second is not
     * flashed (a tagger's 200 ms correction is not a lyric).
     */
    private fun activeIndexAt(timeMs: Long): Int = ActiveLine.activeAt(lines, timeMs)

    // --------------------------------------------------------------- measuring

    private fun remeasureRows() {
        if (lines.isEmpty() || width == 0) {
            rowTop = FloatArray(0)
            rowHeight = FloatArray(0)
            rowWrapped = ArrayList()
            animateLoopCapsule(animate = false)
            return
        }
        val available = width - dp(HORIZONTAL_PADDING_DP) * 2f
        activePaint.textSize = dp(textSizeSp) * scale
        idlePaint.textSize = dp(textSizeSp) * scale

        val tops = FloatArray(lines.size)
        val heights = FloatArray(lines.size)
        val wrapped = ArrayList<List<String>>(lines.size)
        // Every row is measured at the *active* size, so when a line grows the
        // rows around it do not shuffle — the type scales inside a fixed box.
        val measurePaint = Paint(activePaint)
        var cursor = 0f
        for (index in lines.indices) {
            val rows = wrap(lines[index].text.ifBlank { "♪" }, measurePaint, available)
            wrapped.add(rows)
            val lineHeight = measurePaint.textSize * LINE_SPACING
            val height = rows.size * lineHeight + dp(ROW_GAP_DP)
            tops[index] = cursor
            heights[index] = height
            cursor += height
        }
        rowTop = tops
        rowHeight = heights
        rowWrapped = wrapped
        clampScroll()
        animateLoopCapsule(animate = false)
    }

    private fun rowY(index: Int): Float = rowTop.getOrElse(index) { 0f }
    private fun rowAt(index: Int): Float = rowHeight.getOrElse(index) { 0f }

    private fun focalScrollTarget(index: Int): Float =
        ActiveLyricFocus.focalScrollY(
            height.toFloat(),
            rowTop.getOrElse(index) { 0f },
            rowHeight.getOrElse(index) { 0f }
        )

    // Keep the first and last line reachable while preserving the same upper-third
    // focal point at both ends of the lyric document.
    private fun minScroll(): Float = if (lines.isEmpty()) 0f else focalScrollTarget(lines.lastIndex)
    private fun maxScroll(): Float = if (lines.isEmpty()) 0f else focalScrollTarget(0)

    private fun clampScroll() {
        scrollY = clamp(scrollY, minScroll(), maxScroll())
    }

    private fun clamp(value: Float, low: Float, high: Float): Float =
        if (low > high) (low + high) / 2f else value.coerceIn(low, high)

    private fun indexAtScreenY(y: Float): Int {
        val contentY = y - height / 2f - scrollY
        // Row heights vary, so a short scan is the honest lookup here.
        var low = 0
        var high = rowTop.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (rowTop[mid] <= contentY) { found = mid; low = mid + 1 } else high = mid - 1
        }
        return found
    }

    // ------------------------------------------------------------------ frames

    /**
     * The frame driver.
     *
     * **This runnable was never posted.** `ensureFrames()` used to set the flag and
     * call `postInvalidateOnAnimation()`, which schedules a *draw* — not this runnable
     * — so `stepNow()` was never reached from the frame loop and the sheet's entire
     * animation engine was dead code:
     *
     *  - the playhead never interpolated, so the sheet followed the 250 ms ticker
     *    and jumped;
     *  - and worse, [setPosition] only adopted a new index when the reported position
     *    moved more than [STALE_JUMP_MS] (700 ms) — the "this is a seek" guard — so
     *    normal playback, where ticks are 250 ms apart, *never* changed the active
     *    row. The bold line only moved when the user seeked. That is exactly "the
     *    current verse is not bold in the full screen viewer".
     *
     * Posting the runnable is the fix. The invalidation inside [stepNow] still does
     * the drawing.
     */
    private val tick = object : Runnable {
        override fun run() {
            running = false
            if (!isAttachedToWindow || visibility != VISIBLE) return
            if (!stepNow()) return
            ensureFrames()
        }
    }

    private fun ensureFrames() {
        if (running || !isAttachedToWindow || visibility != VISIBLE) return
        running = true
        postOnAnimation(tick)
    }

    private fun needsFrames(): Boolean {
        // A running word fill is motion even when no row is springing.
        if (wordByWord && activeIndex in lines.indices && lines[activeIndex].isTimed &&
            playheadMs >= lines[activeIndex].startMs
        ) {
            return true
        }
        // A live clock means the playhead needs a frame even when nothing on
        // screen is moving yet — otherwise a line change waits for the next tick.
        var moving = clock != null || scrollVelocity > 0.5f || !autoFollow
        // An instrumental row pulses, so keep the clock running over one.
        if (!plainStyle && !moving && activeIndex in lines.indices && lines[activeIndex].text.isBlank()) moving = true
        if (!plainStyle && startCueVisible()) moving = true
        if (autoFollow && activeIndex in rowAnim.indices) {
            moving = moving || abs(rowAnim[activeIndex] - 1f) > 0.002f ||
                abs(rowVelocity[activeIndex]) > 0.002f
        }
        for (i in rowAnim.indices) {
            if (abs(rowVelocity[i]) > 0.002f || abs(rowAnim[i] - target(i)) > 0.002f ||
                abs(opacityVelocity[i]) > 0.002f || abs(focusOpacity[i] - focusOpacityTarget(i)) > 0.002f ||
                abs(scaleVelocity[i]) > 0.002f || abs(focusScale[i] - focusScaleTarget(i)) > 0.002f ||
                abs(blurVelocity[i]) > 0.002f || abs(focusBlur[i] - focusBlurTarget(i)) > 0.002f
            ) {
                moving = true
                break
            }
        }
        return moving || scrollVelocity > 0.5f || userHolding
    }

    /** Advances one frame. Returns true if another frame is needed. */
    private fun stepNow(): Boolean {
        val now = SystemClock.uptimeMillis()
        val last = lastFrameMs
        lastFrameMs = now
        if (last == 0L) {
            // First frame after a start: draw once so the playhead is adopted, then
            // report "still running" — the caller posts the next frame, and this must
            // never invalidate without the loop continuing or the sheet freezes.
            stepPlayhead()
            invalidate()
            return true
        }
        val dtMs = (now - last).coerceIn(0L, 64L)
        if (dtMs <= 0L) return true
        val dt = dtMs / 1000f

        // Move the playhead before the springs, so a line change this frame is
        // already reflected in the row targets below.
        stepPlayhead()

        // --- row springs (position/velocity per row, semi-implicit Euler).
        for (i in rowAnim.indices) {
            val activeTarget = target(i)
            val accel = (activeTarget - rowAnim[i]) * ROW_STIFFNESS - rowVelocity[i] * ROW_DAMPING
            rowVelocity[i] += accel * dt
            rowAnim[i] = (rowAnim[i] + rowVelocity[i] * dt).coerceIn(-0.05f, 1.15f)
            if (abs(rowVelocity[i]) < 0.0015f && abs(activeTarget - rowAnim[i]) < 0.0015f) {
                rowAnim[i] = activeTarget
                rowVelocity[i] = 0f
            }

            val focusTarget = focusOpacityTarget(i)
            val scaleTarget = focusScaleTarget(i)
            val blurTarget = focusBlurTarget(i)
            val opacityAccel = (focusTarget - focusOpacity[i]) * FOCUS_STIFFNESS - opacityVelocity[i] * FOCUS_DAMPING
            opacityVelocity[i] += opacityAccel * dt
            focusOpacity[i] += opacityVelocity[i] * dt
            if (abs(opacityVelocity[i]) < 0.0015f && abs(focusTarget - focusOpacity[i]) < 0.0015f) {
                focusOpacity[i] = focusTarget
                opacityVelocity[i] = 0f
            }
            val scaleAccel = (scaleTarget - focusScale[i]) * FOCUS_STIFFNESS - scaleVelocity[i] * FOCUS_DAMPING
            scaleVelocity[i] += scaleAccel * dt
            focusScale[i] += scaleVelocity[i] * dt
            if (abs(scaleVelocity[i]) < 0.0015f && abs(scaleTarget - focusScale[i]) < 0.0015f) {
                focusScale[i] = scaleTarget
                scaleVelocity[i] = 0f
            }
            val blurAccel = (blurTarget - focusBlur[i]) * FOCUS_STIFFNESS - blurVelocity[i] * FOCUS_DAMPING
            blurVelocity[i] += blurAccel * dt
            focusBlur[i] += blurVelocity[i] * dt
            if (abs(blurVelocity[i]) < 0.0015f && abs(blurTarget - focusBlur[i]) < 0.0015f) {
                focusBlur[i] = blurTarget
                blurVelocity[i] = 0f
            }
        }

        // --- scrolling: fling while held, spring back to the active row after.
        if (userHolding) {
            if (abs(flingVelocity) > 1f) {
                scrollY += flingVelocity * dt
                flingVelocity *= exp(-FLING_FRICTION * dt)
                clampScroll()
                if (abs(flingVelocity) <= 1f) {
                    flingVelocity = 0f
                    userHolding = false
                    lastTouchAt = now
                }
            }
        } else if (autoFollow && activeIndex in rowTop.indices) {
            val target = focalScrollTarget(activeIndex)
            val delta = target - scrollY
            if (abs(delta) < 0.6f && abs(scrollVelocity) < 2f) {
                scrollY = target
                scrollVelocity = 0f
            } else {
                // A lightly under-damped spring gives the active line a small,
                // controlled overshoot before settling at the upper-third focal point.
                val accel = delta * SCROLL_STIFFNESS - scrollVelocity * SCROLL_DAMPING
                scrollVelocity += accel * dt
                scrollY += scrollVelocity * dt
                clampScroll()
            }
        }

        invalidate()
        return needsFrames()
    }

    private fun target(index: Int): Float = if (index == activeIndex) 1f else 0f

    private fun distanceFromActive(index: Int): Int =
        if (activeIndex < 0) Int.MAX_VALUE else abs(index - activeIndex)

    private fun focusOpacityTarget(index: Int): Float = ActiveLyricFocus.opacity(distanceFromActive(index))
    private fun focusScaleTarget(index: Int): Float = ActiveLyricFocus.scale(distanceFromActive(index))
    private fun focusBlurTarget(index: Int): Float = ActiveLyricFocus.blurDp(distanceFromActive(index))

    private fun stopAutoScroll() {
        userHolding = true
        lastTouchAt = SystemClock.uptimeMillis()
        flingVelocity = 0f
        scrollVelocity = 0f
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = gesture.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopAutoScroll()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Hold the position briefly, then let the auto-follow spring win.
                lastTouchAt = SystemClock.uptimeMillis()
                if (abs(flingVelocity) < 1f) userHolding = false
                ensureFrames()
            }
        }
        return handled || super.onTouchEvent(event)
    }

    // -------------------------------------------------------------------- draw

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lines.isEmpty()) {
            drawEmpty(canvas)
            return
        }
        highlightPaint.color = Theme.withAlpha(accentColor, 0x33)
        highlightRulePaint.color = accentColor
        val centre = height / 2f
        val left = dp(HORIZONTAL_PADDING_DP)
        val available = width - left * 2f

        if (loopRangeActive && rowTop.size == lines.size) {
            drawLoopCapsule(canvas, left, available, centre)
        }

        // Before the first sung line the sheet used to sit silent with no reason
        // given. A streaming player tells you why: the lyrics are about to start.
        // The flat style does not explain itself; it just shows the words.
        if (!plainStyle && startCueVisible()) drawStartCue(canvas)
        lastPositionMs = playheadMs

        for (index in lines.indices) {
            val anim = rowAnim.getOrElse(index) { 0f }.coerceIn(0f, 1f)
            val top = centre + scrollY + rowTop[index]
            val bottom = top + rowHeight[index]
            if (bottom < -dp(40f) || top > height + dp(40f)) continue

            // The search highlight: a ring around the matched row, fading out.
            if (index == flashIndex) {
                val age = (android.os.SystemClock.uptimeMillis() - flashStart).toFloat()
                val left01 = 1f - (age / FLASH_MS).coerceIn(0f, 1f)
                if (left01 <= 0f) {
                    flashIndex = -1
                } else {
                    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = dp(1.5f)
                        color = Theme.withAlpha(accentColor, (0xCC * left01).toInt())
                    }
                    val box = android.graphics.RectF(
                        left - dp(8f),
                        top - dp(4f),
                        left + available + dp(8f),
                        bottom + dp(4f)
                    )
                    canvas.drawRoundRect(box, dp(12f), dp(12f), ring)
                    // Keep ticking while the ring is fading.
                    postInvalidateDelayed(60L)
                }
            }

            // Focus follows lyric distance, not viewport position: the next line
            // remains legible even while the user is manually browsing elsewhere.
            val scaleUp = if (plainStyle) 1f else focusScale.getOrElse(index) { 0.96f }
            val size = dp(textSizeSp) * scale
            // The weight is the signal, and it is carried by *this row's own* spring
            // rather than by a threshold: a row that is becoming active thickens as
            // it rises, so the bold line is a state the eye follows instead of a
            // jump from regular to bold at some arbitrary moment in the transition.
            val paint = if (anim > 0.5f) activePaint else if (plainStyle) activePaint else idlePaint
            paint.typeface = if (anim > 0.5f) BOLD_FACE else if (plainStyle) MEDIUM_FACE else REGULAR_FACE
            paint.textSize = size
            // Cross-fade colour: idle #60FFFFFF → active #FFFFFF via the spring value.
            // Past lines stay readable, future lines are a preview. The old sheet
            // gave both the same grey, so "already sung" and "not yet" were only
            // distinguishable by position on screen.
            val passed = lines[index].isTimed && lines[index].startMs < playheadMs
            val inLoop = loopRangeActive && index in loopFirstLine..loopLastLine
            val loopDim = if (loopRangeActive && !inLoop) 0.32f else 1f
            val dim = (if (plainStyle) 1f else focusOpacity.getOrElse(index) { 0.20f }) * loopDim
            val alpha = if (plainStyle) {
                ((if (passed) 0x9A else 0x86) * loopDim).roundToInt().coerceIn(0, 255)
            } else {
                (dim * 255f).roundToInt().coerceIn(0, 255)
            }
            // Mood recolor: only the active row carries the tint, and it comes in
            // with the spring so a mood change reads as the line warming up.
            val tint = emphasisColor
            val rgb = if (tint == null || anim <= 0.02f) {
                0x00FFFFFF
            } else {
                val mix = (anim * 0.85f).coerceIn(0f, 1f)
                val r = (0xFF * (1 - mix) + android.graphics.Color.red(tint) * mix).toInt().coerceIn(0, 255)
                val g = (0xFF * (1 - mix) + android.graphics.Color.green(tint) * mix).toInt().coerceIn(0, 255)
                val b = (0xFF * (1 - mix) + android.graphics.Color.blue(tint) * mix).toInt().coerceIn(0, 255)
                (r shl 16) or (g shl 8) or b
            }
            paint.color = (alpha shl 24) or rgb

            // Quote selection: accent wash + left rule behind the picked rows.
            if (selection.contains(index)) {
                val box = android.graphics.RectF(
                    left - dp(8f),
                    top + dp(2f),
                    width - left + dp(8f),
                    bottom - dp(2f)
                )
                canvas.drawRoundRect(box, dp(14f), dp(14f), highlightPaint)
                canvas.drawRoundRect(
                    android.graphics.RectF(box.left, box.top, box.left + dp(3f), box.bottom),
                    dp(2f), dp(2f), highlightRulePaint
                )
            }

            val raw = lines[index].text
            // An empty line is an instrumental beat: draw the three-dot mark, with
            // the played-through portion filled, instead of leaving a blank row.
            if (raw.isBlank()) {
                // A verse break is just a gap in the flat style.
                if (!plainStyle) drawUnsungDots(canvas, index, left, top, rowHeight[index], size, anim, dim)
                continue
            }

            val blurRadius = if (plainStyle) 0f else focusBlur.getOrElse(index) { 2.5f }
            paint.maskFilter = if (blurRadius > 0.05f) {
                BlurMaskFilter(dp(blurRadius), BlurMaskFilter.Blur.NORMAL)
            } else null
            val rows = rowWrapped.getOrElse(index) { listOf(lines[index].text) }
            val lineHeight = size * LINE_SPACING
            // Vertical centring of the wrapped block inside the row box.
            val blockHeight = rows.size * lineHeight
            var baseline = top + (rowHeight[index] - blockHeight) / 2f + size * 0.74f
            canvas.save()
            // Scale from the row's left edge so wide lines never spill.
            if (!plainStyle) canvas.scale(scaleUp, scaleUp, left, top + rowHeight[index] / 2f)
            // Word fill: the sung part of the active line is drawn in the accent on
            // top of the plain text, clipped at a word boundary so no half-word is
            // ever coloured in the wrong direction. Only the active row, and only
            // when it is timed: an estimated or unsynced sheet has nowhere honest to
            // put the edge.
            val fill = if (index == activeIndex && wordByWord && lines[index].isTimed && anim > 0.4f) {
                ActiveLine.lineProgress(lines, index, playheadMs)
            } else 0f
            if (fill <= 0f) {
                rows.forEach { row ->
                    canvas.drawText(row, left, baseline, paint)
                    baseline += lineHeight
                }
            } else {
                // The unsung part is drawn solid, not in the idle grey: the active
                // line is one line, and half of it fading out would make the fill look
                // like it is deleting the words rather than colouring them in.
                val fillAlpha = if (loopRangeActive) alpha else 0xFF
                paint.color = (fillAlpha shl 24) or (paint.color and 0x00FFFFFF)
                fillPaint.textSize = size
                fillPaint.typeface = BOLD_FACE
                fillPaint.shader = LinearGradient(
                    left, 0f, left + available * fill.coerceIn(0f, 1f), 0f,
                    accentColor, 0xFFFFFFFF.toInt(), Shader.TileMode.CLAMP
                )
                // The fill spans the whole wrapped block: the fraction is measured
                // in characters across all rows, so a two-row line lights up across
                // the line break rather than restarting on row two.
                val total = rows.sumOf { it.length }.coerceAtLeast(1)
                var consumed = 0f
                val upTo = (fill * total)
                rows.forEach { row ->
                    canvas.drawText(row, left, baseline, paint)
                    val room = upTo - consumed
                    if (room > 0f) {
                        val portion = if (room >= row.length) row else row.substring(0, room.toInt())
                        canvas.drawText(portion, left, baseline, fillPaint)
                    }
                    consumed += row.length
                    baseline += lineHeight
                }
            }
            fillPaint.shader = null
            paint.maskFilter = null
            canvas.restore()
        }
    }

    /** Draws the range behind the words, plus the optional restart pulse. */
    private fun drawLoopCapsule(canvas: Canvas, left: Float, available: Float, centre: Float) {
        val top = centre + scrollY + loopCapsuleTop
        val bottom = centre + scrollY + loopCapsuleBottom
        val box = android.graphics.RectF(
            left - dp(8f),
            top - dp(4f),
            left + available + dp(8f),
            bottom + dp(4f)
        )
        loopCapsulePaint.color = Theme.withAlpha(accentColor, 0x28)
        canvas.drawRoundRect(box, dp(18f), dp(18f), loopCapsulePaint)
        if (!loopPulseVisible) return
        val pulseY = box.top + box.height() * loopPulseProgress.coerceIn(0f, 1f)
        val pulseAlpha = (0x30 + 0x90 * (1f - loopPulseProgress)).toInt().coerceIn(0, 255)
        loopPulsePaint.color = Theme.withAlpha(accentColor, pulseAlpha)
        val pulse = android.graphics.RectF(
            box.left + dp(6f),
            pulseY - dp(4f),
            box.right - dp(6f),
            pulseY + dp(4f)
        )
        canvas.drawRoundRect(pulse, dp(4f), dp(4f), loopPulsePaint)
    }

    /**
     * The instrumental mark: three dots on a wide baseline. Unplayed dots are
     * faint, the ones the music has passed are lit, which is exactly the cue a
     * streaming lyric view gives during an instrumental break.
     */
    private fun drawUnsungDots(
        canvas: Canvas,
        index: Int,
        left: Float,
        top: Float,
        rowHeight: Float,
        size: Float,
        anim: Float,
        dim: Float
    ) {
        val centreY = top + rowHeight / 2f
        val radius = size * 0.085f
        val gap = radius * 3.4f
        val startX = left + radius * 1.4f
        val span = (lines[index].endMsOrNext() - lines[index].startMs).coerceAtLeast(1L)
        val progress = if (lines[index].isTimed) {
            ((playheadMs - lines[index].startMs).toFloat() / span).coerceIn(0f, 1f)
        } else 0f
        for (dot in 0 until 3) {
            val lit = progress > dot / 3f
            // A slow shimmer on the dot the music is currently on.
            val pulse = if (lit && progress < (dot + 1) / 3f) {
                0.75f + 0.25f * kotlin.math.sin(SystemClock.uptimeMillis() / 320.0).toFloat()
            } else 1f
            val alpha = ((if (lit) 0xB0 else 0x3A) * dim * pulse * (0.6f + 0.4f * anim))
                .roundToInt().coerceIn(0, 255)
            unsungPaint.color = (alpha shl 24) or 0xFFFFFF
            canvas.drawCircle(startX + dot * gap, centreY, radius, unsungPaint)
        }
    }

    /** End of a line, when [LyricLine] does not track one. */
    private fun com.lyricssync.app.lrc.LyricLine.endMsOrNext(): Long {
        val index = lines.indexOfFirst { it === this }
        val nextStart = lines.getOrNull(index + 1)?.startMs ?: return startMs + 12_000L
        return if (nextStart > startMs) nextStart else startMs + 12_000L
    }

    /** First line with a timestamp, if any. */
    private fun firstTimedStart(): Long? =
        lines.firstOrNull { it.isTimed && it.text.isNotBlank() }?.startMs

    /**
     * Show the start cue while the song runs before its first line, and only if
     * that line is still ahead — an intro longer than [CUE_LEAD_MS].
     */
    private fun startCueVisible(): Boolean {
        if (lines.isEmpty()) return false
        val start = firstTimedStart() ?: return false
        if (playheadMs >= start) return false
        return start - playheadMs > CUE_LEAD_MS
    }

    /** "♪ Lyrics start in 0:07" in a small capsule, top-centre. */
    private fun drawStartCue(canvas: Canvas) {
        val start = firstTimedStart() ?: return
        val remaining = ((start - playheadMs) / 1000L).coerceAtLeast(0L)
        val label = "\u266A  Lyrics start in 0:" + remaining.toString().padStart(2, '0')
        idlePaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        idlePaint.textAlign = Paint.Align.CENTER
        idlePaint.textSize = dp(13f)
        idlePaint.color = 0xB3FFFFFF.toInt()
        val textWidth = idlePaint.measureText(label)
        val h = dp(30f)
        val cx = width / 2f
        val top = dp(6f)
        cuePaint.color = 0x1FFFFFFF
        val rect = android.graphics.RectF(cx - textWidth / 2f - dp(14f), top, cx + textWidth / 2f + dp(14f), top + h)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, cuePaint)
        val baseline = rect.centerY() - (idlePaint.ascent() + idlePaint.descent()) / 2f
        canvas.drawText(label, cx, baseline, idlePaint)
        idlePaint.textAlign = Paint.Align.LEFT
        idlePaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private fun drawEmpty(canvas: Canvas) {
        idlePaint.textSize = dp(17f)
        idlePaint.color = 0x80FFFFFF.toInt()
        idlePaint.textAlign = Paint.Align.CENTER
        canvas.drawText("No lyrics yet", width / 2f, height / 2f - dp(6f), idlePaint)
        idlePaint.textSize = dp(14f)
        canvas.drawText("Tap Edit lyrics to paste or write lines", width / 2f, height / 2f + dp(22f), idlePaint)
        idlePaint.textAlign = Paint.Align.LEFT
    }

    // ------------------------------------------------------------------ gutter

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        remeasureRows()
        // A jump requested before the first layout is applied here, otherwise the
        // sheet opened on line 1 and only caught up on the next tick.
        val target = pendingJump
        if (target != null && target in lines.indices && rowTop.size == lines.size) {
            pendingJump = null
            jumpTo(target)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animateLoopCapsule(animate = false)
        if (activeIndex >= 0 || !autoFollow) ensureFrames()
    }

    override fun onDetachedFromWindow() {
        running = false
        lastFrameMs = 0L
        removeCallbacks(tick)
        loopCapsuleAnimator?.cancel()
        loopCapsuleAnimator = null
        loopPulseAnimator?.cancel()
        loopPulseAnimator = null
        loopPulseVisible = false
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            running = false
            lastFrameMs = 0L
            removeCallbacks(tick)
            loopCapsuleAnimator?.cancel()
            loopCapsuleAnimator = null
            loopPulseAnimator?.cancel()
            loopPulseAnimator = null
            loopPulseVisible = false
        } else {
            animateLoopCapsule(animate = false)
            if (clock != null) {
                // Coming back to the screen: resume interpolation immediately rather than
                // waiting for the first tick after the screen was hidden.
                ensureFrames()
            }
        }
    }

    // ----------------------------------------------------------------- wrapping

    /** Greedy word wrap at [maxWidth]; long words are broken rather than clipped. */
    private fun wrap(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isBlank()) return listOf("♪")
        val rows = ArrayList<String>()
        val words = text.split(' ').filter { it.isNotEmpty() }
        var current = StringBuilder()
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) rows.add(current.toString())
                current = StringBuilder(word)
                // A single word wider than the viewport: split on characters.
                while (paint.measureText(current.toString()) > maxWidth && current.length > 1) {
                    var cut = current.length - 1
                    while (cut > 1 && paint.measureText(current.substring(0, cut)) > maxWidth) cut--
                    rows.add(current.substring(0, cut))
                    current = StringBuilder(current.substring(cut))
                }
            }
        }
        if (current.isNotEmpty()) rows.add(current.toString())
        return if (rows.isEmpty()) listOf(text) else rows
    }

    private companion object {
        /** A story card holds at most four lines. */
        const val MAX_QUOTE_LINES = 4

        /**
         * A reported position this far from the drawn playhead is a seek or a fresh
         * screen, not jitter: take it and snap the scroll instead of gliding.
         */
        const val STALE_JUMP_MS = 700L

        /** Words too common to be a hook. */
        val STOPWORDS = setOf(
            "the", "and", "you", "that", "with", "for", "not", "but", "her", "his",
            "she", "him", "was", "were", "are", "have", "has", "had", "this", "all",
            "from", "they", "them", "then", "than", "when", "what", "who", "how",
            "can", "will", "just", "like", "know", "your", "our", "out", "get"
        )

        const val HORIZONTAL_PADDING_DP = 26f

        /** Show the start cue only when the intro is longer than this. */
        const val CUE_LEAD_MS = 4_000L
        const val ROW_GAP_DP = 14f
        const val LINE_SPACING = 1.22f

        /** Per-row low-bouncy focus springs for emphasis and distance styling. */
        const val ROW_STIFFNESS = 190f
        const val ROW_DAMPING = 22f
        const val FOCUS_STIFFNESS = 190f
        const val FOCUS_DAMPING = 21f

        /** Scroll spring: slightly under-damped for a soft focal landing. */
        const val SCROLL_STIFFNESS = 120f
        const val SCROLL_DAMPING = 16.5f

        const val FLING_FRICTION = 3.4f
        const val MAX_FLING = 4200f

        /** Quiet period before the sheet snaps back to the active line. */
        const val RESUME_AFTER_MS = 3200L
    }
}
