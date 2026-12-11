package com.lyricssync.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Picks a floating-card style, showing each one rather than naming it.
 *
 * A list of six names ("Glass", "Ghost", "Letterbox"…) tells you nothing you could
 * choose from — the names are only meaningful once you have seen them. So every row
 * is a *live preview*: the same three lines of a lyric, drawn in that style's panel,
 * border, typeface and line count, at thumbnail size. Tapping applies it immediately
 * to the card running behind the settings screen, because that is the only honest
 * preview.
 *
 * The preview is drawn by the same rules the real card uses ([CardStyle]), not by a
 * screenshot, so a style cannot be added and then be missing from the picker.
 */
object StyleSheetPicker {

    fun show(activity: Activity, current: String, onPick: (String) -> Unit) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Float) = v * density

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xB3000000.toInt())
            alpha = 0f
            isClickable = true
        }
        // Set after construction: the lambda needs the reference it is stored on.
        root.setOnClickListener { dismiss(root) }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.glass(colors.surface, alpha = 0x66, strokeColor = Theme.withAlpha(colors.textPrimary, 0x22), radiusDp = 24f)
            setPadding(0, dp(22f).toInt(), 0, dp(10f).toInt())
            elevation = 24f * density
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f).toInt(), 0, dp(22f).toInt(), dp(6f).toInt())
        }
        header.addView(TextView(activity).apply {
            text = "Floating card style"
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(colors.textPrimary)
        })
        header.addView(TextView(activity).apply {
            text = "Tap any style to apply it to the card — no restart."
            textSize = 13f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4f).toInt(), 0, 0)
        })
        card.addView(header)

        val scroller = ScrollView(activity)
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f).toInt(), 0, dp(14f).toInt(), dp(8f).toInt())
        }
        CardStyle.STYLES.forEach { style ->
            list.addView(row(activity, colors, style, style.key == current, { v -> dp(v) }) {
                onPick(style.key)
                dismiss(root)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8f).toInt() })
        }
        scroller.addView(list)
        card.addView(scroller, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val close = TextView(activity).apply {
            text = "Done"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(colors.accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(14f).toInt(), 0, dp(12f).toInt())
            setOnClickListener { dismiss(root) }
        }
        card.addView(close, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            setMargins(dp(18f).toInt(), 0, dp(18f).toInt(), 0)
        }
        root.addView(card, params)
        card.translationY = dp(30f)

        val content = activity.findViewById<View>(android.R.id.content) as? ViewGroup ?: return
        content.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.animate().alpha(1f).setDuration(170L).start()
        card.animate().translationY(0f).setDuration(320L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
    }

    private fun dismiss(root: View) {
        root.animate().alpha(0f).setDuration(140L).withEndAction {
            (root.parent as? ViewGroup)?.removeView(root)
        }.start()
    }

    // ------------------------------------------------------------------ row

    private fun row(
        activity: Activity,
        colors: Theme.Colors,
        style: CardStyle.Style,
        selected: Boolean,
        dp: (Float) -> Float,
        onPick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (selected) {
                Theme.rounded(Theme.withAlpha(colors.accent, 0x22), dp(18f), Theme.withAlpha(colors.accent, 0x99))
            } else {
                Theme.rounded(Theme.withAlpha(colors.textPrimary, 0x0E), dp(18f), Theme.withAlpha(colors.textPrimary, 0x14))
            }
            setPadding(dp(10f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(10f).toInt())
            isClickable = true
            setOnClickListener { onPick() }
        }
        Theme.pressable(row, 0.985f)

        row.addView(
            Preview(activity, style, colors),
            LinearLayout.LayoutParams(dp(96f).toInt(), dp(56f).toInt())
        )

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f).toInt(), 0, 0, 0)
        }
        column.addView(TextView(activity).apply {
            text = style.label
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) colors.accent else colors.textPrimary)
        })
        column.addView(TextView(activity).apply {
            text = style.summary
            textSize = 12f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(3f).toInt(), 0, 0)
        })
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (selected) {
            row.addView(TextView(activity).apply {
                text = "✓"
                textSize = 17f
                setTextColor(colors.accent)
                setPadding(dp(6f).toInt(), 0, 0, 0)
            })
        }
        return row
    }

    /**
     * Tiny card, drawn with the style's own numbers.
     *
     * It paints the same three layers the real shell does — fill, border, lyric — so
     * what you see is the rule, not an impression of it.
     */
    private class Preview(context: Context, private val style: CardStyle.Style, private val colors: Theme.Colors) : View(context) {

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val lyric = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val density = resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val radius = if (style.key == "LETTERBOX") 7f * density else 14f * density
            path.reset()
            path.addRoundRect(1f, 1f, w - 1f, h - 1f, radius, radius, Path.Direction.CW)

            // A page behind the preview, so a translucent style reads as translucent
            // rather than as a flat grey rectangle.
            canvas.drawColor(0xFF0E1218.toInt())
            if (style.fillAlpha > 0) {
                fill.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(
                        withAlpha(0xFF20242C.toInt(), style.fillAlpha),
                        withAlpha(0xFF12151A.toInt(), style.fillAlpha)
                    ),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawPath(path, fill)
                fill.shader = null
            }
            when (style.border) {
                CardStyle.Border.NONE -> Unit
                CardStyle.Border.HAIRLINE -> {
                    border.strokeWidth = density
                    border.color = 0x66FFFFFF
                    canvas.drawPath(path, border)
                }
                CardStyle.Border.FRAME -> {
                    border.strokeWidth = 1.6f * density
                    border.color = Theme.withAlpha(colors.accent, 0xCC)
                    canvas.drawPath(path, border)
                }
                CardStyle.Border.AURORA -> {
                    border.strokeWidth = density
                    border.shader = LinearGradient(
                        0f, 0f, w, h,
                        intArrayOf(
                            Theme.withAlpha(colors.accent, 0xB0),
                            Theme.withAlpha(0xFF7BD8FF.toInt(), 0x66),
                            Theme.withAlpha(colors.accent, 0xB0)
                        ),
                        null, Shader.TileMode.CLAMP
                    )
                    canvas.drawPath(path, border)
                    border.shader = null
                }
            }

            val family = Typeface.create(CardStyle.typefaceName(style.type), Typeface.BOLD)
            lyric.typeface = family
            lyric.color = Color.WHITE
            lyric.textSize = 9f * density
            val left = 8f * density
            val single = style.lines == CardStyle.Lines.SINGLE
            val rows = if (single) listOf("the line being sung") else listOf("before", "the line being sung", "after")
            val baselineStart = h / 2f - ((rows.size - 1) * 6f * density) / 2f + 3f * density
            rows.forEachIndexed { index, value ->
                val active = if (single) true else index == 1
                lyric.typeface = if (active) family else Typeface.create(CardStyle.typefaceName(style.type), Typeface.NORMAL)
                lyric.color = if (active) {
                    if (style.wordFill) Theme.withAlpha(colors.accent, 0xFF) else Color.WHITE
                } else {
                    0x55FFFFFF
                }
                lyric.textSize = (if (active) 9f else 7.5f) * density
                canvas.drawText(value, left, baselineStart + index * 12f * density, lyric)
            }
        }

        private fun withAlpha(color: Int, alpha: Int): Int =
            (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
    }
}
