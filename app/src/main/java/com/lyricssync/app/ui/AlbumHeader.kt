package com.lyricssync.app.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.R

/** The scrolling header used only after an album row is opened. */
object AlbumHeader {
    fun create(
        context: Context,
        album: Grouping.Group,
        onPlay: () -> Unit,
        onShuffle: () -> Unit
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val colors = Theme.colors(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(20), dp(22), dp(18))
        }

        // These IDs already exist in screen_sync.xml; keeping them here avoids
        // introducing a second set of view IDs for the same header concepts.
        val cover = ImageView(context).apply {
            id = R.id.syncArt
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = Theme.rounded(colors.surfaceAlt, dp(12).toFloat())
            contentDescription = "${album.name} album cover"
            setImageResource(R.drawable.ic_album)
        }
        root.addView(cover, LinearLayout.LayoutParams(dp(220), dp(220)))
        Artwork.load(context, album.art, 640) { bitmap ->
            if (bitmap != null) cover.setImageBitmap(bitmap)
        }

        root.addView(TextView(context).apply {
            id = R.id.syncTitle
            text = album.name
            textSize = 25f
            setTextColor(colors.textPrimary)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(16), 0, dp(4))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(TextView(context).apply {
            id = R.id.syncSubtitle
            text = "${album.tracks.size} songs · ${Grouping.totalDuration(album.tracks)}"
            textSize = 13f
            setTextColor(colors.textSecondary)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }
        val play = Button(context).apply {
            id = R.id.btnPlay
            text = "Play"
            setTextColor(colors.textPrimary)
            background = Theme.rounded(colors.surfaceAlt, dp(12).toFloat())
            setOnClickListener { onPlay() }
        }
        val shuffle = Button(context).apply {
            id = R.id.btnShuffle
            text = "Shuffle"
            setTextColor(colors.textPrimary)
            background = Theme.rounded(colors.surfaceAlt, dp(12).toFloat())
            setOnClickListener { onShuffle() }
        }
        actions.addView(play, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        actions.addView(shuffle, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(6)
        })
        root.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        return root
    }
}
