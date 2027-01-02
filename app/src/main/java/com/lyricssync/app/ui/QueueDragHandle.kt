package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

/** Six-dot reorder handle with screen-reader move actions. */
class QueueDragHandle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GRAY }

    var onMoveUp: (() -> Boolean)? = null
    var onMoveDown: (() -> Boolean)? = null
    /** Dynamic boundary/lock checks, evaluated when TalkBack builds the node. */
    var canMoveUp: () -> Boolean = { true }
    var canMoveDown: () -> Boolean = { true }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Reorder song"
    }

    fun setDotColor(color: Int) {
        if (dotPaint.color == color) return
        dotPaint.color = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = (48 * density).toInt() + paddingLeft + paddingRight
        val desiredHeight = (40 * density).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(maxOf(desiredWidth, suggestedMinimumWidth), widthMeasureSpec),
            resolveSize(maxOf(desiredHeight, suggestedMinimumHeight), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = 1.65f * density
        val columnGap = 6f * density
        val rowGap = 7f * density
        val centerX = width / 2f
        val centerY = height / 2f
        for (row in 0 until 3) {
            for (column in 0 until 2) {
                canvas.drawCircle(
                    centerX + (column - 0.5f) * columnGap,
                    centerY + (row - 1) * rowGap,
                    radius,
                    dotPaint
                )
            }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.isClickable = true
        info.isFocusable = true
        val upAvailable = onMoveUp != null && canMoveUp()
        val downAvailable = onMoveDown != null && canMoveDown()
        info.isEnabled = isEnabled && (upAvailable || downAvailable)
        if (upAvailable) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_MOVE_UP, "Move up"))
        }
        if (downAvailable) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_MOVE_DOWN, "Move down"))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        ACTION_MOVE_UP -> canMoveUp() && onMoveUp?.invoke() == true
        ACTION_MOVE_DOWN -> canMoveDown() && onMoveDown?.invoke() == true
        else -> super.performAccessibilityAction(action, arguments)
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        const val ACTION_MOVE_UP = 0x00010001
        const val ACTION_MOVE_DOWN = 0x00010002
    }
}
