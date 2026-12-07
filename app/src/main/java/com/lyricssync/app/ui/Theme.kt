package com.lyricssync.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.WindowInsetsController
import android.widget.TextView
import com.lyricssync.app.R
import com.lyricssync.app.storage.Prefs

/**
 * Applies the chosen theme at runtime (dark / black / light) and recolours the
 * accent-dependent views. Everything is done by walking the view tree, which is
 * cheap for these small screens and avoids animations on Activity recreate.
 */
object Theme {

    data class Colors(
        val background: Int,
        val surface: Int,
        val surfaceAlt: Int,
        val accent: Int,
        val accentDim: Int,
        val accentAlt: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val divider: Int,
        val isLight: Boolean
    )

    fun colors(context: Context): Colors {
        val prefs = Prefs(context)
        val accent = accentColor(prefs.accent)
        return when (prefs.themeMode) {
            1 -> Colors(
                background = Color.parseColor("#000000"),
                surface = Color.parseColor("#0B0B0D"),
                surfaceAlt = Color.parseColor("#16161A"),
                accent = accent,
                accentDim = withAlpha(accent, 0x33),
                accentAlt = Color.parseColor("#4ADEC0"),
                textPrimary = Color.parseColor("#F2F4F8"),
                textSecondary = Color.parseColor("#98A0AE"),
                divider = withAlpha(Color.WHITE, 0x18),
                isLight = false
            )
            2 -> Colors(
                background = Color.parseColor("#F4F5F8"),
                surface = Color.parseColor("#FFFFFF"),
                surfaceAlt = Color.parseColor("#ECEEF3"),
                accent = darken(accent, 0.12f),
                accentDim = withAlpha(accent, 0x24),
                accentAlt = Color.parseColor("#0F9E86"),
                textPrimary = Color.parseColor("#12161D"),
                textSecondary = Color.parseColor("#5B6472"),
                divider = withAlpha(Color.BLACK, 0x14),
                isLight = true
            )
            else -> Colors(
                background = Color.parseColor("#0B0F14"),
                surface = Color.parseColor("#141A22"),
                surfaceAlt = Color.parseColor("#1B2431"),
                accent = accent,
                accentDim = withAlpha(accent, 0x33),
                accentAlt = Color.parseColor("#4ADEC0"),
                textPrimary = Color.parseColor("#EDF1F7"),
                textSecondary = Color.parseColor("#9AA5B6"),
                divider = withAlpha(Color.WHITE, 0x22),
                isLight = false
            )
        }
    }

    fun accentColor(index: Int): Int = when (index) {
        1 -> Color.parseColor("#4ADEC0")
        2 -> Color.parseColor("#F6B93B")
        3 -> Color.parseColor("#A98BFF")
        else -> Color.parseColor("#FF5C8A")
    }

    /** Repaints the chrome: background, status bar and the standard containers. */
    fun apply(activity: Activity) {
        val colors = colors(activity)
        activity.window?.apply {
            statusBarColor = colors.background
            navigationBarColor = colors.background
            decorView.setBackgroundColor(colors.background)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                insetsController?.setSystemBarsAppearance(
                    if (colors.isLight) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    else 0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                )
            } else {
                @Suppress("DEPRECATION")
                decorView.systemUiVisibility =
                    if (colors.isLight) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
            }
        }
        val root = activity.findViewById<View>(android.R.id.content)
        root?.setBackgroundColor(colors.background)
        tint(root ?: return, colors)
        val title = activity.findViewById<TextView>(R.id.screenTitle)
        title?.setTextColor(colors.textPrimary)
    }

    /** Recolours standard containers by id/tag so layouts stay declarative. */
    private fun tint(view: View, colors: Colors) {
        when (view.id) {
            R.id.bottomBar, R.id.miniPlayer -> view.background = rounded(colors.surface, 0f)
            R.id.bottomBar -> view.background = rounded(colors.surface, 0f)
        }
        when (view.tag) {
            "card" -> view.background = rounded(colors.surface, dp(view, 20f), colors.divider)
            "accent-dim" -> view.background = rounded(colors.accentDim, dp(view, 999f))
            "accent" -> view.background = rounded(colors.accent, dp(view, 14f))
            "ghost" -> view.background = rounded(colors.surfaceAlt, dp(view, 12f), colors.divider)
            "input" -> view.background = rounded(colors.surfaceAlt, dp(view, 14f), colors.divider)
            "pill" -> view.background = rounded(colors.surfaceAlt, dp(view, 999f))
        }
        if (view is TextView && view.tag == "accent-text") view.setTextColor(colors.accent)
        if (view is TextView && view.tag == "secondary") view.setTextColor(colors.textSecondary)
        if (view is TextView && view.tag == "primary") view.setTextColor(colors.textPrimary)
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) tint(view.getChildAt(index), colors)
        }
    }

    fun rounded(color: Int, radius: Float, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (strokeColor != null) setStroke(1, strokeColor)
        }

    fun gradient(top: Int, bottom: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))

    private fun dp(view: View, value: Float): Float =
        value * view.resources.displayMetrics.density

    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    fun darken(color: Int, factor: Float): Int {
        val r = ((color shr 16) and 0xFF) * (1 - factor)
        val g = ((color shr 8) and 0xFF) * (1 - factor)
        val b = (color and 0xFF) * (1 - factor)
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }
}
