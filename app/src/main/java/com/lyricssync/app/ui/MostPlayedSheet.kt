package com.lyricssync.app.ui

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.media.Track
import com.lyricssync.app.stats.ListeningExport
import com.lyricssync.app.stats.PlayLog
import com.lyricssync.app.storage.Prefs

/**
 * Most played, per period — and the export.
 *
 * "Most played" in the app was one lifetime number: a song played twelve times in
 * 2019 outranked the one on repeat this week, forever. This screen asks the dated
 * play log instead, so each period is a separate ranking: the week, the rolling
 * year, *this* calendar year, and the five years the log keeps.
 *
 * A period with no plays is shown as empty rather than with a fallback list — an
 * empty week is a true answer, and quietly showing "all time" instead would be a
 * lie the screen cannot take back.
 */
object MostPlayedSheet {

    fun open(
        activity: Activity,
        library: List<Track>,
        prefs: Prefs,
        onPlay: (List<Track>) -> Unit
    ) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        var period = PlayLog.Period.WEEK

        // Declared before the chip painter that calls it: a local fun has to exist
        // by name before the code that references it.
        lateinit var repaint: () -> Unit

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(12))
            tag = "card"
            background = Theme.roundedTop(colors.surface, dp(24).toFloat())
        }
        root.addView(View(activity).apply {
            background = Theme.rounded(colors.textSecondary, dp(999).toFloat())
            alpha = 0.45f
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        })
        root.addView(TextView(activity).apply {
            text = "Most played"
            setTextColor(colors.textPrimary)
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val caption = TextView(activity).apply {
            setTextColor(colors.textSecondary)
            textSize = 12f
            setPadding(0, dp(3), 0, dp(10))
        }
        root.addView(caption)

        val chips = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(chips, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val scroller = ScrollView(activity)
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroller.addView(body)
        root.addView(scroller, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val byUri = library.associateBy { it.uri }

        fun repaintChips() {
            chips.removeAllViews()
            PlayLog.Period.entries.chunked(2).forEach { entries ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                entries.forEach { entry ->
                    val selected = entry == period
                    val chip = Sheets.pill(activity, entry.label, selected) {
                        period = entry
                        repaintChips()
                        repaint()
                    }.apply {
                        isSingleLine = true
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(8), dp(10), dp(8), dp(10))
                        minHeight = dp(44)
                    }
                    row.addView(chip, LinearLayout.LayoutParams(
                        0, dp(44), 1f
                    ).apply {
                        marginStart = dp(3)
                        marginEnd = dp(3)
                    })
                }
                if (entries.size == 1) {
                    row.addView(View(activity), LinearLayout.LayoutParams(0, dp(44), 1f))
                }
                chips.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) })
            }
        }

        repaint = {
            body.removeAllViews()
            val counts = prefs.playsIn(period)
            val ranked = counts.entries
                .mapNotNull { (uri, plays) -> byUri[uri]?.let { it to plays } }
                .filter { it.second > 0 }
                .sortedWith(compareByDescending<Pair<Track, Int>> { it.second }.thenBy { it.first.title.lowercase() })

            val total = counts.values.sum()
            caption.text = when {
                !prefs.hasPlayHistory ->
                    "No listening history yet. Plays are counted as songs start."
                total == 0 ->
                    "Nothing played in ${period.label.lowercase()}."
                else ->
                    "$total play${if (total == 1) "" else "s"} in ${period.label.lowercase()} · " +
                        "${ranked.size} song${if (ranked.size == 1) "" else "s"}"
            }

            if (ranked.isNotEmpty()) {
                val playAll = TextView(activity).apply {
                    text = "Play these ${ranked.size}"
                    setTextColor(colors.accent)
                    textSize = 13.5f
                    setPadding(0, dp(2), 0, dp(10))
                    setOnClickListener {
                        onPlay(ranked.map { it.first })
                        Sheets.dismiss(activity)
                    }
                }
                body.addView(playAll)
                ranked.take(50).forEachIndexed { index, (track, plays) ->
                    body.addView(row(activity, index + 1, track, plays) { value -> dp(value) })
                }
            }

            // Export lives under the list: it exports everything, not this period.
            body.addView(TextView(activity).apply {
                text = if (prefs.listeningExportFinishedAt > 0L) "Export again" else "Export listening data"
                setTextColor(colors.accent)
                textSize = 14f
                setPadding(0, dp(18), 0, dp(4))
                setOnClickListener { export(activity, library, prefs, this) }
            })
            body.addView(TextView(activity).apply {
                text = "Three CSV files: songs and artists by week, 12 months, this year and " +
                    "five years, plus the dated play log. Opens in any spreadsheet."
                setTextColor(colors.textSecondary)
                textSize = 11.5f
                setPadding(0, 0, 0, dp(16))
            })
        }

        repaintChips()
        repaint.invoke()
        Sheets.show(activity, root, 0.82f)
    }

    private fun row(activity: Activity, rank: Int, track: Track, plays: Int, dp: (Int) -> Int): View {
        val colors = Theme.colors(activity)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(TextView(activity).apply {
            text = rank.toString()
            setTextColor(colors.textSecondary)
            textSize = 12f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(24), LinearLayout.LayoutParams.WRAP_CONTENT))
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(activity).apply {
            text = track.title
            setTextColor(colors.textPrimary)
            textSize = 14.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        titles.addView(TextView(activity).apply {
            text = track.subtitle
            setTextColor(colors.textSecondary)
            textSize = 11.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(activity).apply {
            text = "${plays}×"
            setTextColor(colors.accent)
            textSize = 13f
        })
        return row
    }

    /** Writes the CSVs, then offers them through the share sheet. */
    private fun export(activity: Activity, library: List<Track>, prefs: Prefs, anchor: TextView) {
        anchor.text = "Writing…"
        val result = ListeningExport.write(activity, prefs, library)
        anchor.text = "Export again"
        if (result.files.isEmpty()) {
            android.widget.Toast.makeText(
                activity,
                "Nothing to export yet — play something first",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        ListeningExport.share(activity, result.files)
    }
}
