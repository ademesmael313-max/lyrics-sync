package com.lyricssync.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * A container that claims one vertical drag out of its children and reports it.
 *
 * Why this exists: the mini player's swipe-up gesture used to be a plain
 * `setOnTouchListener` on the card. An `OnTouchListener` is only consulted when
 * **no child consumed the press**, and the card is almost entirely children — art,
 * title block, play, lyrics and next, all clickable. So every drag that started on
 * anything but the card's 8 dp of padding was swallowed before it began: the sheet
 * "did not swipe". A parent can only steal a gesture in `onInterceptTouchEvent`,
 * which is what this class does.
 *
 * The rule is deliberately conservative:
 *
 *  - A press is claimed only after the finger passes the system touch slop, so
 *    taps and long presses still reach the buttons.
 *  - The drag must be vertically dominant ([HORIZONTAL_TOLERANCE]), so horizontal
 *    flicks keep belonging to whatever is underneath.
 *  - [direction] restricts it to one way, and [canStart] lets the owner veto a
 *    gesture (Now Playing only closes on a downward drag when the page is already
 *    at the top, otherwise the drag belongs to the scroll).
 *
 * Once claimed, children receive a cancel, so no button is left stuck in its
 * pressed state.
 *
 * It extends `LinearLayout` rather than `FrameLayout` so it can stand in for a row:
 * the mini player card is a horizontal row of art, title, and three buttons, and a
 * `FrameLayout` would have stacked all five on top of each other.
 */
class DragLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    companion object {
        /** Either direction is offered to the owner. */
        const val EITHER = 0

        /** Only an upward drag is claimed (the mini player, growing into the screen). */
        const val UP = -1

        /** Only a downward drag is claimed (a full screen collapsing back down). */
        const val DOWN = 1

        /** How much more vertical than horizontal a drag must be. */
        private const val HORIZONTAL_TOLERANCE = 1.3f
    }

    /** Called once, when a gesture is claimed. */
    var onDragStart: (() -> Unit)? = null

    /** Called with the travel in pixels from where the finger went down. */
    var onDrag: ((dy: Float) -> Unit)? = null

    /** Called on finger up or cancel, with the final travel. */
    var onRelease: ((dy: Float) -> Unit)? = null

    /** Which way this container is willing to be dragged. */
    var direction: Int = EITHER

    /**
     * Checked before a gesture may be claimed. Returning false leaves the drag to
     * the children — used to keep a scrolled page scrolling.
     */
    var canStart: (() -> Boolean)? = null

    /**
     * Optional veto by *where* the press began, in raw screen coordinates.
     *
     * Needed because one screen can own two vertical gestures on different parts of
     * itself: Now Playing closes when dragged down from the page, but the same
     * downward drag on the album cover means "previous song". `canStart` alone cannot
     * tell them apart — by the time it runs the finger has already moved, and the
     * press could have started anywhere. This is asked once, on the press.
     */
    var excludeStart: ((x: Float, y: Float) -> Boolean)? = null

    /** True when the current press began in a region that must keep its own gesture. */
    private var startExcluded = false

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var downY = 0f
    private var downX = 0f
    private var claimed = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = ev.rawY
                downX = ev.rawX
                claimed = false
                startExcluded = excludeStart?.invoke(ev.rawX, ev.rawY) == true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = ev.rawY - downY
                val dx = ev.rawX - downX
                if (abs(dy) > touchSlop && abs(dy) > abs(dx) * HORIZONTAL_TOLERANCE) {
                    val allowed = when (direction) {
                        UP -> dy < 0f
                        DOWN -> dy > 0f
                        else -> true
                    }
                    if (allowed && !startExcluded && (canStart?.invoke() ?: true)) {
                        claimed = true
                        onDragStart?.invoke()
                    } else if (!allowed) {
                        // Wrong way: stop reconsidering until the next press, so a
                        // gesture that started as a scroll does not get hijacked mid-way.
                        downY = ev.rawY
                        downX = ev.rawX
                    }
                }
                if (claimed) onDrag?.invoke(dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                claimed = false
            }
        }
        return claimed
    }

    /**
     * After a claim, events bypass `onInterceptTouchEvent` and land here, so the
     * drag has to be tracked again rather than only intercepted once.
     */
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!claimed) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> onDrag?.invoke(ev.rawY - downY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                claimed = false
                onRelease?.invoke(ev.rawY - downY)
            }
        }
        return true
    }
}
