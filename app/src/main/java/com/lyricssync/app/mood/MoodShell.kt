package com.lyricssync.app.mood

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.SpotifyLyricsView

/**
 * Binds a screen to the mood engine.
 *
 * The lyric sheet ("living" mode) and the Now Playing screen both want the same
 * thing: detect the mood of the current song, paint the breathing backdrop, tint
 * the active lyric line with the mood's colour and show a legend. That is this
 * class — one owner for the engine and its views, so neither screen has to know how
 * detection works.
 *
 * It is deliberately forgiving: with no audio permission the engine falls back to
 * the artwork, and if the user turned the whole feature off it simply does nothing.
 */
class MoodShell(
    private val activity: Activity,
    private val prefs: Prefs,
    private val backdrop: MoodBackdrop,
    private val lyrics: SpotifyLyricsView?,
    private val badge: MoodBadge?,
    private val legend: LinearLayout?,
    /** Optional title that adopts the mood colour. */
    private val title: android.widget.TextView? = null
) {

    private val engine = MoodEngine(activity)
    private val player = PlayerController.get(activity)
    private val main = Handler(Looper.getMainLooper())
    private var enabled = false
    private var lastAccent = 0

    /** Cover currently used for the fallback / accent, refreshed on every track. */
    private var artwork: Bitmap? = null

    /** The mood currently painted, for the legend and for tests. */
    var mood: Mood = Mood.NEUTRAL
        private set

    fun start() {
        enabled = prefs.moodEngine
        if (!enabled) {
            engine.stop()
            return
        }
        bindLegend()
        refreshArtwork()
        attach()
    }

    /** Loads the cover for the fallback heuristic and the accent, then repaints. */
    private fun refreshArtwork() {
        val track = player.current()
        Artwork.load(activity, track, 256) { bitmap ->
            artwork = bitmap
            if (!enabled) return@load
            if (!engine.isLive) render(MoodEngine.fromArtwork(bitmap), 0.3f, false)
            val accent = bitmap?.let { com.lyricssync.app.ui.ColorPalette.from(it).primary }
            if (accent != null) {
                lastAccent = accent
                backdrop.setAccent(accent)
            }
        }
    }

    /** Re-attaches after a session change (new track) or a permission grant. */
    fun attach() {
        if (!enabled) return
        refreshArtwork()
        engine.listenerEnergy = { energy -> backdrop.setEnergy(energy) }
        val ok = engine.start(player.audioSessionId) { next, energy, live ->
            main.post { render(next, energy, live) }
        }
        if (!ok) render(MoodEngine.fromArtwork(artwork), 0.3f, false)
    }

    fun tick() {
        if (!enabled) return
        engine.tick()
        // Artwork fallback still tracks the cover if the engine cannot listen.
        if (!engine.isLive) {
            val guess = MoodEngine.fromArtwork(artwork)
            if (guess != mood) render(guess, 0.3f, false)
        }
    }

    fun stop() {
        engine.stop()
    }

    fun release() {
        engine.release()
    }

    private fun render(next: Mood, energy: Float, live: Boolean) {
        mood = next
        backdrop.setEnergy(energy)
        backdrop.setMood(next)
        lyrics?.applyEmphasisColor(next.lyric)
        badge?.bind(next, live, energy)
        paintLegend(next)
        title?.setTextColor(next.lyric)
    }

    // ------------------------------------------------------------------ legend

    private fun bindLegend() {
        val row = legend ?: return
        row.removeAllViews()
        Mood.legible.forEach { entry ->
            val dot = TextView(activity).apply {
                text = "●"
                textSize = 9f
                setPadding(0, 0, dp(4), 0)
                setTextColor(muted(entry.badge, 0.5f))
            }
            val label = TextView(activity).apply {
                text = entry.label
                textSize = 10.5f
                letterSpacing = 0.02f
                setTextColor(0x8CFFFFFF.toInt())
                setPadding(0, 0, dp(12), 0)
            }
            row.addView(dot)
            row.addView(label)
        }
    }

    private fun paintLegend(current: Mood) {
        val row = legend ?: return
        var index = 0
        for (i in 0 until row.childCount) {
            val view = row.getChildAt(i) as? TextView ?: continue
            if (i % 2 == 0) continue // dots are even children
            val entry = Mood.legible[index]
            val active = entry == current
            view.alpha = if (active) 1f else 0.55f
            view.setTextColor(if (active) entry.badge else 0x8CFFFFFF.toInt())
            (row.getChildAt(i - 1) as? TextView)?.alpha = if (active) 1f else 0.5f
            index++
        }
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}

/** Convenience: a legend row you can drop into any layout. */
fun legendRow(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = android.view.Gravity.CENTER_VERTICAL
}


