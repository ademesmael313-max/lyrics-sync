package com.lyricssync.app.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The wrapped chip row under the screen title ("Shuffle all · Recently added ·
 * A → Z · Most played"), drawn as real rounded pills that flow onto a second
 * line instead of being clipped by the list header.
 */
object QuickChips {

    /**
     * Lays [chips] out in rows of at most two, so long labels keep their shape
     * on narrow phones and tablets alike.
     */
    fun row(activity: Activity, chips: List<Pair<String, () -> Unit>>, perRow: Int = 2): View {
        val colors = Theme.colors(activity)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 4), dp(activity, 16), dp(activity, 12))
        }
        chips.chunked(perRow).forEach { line ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
                setPadding(0, dp(activity, 4), 0, 0)
            }
            line.forEach { (label, action) ->
                val pill = TextView(activity).apply {
                    text = label
                    textSize = 13f
                    setTextColor(colors.textPrimary)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
                    background = Theme.rounded(colors.surfaceAlt, 999f, colors.divider)
                    isClickable = true
                    setOnClickListener { action() }
                    Theme.pressable(this, 0.94f)
                }
                val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                params.marginEnd = dp(activity, 8)
                row.addView(pill, params)
            }
            // Keep the grid even when the last line is short.
            if (line.size < perRow) {
                val filler = View(activity)
                val params = LinearLayout.LayoutParams(0, 1, (perRow - line.size).toFloat())
                params.marginEnd = dp(activity, 8)
                row.addView(filler, params)
            }
            column.addView(row)
        }
        return column
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
