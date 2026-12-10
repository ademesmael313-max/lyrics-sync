package com.lyricssync.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.lyricssync.app.lrc.LyricAutoFill
import com.lyricssync.app.lrc.LyricsCoverage

/**
 * The one screen the automatic fill ever shows: opened by hand from the menu, it
 * says how many songs are being looked up and what has happened so far, and it has
 * a Stop that is honoured after the current song.
 *
 * The fill itself is silent — this sheet is not a notification, it does not open by
 * itself, and closing it does not stop anything.
 */
object FillLyricsSheet {

    fun show(activity: Activity) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(18))
        }

        val title = TextView(activity).apply {
            text = "Finding lyrics"
            setTextColor(colors.textPrimary)
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        root.addView(title)

        val status = TextView(activity).apply {
            setTextColor(colors.textSecondary)
            textSize = 13f
            setPadding(0, dp(6), 0, dp(14))
        }
        root.addView(status)

        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(colors.accent)
        }
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(6)
        ).apply { bottomMargin = dp(14) })

        val current = TextView(activity).apply {
            setTextColor(colors.textPrimary)
            textSize = 13.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        root.addView(current)

        val stop = TextView(activity).apply {
            text = "Stop"
            setTextColor(colors.accent)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(10))
            setOnClickListener { LyricAutoFill.stop() }
        }
        root.addView(stop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })

        fun paint(done: Int, total: Int, name: String?) {
            title.text = if (done >= total && total > 0) "Lyrics added" else "Finding lyrics"
            status.text = if (total == 0) {
                "Nothing to look up — every song already has lyrics."
            } else {
                "$done of $total songs · ${total - done} to go"
            }
            bar.progress = if (total == 0) 100 else (done * 100 / total)
            current.text = name.orEmpty()
            stop.visibility = if (done >= total) android.view.View.GONE else android.view.View.VISIBLE
        }

        LyricAutoFill.onProgress = { done, total, name -> paint(done, total, name) }
        LyricAutoFill.onFinished = { result ->
            LyricAutoFill.onProgress = null
            LyricAutoFill.onFinished = null
            title.text = "Done"
            status.text = result.summary()
            bar.progress = 100
            current.text = ""
            stop.text = "Close"
            stop.setOnClickListener { Sheets.dismiss(activity) }
        }

        paint(0, 0, null)
        if (!LyricAutoFill.isRunning) {
            // Before the first song comes back there is no total to show, so say
            // what is happening rather than "nothing to look up", which is a lie
            // for the second or two the library scan takes.
            status.text = "Looking through your library…"
            bar.progress = 0
            LyricAutoFill.start(activity, delayMs = 0L)
        }
        Sheets.show(activity, root, 0.42f)
    }
}
