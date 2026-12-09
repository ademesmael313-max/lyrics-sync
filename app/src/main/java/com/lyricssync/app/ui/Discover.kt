package com.lyricssync.app.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The little pieces the search screen needs, built in code so there is no new
 * layout file per idea:
 *
 *  - [section] a heading with a quiet count on the right;
 *  - [chips] wrapped pills (recent searches, genre shortcuts);
 *  - [artistRow] a horizontal run of round cover tiles for "try one of these";
 *  - [card] a rounded surface the sections sit on.
 *
 * Everything takes its colours from [Theme] at call time, so a theme switch is
 * picked up when the screen is rebuilt.
 */
object Discover {

    fun section(activity: Activity, title: String, subtitle: String? = null): LinearLayout =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val colors = Theme.colors(activity)
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(colors.textPrimary)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(colors.textSecondary)
                    setPadding(dp(activity, 8), 0, 0, 0)
                })
            }
        }

    /**
     * Pills that wrap onto as many lines as they need. [perRow] is ignored on
     * purpose: search phrases have wildly different widths and a fixed grid
     * either clips them or wastes half the screen.
     */
    fun chips(activity: Activity, labels: List<String>, onPick: (String) -> Unit): View {
        val colors = Theme.colors(activity)
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        var row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        val screen = activity.resources.displayMetrics.widthPixels - dp(activity, 40)
        var used = 0
        fun flush() {
            if (row.childCount > 0) column.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) })
            row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
            }
            used = 0
        }
        labels.forEach { label ->
            val pill = TextView(activity).apply {
                text = label
                textSize = 13f
                setTextColor(colors.textPrimary)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(activity, 14), dp(activity, 9), dp(activity, 14), dp(activity, 9))
                background = Theme.rounded(colors.surfaceAlt, 999f, colors.divider)
                isClickable = true
                setOnClickListener {
                    Motion.pop(it, 0.94f)
                    onPick(label)
                }
            }
            val width = (pill.paint.measureText(label) + dp(activity, 30)).toInt()
            if (used > 0 && used + width > screen) flush()
            row.addView(pill, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(activity, 8) })
            used += width + dp(activity, 8)
        }
        flush()
        return column
    }

    /**
     * A horizontal shelf of round cover tiles: one per artist, used as a
     * "start somewhere" row when there is no query yet.
     */
    fun artistRow(
        activity: Activity,
        entries: List<Pair<String, com.lyricssync.app.media.Track>>,
        onPick: (String) -> Unit
    ): View {
        val colors = Theme.colors(activity)
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
        }
        val tile = dp(activity, 74)
        entries.forEachIndexed { index, (name, track) ->
            val column = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setOnClickListener {
                    Motion.pop(it, 0.95f)
                    onPick(name)
                }
            }
            val art = ImageView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(tile, tile)
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Theme.rounded(colors.surfaceAlt, (tile / 2).toFloat())
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
            }
            Artwork.load(activity, track, tile) { bitmap ->
                if (bitmap != null) art.setImageBitmap(bitmap)
            }
            column.addView(art)
            column.addView(TextView(activity).apply {
                text = name
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_HORIZONTAL
                setTextColor(colors.textSecondary)
                setPadding(0, dp(activity, 6), 0, 0)
            }, LinearLayout.LayoutParams(tile + dp(activity, 10), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(column, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(activity, 14) })
            // Cascade in, so the row assembles rather than appearing.
            column.alpha = 0f
            column.translationY = dp(activity, 12).toFloat()
            column.animate().alpha(1f).translationY(0f)
                .setStartDelay(60L + index * 55L)
                .setDuration(280L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                .start()
        }
        return row
    }

    /** A rounded, translucent card to group a section on. */
    fun card(activity: Activity, content: View): View {
        val colors = Theme.colors(activity)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.rounded(Theme.withAlpha(colors.textPrimary, 0x0D), dp(activity, 18).toFloat())
            setPadding(dp(activity, 16), dp(activity, 14), dp(activity, 16), dp(activity, 14))
            addView(content, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
    }

    /** A message block for "no results": a glyph, a line, and a hint. */
    fun emptyState(activity: Activity, glyph: String, title: String, hint: String): View {
        val colors = Theme.colors(activity)
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 24), dp(activity, 44), dp(activity, 24), dp(activity, 24))
            addView(TextView(activity).apply {
                text = glyph
                textSize = 34f
                gravity = Gravity.CENTER
                alpha = 0.35f
                setTextColor(colors.textPrimary)
            })
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(colors.textPrimary)
                setPadding(0, dp(activity, 12), 0, 0)
            })
            addView(TextView(activity).apply {
                text = hint
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(colors.textSecondary)
                setPadding(0, dp(activity, 6), 0, 0)
            })
            alpha = 0f
            animate().alpha(1f).setDuration(240L).start()
        }
    }

    /** Transparent spacer block used to separate sections. */
    fun gap(activity: Activity, heightDp: Int): View = View(activity).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, heightDp))
        background = ColorDrawable(Color.TRANSPARENT)
    }

    fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
