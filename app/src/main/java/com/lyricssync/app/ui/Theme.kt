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

    fun colors(context: Context, mode: Int? = null): Colors {
        val prefs = Prefs(context)
        val accent = accentColor(prefs.accent)
        return when (mode ?: prefs.themeMode) {
            // Pure black for AMOLED: the panel, the bars and the list all sit on
            // #000000 so unlit pixels really are off, not a very dark grey.
            1 -> Colors(
                background = Color.parseColor("#000000"),
                surface = Color.parseColor("#000000"),
                surfaceAlt = Color.parseColor("#0D0D10"),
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
    fun apply(activity: Activity, updateSystemBars: Boolean = true) {
        val colors = colors(activity)
        if (updateSystemBars) applySystemBars(activity, colors)
        activity.window?.decorView?.setBackgroundColor(colors.background)
        val root = activity.findViewById<View>(android.R.id.content)
        root?.setBackgroundColor(colors.background)
        // Layout roots used to be painted with the static dark colour, which is
        // why AMOLED mode stayed #0B0F14 instead of pure black. They are painted
        // here now, from the live palette.
        listOf(R.id.playerRoot, R.id.syncRootLayout, R.id.nowPlayingRoot).forEach { id ->
            activity.findViewById<View>(id)?.setBackgroundColor(colors.background)
        }
        tint(root ?: return, colors)
        val title = activity.findViewById<TextView>(R.id.screenTitle)
        title?.setTextColor(colors.textPrimary)
    }

    /** Update only the system bars, used when a wipe is covering the content. */
    fun applySystemBars(activity: Activity) {
        applySystemBars(activity, colors(activity))
    }

    private fun applySystemBars(activity: Activity, colors: Colors) {
        activity.window?.apply {
            statusBarColor = colors.background
            navigationBarColor = colors.background
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val appearanceMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                insetsController?.setSystemBarsAppearance(
                    if (colors.isLight) appearanceMask else 0,
                    appearanceMask
                )
            } else {
                @Suppress("DEPRECATION")
                val lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                decorView.systemUiVisibility = if (colors.isLight) {
                    decorView.systemUiVisibility or lightFlags
                } else {
                    decorView.systemUiVisibility and lightFlags.inv()
                }
            }
        }
    }

    /**
     * Re-applies the theme to a window that is already on screen.
     *
     * `recreate()` rebuilds the current activity, but the ones underneath it — the
     * player list, a now playing screen still in the back stack — would keep the
     * old palette and reappear in the wrong theme on back. Writing the shared
     * preference tells every live activity to repaint itself instead.
     */
    fun notifyChanged(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong("theme_revision", System.currentTimeMillis()).apply()
    }

    private const val PREFS = "lyrics_sync"

    /**
     * Repaints an activity whenever the theme revision changes, so a switch made
     * in Settings reaches screens that are already open — including the ones
     * sitting under Settings in the back stack.
     */
    fun watch(activity: Activity, shouldRepaint: () -> Boolean = { true }) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "theme_revision") {
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed || !shouldRepaint()) {
                        return@runOnUiThread
                    }
                    try {
                        repaint(activity)
                    } catch (_: Throwable) {
                        // The window may have been torn down between the check and repaint.
                    }
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // Keep the listener alive for the activity's lifetime; SharedPreferences
        // only holds it weakly, which would let it be collected mid-session.
        watchers[activity] = listener
    }

    private val watchers = java.util.WeakHashMap<Activity, android.content.SharedPreferences.OnSharedPreferenceChangeListener>()

    /** Repaints an already-open screen with the current palette. */
    fun repaint(activity: Activity, updateSystemBars: Boolean = true) {
        val colors = colors(activity)
        apply(activity, updateSystemBars)
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        tint(root, colors)
        recolorText(root, colors)
    }

    /**
     * The declarative ids do not cover every label (titles in a list header, the
     * mini player, the clocks), so anything explicitly coloured by a screen is
     * re-derived here. Views that set their colour from a palette — album art,
     * artwork washes — are left alone.
     */
    private fun recolorText(view: View, colors: Colors) {
        when {
            view is android.widget.TextView && view.id == R.id.screenSubtitle ->
                view.setTextColor(colors.textSecondary)
            view is android.widget.TextView && view.id == R.id.setTitle ->
                view.setTextColor(colors.textPrimary)
            view is android.widget.EditText && view.id == R.id.setFilter -> {
                view.setTextColor(colors.textPrimary)
                view.setHintTextColor(colors.textSecondary)
            }
            view is android.widget.ImageButton &&
                (view.id == R.id.setBack || view.id == R.id.setSearch || view.id == R.id.setClose) ->
                view.setColorFilter(colors.textPrimary)
            view is LiquidHeartView -> view.setOutlineColor(colors.textPrimary)
            view.id == R.id.miniPlayer -> repaintMini(view, colors)
            view is android.view.ViewGroup -> {
                for (index in 0 until view.childCount) recolorText(view.getChildAt(index), colors)
            }
        }
    }

    private fun repaintMini(view: View, colors: Colors) {
        val mini = view as android.view.ViewGroup
        for (index in 0 until mini.childCount) {
            val child = mini.getChildAt(index)
            if (child is android.widget.TextView) child.setTextColor(colors.textPrimary)
            if (child is android.widget.ImageButton) child.setColorFilter(colors.textPrimary)
        }
    }
    private fun tint(view: View, colors: Colors) {
        if (view.id == R.id.bottomBar) {
            // Docked bar: lifted surface with a rounded top edge, so the list
            // visibly scrolls underneath it instead of stopping at a hard line.
            view.background = roundedTop(
                colors.surface,
                18f * view.resources.displayMetrics.density,
                colors.divider
            )
            view.elevation = 10f * view.resources.displayMetrics.density
        }
        // Static drawables that baked the dark palette: repaint them from the
        // live one, or AMOLED/Light keep showing #141A22 inputs.
        when {
            view.background is GradientDrawable &&
                (view.id == R.id.setFilter || view.id == R.id.searchInput) -> {
                view.background = rounded(colors.surfaceAlt, dp(view, 14f), colors.divider)
            }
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

    /** Card/badge with only the top corners rounded, for bars docked at the bottom. */
    fun roundedTop(color: Int, radius: Float, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            if (strokeColor != null) setStroke(1, strokeColor)
        }

    fun gradient(top: Int, bottom: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))

    /** Content transitions used by every activity (shared element-ish fade + rise). */
    fun enter(activity: Activity, root: View, delayMs: Long = 0L, riseDp: Float = 18f) {
        val density = activity.resources.displayMetrics.density
        root.alpha = 0f
        root.translationY = riseDp * density
        root.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(320L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()
    }

    /** Springy press feedback for icon buttons and cards. */
    fun pressable(view: View, scale: Float = 0.9f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(scale).scaleY(scale).setDuration(90L).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(160L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    /** Three-stop wash used behind Now Playing and the lyric sheet. */
    fun wash(top: Int, middle: Int, bottom: Int): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, middle, bottom)
        )

    /** Glass card: translucent surface, hairline border, large radius. */
    fun glass(
        fill: Int,
        alpha: Int = 0x2E,
        strokeColor: Int? = null,
        radiusDp: Float = 22f
    ): GradientDrawable {
        val colors = fill
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(withAlpha(colors, alpha), withAlpha(colors, (alpha * 0.55f).toInt()))
        ).apply {
            cornerRadius = radiusDp * 2.6f
            if (strokeColor != null) setStroke(1, strokeColor)
        }
    }

    /** Circular glass button (the Musixmatch-style pill on the artwork). */
    fun circle(fill: Int, radiusPx: Float, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = radiusPx
            colors = intArrayOf(fill, withAlpha(fill, 0xC0))
            if (strokeColor != null) setStroke(1, strokeColor)
        }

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
