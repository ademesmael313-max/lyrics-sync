package com.lyricssync.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.R

/**
 * The music-library permission, asked as a panel instead of a dialog.
 *
 * Three problems with the platform dialog it replaces:
 *
 *  1. It said "Allow" before telling you what you were allowing. Android's own sheet
 *     arrives on top of it a moment later, so the two read as one confusing thing.
 *  2. It was a one-shot on launch. Dismiss it and the only way back was Settings,
 *     which is not discoverable from "Scan library does nothing".
 *  3. The second refusal is *permanent* — the system stops showing its sheet after
 *     two denials — and the old dialog kept offering "Allow", which then did nothing
 *     at all. That is the bug behind "it never asks again".
 *
 * So this panel: a rising card that explains what the permission is for before the
 * system sheet appears, stays reachable from every place that needs the library, and
 * turns itself into an "open App settings" panel once Android will no longer ask.
 *
 * No custom font, no bitmap: the artwork is a small concentric-rings drawing so the
 * panel needs no asset and scales with the theme accent.
 */
object PermissionSheet {

    /**
     * @param permanent true when the system will no longer show its own sheet, so
     *   the only honest action is the app's settings page.
     * @param onAllow invoked for the "Give access" tap; the caller requests.
     */
    fun show(
        activity: Activity,
        permanent: Boolean,
        onAllow: (() -> Unit)? = null,
        onDismissed: (() -> Unit)? = null
    ) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(value: Float) = value * density

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            alpha = 0f
        }

        // The card itself. A vertical stack: art, title, body, the three facts, and
        // one accent button — no second button competing with it.
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Theme.glass(
                colors.surface,
                alpha = 0x55,
                strokeColor = Theme.withAlpha(colors.textPrimary, 0x22),
                radiusDp = 26f
            )
            setPadding(dp(24f).toInt(), dp(28f).toInt(), dp(24f).toInt(), dp(20f).toInt())
            elevation = 24f * density
        }

        card.addView(Artwork(activity, colors.accent), LinearLayout.LayoutParams(dp(76f).toInt(), dp(76f).toInt()))

        card.addView(
            text(activity, "Your music library", 21f, colors.textPrimary, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(18f).toInt(), 0, 0)
            }
        )

        card.addView(
            text(
                activity,
                if (permanent) {
                    "Access is switched off. Android will not ask again on its own — " +
                        "you can turn it on in the app's settings."
                } else {
                    "Lyrics Sync reads the audio files on this device to show your songs, " +
                        "albums and artists. Nothing is uploaded, and the app works offline."
                },
                14f,
                colors.textSecondary
            ).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp(3f), 1f)
                setPadding(0, dp(8f).toInt(), 0, dp(16f).toInt())
            }
        )

        // Three short facts, not a paragraph: what is read, what is not, what happens
        // if you say no. Each is a row so they scan.
        listOf(
            Triple("Reads", "Audio files on this device only", colors.accent),
            Triple("Never sent", "No upload, no account, works offline", colors.accentAlt),
            Triple("Without it", "Demo songs and your imports still play", colors.textSecondary)
        ).forEach { (label, body, tint) ->
            card.addView(factRow(activity, colors, label, body, tint, ::dp))
        }

        // Every exit runs this: the caller uses it to undo a playback hold, so the
        // song comes back whether the panel was answered, dismissed or tapped away.
        val done: () -> Unit = { onDismissed?.invoke() }

        val primary = accentButton(
            activity,
            colors,
            if (permanent) "Open app settings" else "Give access",
            ::dp
        )
        primary.setOnClickListener {
            dismiss(root, done) {
                if (permanent) {
                    // Straight to this app's page: the permission list is a maze and
                    // the user has already been through the system sheet twice.
                    runCatching {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", activity.packageName, null)
                            )
                        )
                    }
                } else {
                    onAllow?.invoke()
                }
            }
        }
        card.addView(primary, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50f).toInt()
        ).apply { topMargin = dp(20f).toInt() })

        val secondary = TextView(activity).apply {
            text = "Not now"
            textSize = 14f
            setTextColor(colors.textSecondary)
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(0, dp(14f).toInt(), 0, dp(2f).toInt())
            background = selectable(activity)
            setOnClickListener { dismiss(root, done) }
        }
        card.addView(secondary, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            setMargins(dp(22f).toInt(), 0, dp(22f).toInt(), 0)
        }
        root.addView(card, cardParams)
        card.translationY = dp(26f)
        // Tapping the scrim is "Not now": a panel this size that traps you until you
        // answer is the behaviour this was written to remove.
        root.setOnClickListener { dismiss(root, done) }

        val content = activity.findViewById<View>(android.R.id.content) as? ViewGroup ?: return
        content.addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        root.animate().alpha(1f).setDuration(180L).start()
        card.animate().translationY(0f).setDuration(320L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
    }

    /** Fades the whole overlay out and removes it. */
    private fun dismiss(root: View, done: () -> Unit = {}, then: () -> Unit = {}) {
        done()
        root.animate().alpha(0f).setDuration(150L).withEndAction {
            (root.parent as? ViewGroup)?.removeView(root)
            then()
        }.start()
    }

    // ----------------------------------------------------------------- pieces

    private fun factRow(
        activity: Activity,
        colors: Theme.Colors,
        label: String,
        body: String,
        tint: Int,
        dp: (Float) -> Float
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp(6f).toInt(), 0, dp(6f).toInt())
        }
        // A small dot instead of an icon font or a drawable: one line, themes cleanly.
        val dot = View(activity).apply {
            background = Theme.circle(Theme.withAlpha(tint, 0x66), dp(3f), Theme.withAlpha(tint, 0xCC))
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(6f).toInt(), dp(6f).toInt()).apply {
            topMargin = dp(7f).toInt()
        })
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f).toInt(), 0, 0, 0)
        }
        column.addView(text(activity, label, 12f, colors.textSecondary, bold = true))
        column.addView(text(activity, body, 13f, colors.textPrimary))
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun accentButton(
        activity: Activity,
        colors: Theme.Colors,
        label: String,
        dp: (Float) -> Float
    ): TextView {
        val button = TextView(activity).apply {
            text = label
            textSize = 15f
            setTextColor(if (colors.isLight) Color.WHITE else Color.parseColor("#0B0F14"))
            gravity = Gravity.CENTER
            isClickable = true
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(25f)
                setColor(colors.accent)
            }
        }
        Theme.pressable(button, 0.97f)
        return button
    }

    private fun text(context: Context, value: String, sizeSp: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        }

    private fun selectable(context: Context): android.graphics.drawable.Drawable =
        context.getDrawable(android.R.drawable.list_selector_background) ?: android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)

    /**
     * The artwork: concentric arcs in the accent colour on a soft radial glow.
     *
     * Drawn rather than shipped as a PNG so it follows the theme accent (there are
     * four) and stays crisp on any density. It reads as "sound waves" without being
     * a music note, which the app already uses in ten other places.
     */
    private class Artwork(context: Context, private val accent: Int) : View(context) {

        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val radius = minOf(w, h) / 2f
            glow.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(Theme.withAlpha(accent, 0x4A), Theme.withAlpha(accent, 0x00)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, glow)
            ring.strokeWidth = radius * 0.055f
            // Five arcs, opening upward like a speaker facing right.
            for (index in 0 until 4) {
                val r = radius * (0.24f + index * 0.16f)
                ring.color = Theme.withAlpha(accent, (0xEE - index * 0x2E).coerceAtLeast(0x50))
                canvas.drawArc(
                    cx - r, cy - r, cx + r, cy + r,
                    -50f, 100f, false, ring
                )
            }
            // The source dot at the centre of the arcs.
            glow.shader = null
            glow.color = accent
            canvas.drawCircle(cx, cy, radius * 0.1f, glow)
        }
    }

    /** True when Android will no longer show its own permission sheet. */
    fun isPermanentDenial(activity: Activity, permission: String): Boolean {
        val activityCompat = activity
        return !activityCompat.shouldShowRequestPermissionRationale(permission) &&
            activityCompat.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}
