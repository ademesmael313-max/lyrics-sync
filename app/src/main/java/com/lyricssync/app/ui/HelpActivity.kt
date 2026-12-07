package com.lyricssync.app.ui

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * "Help and info": what the app does, where lyrics come from, and the offline
 * policy — one scrollable sheet so the menu's Help row has somewhere real to go.
 */
class HelpActivity : Activity() {

    /** Version straight from the manifest, so there is no generated class to import. */
    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull() ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val colors = Theme.colors(this)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(32))
        }

        column.addView(TextView(this).apply {
            text = "Lyrics Sync"
            setTextColor(colors.textPrimary)
            textSize = 26f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        })
        column.addView(TextView(this).apply {
            text = "Offline player with time-synced lyrics · " + versionName()
            setTextColor(colors.textSecondary)
            textSize = 13f
            setPadding(0, dp(6), 0, dp(22))
        })

        fun section(title: String, body: String) {
            column.addView(TextView(this).apply {
                text = title
                setTextColor(colors.accent)
                textSize = 12f
                letterSpacing = 0.12f
                isAllCaps = true
                setPadding(0, dp(18), 0, dp(6))
            })
            column.addView(TextView(this).apply {
                text = body
                setTextColor(colors.textPrimary)
                textSize = 14.5f
                setLineSpacing(dp(5).toFloat(), 1f)
            })
        }

        section(
            "Where lyrics come from",
            "1 · A .lrc file next to the audio file wins.\n" +
                "2 · Otherwise the copy saved inside the app is used.\n" +
                "3 · Online lookup runs only when you turn it on in Settings → Lyrics, and the card and sheet both tell you which source is showing."
        )
        section(
            "Offline first",
            "Nothing leaves the device unless you ask for an online lyric lookup or online artwork. The app has no accounts, no ads and no analytics."
        )
        section(
            "The floating card",
            "Header drags the card, tap opens the full sheet. The bottom strip holds A (text size), the up/down grip (resize, or tap to jump between short and tall) and + (look lyrics up again). The grey × below the card closes it."
        )
        section(
            "Keyboard and gestures",
            "Swipe the mini player up for Now Playing. Tap the clock time to scrub. Long-press a song for its sheet: play next, add to playlist, edit lyrics, edit tags."
        )

        val scroll = ScrollView(this).apply {
            setBackgroundColor(colors.background)
            addView(column)
        }
        setContentView(scroll)
        Theme.enter(this, scroll, riseDp = 0f)
    }
}
