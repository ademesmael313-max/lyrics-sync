package com.lyricssync.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import com.lyricssync.app.R

/**
 * Rows of the Settings screen. One adapter for headers, navigation rows, toggle
 * switches, sliders and plain values keeps the screen declarative: the activity
 * only describes its rows, this class draws them.
 */
sealed class SettingRow {
    /** Small green section title, e.g. "Appearance". */
    data class Section(val title: String) : SettingRow()

    /** Large first row of a category list: icon + label, like Musicolet's. */
    data class Entry(
        val title: String,
        val subtitle: String = "",
        val iconRes: Int = 0,
        val onTap: () -> Unit
    ) : SettingRow()

    /** Row that opens another screen; shows the current value on the right. */
    data class Value(
        val title: String,
        val value: String,
        val subtitle: String = "",
        val onTap: () -> Unit
    ) : SettingRow()

    /** On/off row with a real switch. */
    data class Toggle(
        val title: String,
        val subtitle: String = "",
        val checked: Boolean,
        val onChange: (Boolean) -> Unit
    ) : SettingRow()

    /** 0..[steps] slider with a label on the right, e.g. fade duration. */
    data class Slider(
        val title: String,
        val value: Int,
        val max: Int,
        val label: (Int) -> String,
        val onChange: (Int) -> Unit
    ) : SettingRow()

    /** Wrapped descriptive text (the "About" block). */
    data class Note(val text: String) : SettingRow()

    /** Plain row with no interaction, used for read-only facts. */
    data class Info(val title: String, val subtitle: String = "") : SettingRow()
}

class SettingsAdapter(
    private val rows: List<SettingRow>,
    private val colors: Theme.Colors
) : BaseAdapter() {

    /**
     * Rows already animated in. A settings page is re-rendered on every search
     * keystroke, so without this the list would replay its cascade while you type
     * — the reveal is for arriving on a page, not for filtering one.
     */
    private val revealed = java.util.WeakHashMap<View, Any>()

    /** Clears the memory of what has already cascaded, e.g. when a page opens. */
    fun forgetReveals() = revealed.clear()

    /**
     * Staggers the visible rows in on the next layout pass: each one rises a few
     * dp and fades up, [STEP_MS] after the one above it, capped so a long page
     * still finishes quickly.
     */
    fun revealVisible(list: android.widget.ListView, stepMs: Long = STEP_MS) {
        list.post {
            val count = minOf(list.childCount, MAX_REVEAL_ROWS)
            for (index in 0 until count) {
                val child = list.getChildAt(index) ?: continue
                if (revealed[child] != null) continue
                revealed[child] = child
                val rise = child.resources.displayMetrics.density * 10f
                child.animate().cancel()
                child.alpha = 0f
                child.translationY = rise
                child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(index * stepMs)
                    .setDuration(280L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
                    .start()
            }
        }
    }

    /** True when every visible row has already been revealed once. */
    private fun alreadyRevealed(view: View) = revealed[view] != null

    override fun getCount(): Int = rows.size
    override fun getItem(position: Int): SettingRow = rows[position]
    override fun getItemId(position: Int): Long = position.toLong()
    override fun isEnabled(position: Int): Boolean = when (rows[position]) {
        is SettingRow.Section, is SettingRow.Note, is SettingRow.Info -> false
        else -> true
    }

    override fun getViewTypeCount(): Int = 4
    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is SettingRow.Section -> 0
        is SettingRow.Note -> 1
        else -> 2
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val row = rows[position]
        if (row is SettingRow.Section) return section(row, convertView, parent)
        if (row is SettingRow.Note) return note(row, convertView, parent)
        return item(row, convertView, parent)
    }

    private fun section(row: SettingRow.Section, convert: View?, parent: ViewGroup?): View {
        val view = convert ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_setting_section, parent, false)
        val title = view as TextView
        title.text = row.title
        title.setTextColor(colors.accentAlt)
        return view
    }

    private fun note(row: SettingRow.Note, convert: View?, parent: ViewGroup?): View {
        val view = convert ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_setting_note, parent, false)
        val text = view as TextView
        text.text = row.text
        text.setTextColor(colors.textSecondary)
        return view
    }

    private fun item(row: SettingRow, convert: View?, parent: ViewGroup?): View {
        val view = convert ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_setting, parent, false)
        val icon = view.findViewById<ImageView>(R.id.setIcon)
        val label = view.findViewById<TextView>(R.id.setLabel)
        val subtitle = view.findViewById<TextView>(R.id.setSubtitle)
        val trailing = view.findViewById<TextView>(R.id.setTrailing)
        val toggle = view.findViewById<android.widget.Switch>(R.id.setSwitch)
        val chevron = view.findViewById<ImageView>(R.id.setChevron)

        label.setTextColor(colors.textPrimary)
        subtitle.setTextColor(colors.textSecondary)
        trailing.setTextColor(colors.textSecondary)
        chevron.setColorFilter(colors.textSecondary)
        icon.setColorFilter(colors.textSecondary)

        // Press feedback matches the cards and chips elsewhere on the screen.
        Theme.pressable(view, 0.985f)
        // Reset everything, then show only what this row uses.
        icon.visibility = View.GONE
        subtitle.visibility = View.GONE
        trailing.visibility = View.GONE
        toggle.visibility = View.GONE
        chevron.visibility = View.GONE
        view.isClickable = true
        view.setOnClickListener(null)

        // Recycled rows start at full opacity; the cascade is driven by
        // revealVisible(), not by binding.
        if (!alreadyRevealed(view)) {
            view.alpha = 1f
            view.translationY = 0f
        }

        when (row) {
            is SettingRow.Entry -> {
                label.text = row.title
                if (row.iconRes != 0) {
                    icon.setImageResource(row.iconRes)
                    icon.visibility = View.VISIBLE
                }
                if (row.subtitle.isNotBlank()) {
                    subtitle.text = row.subtitle
                    subtitle.visibility = View.VISIBLE
                }
                chevron.visibility = View.VISIBLE
                view.setOnClickListener { row.onTap() }
            }
            is SettingRow.Value -> {
                label.text = row.title
                trailing.text = row.value
                trailing.visibility = View.VISIBLE
                if (row.subtitle.isNotBlank()) {
                    subtitle.text = row.subtitle
                    subtitle.visibility = View.VISIBLE
                }
                chevron.visibility = View.VISIBLE
                view.setOnClickListener { row.onTap() }
            }
            is SettingRow.Toggle -> {
                label.text = row.title
                if (row.subtitle.isNotBlank()) {
                    subtitle.text = row.subtitle
                    subtitle.visibility = View.VISIBLE
                }
                toggle.isChecked = row.checked
                toggle.visibility = View.VISIBLE
                // A switch on its own only slides its thumb; this makes the whole
                // control answer the tap, so the state change is felt as well as seen.
                toggle.setOnCheckedChangeListener { switch, checked ->
                    switch.animate().cancel()
                    switch.scaleX = 0.9f
                    switch.scaleY = 0.9f
                    switch.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(260L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(3.4f))
                        .start()
                    if (checked == row.checked) return@setOnCheckedChangeListener
                    row.onChange(checked)
                }
                toggle.setOnTouchListener { switch, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        // Squash on touch-down; the spring on the state change
                        // above handles the release. Returning false keeps the
                        // tap, the thumb slide and the tint all working.
                        switch.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
                    }
                    false
                }
                view.setOnClickListener {
                    val next = !toggle.isChecked
                    toggle.isChecked = next
                }
            }
            is SettingRow.Slider -> {
                label.text = row.title
                subtitle.text = row.label(row.value)
                subtitle.setTextColor(colors.accent)
                subtitle.visibility = View.VISIBLE
                // Tap steps the value, long-press resets it - no extra widget to style.
                view.setOnClickListener {
                    val next = if (row.value >= row.max) 0 else (row.value + 1).coerceAtMost(row.max)
                    row.onChange(next)
                    subtitle.text = row.label(next)
                }
                view.setOnLongClickListener {
                    row.onChange(0)
                    subtitle.text = row.label(0)
                    true
                }
            }
            is SettingRow.Info -> {
                label.text = row.title
                view.isClickable = false
                if (row.subtitle.isNotBlank()) {
                    subtitle.text = row.subtitle
                    subtitle.visibility = View.VISIBLE
                }
            }
            else -> Unit
        }
        return view
    }

    private companion object {
        /** Gap between two rows in the arrival cascade. */
        const val STEP_MS = 34L

        /** Rows beyond this share the last delay, so long pages do not crawl. */
        const val MAX_REVEAL_ROWS = 14
    }
}
