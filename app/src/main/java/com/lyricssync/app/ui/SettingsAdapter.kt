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
                view.setOnClickListener {
                    val next = !toggle.isChecked
                    toggle.isChecked = next
                    row.onChange(next)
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
}
