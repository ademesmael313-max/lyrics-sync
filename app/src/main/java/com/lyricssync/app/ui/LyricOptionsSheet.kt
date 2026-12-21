package com.lyricssync.app.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.R
import com.lyricssync.app.storage.Prefs

/**
 * The "A" sheet of the lyric screen: word-by-word highlight, font size,
 * background wash and a few shortcuts - laid out like the Musixmatch options
 * panel, but using this app's own palette.
 */
object LyricOptionsSheet {

    /** Background presets: id, label, colour pair. 0 = follow the cover art. */
    data class Backdrop(val id: Int, val label: String, val top: Int, val bottom: Int)

    val BACKDROPS = listOf(
        Backdrop(0, "Artwork", 0, 0),
        Backdrop(1, "Charcoal", Color.parseColor("#171A1F"), Color.parseColor("#0D0F12")),
        Backdrop(2, "Indigo", Color.parseColor("#1B1B3A"), Color.parseColor("#111128")),
        Backdrop(3, "Plum", Color.parseColor("#2A1030"), Color.parseColor("#150818")),
        Backdrop(4, "Ocean", Color.parseColor("#0F2330"), Color.parseColor("#08141B"))
    )

    fun backdrop(prefs: Prefs): Backdrop =
        BACKDROPS.getOrElse(prefs.lyricBackground) { BACKDROPS[0] }

    /** Gradient for the lyric screen: null means "keep the artwork wash". */
    fun backgroundDrawable(prefs: Prefs): GradientDrawable? {
        val preset = backdrop(prefs)
        if (preset.id == 0) return null
        return Theme.gradient(preset.top, preset.bottom)
    }

    fun show(
        activity: Activity,
        prefs: Prefs,
        onChanged: () -> Unit,
        actions: List<Pair<String, () -> Unit>>
    ) {
        val colors = Theme.colors(activity)
        val content = LayoutInflater.from(activity).inflate(R.layout.sheet_lyric_options, null)
        val wordSwitch = content.findViewById<LiquidToggle>(R.id.lyricWordSwitch)
        val row = content.findViewById<LinearLayout>(R.id.lyricMoreRows)

        // Flat sheet switch, at the top of the sheet: this is the one setting that
        // changes what the screen *is*, not how a detail of it looks.
        val plainSwitch = content.findViewById<LiquidToggle>(R.id.lyricPlainSwitch)
        plainSwitch.setCheckedImmediately(prefs.plainLyrics)
        plainSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.plainLyrics = checked
            onChanged()
        }

        wordSwitch.setCheckedImmediately(prefs.lyricWordByWord)
        wordSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.lyricWordByWord = checked
            onChanged()
        }

        // See-through card: the same three levels the floating card uses.
        val transparencyRow = content.findViewById<LinearLayout>(R.id.lyricTransparencyRow)
        fun paintTransparency() {
            transparencyRow.removeAllViews()
            CardTransparency.LABELS.forEachIndexed { level, label ->
                val pill = Sheets.pill(activity, label, prefs.cardTransparency == level) {
                    prefs.cardTransparency = level
                    paintTransparency()
                    onChanged()
                }
                transparencyRow.addView(pill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (level < CardTransparency.LABELS.lastIndex) marginEnd = Sheets.dp(activity, 8)
                })
            }
        }
        paintTransparency()
        val fadeSwitch = content.findViewById<LiquidToggle>(R.id.lyricAutoFadeSwitch)
        fadeSwitch.setCheckedImmediately(prefs.cardAutoFade)
        fadeSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.cardAutoFade = checked
            onChanged()
        }

        val sizes = listOf(
            R.id.lyricFontSmall to 0,
            R.id.lyricFontNormal to 1,
            R.id.lyricFontLarge to 2
        )
        fun paintSizes() {
            sizes.forEach { (id, step) ->
                val view = content.findViewById<TextView>(id)
                val selected = prefs.lyricFontStep == step
                view.setTextColor(if (selected) colors.accent else colors.textSecondary)
                view.background = Theme.rounded(
                    if (selected) colors.accentDim else Color.TRANSPARENT,
                    Sheets.dp(activity, 10).toFloat()
                )
            }
        }
        paintSizes()
        sizes.forEach { (id, step) ->
            content.findViewById<View>(id).setOnClickListener {
                prefs.lyricFontStep = step
                paintSizes()
                onChanged()
            }
        }

        // Background swatches: 76x104 cards, the selected one outlined.
        val strip = content.findViewById<LinearLayout>(R.id.lyricBackgrounds)
        fun paintSwatches() {
            strip.removeAllViews()
            BACKDROPS.forEach { preset ->
                val card = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END or Gravity.BOTTOM
                    background = if (preset.id == 0) {
                        Theme.rounded(colors.surfaceAlt, Sheets.dp(activity, 16).toFloat(), colors.divider)
                    } else {
                        Theme.gradient(preset.top, preset.bottom).apply {
                            cornerRadius = Sheets.dp(activity, 16).toFloat()
                            if (prefs.lyricBackground == preset.id) setStroke(Sheets.dp(activity, 2), colors.accent)
                            else setStroke(1, colors.divider)
                        }
                    }
                    setPadding(Sheets.dp(activity, 8), Sheets.dp(activity, 8), Sheets.dp(activity, 8), Sheets.dp(activity, 8))
                }
                val label = TextView(activity).apply {
                    text = preset.label
                    textSize = 11f
                    setTextColor(if (preset.id == 0) colors.textSecondary else Color.WHITE)
                }
                card.addView(label)
                if (preset.id == 0) {
                    // First card previews the current cover.
                    val art = ImageView(activity)
                    card.addView(art, LinearLayout.LayoutParams(Sheets.dp(activity, 40), Sheets.dp(activity, 40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = Sheets.dp(activity, 6)
                    })
                }
                val params = LinearLayout.LayoutParams(
                    Sheets.dp(activity, 76),
                    Sheets.dp(activity, 104)
                )
                params.marginEnd = Sheets.dp(activity, 12)
                card.setOnClickListener {
                    prefs.lyricBackground = preset.id
                    paintSwatches()
                    onChanged()
                }
                strip.addView(card, params)
            }
        }
        paintSwatches()

        // Shortcuts, one row each with a chevron like the reference sheet.
        actions.forEach { (label, action) ->
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Sheets.dp(activity, 16), 0, Sheets.dp(activity, 16))
                isClickable = true
                setOnClickListener { action() }
            }
            item.addView(TextView(activity).apply {
                text = label
                textSize = 16f
                setTextColor(colors.textPrimary)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val chevron = ImageView(activity)
            chevron.setImageResource(R.drawable.ic_chevron_down)
            chevron.rotation = -90f
            chevron.setColorFilter(colors.textSecondary)
            item.addView(chevron, LinearLayout.LayoutParams(
                Sheets.dp(activity, 18), Sheets.dp(activity, 18)
            ))
            row.addView(item)
        }

        Sheets.show(activity, content, 0.86f)
    }
}
