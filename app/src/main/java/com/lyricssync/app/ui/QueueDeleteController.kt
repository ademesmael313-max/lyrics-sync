package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageButton
import android.widget.ListView
import com.lyricssync.app.R
import com.lyricssync.app.player.QueueRemoval
import com.lyricssync.app.player.QueueRemovalMath
import kotlin.math.roundToInt

/**
 * Views-only delete-collapse coordinator for [QueueAdapter].
 *
 * A row stays in the adapter while its animator runs. The host is called only
 * after the fold, through QueueAdapter.commitRemoval(), which resolves the
 * occurrence ID again instead of trusting a stale position.
 */
class QueueDeleteController(
    private val activity: Activity,
    private val list: ListView,
    private val adapter: QueueAdapter,
    private val contentHost: View? = null,
    private val resizeContentHost: Boolean = false
) {
    private data class CollapseState(
        val occurrenceId: Long,
        val originalHeight: Int,
        val requestedIndex: Int,
        var elapsedMs: Long,
        var row: View?,
        var animator: ValueAnimator? = null,
        val unfolding: Boolean = false,
        var removeBaseColor: Int? = null,
        var backgroundLayer: LayerDrawable? = null,
        var redOverlay: ColorDrawable? = null,
        var hostAnimated: Boolean = false,
        var lastRowHeight: Int = originalHeight,
        val batchId: Long? = null
    )

    private data class UndoRecord(
        val removal: QueueRemoval,
        val rowHeight: Int
    )

    private val states = LinkedHashMap<Long, CollapseState>()
    private val batchRecords = HashMap<Long, MutableList<UndoRecord>>()
    private var latestUndo: UndoRecord? = null
    private var latestBatchId: Long? = null
    private var activeBatchId: Long? = null
    private var activeBatchCurrentId: Long? = null
    private var nextBatchId = 1L
    private var disposed = false
    private var finishing = false
    private var hostManaged = false
    private var hostReleaseToWrap = false
    private var hostMinimumHeight = 0

    /** Host persistence/playback callback used after an occurrence is restored. */
    var onRestore: ((QueueRemoval) -> Boolean)? = null
    /** Restores the original current row only when a batch undo started empty. */
    var onRestoreCurrent: ((Long) -> Unit)? = null

    val isActive: Boolean get() = states.isNotEmpty()
    val latestRemoval: QueueRemoval?
        get() = latestUndo?.removal
            ?: latestBatchId?.let { batchRecords[it]?.lastOrNull()?.removal }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = finishAllImmediate()
    }

    private val removeRequest: (Int, View?) -> Boolean = { position, row ->
        requestRemoval(position, row)
    }
    private val visualizer: (Long, Int, View) -> Unit = { occurrenceId, _, view ->
        states[occurrenceId]?.let { state ->
            state.row = view
            applyState(state, view)
        }
    }

    init {
        list.addOnAttachStateChangeListener(attachListener)
        adapter.onRemoveRequest = removeRequest
        adapter.rowVisualizer = visualizer
    }

    /** Starts a confirmed multi-row action whose undo restores the whole batch. */
    fun beginRemovalBatch(): Long {
        val id = nextBatchId++
        activeBatchId = id
        activeBatchCurrentId = adapter.currentIndex
            .takeIf { it in 0 until adapter.count }
            ?.let(adapter::getItemId)
        return id
    }

    /** Starts one collapse. A second tap on the same occurrence is consumed. */
    fun requestRemoval(position: Int, row: View? = null): Boolean {
        if (position !in 0 until adapter.count) return false
        return requestRemoval(adapter.getItemId(position), row, position)
    }

    /** ID-based entry point used by row menus and confirmed bulk removal. */
    fun requestRemoval(
        occurrenceId: Long,
        row: View? = null,
        requestedIndex: Int = -1,
        batchId: Long? = null
    ): Boolean {
        if (disposed || finishing) return false
        val position = adapter.occurrenceIds().indexOf(occurrenceId)
        if (position < 0 || adapter.isCollapsing(occurrenceId) || states.containsKey(occurrenceId)) {
            return position >= 0
        }
        // A drag owns the list until its drop finishes. Consume the request rather
        // than falling back to an immediate delete on a stale position.
        if (adapter.isDragging || adapter.rowTransform != null) return true
        if (!adapter.markCollapsing(occurrenceId)) return true

        val candidateRow = row ?: findRow(occurrenceId)
        val targetRow = candidateRow?.takeIf {
            it.getTag(R.id.queueRowId) == occurrenceId
        }
        val measuredHeight = targetRow?.height?.takeIf { it > 0 } ?: 0
        val originalHeight = measuredHeight
        val hostAnimated = measuredHeight > 0 && shouldAnimateHost()
        val state = CollapseState(
            occurrenceId = occurrenceId,
            originalHeight = originalHeight,
            requestedIndex = if (requestedIndex >= 0) requestedIndex else position,
            elapsedMs = 0L,
            row = targetRow,
            hostAnimated = hostAnimated,
            batchId = batchId ?: activeBatchId
        )
        states[occurrenceId] = state
        targetRow?.let { ensureShadow(it) }

        // An off-screen row has no meaningful row animation. Complete that commit
        // immediately instead of inventing a height or animating a recycled view.
        if (!animationsEnabled() || measuredHeight <= 0) {
            finishImmediate(state)
            return true
        }

        // One light haptic at the beginning of the gesture, never per frame.
        targetRow?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val animator = ValueAnimator.ofFloat(0f, QueueRemovalMath.TOTAL_DURATION_MS.toFloat())
        animator.duration = QueueRemovalMath.TOTAL_DURATION_MS
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { animation ->
            if (states[occurrenceId] !== state) return@addUpdateListener
            if (!adapter.hasOccurrence(occurrenceId)) {
                finishImmediate(state)
                return@addUpdateListener
            }
            state.elapsedMs = (animation.animatedValue as Float).toLong()
            state.row?.let { applyState(state, it) }
            list.requestLayout()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            private var finished = false
            override fun onAnimationCancel(animation: Animator) {
                if (finished) return
                finished = true
                finishImmediate(state)
            }
            override fun onAnimationEnd(animation: Animator) {
                if (finished) return
                finished = true
                finishAnimation(state)
            }
        })
        state.animator = animator
        animator.start()
        return true
    }

    /** Restores the latest single removal or confirmed batch in reverse motion. */
    fun undoLatest(): Boolean {
        if (disposed || finishing || states.isNotEmpty()) return false
        val batchId = latestBatchId
        if (batchId != null) {
            val records = batchRecords.remove(batchId).orEmpty()
            latestBatchId = null
            if (records.isEmpty()) return false
            val currentBeforeUndo = adapter.currentIndex
                .takeIf { it in 0 until adapter.count }
                ?.let(adapter::getItemId)
            val originalCurrentId = activeBatchCurrentId?.takeIf { occurrenceId ->
                currentBeforeUndo == null && records.any { it.removal.occurrenceId == occurrenceId }
            }
            val useCommitIndex = records.size > 1
            for (index in records.indices.reversed()) {
                if (startUndo(records[index], useCommitIndex = useCommitIndex)) continue
                // Keep the failed record and all older records for a later retry;
                // records already unfolded are intentionally not restored again.
                batchRecords[batchId] = records.subList(0, index + 1).toMutableList()
                latestBatchId = batchId
                return false
            }
            if (originalCurrentId != null) onRestoreCurrent?.invoke(originalCurrentId)
            activeBatchId = null
            activeBatchCurrentId = null
            return true
        }
        val record = latestUndo ?: return false
        if (!startUndo(record, useCommitIndex = false)) {
            latestUndo = record
            return false
        }
        latestUndo = null
        return true
    }

    private fun startUndo(record: UndoRecord, useCommitIndex: Boolean): Boolean {
        val removal = record.removal.copy(
            restoreIndex = if (useCommitIndex) {
                record.removal.index
            } else {
                QueueRemovalMath.restorationIndex(record.removal, adapter.occurrenceIds())
            }
        )
        val occurrenceId = removal.occurrenceId
        if (adapter.hasOccurrence(occurrenceId)) return false

        val state = CollapseState(
            occurrenceId = occurrenceId,
            originalHeight = record.rowHeight,
            requestedIndex = removal.restoreIndex,
            elapsedMs = QueueRemovalMath.TOTAL_DURATION_MS,
            row = null,
            unfolding = true,
            hostAnimated = shouldAnimateHost(),
            lastRowHeight = 0
        )
        states[occurrenceId] = state
        // The ID is not in the adapter yet. Mark it before restoreRemoval() so
        // the first bind is already in the collapsed visual state.
        if (!adapter.markCollapsing(occurrenceId, requireExisting = false) ||
            !adapter.restoreRemoval(removal, useCommitIndex = useCommitIndex)
        ) {
            states.remove(occurrenceId)
            adapter.unmarkCollapsing(occurrenceId)
            if (states.isEmpty()) releaseHostHeightWhenIdle()
            return false
        }
        state.row = findRow(occurrenceId)
        val accepted = try {
            onRestore?.invoke(removal) != false
        } catch (_: Throwable) {
            false
        }
        if (!accepted) {
            states.remove(occurrenceId)
            adapter.discardRestoredRemoval(removal)
            adapter.unmarkCollapsing(occurrenceId)
            state.row?.let { adapter.resetRowVisuals(it) }
            if (states.isEmpty()) releaseHostHeightWhenIdle()
            return false
        }

        // Off-screen removals committed without a measured height. Their undo is
        // already a complete structural restore; do not fold a zero-height row.
        if (record.rowHeight <= 0 || !animationsEnabled()) {
            finishAnimation(state)
            return true
        }
        val animator = ValueAnimator.ofFloat(
            QueueRemovalMath.TOTAL_DURATION_MS.toFloat(), 0f
        )
        animator.duration = QueueRemovalMath.UNDO_DURATION_MS
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { animation ->
            if (states[occurrenceId] !== state) return@addUpdateListener
            if (!adapter.hasOccurrence(occurrenceId)) {
                finishImmediate(state)
                return@addUpdateListener
            }
            state.elapsedMs = (animation.animatedValue as Float).toLong()
            state.row?.let { applyState(state, it) }
            list.requestLayout()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            private var finished = false
            override fun onAnimationCancel(animation: Animator) {
                if (finished) return
                finished = true
                finishImmediate(state)
            }
            override fun onAnimationEnd(animation: Animator) {
                if (finished) return
                finished = true
                finishAnimation(state)
            }
        })
        state.animator = animator
        animator.start()
        return true
    }

    /** Finishes every pending operation without animation, including teardown. */
    fun finishAllImmediate() {
        if (finishing) return
        finishing = true
        try {
            for (state in states.values.toList()) {
                if (states[state.occurrenceId] !== state) continue
                finishImmediate(state)
            }
            states.clear()
            releaseHostHeightWhenIdle()
            list.requestLayout()
        } finally {
            finishing = false
        }
    }

    fun dispose() {
        if (disposed) return
        finishAllImmediate()
        disposed = true
        list.removeOnAttachStateChangeListener(attachListener)
        if (adapter.onRemoveRequest === removeRequest) adapter.onRemoveRequest = null
        if (adapter.rowVisualizer === visualizer) adapter.rowVisualizer = null
    }

    private fun finishImmediate(state: CollapseState) {
        if (states[state.occurrenceId] !== state) return
        val occurrencePresent = adapter.hasOccurrence(state.occurrenceId)
        states.remove(state.occurrenceId)
        cancelAnimator(state)
        adapter.unmarkCollapsing(state.occurrenceId)
        val committed = if (state.unfolding) true else occurrencePresent && commit(state)
        if (occurrencePresent) {
            finishHost(state, committed)
        } else if (states.isEmpty()) {
            releaseHostHeightWhenIdle()
        }
        state.row?.let { adapter.resetRowVisuals(it) }
        list.requestLayout()
    }

    private fun finishAnimation(state: CollapseState) {
        if (states[state.occurrenceId] !== state) return
        val occurrencePresent = adapter.hasOccurrence(state.occurrenceId)
        states.remove(state.occurrenceId)
        cancelAnimator(state)
        adapter.unmarkCollapsing(state.occurrenceId)
        val committed = if (state.unfolding) true else occurrencePresent && commit(state)
        if (occurrencePresent) {
            finishHost(state, committed)
        } else if (states.isEmpty()) {
            releaseHostHeightWhenIdle()
        }
        state.row?.let { adapter.resetRowVisuals(it) }
        list.requestLayout()
    }

    private fun commit(state: CollapseState): Boolean {
        val removal = adapter.commitRemoval(state.occurrenceId, state.requestedIndex) ?: return false
        val record = UndoRecord(removal = removal, rowHeight = state.originalHeight)
        val batchId = state.batchId
        if (batchId == null) {
            latestUndo = record
            latestBatchId = null
            activeBatchId = null
        } else {
            batchRecords.getOrPut(batchId) { ArrayList() }.add(record)
            latestBatchId = batchId
            latestUndo = null
            if (activeBatchId == batchId && states.values.none { it.batchId == batchId }) {
                activeBatchId = null
            }
        }
        return true
    }

    private fun cancelAnimator(state: CollapseState) {
        val animator = state.animator ?: return
        state.animator = null
        animator.removeAllListeners()
        animator.cancel()
    }

    /** Reapplies the current frame if ListView binds a different row view. */
    private fun applyState(state: CollapseState, view: View) {
        if (view.getTag(R.id.queueRowId) != state.occurrenceId) return
        val fold = QueueRemovalMath.foldProgress(state.elapsedMs)
        val color = QueueRemovalMath.colorProgress(state.elapsedMs)
        val params = view.layoutParams
        if (params != null) {
            val height = QueueRemovalMath.heightAt(state.originalHeight, state.elapsedMs)
            if (params.height != height) {
                params.height = height
                view.layoutParams = params
                view.requestLayout()
            }
        }
        view.alpha = QueueRemovalMath.alphaAt(state.elapsedMs)
        view.findViewById<View>(R.id.queueRowContent)?.let { content ->
            content.pivotY = 0f
            content.scaleY = QueueRemovalMath.scaleAt(state.elapsedMs)
        }
        view.findViewById<ImageButton>(R.id.queueRemove)?.let { remove ->
            if (state.removeBaseColor == null) state.removeBaseColor = readRemoveColor(remove)
            remove.imageTintList = ColorStateList.valueOf(
                blend(state.removeBaseColor ?: Theme.colors(activity).textSecondary, DELETE_RED, color)
            )
        }
        if (state.backgroundLayer == null) {
            val original = view.background ?: ColorDrawable(Color.TRANSPARENT)
            val overlay = ColorDrawable(DELETE_RED)
            state.redOverlay = overlay
            state.backgroundLayer = LayerDrawable(arrayOf(original, overlay))
        }
        state.redOverlay?.alpha = (color * 42f).roundToInt().coerceIn(0, 255)
        view.background = state.backgroundLayer
        view.findViewById<View>(R.id.queueDeleteShadow)?.let { shadow ->
            ensureShadow(view)
            shadow.visibility = if (fold > 0f) View.VISIBLE else View.GONE
            shadow.alpha = fold * 0.72f
        }
        applyHostHeight(state)
    }

    /** Only wrap-content hosts participate; fixed-height sheets stay fixed. */
    private fun shouldAnimateHost(): Boolean {
        val host = contentHost ?: return false
        val wrapsContent = host.layoutParams?.height == ViewGroup.LayoutParams.WRAP_CONTENT
        if (!hostManaged && (wrapsContent || resizeContentHost)) {
            hostManaged = true
            hostReleaseToWrap = wrapsContent
            hostMinimumHeight = (host.height - list.height).coerceAtLeast(0)
        }
        return hostManaged && host.height > 0
    }

    /** Applies only this row's height delta, so simultaneous rows accumulate. */
    private fun applyHostHeight(state: CollapseState) {
        if (!state.hostAnimated) return
        val host = contentHost ?: return
        val newRowHeight = QueueRemovalMath.heightAt(
            state.originalHeight, state.elapsedMs
        )
        val delta = newRowHeight - state.lastRowHeight
        state.lastRowHeight = newRowHeight
        if (delta == 0) return
        val params = host.layoutParams ?: return
        val currentHeight = if (params.height >= 0) params.height else host.height
        val target = (currentHeight + delta).coerceAtLeast(hostMinimumHeight)
        if (params.height == target) return
        params.height = target
        host.layoutParams = params
        host.requestLayout()
    }

    /** Completes an instant removal/undo and releases a managed host when idle. */
    private fun finishHost(state: CollapseState, committed: Boolean = true) {
        if (state.hostAnimated) {
            val host = contentHost
            val targetRowHeight = if (state.unfolding || !committed) state.originalHeight else 0
            val delta = targetRowHeight - state.lastRowHeight
            state.lastRowHeight = targetRowHeight
            if (host != null && delta != 0) {
                val params = host.layoutParams
                if (params != null) {
                    val currentHeight = if (params.height >= 0) params.height else host.height
                    params.height = (currentHeight + delta).coerceAtLeast(hostMinimumHeight)
                    host.layoutParams = params
                    host.requestLayout()
                }
            }
        }
        if (states.isEmpty()) releaseHostHeightWhenIdle()
    }

    private fun releaseHostHeightWhenIdle() {
        if (!hostManaged || states.isNotEmpty()) return
        if (!hostReleaseToWrap) {
            // A resizable fixed-height sheet keeps its newly shrunk height.
            hostManaged = false
            return
        }
        val host = contentHost ?: return
        host.post {
            if (!hostManaged || states.isNotEmpty()) return@post
            val params = host.layoutParams
            if (params != null && params.height != ViewGroup.LayoutParams.WRAP_CONTENT &&
                params.height != ViewGroup.LayoutParams.MATCH_PARENT
            ) {
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
                host.layoutParams = params
                host.requestLayout()
            }
            hostManaged = false
            hostReleaseToWrap = false
        }
    }

    private fun findRow(occurrenceId: Long): View? {
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index) ?: continue
            if (child.getTag(R.id.queueRowId) == occurrenceId) return child
        }
        return null
    }

    private fun ensureShadow(row: View) {
        val shadow = row.findViewById<View>(R.id.queueDeleteShadow) ?: return
        if (shadow.background is GradientDrawable) return
        shadow.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, Color.argb(110, 0, 0, 0))
        )
    }

    private fun readRemoveColor(remove: ImageButton): Int {
        val colors = Theme.colors(activity)
        return remove.imageTintList?.getColorForState(intArrayOf(), colors.textSecondary)
            ?: colors.textSecondary
    }

    private fun blend(from: Int, to: Int, fraction: Float): Int {
        fun channel(shift: Int): Int {
            val start = (from ushr shift) and 0xff
            val end = (to ushr shift) and 0xff
            return (start + (end - start) * fraction).roundToInt().coerceIn(0, 255)
        }
        return Color.rgb(channel(16), channel(8), channel(0))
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

    private companion object {
        val DELETE_RED: Int = Color.rgb(239, 83, 80)
    }
}
