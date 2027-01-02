package com.lyricssync.app.ui

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Small Views-only undo affordance shared by the queue sheet and queue tab. */
class QueueUndoBar(
    context: Context,
    private val onUndo: () -> Boolean
) : LinearLayout(context) {

    private val message = TextView(context)
    private val action = TextView(context)
    private var hideRunnable: Runnable? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        val colors = Theme.colors(context)
        val density = resources.displayMetrics.density
        setPadding((14 * density).toInt(), (8 * density).toInt(),
            (14 * density).toInt(), (8 * density).toInt())
        background = Theme.rounded(colors.surfaceAlt, 12f * density, colors.divider)

        message.apply {
            setTextColor(colors.textPrimary)
            textSize = 12.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        addView(message, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        action.apply {
            text = "UNDO"
            setTextColor(colors.accent)
            textSize = 12f
            setPadding((12 * density).toInt(), (6 * density).toInt(),
                (12 * density).toInt(), (6 * density).toInt())
            contentDescription = "Undo removal"
            setOnClickListener {
                if (onUndo()) hide()
            }
        }
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun show(text: String) {
        message.text = text
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0f
            translationX = 0f
            translationY = 0f
            scaleX = 1f
            scaleY = 1f
            rotation = 0f
            animate().cancel()
            animate().alpha(1f).setDuration(150L).start()
        }
        hideRunnable?.let { removeCallbacks(it) }
        val hide = Runnable { hide() }
        hideRunnable = hide
        postDelayed(hide, UNDO_MS)
    }

    fun hide() {
        hideRunnable?.let { removeCallbacks(it) }
        hideRunnable = null
        animate().cancel()
        alpha = 1f
        visibility = GONE
    }

    fun dispose() {
        hide()
        (parent as? ViewGroup)?.removeView(this)
    }

    private companion object {
        const val UNDO_MS = 4_000L
    }
}
