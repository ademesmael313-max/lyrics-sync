package com.lyricssync.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.lyricssync.app.R
import kotlin.math.roundToInt

/** Compact, touch-friendly in-app volume control for Now Playing. */
class VolumeSheet private constructor(private val activity: Activity) {

    private val colors = Theme.colors(activity)
    private val density = activity.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private var level = 1f
    private var onChange: ((Float) -> Unit)? = null
    private var onCommit: ((Float) -> Unit)? = null

    fun onLevelChanged(block: (Float) -> Unit) = apply { onChange = block }
    fun onLevelCommitted(block: (Float) -> Unit) = apply { onCommit = block }

    fun show() {
        val scrim = FrameLayout(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            alpha = 0f
            setOnClickListener { /* outside touch is handled by the dialog */ }
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = Theme.rounded(colors.surface, dp(26).toFloat(), colors.divider)
            setPadding(dp(20), dp(12), dp(20), dp(20))
            elevation = dp(18).toFloat()
            alpha = 0f
            translationY = dp(20).toFloat()
            setOnClickListener { /* consume taps so they do not dismiss the sheet */ }
        }

        val handle = View(activity).apply {
            background = Theme.rounded(Theme.withAlpha(colors.textSecondary, 0x99), dp(999).toFloat())
        }
        card.addView(handle, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(18)
        })

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val speaker = ImageView(activity).apply {
            setImageResource(R.drawable.ic_volume)
            setColorFilter(if (level <= 0.001f) colors.textSecondary else colors.accent)
            contentDescription = "Player volume"
        }
        header.addView(speaker, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            marginEnd = dp(12)
        })
        val labels = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(TextView(activity).apply {
            text = "Player volume"
            textSize = 17f
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            setTextColor(colors.textPrimary)
        })
        labels.addView(TextView(activity).apply {
            text = "Separate from your phone volume"
            textSize = 12f
            setTextColor(colors.textSecondary)
        })
        header.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val percent = TextView(activity).apply {
            text = "${(level * 100).roundToInt()}%"
            textSize = 20f
            typeface = android.graphics.Typeface.create("sans-serif-medium", 0)
            setTextColor(colors.textPrimary)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            minWidth = dp(54)
        }
        header.addView(percent)
        card.addView(header)

        val controls = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        var lastNonZero = (level * 100).roundToInt().takeIf { it > 0 } ?: 70
        val slider = SeekBar(activity).apply {
            max = 100
            progress = (level * 100).roundToInt().coerceIn(0, 100)
            setSplitTrack(false)
            progressTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(
                Theme.withAlpha(colors.textPrimary, 0x35)
            )
            contentDescription = "Player volume level"
        }
        val mute = ImageView(activity).apply {
            setImageResource(R.drawable.ic_volume)
            setColorFilter(if (level <= 0.001f) colors.textSecondary else colors.accent)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = if (level <= 0.001f) "Restore player volume" else "Mute player"
            isClickable = true
            isFocusable = true
        }
        controls.addView(slider, LinearLayout.LayoutParams(0, dp(48), 1f))
        controls.addView(mute, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginStart = dp(8)
        })
        card.addView(controls)

        fun publish(progress: Int, commit: Boolean) {
            val value = progress.coerceIn(0, 100) / 100f
            level = value
            percent.text = "$progress%"
            val audible = progress > 0
            speaker.setColorFilter(if (audible) colors.accent else colors.textSecondary)
            mute.setColorFilter(if (audible) colors.accent else colors.textSecondary)
            mute.contentDescription = if (audible) "Mute player" else "Restore player volume"
            onChange?.invoke(value)
            if (commit) onCommit?.invoke(value)
        }

        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) publish(progress, false)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (bar.progress > 0) lastNonZero = bar.progress
                publish(bar.progress, true)
            }
        })
        mute.setOnClickListener {
            if (slider.progress > 0) lastNonZero = slider.progress
            val next = if (slider.progress == 0) lastNonZero else 0
            slider.progress = next
            publish(next, true)
            Motion.pop(it, 0.92f)
        }

        scrim.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(16)
            rightMargin = dp(16)
            bottomMargin = dp(20)
        })

        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(scrim)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            setCanceledOnTouchOutside(true)
            setOnShowListener {
                scrim.animate().alpha(1f).setDuration(150L).start()
                card.animate().alpha(1f).translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                    .start()
            }
        }
        scrim.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    companion object {
        /** Opens the control at [level]; callbacks fire live and on release. */
        fun show(
            activity: Activity,
            level: Float,
            onChanged: (Float) -> Unit,
            onCommitted: (Float) -> Unit
        ) {
            VolumeSheet(activity)
                .also { it.level = level.coerceIn(0f, 1f) }
                .onLevelChanged(onChanged)
                .onLevelCommitted(onCommitted)
                .show()
        }
    }
}
