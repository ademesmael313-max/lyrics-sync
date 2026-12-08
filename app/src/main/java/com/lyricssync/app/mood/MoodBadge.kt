package com.lyricssync.app.mood

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.ui.Theme

/**
 * The small "Mood detected" badge: a dot, a label, and the mood's colour.
 *
 * It has a **`(Context, AttributeSet)` constructor** because it is inflated from
 * `screen_sync.xml`. A view that is only constructible from code cannot be inflated:
 * `LayoutInflater` throws `InflateException`, and since the player runs in the same
 * process, that took playback down with it. Both constructors are kept, and the
 * XML one honours `android:visibility` through the normal `View` lifecycle.
 */
class MoodBadge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val dot = TextView(context).apply {
        text = "●"
        textSize = 11f
    }

    private val title = TextView(context).apply {
        textSize = 11f
        letterSpacing = 0.06f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(5), dp(12), dp(5))
        addView(dot)
        addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        background = Theme.rounded(0x33FFFFFF, dp(999).toFloat(), 0x22FFFFFF)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun bind(mood: Mood, live: Boolean, energy: Float) {
        val colour = mood.badge
        dot.setTextColor(colour)
        title.text = if (live) "Mood detected · ${mood.label}" else "Mood · ${mood.label}"
        title.setTextColor(colour)
        // The badge itself brightens with the energy, like the glow behind it. Kept
        // clear of 0 so the label stays readable on a quiet passage.
        alpha = 0.72f + 0.28f * energy.coerceIn(0f, 1f)
    }
}
