package com.lyricssync.app.ui

import android.content.Context
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.math.abs

/**
 * A floating section label that rides the top of a [ListView].
 *
 * Two pieces of behaviour, both absent from a plain list:
 *
 *  - **Sticky.** The label always names the section you are inside. When the next
 *    section's row reaches the top the label slides up and out while the incoming
 *    one slides in from below — it swaps rather than blinking.
 *  - **Consumed.** It behaves like the header of whatever row is at the top: the
 *    half-scrolled *next* header is what you see, so a section change is legible
 *    mid-drag, not just on release.
 *
 * The label itself is a single [TextView] that is re-pointed at the current
 * section, so a list with twenty sections still only owns one view.
 */
class SectionStickyHeader @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** Section headings, in the order they appear in the list. */
    private var sections: List<Pair<String, Int>> = emptyList()

    private val label: TextView = TextView(context).apply {
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textSize = 13f
        gravity = Gravity.BOTTOM or Gravity.START
        setPadding(dp(20), dp(8), dp(20), dp(7))
        isClickable = false
    }

    private val incoming: TextView = TextView(context).apply {
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        textSize = 13f
        gravity = Gravity.BOTTOM or Gravity.START
        setPadding(dp(20), dp(8), dp(20), dp(7))
        isClickable = false
        visibility = GONE
    }

    private var textColor: Int = 0xFF7C5CFF.toInt()
    private var backdrop: Int = 0x00000000

    /** Height of the label; the list gets this as top padding so nothing hides. */
    val headerHeight: Int get() = dp(34)

    /** Name currently pinned, so callers can avoid re-running work per frame. */
    var currentSection: String? = null
        private set

    fun bind(sections: List<Pair<String, Int>>, textColor: Int, backdrop: Int) {
        this.sections = sections
        this.textColor = textColor
        this.backdrop = backdrop
        label.setTextColor(textColor)
        incoming.setTextColor(textColor)
        setBackgroundColor(backdrop)
        currentSection = null
        visibility = if (sections.isEmpty()) GONE else VISIBLE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    init {
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(incoming, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // The two labels live inside this frame; clip so a sliding label cannot
        // draw over the row beneath it.
        clipChildren = true
        clipToPadding = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = false
        }
    }

    /** Matches `fitSystemWindows` behaviour of the activity's root. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(headerHeight, MeasureSpec.EXACTLY)
        )
    }

    /**
     * Recomputes the pinned section from the list's scroll state. Called from the
     * list's scroll listener and once after every re-render.
     */
    fun sync(list: ListView) {
        if (sections.isEmpty()) return
        val first = list.firstVisiblePosition
        val childCount = list.childCount
        if (childCount == 0) return

        // The section whose heading is at or above the first visible row.
        var index = 0
        sections.forEachIndexed { i, (_, position) ->
            if (position <= first) index = i
        }
        val (name, position) = sections[index]

        // While the real heading is still visible below the label, the label would
        // just repeat it — stay hidden.
        val ownChild = list.getChildAt(position - first)
        if (ownChild != null && ownChild.top >= headerHeight) {
            fadeOut()
            return
        }
        fadeIn()

        // If the *next* heading is sliding up into the label's space, push the
        // current label out by exactly the distance the new one has travelled.
        var shift = 0
        val next = sections.getOrNull(index + 1)
        if (next != null) {
            val nextChild = list.getChildAt(next.second - first)
            if (nextChild != null && nextChild.top < headerHeight) {
                shift = nextChild.top - headerHeight
            }
        }
        setLabel(name, shift)
    }

    private fun fadeIn() {
        if (visibility == VISIBLE && alpha > 0.99f) return
        animate().cancel()
        visibility = VISIBLE
        animate().alpha(1f).setDuration(140L).start()
    }

    private fun fadeOut() {
        if (visibility != VISIBLE) return
        animate().cancel()
        animate().alpha(0f).setDuration(120L).withEndAction {
            visibility = GONE
        }.start()
    }

    private fun setLabel(name: String, shift: Int) {
        if (name != currentSection) {
            val forward = (sections.indexOfFirst { it.first == name }) >=
                (sections.indexOfFirst { it.first == (currentSection ?: name) })
            currentSection = name
            // Slide the old label out and the new one in from the opposite edge;
            // never swap text in place, which reads as a flicker.
            if (incoming.visibility != VISIBLE) {
                incoming.text = name
                incoming.setTextColor(textColor)
                incoming.visibility = VISIBLE
                val travel = if (forward) dp(18) else -dp(18)
                incoming.translationY = travel.toFloat()
                incoming.alpha = 0f
                incoming.animate().translationY(0f).alpha(1f).setDuration(180L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                    .withEndAction {
                        label.text = name
                        label.translationY = 0f
                        label.alpha = 1f
                        incoming.visibility = GONE
                        incoming.alpha = 1f
                    }
                    .start()
                label.animate()
                    .translationY(if (forward) -dp(18).toFloat() else dp(18).toFloat())
                    .alpha(0f)
                    .setDuration(160L)
                    .start()
            }
        }
        // The push-up that happens while the next section arrives.
        if (incoming.visibility != VISIBLE) {
            label.translationY = shift.toFloat()
        }
    }
}
