package com.lyricssync.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A floating glass menu, drawn in-app instead of as a platform popup.
 *
 * Two reasons it is not `PopupMenu`: the platform menu cannot be made
 * translucent (it paints an opaque rectangle behind the items), and an in-app
 * card can animate — it fades and scales out of the anchor while the rest of the
 * screen dims behind it.
 */
object GlassMenu {

    /**
     * Shows [entries] as frosted rows anchored near [anchor].
     * Each row is `label to iconRes`, and the callback fires with the row index.
     */
    fun show(
        activity: Activity,
        anchor: View,
        title: String?,
        entries: List<Pair<String, Int>>,
        onPick: (Int) -> Unit
    ) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density

        val scrim = FrameLayout(activity).apply { setBackgroundColor(0x99000000.toInt()) }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = glassPanel(colors, 24f * density)
            setPadding(0, dp(activity, 10), 0, dp(activity, 10))
            elevation = 18f * density
            clipToOutline = false
        }

        if (title != null) {
            panel.addView(TextView(activity).apply {
                text = title
                setTextColor(colors.textSecondary)
                textSize = 11f
                letterSpacing = 0.14f
                isAllCaps = true
                setPadding(dp(activity, 18), dp(activity, 6), dp(activity, 18), dp(activity, 8))
            })
        }

        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(scrim)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.25f)
            }
            setCanceledOnTouchOutside(true)
        }
        entries.forEachIndexed { index, (label, iconRes) ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 20), dp(activity, 12))
                isClickable = true
                background = rippleRow()
            }
            row.addView(ImageView(activity).apply {
                setImageResource(iconRes)
                setColorFilter(colors.textPrimary)
                layoutParams = LinearLayout.LayoutParams(dp(activity, 21), dp(activity, 21))
            })
            row.addView(TextView(activity).apply {
                text = label
                setTextColor(colors.textPrimary)
                textSize = 16.5f
                setPadding(dp(activity, 16), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            panel.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            row.setOnClickListener {
                dismissAnimated(dialog, panel)
                panel.postDelayed({ onPick(index) }, 90L)
            }
            Theme.pressable(row, 0.97f)
        }

        scrim.setOnClickListener { dismissAnimated(dialog, panel) }

        // Place the card relative to the actual button, not at a fixed screen corner.
        // Align the nearest edge with the anchor, then clamp the card into the visible
        // display area. The same geometry is reused below as the animation origin.
        val metrics = activity.resources.displayMetrics
        val width = dp(activity, 236).coerceAtMost(metrics.widthPixels - dp(activity, 32))
        // The panel is put inside a ScrollView. More's menu is the longest in the app
        // (nine rows); anchored under a button near the top on a short screen it used
        // to run off the bottom with no way to reach the last entries - "Close app"
        // and "Help and info" were simply cut away. Capped to two thirds of the
        // screen, so a long menu scrolls while a short one is unaffected.
        val scroller = android.widget.ScrollView(activity).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(panel, FrameLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val margin = dp(activity, 16)
        val gap = dp(activity, 6)

        // Prefer below, but open upward when the clicked control is near the bottom.
        // Keep enough room to make the menu scrollable rather than letting it run off.
        val belowTop = location[1] + anchor.height + gap
        val aboveTop = location[1] - gap
        val openAbove = screenH - belowTop < dp(activity, 280) && aboveTop > dp(activity, 120)
        val estimatedHeight = dp(activity, entries.size * 48 + if (title == null) 20 else 48)
        val top = if (openAbove) {
            (aboveTop - estimatedHeight).coerceAtLeast(margin)
        } else {
            belowTop.coerceAtLeast(margin)
        }
        val availableHeight = if (openAbove) aboveTop - top else screenH - top - margin

        // Anchor horizontally to the button's nearer screen edge, not always END.
        val anchorCenterX = location[0] + anchor.width / 2
        val proposedLeft = if (anchorCenterX > screenW / 2) {
            location[0] + anchor.width - width
        } else {
            location[0]
        }
        val left = proposedLeft.coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        val room = availableHeight.coerceAtLeast(dp(activity, 160))
        scrim.addView(scroller, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            leftMargin = left
            topMargin = top
        })

        scroller.post {
            if (panel.height > room) {
                scroller.layoutParams = (scroller.layoutParams as FrameLayout.LayoutParams)
                    .apply { height = room }
            }
        }

        // The transform's pivot is the exact point in the card beneath the button.
        // So the first frame is visually attached to the control the user tapped.
        val originX = (anchorCenterX - left).coerceIn(0, width).toFloat()
        val originY = if (openAbove) {
            (location[1] - top).coerceIn(0, room).toFloat()
        } else {
            (location[1] + anchor.height - top).coerceIn(0, room).toFloat()
        }
        panel.alpha = 0f
        panel.pivotX = originX
        panel.pivotY = originY
        panel.scaleX = 0.84f
        panel.scaleY = 0.84f
        dialog.show()
        panel.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(220L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.08f))
            .start()
    }

    /** Shrinks and fades the card, then closes the dialog that hosts it. */
    private fun dismissAnimated(dialog: Dialog, panel: View) {
        panel.animate()
            .alpha(0f).scaleX(0.92f).scaleY(0.92f).translationY(-8f)
            .setDuration(130L)
            .withEndAction { runCatching { dialog.dismiss() } }
            .start()
    }

    /** Frosted panel: translucent gradient + hairline highlight, big radius. */
    private fun glassPanel(colors: Theme.Colors, radius: Float) =
        Theme.glass(colors.surface, alpha = 0x3A, strokeColor = Theme.withAlpha(colors.textPrimary, 0x2A), radiusDp = radius / 2.6f)

    /** Rounded row that ripples on press. */
    private fun rippleRow(): android.graphics.drawable.Drawable {
        val ripple = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            ColorDrawable(Color.TRANSPARENT),
            null
        )
        return ripple
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
