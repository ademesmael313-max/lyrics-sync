package com.lyricssync.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import com.lyricssync.app.player.QueueDragMath
import kotlin.math.abs

/**
 * Views-only drag-lift controller for [QueueAdapter].
 *
 * The adapter keeps its original order while the gesture is active. Other rows
 * are translated to open a gap, and the adapter is committed once after the
 * floating copy reaches that gap. This avoids ListView recycling a half-reordered
 * row underneath the finger.
 */
class QueueDragController(
    private val activity: Activity,
    private val list: ListView,
    private val adapter: QueueAdapter,
    private val overlayHost: ViewGroup
) {
    private enum class State { IDLE, DRAGGING, DROPPING }
    private enum class TouchSource { LIST, ROW, HANDLE }

    private val handler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private val listLocation = IntArray(2)
    private val overlayLocation = IntArray(2)
    private val rowLocation = IntArray(2)
    private val rowBounds = FloatArray(2)
    private val rowHeights = HashMap<Int, Float>()
    private val centerProvider: (Int) -> Float = { index -> rowCenter(index) }

    private var state = State.IDLE
    private var disposed = false
    private var generation = 0L
    private var from = -1
    private var target = -1
    private var rowHeight = 1f
    private var copy: ImageView? = null
    private var copyBitmap: Bitmap? = null
    private var overlay: FrameLayout? = null
    private var dropLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var dropTimeout: Runnable? = null
    private var grabOffsetY = 0f
    private var lastRawY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastDownRawY: Float? = null
    private var lastDownPointerId = MotionEvent.INVALID_POINTER_ID
    private var swallowUntilUp = false
    private var touchSource: TouchSource? = null
    private var pendingSource: TouchSource? = null

    private var autoScrollDirection = 0
    private var autoScrollProximity = 0f
    private var autoScrollScheduled = false

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = cancel()
    }

    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            autoScrollScheduled = false
            if (state != State.DRAGGING || autoScrollDirection == 0) return
            val direction = autoScrollDirection
            if (!list.canScrollVertically(direction)) {
                stopAutoScroll()
                return
            }
            val minimum = MIN_AUTO_SCROLL_DP_PER_FRAME * density
            val maximum = MAX_AUTO_SCROLL_DP_PER_FRAME * density
            val distance = (minimum + (maximum - minimum) * autoScrollProximity)
                .toInt().coerceAtLeast(1) * direction
            list.scrollListBy(distance)
            updateDrag(lastRawY)
            if (state == State.DRAGGING && autoScrollDirection == direction) {
                autoScrollScheduled = true
                handler.postDelayed(this, AUTO_SCROLL_FRAME_MS)
            }
        }
    }

    init {
        list.addOnAttachStateChangeListener(attachListener)
        adapter.onHandleTouch = { handle, position, event ->
            handleTouchFromHandle(handle, position, event)
        }
        adapter.onRowTouch = { _, event -> onRowTouch(event) }
        adapter.onRowLongClick = { position, row -> startLongPressDrag(position, row) }
        adapter.onStructureChanged = { cancel() }
    }

    /** True for both dragging and the drop animation, so hosts can block gestures. */
    val isActive: Boolean get() = state != State.IDLE || adapter.isDragging ||
        adapter.rowTransform != null || copy != null || copyBitmap != null || overlay != null

    /** List and row listeners share the same gesture state machine. */
    fun onListTouch(event: MotionEvent): Boolean = onTouch(TouchSource.LIST, event)
    fun onRowTouch(event: MotionEvent): Boolean = onTouch(TouchSource.ROW, event)

    /** Starts a long-press drag using the most recent row/list down event. */
    fun startLongPressDrag(position: Int, row: View): Boolean {
        if (disposed || isActive) return false
        row.getLocationOnScreen(rowLocation)
        // An accessibility long-click has no MotionEvent/release pair. Do not
        // start a floating drag that could only be finished by a later touch.
        val rawY = lastDownRawY ?: return false
        val pointerId = lastDownPointerId.takeIf { it != MotionEvent.INVALID_POINTER_ID } ?: 0
        val started = startDrag(position, row, rawY, pointerId, pendingSource ?: TouchSource.ROW)
        if (!started) {
            pendingSource = null
            touchSource = null
        }
        return started
    }

    /** Starts a drag and keeps the exact vertical grab offset. */
    private fun startDrag(
        position: Int,
        row: View,
        rawY: Float,
        pointerId: Int,
        source: TouchSource
    ): Boolean {
        if (disposed || isActive || position !in 0 until adapter.count ||
            row.width <= 0 || row.height <= 0
        ) return false
        val bitmap = captureRow(row) ?: return false

        rowHeights.clear()
        from = position
        target = position
        rowHeight = row.height.toFloat()
        lastRawY = rawY
        activePointerId = if (pointerId == MotionEvent.INVALID_POINTER_ID) 0 else pointerId
        lastDownRawY = rawY
        lastDownPointerId = activePointerId
        row.getLocationOnScreen(rowLocation)
        grabOffsetY = (rawY - rowLocation[1]).coerceIn(0f, rowHeight)

        val colors = Theme.colors(activity)
        val copyView = ImageView(activity).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
            alpha = 1f
            background = Theme.rounded(colors.surface, CORNER_RADIUS_DP * density, colors.divider)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            elevation = 0f
            translationZ = 0f
            isClickable = false
            isFocusable = false
        }
        val overlayView = FrameLayout(activity).apply {
            isClickable = true
            isFocusable = true
            setOnTouchListener { _, event -> onOverlayTouch(event) }
        }
        overlayView.addView(
            copyView,
            FrameLayout.LayoutParams(row.width, row.height).apply {
                leftMargin = rowLocation[0] - run {
                    overlayHost.getLocationOnScreen(overlayLocation)
                    overlayLocation[0]
                }
            }
        )
        copy = copyView
        copyBitmap = bitmap
        overlay = overlayView
        try {
            overlayHost.addView(
                overlayView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } catch (_: Throwable) {
            cleanupVisuals()
            resetDragFields()
            return false
        }
        overlayView.getLocationOnScreen(overlayLocation)
        (copyView.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            params.leftMargin = rowLocation[0] - overlayLocation[0]
            copyView.layoutParams = params
        }
        copyView.translationY = (rowLocation[1] - overlayLocation[1]).toFloat()
        state = State.DRAGGING
        generation++
        touchSource = source
        pendingSource = null
        swallowUntilUp = false
        list.cancelLongPress()
        row.cancelLongPress()
        // startDrag() rejects a second interaction. Install the transform only
        // after it has marked this drag active; otherwise the new rowTransform
        // itself would look like an already-active interaction and reject us.
        adapter.startDrag(position)
        if (!adapter.isDragging || state != State.DRAGGING) {
            cleanupVisuals()
            state = State.IDLE
            resetDragFields()
            adapter.cancelDrag()
            return false
        }
        adapter.rowTransform = { position, view -> transformBoundRow(position, view) }
        applyRowOffsets(animate = false)
        animateLift()
        // Request on the ListView itself; this also propagates to its ancestors.
        // Calling it only on list.parent would still let ListView steal the move.
        list.requestDisallowInterceptTouchEvent(true)
        list.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        updateAutoScroll(rawY)
        overlayView.post {
            // addView() does not lay out the overlay synchronously. Correct the
            // initial position once its real window bounds are available.
            if (disposed || overlay !== overlayView || state != State.DRAGGING) return@post
            updateOverlayLocation()
            (copyView.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.leftMargin = rowLocation[0] - overlayLocation[0]
                copyView.layoutParams = params
            }
            updateDrag(lastRawY)
        }
        return true
    }

    /**
     * Routes a list/row event without stealing an idle tap. Handle drags stay with
     * the handle; row/list long-press sources may hand off; release is always safe.
     */
    private fun onTouch(source: TouchSource, event: MotionEvent): Boolean {
        if (disposed) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (isActive) {
                swallowUntilUp = true
                return true
            }
            swallowUntilUp = false
            touchSource = null
            pendingSource = source
            lastDownRawY = event.rawY
            lastDownPointerId = event.getPointerId(0)
            return false
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && isActive) {
            cancelFromTouch()
            return true
        }
        if (state == State.IDLE) {
            if (swallowUntilUp) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    swallowUntilUp = false
                }
                return true
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                lastDownRawY = null
                lastDownPointerId = MotionEvent.INVALID_POINTER_ID
                pendingSource = null
                return false
            }
            if (lastDownRawY != null &&
                (event.pointerCount != 1 || event.getPointerId(0) != lastDownPointerId)
            ) {
                lastDownRawY = null
                pendingSource = null
            }
            return false
        }
        if (swallowUntilUp) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                swallowUntilUp = false
            }
            return true
        }
        // A long press may be delivered first to the row and later to the list (or
        // vice versa). Those two sources are interchangeable; a handle drag is not.
        val handleMismatch = (touchSource == TouchSource.HANDLE) != (source == TouchSource.HANDLE)
        if (handleMismatch && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
            return true
        }
        if (touchSource == null) touchSource = source
        return handleEvent(event)
    }

    /** Cancels without committing and restores every visible recycled row. */
    fun cancel() {
        if (disposed) return
        if (!isActive) {
            touchSource = null
            pendingSource = null
            lastDownRawY = null
            lastDownPointerId = MotionEvent.INVALID_POINTER_ID
            return
        }
        // If this cancellation ends the current gesture, consume its remaining
        // events instead of allowing the release to become an accidental row tap.
        swallowUntilUp = true
        generation++
        stopAutoScroll()
        state = State.IDLE
        cleanupVisuals()
        resetDragFields()
        adapter.cancelDrag()
    }

    /** Permanently detaches this controller from its list and adapter. */
    fun dispose() {
        if (disposed) return
        cancel()
        disposed = true
        swallowUntilUp = false
        list.removeOnAttachStateChangeListener(attachListener)
        adapter.onHandleTouch = null
        adapter.onRowTouch = null
        adapter.onRowLongClick = null
        adapter.onStructureChanged = null
        adapter.rowTransform = null
    }

    /** The overlay is above the list; never let it strand a gesture or a new down. */
    private fun onOverlayTouch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isActive) {
            cancelFromTouch()
            return true
        }
        onTouch(touchSource ?: TouchSource.LIST, event)
        return true
    }

    private fun handleTouchFromHandle(
        handle: QueueDragHandle,
        position: Int,
        event: MotionEvent
    ): Boolean {
        if (disposed) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (isActive) {
                swallowUntilUp = true
                return true
            }
            val row = handle.parent as? View ?: return true
            swallowUntilUp = false
            touchSource = null
            pendingSource = TouchSource.HANDLE
            lastDownRawY = event.rawY
            lastDownPointerId = event.getPointerId(0)
            val started = startDrag(
                position,
                row,
                event.rawY,
                event.getPointerId(0),
                TouchSource.HANDLE
            )
            if (!started) {
                pendingSource = null
                touchSource = null
            }
            return true
        }
        onTouch(TouchSource.HANDLE, event)
        // A handle is a deliberate drag affordance, not a row tap.
        return true
    }

    private fun handleEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_MOVE -> {
            if (state != State.DRAGGING) {
                true
            } else {
                if (event.pointerCount != 1 || event.getPointerId(0) != activePointerId) {
                    cancelFromTouch()
                } else {
                    updateDrag(event.rawY)
                    updateAutoScroll(event.rawY)
                }
                true
            }
        }
        MotionEvent.ACTION_UP -> {
            if (state == State.DRAGGING) {
                if (event.pointerCount != 1 || event.getPointerId(0) != activePointerId) {
                    cancelFromTouch()
                } else {
                    drop()
                    touchSource = null
                }
            }
            true
        }
        MotionEvent.ACTION_CANCEL -> {
            if (state != State.IDLE) cancelFromTouch()
            true
        }
        MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
            if (state != State.IDLE) cancelFromTouch()
            true
        }
        else -> state != State.IDLE
    }

    private fun cancelFromTouch() {
        swallowUntilUp = true
        cancel()
    }

    private fun updateDrag(rawY: Float) {
        if (state != State.DRAGGING) return
        val copyView = copy ?: return
        lastRawY = rawY
        updateOverlayLocation()
        list.getLocationOnScreen(listLocation)
        val draggedHeight = copyView.height.takeIf { it > 0 }?.toFloat() ?: rowHeight
        val maximumY = (overlayHeight() - draggedHeight).coerceAtLeast(0f)
        copyView.translationY = (rawY - grabOffsetY - overlayLocation[1]).coerceIn(0f, maximumY)
        val draggedCenter = copyView.translationY + overlayLocation[1] - listLocation[1] +
            draggedHeight / 2f
        val next = QueueDragMath.advanceTarget(target, draggedCenter, adapter.count, centerProvider)
        if (next != target && adapter.dragTo(next)) {
            target = next
            applyRowOffsets(animate = true)
        }
    }

    private fun animateLift() {
        val copyView = copy ?: return
        copyView.animate().cancel()
        if (!animationsEnabled()) {
            copyView.scaleX = LIFT_SCALE
            copyView.scaleY = LIFT_SCALE
            copyView.rotation = LIFT_ROTATION_DEGREES
            copyView.translationZ = SHADOW_Z_DP * density
            return
        }
        copyView.animate()
            .scaleX(LIFT_SCALE)
            .scaleY(LIFT_SCALE)
            .rotation(LIFT_ROTATION_DEGREES)
            .translationZ(SHADOW_Z_DP * density)
            .setDuration(LIFT_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun drop() {
        if (state != State.DRAGGING) return
        if (from !in 0 until adapter.count || target !in 0 until adapter.count) {
            cancel()
            return
        }
        state = State.DROPPING
        stopAutoScroll()
        val copyView = copy ?: run {
            cancel()
            return
        }
        val token = ++generation
        val duration = durationOrZero(DROP_MS)
        val destination = dropCopyY()
        copyView.animate().cancel()
        if (duration == 0L) {
            copyView.translationY = destination
            finishDrop()
            return
        }
        copyView.animate()
            .translationY(destination)
            .scaleX(1f)
            .scaleY(1f)
            .rotation(0f)
            .translationZ(0f)
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (token == generation && state == State.DROPPING) finishDrop()
            }
            .start()
    }

    private fun finishDrop() {
        if (state != State.DROPPING) return
        val token = generation
        // Keep the floating copy and the old visual transforms until ListView has
        // bound the committed order. Resetting first would show the old order for a
        // frame and cause exactly the flicker this interaction is meant to avoid.
        adapter.endDrag(preserveTransform = true)
        if (token != generation || state != State.DROPPING) return
        if (!animationsEnabled()) {
            // There is no drop animation to hide a rebind. Clean up now instead
            // of leaving the floating copy up for the layout fallback timeout.
            revealDroppedRow(token)
            return
        }
        // Rebind visible children now when ListView supports it; the layout listener
        // below covers the case where it defers that work until the next traversal.
        list.invalidateViews()
        if (committedRowsAreVisible()) {
            revealDroppedRow(token)
            return
        }
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (token != generation || state != State.DROPPING) {
                    removeDropLayoutListener()
                    return
                }
                if (!committedRowsAreVisible()) return
                removeDropLayoutListener()
                revealDroppedRow(token)
            }
        }
        dropLayoutListener = listener
        list.viewTreeObserver.addOnGlobalLayoutListener(listener)
        list.requestLayout()
        val timeout = Runnable {
            if (token != generation || state != State.DROPPING) return@Runnable
            list.invalidateViews()
            // The adapter is already committed. This fallback only runs if a host
            // prevents normal layout; never leave a hidden row/overlay stranded.
            revealDroppedRow(token)
        }
        dropTimeout = timeout
        handler.postDelayed(timeout, DROP_REVEAL_TIMEOUT_MS)
    }

    /** True when every visible queue child carries its committed occurrence ID. */
    private fun committedRowsAreVisible(): Boolean {
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index) ?: continue
            val position = adapterPosition(child) ?: continue
            if (child.getTag(com.lyricssync.app.R.id.queueRowId) != adapter.getItemId(position)) return false
        }
        return true
    }

    private fun revealDroppedRow(token: Long) {
        if (token != generation || state != State.DROPPING) return
        removeDropLayoutListener()
        // Invalidate animator callbacks before cleanup cancels the copy animator.
        // Otherwise an end-action could re-enter finishDrop() for the same drop.
        state = State.IDLE
        generation++
        cleanupVisuals()
        resetDragFields()
        list.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun removeDropLayoutListener() {
        val listener = dropLayoutListener ?: return
        dropLayoutListener = null
        try {
            list.viewTreeObserver.removeOnGlobalLayoutListener(listener)
        } catch (_: Throwable) {
            // The view tree may already be gone during activity/sheet teardown.
        }
    }

    private fun removeDropTimeout() {
        dropTimeout?.let { handler.removeCallbacks(it) }
        dropTimeout = null
    }

    private fun dropCopyY(): Float {
        val bounds = rowBounds(target)
        // For a downward move with variable-height rows, the destination is
        // the target row's bottom minus the dragged row's height. For an
        // upward move it is simply the target row's top.
        val targetTop = if (from < target) bounds[1] - rowHeight else bounds[0]
        list.getLocationOnScreen(listLocation)
        updateOverlayLocation()
        val maximumY = (overlayHeight() - rowHeight).coerceAtLeast(0f)
        return (listLocation[1] + targetTop - overlayLocation[1]).coerceIn(0f, maximumY)
    }

    /** Height available to the floating copy, including before its first layout. */
    private fun overlayHeight(): Float {
        val current = overlay
        val height = current?.height?.takeIf { it > 0 }
            ?: overlayHost.height.takeIf { it > 0 }
            ?: current?.layoutParams?.height?.takeIf { it > 0 }
        // Before the first traversal there is no meaningful clamp. Let the
        // finger/track destination through; the posted layout pass will rebind it.
        return height?.toFloat() ?: Float.POSITIVE_INFINITY
    }

    private fun updateOverlayLocation() {
        val current = overlay
        if (current != null) current.getLocationOnScreen(overlayLocation)
        else overlayHost.getLocationOnScreen(overlayLocation)
    }

    private fun transformBoundRow(position: Int, view: View) {
        // endDrag() deliberately keeps the adapter's interaction lock until the
        // overlay is removed. A row rebound during DROPPING is already committed,
        // so it must keep the adapter's normal, reset visuals.
        if (state != State.DRAGGING) return
        view.translationY = offsetFor(position)
        if (position == from) view.alpha = 0f
    }

    private fun applyRowOffsets(animate: Boolean) {
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index) ?: continue
            val position = adapterPosition(child) ?: continue
            val desired = offsetFor(position)
            if (position == from) child.alpha = 0f
            if (!animate || !animationsEnabled()) {
                child.animate().cancel()
                child.translationY = desired
            } else {
                child.animate().cancel()
                if (child.translationY != desired) {
                    child.animate()
                        .translationY(desired)
                        .setDuration(ROW_SHIFT_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
        }
    }

    /** Opens a gap equal to the dragged occurrence's height; other rows may differ. */
    private fun offsetFor(position: Int): Float {
        if (from < 0 || from == target || position == from) return 0f
        return when {
            from < target && position > from && position <= target -> -rowHeight
            from > target && position >= target && position < from -> rowHeight
            else -> 0f
        }
    }

    private fun rowCenter(index: Int): Float {
        val bounds = rowBounds(index)
        return (bounds[0] + bounds[1]) / 2f
    }

    /**
     * Original layout bounds. Visible children provide exact bounds and measured
     * heights; the nearest anchor plus those heights estimates off-screen rows
     * without assuming a fixed height for every item.
     */
    private fun rowBounds(index: Int): FloatArray {
        var anchor: View? = null
        var anchorPosition = -1
        var anchorDistance = Int.MAX_VALUE
        var exactTop: Float? = null
        var exactBottom: Float? = null
        for (childIndex in 0 until list.childCount) {
            val child = list.getChildAt(childIndex) ?: continue
            val position = adapterPosition(child) ?: continue
            if (child.height <= 0) continue
            rowHeights[position] = child.height.toFloat()
            if (position == index) {
                exactTop = child.top.toFloat()
                exactBottom = child.bottom.toFloat()
            }
            val distance = abs(position - index)
            if (distance < anchorDistance) {
                anchor = child
                anchorPosition = position
                anchorDistance = distance
            }
        }
        if (exactTop != null && exactBottom != null) {
            rowBounds[0] = exactTop
            rowBounds[1] = exactBottom
            return rowBounds
        }
        val anchorView = anchor
        if (anchorView != null) {
            val anchorTop = anchorView.top.toFloat()
            val top = if (index >= anchorPosition) {
                anchorTop + estimatedHeight(anchorPosition, index)
            } else {
                anchorTop - estimatedHeight(index, anchorPosition)
            }
            val height = rowHeights[index] ?: estimatedRowHeight()
            rowBounds[0] = top
            rowBounds[1] = top + height
            return rowBounds
        }
        val firstPosition = (list.firstVisiblePosition - list.headerViewsCount).coerceAtLeast(0)
        val firstTop = list.paddingTop.toFloat()
        val top = firstTop + (index - firstPosition) * estimatedRowHeight()
        rowBounds[0] = top
        rowBounds[1] = top + estimatedRowHeight()
        return rowBounds
    }

    private fun estimatedHeight(fromInclusive: Int, untilExclusive: Int): Float {
        val count = untilExclusive - fromInclusive
        if (count <= 0) return 0f
        var measuredHeight = 0f
        var measuredCount = 0
        // Only visible rows have exact heights. Walk that small map rather than
        // every off-screen position when a fast finger crosses hundreds of rows.
        for ((position, height) in rowHeights) {
            if (position >= fromInclusive && position < untilExclusive) {
                measuredHeight += height
                measuredCount++
            }
        }
        val average = estimatedRowHeight()
        return measuredHeight + (count - measuredCount) * average
    }

    private fun estimatedRowHeight(): Float {
        if (rowHeights.isEmpty()) return rowHeight
        var total = 0f
        for (height in rowHeights.values) total += height
        return total / rowHeights.size
    }

    private fun adapterPosition(child: View): Int? {
        val position = list.getPositionForView(child) - list.headerViewsCount
        return position.takeIf { it in 0 until adapter.count }
    }

    private fun updateAutoScroll(rawY: Float) {
        if (state != State.DRAGGING) {
            stopAutoScroll()
            return
        }
        list.getLocationOnScreen(listLocation)
        if (list.height <= 0) {
            stopAutoScroll()
            return
        }
        val localY = rawY - listLocation[1]
        // On a very short list the usual 48 dp edge zones would overlap. Keep
        // them disjoint so a small landscape sheet cannot scroll in both directions.
        val edge = (EDGE_SIZE_DP * density).coerceAtMost(list.height / 2f).coerceAtLeast(1f)
        val direction: Int
        val proximity: Float
        when {
            localY < edge -> {
                direction = -1
                proximity = 1f - localY.coerceIn(0f, edge) / edge
            }
            localY > list.height - edge -> {
                direction = 1
                proximity = 1f - (list.height - localY).coerceIn(0f, edge) / edge
            }
            else -> {
                stopAutoScroll()
                return
            }
        }
        if (!list.canScrollVertically(direction)) {
            stopAutoScroll()
            return
        }
        autoScrollDirection = direction
        autoScrollProximity = proximity
        if (!autoScrollScheduled) {
            autoScrollScheduled = true
            handler.post(autoScrollRunnable)
        }
    }

    private fun stopAutoScroll() {
        autoScrollDirection = 0
        autoScrollProximity = 0f
        autoScrollScheduled = false
        handler.removeCallbacks(autoScrollRunnable)
    }

    private fun cleanupVisuals() {
        removeDropLayoutListener()
        removeDropTimeout()
        copy?.animate()?.cancel()
        overlay?.let { current ->
            try {
                (current.parent as? ViewGroup)?.removeView(current)
            } catch (_: Throwable) {
                // The host may already have removed its children during teardown.
            }
        }
        val bitmap = copyBitmap
        val canRecycle = overlay?.parent == null
        copy?.setImageBitmap(null)
        copy = null
        copyBitmap = null
        overlay = null
        if (canRecycle) bitmap?.let { if (!it.isRecycled) it.recycle() }
        adapter.rowTransform = null
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index) ?: continue
            val rawPosition = list.getPositionForView(child)
            if (rawPosition >= 0 && rawPosition < list.headerViewsCount) continue
            child.animate().cancel()
            child.visibility = View.VISIBLE
            child.isPressed = false
            child.isSelected = false
            child.isActivated = false
            child.alpha = 1f
            child.scaleX = 1f
            child.scaleY = 1f
            child.rotation = 0f
            child.rotationX = 0f
            child.rotationY = 0f
            child.translationX = 0f
            child.translationY = 0f
            child.elevation = 0f
            child.translationZ = 0f
        }
        list.isPressed = false
        list.requestDisallowInterceptTouchEvent(false)
    }

    private fun resetDragFields() {
        stopAutoScroll()
        from = -1
        target = -1
        rowHeight = 1f
        grabOffsetY = 0f
        lastRawY = 0f
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastDownRawY = null
        lastDownPointerId = MotionEvent.INVALID_POINTER_ID
        touchSource = null
        pendingSource = null
        rowHeights.clear()
    }

    private fun captureRow(row: View): Bitmap? {
        val bitmap = runCatching {
            Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null
        return try {
            row.draw(Canvas(bitmap))
            bitmap
        } catch (_: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            null
        }
    }

    private fun animationsEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
    }.getOrDefault(true)

    private fun durationOrZero(duration: Long): Long = if (animationsEnabled()) duration else 0L

    private companion object {
        const val LIFT_MS = 150L
        const val ROW_SHIFT_MS = 200L
        const val DROP_MS = 250L
        const val LIFT_SCALE = 1.03f
        const val LIFT_ROTATION_DEGREES = 2f
        const val SHADOW_Z_DP = 12f
        const val CORNER_RADIUS_DP = 14f
        const val EDGE_SIZE_DP = 48f
        const val MIN_AUTO_SCROLL_DP_PER_FRAME = 2f
        const val MAX_AUTO_SCROLL_DP_PER_FRAME = 18f
        const val AUTO_SCROLL_FRAME_MS = 16L
        const val DROP_REVEAL_TIMEOUT_MS = 500L
    }
}
