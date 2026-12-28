package com.lyricssync.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.lyricssync.app.LyricsActivity
import com.lyricssync.app.NowPlayingActivity
import com.lyricssync.app.PlayerActivity
import com.lyricssync.app.R
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricTiming
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs

/**
 * Home-screen widget: current song on top, the line being sung underneath.
 *
 * A widget cannot draw at 10 fps, so it refreshes on a 5 s alarm-less cycle from
 * [PlayerController]'s listener instead of on every tick; the line shown is
 * always the one that would be highlighted in the app.
 */
class LyricsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> manager.updateAppWidget(id, views(context)) }
    }

    companion object {
        /** Redraws every placed widget; safe to call often. */
        fun refresh(context: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, LyricsWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val views = views(context)
                ids.forEach { id -> manager.updateAppWidget(id, views) }
            }
        }

        private fun views(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_lyrics)
            val player = PlayerController.get(context)
            val prefs = Prefs(context)
            val track = player.current()

            if (track == null) {
                views.setTextViewText(R.id.widgetTitle, "Lyrics Sync")
                views.setTextViewText(R.id.widgetArtist, "Nothing playing")
                views.setTextViewText(R.id.widgetLine, "Tap to open your library")
            } else {
                views.setTextViewText(R.id.widgetTitle, prefs.displayTitle(track.uri, track.title))
                views.setTextViewText(R.id.widgetArtist, prefs.displayArtist(track.uri, track.subtitle))
                views.setTextViewText(R.id.widgetLine, lineFor(context, track, player.positionMs) ?: "No lyrics saved")
            }
            views.setImageViewResource(
                R.id.widgetPlay,
                if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )

            views.setOnClickPendingIntent(R.id.widgetOpen, activity(context, NowPlayingActivity::class.java))
            views.setOnClickPendingIntent(R.id.widgetLine, activity(context, LyricsActivity::class.java))
            views.setOnClickPendingIntent(R.id.widgetPlay, broadcast(context, com.lyricssync.app.player.PlaybackService.ACTION_TOGGLE))
            views.setOnClickPendingIntent(R.id.widgetNext, broadcast(context, com.lyricssync.app.player.PlaybackService.ACTION_NEXT))
            views.setOnClickPendingIntent(R.id.widgetPrevious, broadcast(context, com.lyricssync.app.player.PlaybackService.ACTION_PREVIOUS))
            return views
        }

        private fun lineFor(context: Context, track: Track, positionMs: Long): String? {
            val file = MediaRepository.siblingLrc(track.folder)
            val stored = LyricsStore.library(context.filesDir).song(
                "track-" + track.uri.hashCode().toUInt().toString(16)
            )
            val text = file?.let { runCatching { it.readText() }.getOrNull() }
                ?: stored?.lrc?.takeIf { it.isNotBlank() }
                ?: com.lyricssync.app.demo.DemoLyrics.forTrack(track)
                ?: return null
            val lines: List<LyricLine> = Lrc.parse(text).sorted().lines
            // Plain lyrics get estimated timings, so the widget's line advances
            // with the song rather than staying on the first one.
            val prepared = com.lyricssync.app.lrc.LyricsSync.prepare(
                lines,
                track.durationMs,
                Prefs(context).estimateTiming
            )
            val corrected = LyricTiming.correctedPosition(
                positionMs,
                Prefs(context).lyricOffset(track.uri)
            )
            val index = Lrc.indexAt(prepared.lines, corrected)
            if (index < 0) return prepared.lines.firstOrNull()?.text
            return prepared.lines.getOrNull(index)?.text
        }

        private fun activity(context: Context, target: Class<*>): PendingIntent =
            PendingIntent.getActivity(
                context, target.hashCode(),
                Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

        private fun broadcast(context: Context, action: String): PendingIntent =
            PendingIntent.getBroadcast(
                context, action.hashCode(),
                Intent(context, com.lyricssync.app.player.PlaybackService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
