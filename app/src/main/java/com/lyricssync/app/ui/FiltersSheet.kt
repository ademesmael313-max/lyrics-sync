package com.lyricssync.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The filter card behind the header's filter button — where the grid of pills
 * used to live.
 *
 * The pills took three rows of the screen before the first song, every time the
 * list opened. Filters are reached occasionally, so they now cost one tap and no
 * vertical space: the list starts with music.
 */
object FiltersSheet {

    /** One entry in the card: a label, and whether it is the current view. */
    data class Choice(val label: String, val active: Boolean, val action: () -> Unit)

    /**
     * Shows the card. Each chosen row runs its action and closes; [onAll] is the
     * "All songs" reset at the bottom, always available.
     */
    fun show(activity: Activity, choices: List<Choice>, onAll: () -> Unit) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(16))
            background = Theme.roundedTop(colors.surface, 24f * density, colors.divider)
        }

        column.addView(TextView(activity).apply {
            text = "Filter songs"
            setTextColor(colors.textSecondary)
            textSize = 12f
            letterSpacing = 0.08f
            setPadding(dp(16), dp(8), dp(16), dp(10))
        })

        val dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
        fun close() {
            activity.window?.decorView?.foreground = null
            runCatching { dialog.dismiss() }
        }

        column.addView(row(activity, colors, label = "All songs", tint = colors.textSecondary) {
            close()
            onAll()
        })

        choices.forEach { choice ->
            column.addView(
                row(activity, colors, choice.label, if (choice.active) colors.accent else colors.textPrimary) {
                    close()
                    choice.action()
                }
            )
        }

        dialog.setOnDismissListener { activity.window?.decorView?.foreground = null }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        dialog.setContentView(column, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        // A faint dim over the list behind the card, then show.
        activity.window?.decorView?.foreground = ColorDrawable(0x66000000)
        dialog.show()
    }

    private fun row(
        activity: Activity,
        colors: Theme.Colors,
        label: String,
        tint: Int,
        onTap: () -> Unit
    ): TextView {
        val density = activity.resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (13 * density).toInt()
        return TextView(activity).apply {
            text = label
            textSize = 15f
            setTextColor(tint)
            setPadding(padH, padV, padH, padV)
            background = Theme.rounded(0x14FFFFFF, 14f * density)
            isClickable = true
            setOnClickListener { onTap() }
        }
    }
}
