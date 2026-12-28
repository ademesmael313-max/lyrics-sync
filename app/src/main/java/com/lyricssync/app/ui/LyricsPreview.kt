package com.lyricssync.app.ui

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.R
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricTiming
import com.lyricssync.app.lrc.LyricsSync
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.sameAs
import com.lyricssync.app.storage.Prefs

/**
 * The "Lyrics preview" card under the transport.
 *
 * Shows the line being sung plus a few lines ahead, the way a streaming player
 * does, and hands the full sheet off on tap. Lyrics come from the same three
 * places the sheet uses, in the same order — a sibling `.lrc`, the app's store,
 * then the bundled demo text — so the preview never disagrees with the sheet.
 *
 * Lines are fetched off the main thread on a track change (a sibling file read is
 * disk I/O) and the card blanks rather than showing the previous song's words.
 */
class LyricsPreview(private val activity: Activity) {

    private val card: View = activity.findViewById(R.id.npLyricsCard)
    private val line: TextView = activity.findViewById(R.id.npLyricLine)
    private val next: TextView = activity.findViewById(R.id.npLyricNext)
    private val caption: TextView = activity.findViewById(R.id.npLyricsCaption)
    private val button: View = activity.findViewById(R.id.npShowLyrics)

    private val store = LyricsStore.library(activity.filesDir)
    private val prefs = Prefs(activity)

    private var trackKey: String? = null
    private var currentUri: String? = null
    private var lines: List<LyricLine> = emptyList()
    private var activeIndex = -1

    /** Stops a late background load from overwriting a newer track. */
    private var generation = 0

    fun attach(onOpen: () -> Unit) {
        button.setOnClickListener { onOpen() }
        card.setOnClickListener { onOpen() }
        card.visibility = View.GONE
    }

    /** Called on every track change. */
    fun load(track: Track?) {
        if (track == null) {
            trackKey = null
            currentUri = null
            lines = emptyList()
            activeIndex = -1
            card.visibility = View.GONE
            return
        }
        val key = track.uri
        currentUri = key
        if (key == trackKey) return
        trackKey = key
        // Blank immediately: the previous song's words must never linger.
        lines = emptyList()
        activeIndex = -1
        line.text = ""
        next.text = ""
        card.visibility = View.VISIBLE
        caption.text = "Lyrics preview"
        line.text = "Looking for lyrics…"
        val token = ++generation
        Thread {
            val loaded = read(track)
            activity.runOnUiThread {
                if (token != generation) return@runOnUiThread
                lines = loaded
                if (loaded.isEmpty()) {
                    // No lyrics: the card becomes the invitation to add them.
                    line.text = "No lyrics yet"
                    next.text = "Add lines and they appear here as the song plays."
                    button.visibility = View.VISIBLE
                    (button as? TextView)?.text = "Add lyrics"
                } else {
                    button.visibility = View.VISIBLE
                    (button as? TextView)?.text = "Show lyrics"
                    render(0L)
                }
            }
        }.start()
    }

    /** Called from the progress tick; cheap when the line has not changed. */
    fun update(positionMs: Long, playing: Boolean) {
        if (lines.isEmpty()) return
        render(positionMs)
    }

    private fun render(positionMs: Long) {
        val corrected = LyricTiming.correctedPosition(
            positionMs,
            prefs.lyricOffset(currentUri.orEmpty())
        )
        val index = Lrc.indexAt(lines, corrected)
        val target = if (index >= 0) index else firstTimedIndex()
        if (target < 0) return
        if (target == activeIndex) return
        activeIndex = target
        val current = lines[target].text
        line.text = current.ifBlank { "♪" }
        // A few lines ahead, so the card reads like a window into the song.
        val ahead = lines.drop(target + 1)
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
        next.text = ahead.joinToString("\n")
        next.visibility = if (ahead.isEmpty()) View.GONE else View.VISIBLE
        // Whisper in the provenance: "estimated" and "demo" are worth knowing.
        caption.text = "Lyrics preview"
    }

    private fun firstTimedIndex(): Int = lines.indexOfFirst { it.text.isNotBlank() }

    /** Same resolution order as the lyrics sheet. Runs off the main thread. */
    private fun read(track: Track): List<LyricLine> {
        val raw = runCatching {
            MediaRepository.siblingLrc(track.folder)?.let { file ->
                Lrc.parse(file.readText()).sorted().lines.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
            ?: runCatching {
                val id = "track-" + track.uri.hashCode().toUInt().toString(16)
                store.song(id)?.lrc?.takeIf { it.isNotBlank() }
                    ?.let { Lrc.parse(it).sorted().lines.takeIf { list -> list.isNotEmpty() } }
            }.getOrNull()
            ?: runCatching { com.lyricssync.app.demo.DemoLyrics.forTrack(track) }
                .getOrNull()?.let { Lrc.parse(it).sorted().lines }
            ?: emptyList()
        // Local lyrics rarely carry a duration in this column; the player's own
        // duration makes the estimate match the sheet's.
        val duration = PlayerController.get(activity).durationMs.takeIf { it > 0L }
            ?: track.durationMs
        return LyricsSync.prepare(raw, duration, prefs.estimateTiming).lines
    }

    /**
     * Related shelf: a few neighbours from the same artist and album, as cover
     * tiles. Built by hand rather than with a RecyclerView — these are at most
     * six views and they never recycle.
     */
    fun showRelated(track: Track?, row: LinearLayout, title: TextView, onPick: (Track) -> Unit) {
        row.removeAllViews()
        if (track == null) {
            row.visibility = View.GONE
            title.visibility = View.GONE
            return
        }
        val library = runCatching { MediaRepository(activity).loadLibrary() }.getOrDefault(emptyList())
        if (library.isEmpty()) {
            row.visibility = View.GONE
            title.visibility = View.GONE
            return
        }
        val sameAlbum = library.filter {
            it.albumKey == track.albumKey && !it.sameAs(track)
        }.take(20)
        val sameArtist = library.filter {
            it.artist.equals(track.artist, ignoreCase = true) &&
                it.albumKey != track.albumKey
        }.distinctBy { it.albumKey }.take(20)
        // Keep a useful horizontal shelf instead of a fixed handful: album songs
        // come first, followed by one representative track from other albums.
        val picks = (sameAlbum + sameArtist).distinctBy { it.uri }.take(20)
        if (picks.isEmpty()) {
            row.visibility = View.GONE
            title.visibility = View.GONE
            return
        }
        // The row is filled after a MediaStore scan, so it appears on its own
        // beat: the heading fades up, then each tile cascades in behind it.
        title.visibility = View.VISIBLE
        row.visibility = View.VISIBLE
        title.alpha = 0f
        title.translationY = 8f * activity.resources.displayMetrics.density
        title.animate().alpha(1f).translationY(0f).setDuration(240L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
            .start()
        title.text = if (sameAlbum.isNotEmpty()) "More from ${track.album}" else "More from ${track.subtitle}"
        val density = activity.resources.displayMetrics.density
        val tileWidth = ((activity.resources.displayMetrics.widthPixels - 40 * density) / 2.6f).toInt()
        picks.forEachIndexed { index, pick ->
            val tile = LayoutInflater.from(activity)
                .inflate(R.layout.item_np_related, row, false)
            tile.layoutParams = LinearLayout.LayoutParams(tileWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = (12 * density).toInt() }
            tile.findViewById<TextView>(R.id.relatedTitle).text = pick.title
            tile.findViewById<TextView>(R.id.relatedSub).text = pick.subtitle
            val art = tile.findViewById<ImageView>(R.id.relatedArt)
            art.layoutParams.height = tileWidth
            Artwork.load(activity, pick, tileWidth.coerceAtLeast(64)) { bitmap ->
                if (bitmap != null) art.setImageBitmap(bitmap)
            }
            tile.setOnClickListener {
                onPick(pick)
                Motion.pop(tile, 0.94f)
            }
            // Cascade: each cover rises and fades in 70 ms after the previous one,
            // so the shelf assembles left-to-right instead of snapping into place.
            tile.alpha = 0f
            tile.translationY = 16f * density
            tile.scaleX = 0.94f
            tile.scaleY = 0.94f
            tile.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(90L + index * 70L)
                .setDuration(340L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f))
                .start()
            row.addView(tile)
        }
    }
}
