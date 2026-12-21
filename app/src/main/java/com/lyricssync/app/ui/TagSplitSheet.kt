package com.lyricssync.app.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.media.TagSplit
import com.lyricssync.app.storage.Prefs

/**
 * The sheet that decides what counts as a separator.
 *
 * Each rule shows a **live example of what it does**, using the user's own library
 * where possible: turning on `&` next to a list that currently reads "Simon &
 * Garfunkel" is only meaningful if the sheet also says that turning it on will split
 * that into two artists. So every row carries the before/after, computed by the same
 * [TagSplit] the library uses rather than by a sentence that could drift from it.
 *
 * A sample line at the top shows what the artist field of the song on screen becomes
 * under the current rules, which is the fastest way to see the effect of a change.
 */
object TagSplitSheet {

    fun show(activity: Activity, prefs: Prefs, sampleArtist: String?, onChanged: () -> Unit) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(10))
        }
        root.addView(TextView(activity).apply {
            text = "Split multiple names"
            setTextColor(colors.textPrimary)
            textSize = 21f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        root.addView(TextView(activity).apply {
            text = "One tag can hold several artists or genres. Pick the separators that " +
                "mean \"several\" to you: the wrong one invents artists that do not exist."
            setTextColor(colors.textSecondary)
            textSize = 12.5f
            setPadding(0, dp(4), 0, dp(12))
        })

        val scroller = ScrollView(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroller.addView(list)
        root.addView(scroller, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val sample = TextView(activity).apply {
            setTextColor(colors.accent)
            textSize = 13f
            setPadding(0, dp(6), 0, dp(10))
        }
        root.addView(sample)

        fun rules(): TagSplit.Rules =
            if (!prefs.splitTags) TagSplit.Rules.NONE
            else TagSplit.Rules.fromNames(prefs.tagSeparators)

        fun repaint() {
            val current = rules()
            val demo = sampleArtist?.takeIf { it.isNotBlank() } ?: "A feat. B; C"
            val parts = TagSplit.split(demo, current)
            sample.text = "“$demo” → " + if (parts.isEmpty()) "—" else TagSplit.join(parts, "  ·  ")
        }

        fun buildRows() {
            list.removeAllViews()
            list.addView(row(
                activity, "Split tags at all",
                "Off shows every field exactly as it is tagged",
                prefs.splitTags
            ) { on ->
                prefs.splitTags = on
                buildRows()
                onChanged()
            })
            TagSplit.Separator.entries.forEach { separator ->
                list.addView(separatorRow(activity, separator, prefs) {
                    buildRows()
                    onChanged()
                })
            }
            repaint()
        }

        buildRows()
        Sheets.show(activity, root, 0.8f)
    }

    /** A separator rule, with the before/after it produces. */
    private fun separatorRow(
        activity: Activity,
        separator: TagSplit.Separator,
        prefs: Prefs,
        onChange: () -> Unit
    ): View {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val example = EXAMPLE[separator] ?: ("A ${separator.label} B" to "A · B  /  unchanged")
        val withRule = TagSplit.Rules(prefs.tagSeparators.mapNotNull {
            runCatching { TagSplit.Separator.valueOf(it) }.getOrNull()
        }.toSet() + separator)
        val after = TagSplit.split(example.first, withRule)

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(activity).apply {
            this.text = name(separator)
            setTextColor(colors.textPrimary)
            textSize = 15f
        })
        text.addView(TextView(activity).apply {
            this.text = if (after.size > 1) {
                "“${example.first}” → ${TagSplit.join(after, " · ")}"
            } else {
                "“${example.first}” stays one name"
            }
            setTextColor(if (after.size > 1) colors.accent else colors.textSecondary)
            textSize = 11.5f
            setPadding(0, dp(2), 0, 0)
        })
        top.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = LiquidToggle(activity).apply {
            setCheckedImmediately(separator.name in prefs.tagSeparators && prefs.splitTags)
            isEnabled = prefs.splitTags
            alpha = if (prefs.splitTags) 1f else 0.4f
            setOnCheckedChangeListener { _, checked ->
                val next = prefs.tagSeparators.toMutableSet()
                if (checked) next.add(separator.name) else next.remove(separator.name)
                prefs.tagSeparators = next
                onChange()
            }
        }
        top.addView(toggle)
        row.addView(top)
        // The switch is small; the whole row should toggle it.
        row.setOnClickListener { if (prefs.splitTags) toggle.isChecked = !toggle.isChecked }
        return row
    }

    private fun row(
        activity: Activity,
        title: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): View {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(activity).apply {
            this.text = title
            setTextColor(colors.textPrimary)
            textSize = 15f
        })
        text.addView(TextView(activity).apply {
            this.text = subtitle
            setTextColor(colors.textSecondary)
            textSize = 11.5f
        })
        row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = LiquidToggle(activity).apply {
            setCheckedImmediately(checked)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        row.addView(toggle)
        return row
    }

    private fun name(separator: TagSplit.Separator): String = when (separator) {
        TagSplit.Separator.SEMICOLON -> "Semicolon  ;"
        TagSplit.Separator.SLASH -> "Slash  /"
        TagSplit.Separator.AMPERSAND -> "Ampersand  &"
        TagSplit.Separator.COMMA -> "Comma  ,"
        TagSplit.Separator.FEATURING -> "feat.  /  ft."
        TagSplit.Separator.WITH -> "with"
        TagSplit.Separator.VS -> "vs."
    }

    /**
     * A line that shows both what each rule does and where it must not act.
     * `AC/DC` and `Simon & Garfunkel` are in here on purpose: the sheet has to be
     * honest that some separators break real names.
     */
    private val EXAMPLE = mapOf(
        TagSplit.Separator.SEMICOLON to ("Drake; Rihanna" to ""),
        TagSplit.Separator.SLASH to ("Pop/Rock, or AC/DC" to ""),
        TagSplit.Separator.AMPERSAND to ("Simon & Garfunkel" to ""),
        TagSplit.Separator.COMMA to ("Tyler, The Creator" to ""),
        TagSplit.Separator.FEATURING to ("Drake feat. Rihanna" to ""),
        TagSplit.Separator.WITH to ("A with B" to ""),
        TagSplit.Separator.VS to ("A vs. B" to "")
    )
}
