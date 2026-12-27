package com.lyricssync.app.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.AbsListView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import com.lyricssync.app.R
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track

/** Shared formatting helpers. */
object Formats {
    fun duration(ms: Long): String = if (ms <= 0) "--:--" else Lrc.clock(ms)
}

/** Error boundary for adapter binding: a malformed row must not crash the entire Activity. */
private fun adapterErrorRow(parent: ViewGroup?, adapter: String, position: Int, failure: RuntimeException): View {
    android.util.Log.e("LibraryAdapter", "$adapter failed binding position=$position", failure)
    val context = parent?.context ?: throw failure
    return TextView(context).apply {
        text = "Couldn't display this item"
        textSize = 14f
        setTextColor(Theme.colors(context).textSecondary)
        setPadding(24, 20, 24, 20)
        layoutParams = AbsListView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
}

/**
 * Renders one row of the song list. View creation and binding live here so the
 * screens only provide behaviour, which keeps the Activities small.
 */
object TrackRow {

    fun view(parent: ViewGroup?): View =
        LayoutInflater.from(parent?.context).inflate(R.layout.item_track, parent, false)

    fun bind(
        view: View,
        track: Track,
        subtitleMode: Subtitle,
        cache: MutableMap<String, Bitmap?>,
        playing: Boolean
    ) {
        val prefs = com.lyricssync.app.storage.Prefs(view.context)
        view.findViewById<TextView>(R.id.trackTitle).text = prefs.displayTitle(track.uri, track.title)
        view.findViewById<TextView>(R.id.trackTitle).setTextColor(
            if (playing) view.resources.getColor(R.color.accent, null)
            else RowColors.textPrimary(view)
        )
        view.findViewById<TextView>(R.id.trackSubtitle).setTextColor(RowColors.textSecondary(view))
        view.findViewById<TextView>(R.id.trackDuration).setTextColor(RowColors.textSecondary(view))
        view.findViewById<TextView>(R.id.trackBadge).setTextColor(Theme.colors(view.context).accentAlt)
        view.findViewById<TextView>(R.id.trackSubtitle).text = when (subtitleMode) {
            Subtitle.ARTIST_ALBUM -> "${prefs.displayArtist(track.uri, track.subtitle)} · ${track.album}"
            Subtitle.ALBUM -> track.album
            Subtitle.FOLDER -> MediaRepository.let { com.lyricssync.app.media.MediaRowMapper.folderName(track.folder) }
            Subtitle.ARTIST -> prefs.displayArtist(track.uri, track.subtitle)
        }
        view.findViewById<TextView>(R.id.trackDuration).text = Formats.duration(track.durationMs)

        // "Continue 12:04" where a position is saved. Read from prefs each bind: the
        // value changes as songs play, and a stale marker would be a lie.
        val resume = view.findViewById<TextView>(R.id.trackResume)
        val saved = com.lyricssync.app.player.ResumePoints(view.context).position(track.uri)
        if (saved > 0L && prefs.resumePlayback) {
            resume.visibility = View.VISIBLE
            resume.text = "\u25B8 " + Formats.duration(saved)
        } else {
            resume.visibility = View.GONE
        }

        val badge = view.findViewById<TextView>(R.id.trackBadge)
        badge.background = Theme.rounded(Theme.withAlpha(Theme.colors(view.context).accent, 0x33), 999f)
        val lrc = hasLyrics(track, cache)
        badge.visibility = if (lrc) View.VISIBLE else View.GONE

        val art = view.findViewById<ImageView>(R.id.trackArt)
        art.clipToOutline = true
        art.background = Theme.rounded(Theme.colors(view.context).surfaceAlt, 12f * view.resources.displayMetrics.density)
        val artKey = Artwork.key(track, 160)
        // Claim the row before any async load: a callback that lands after the
        // list has recycled this view must not paint the previous song's cover.
        view.tag = track.id
        if (cache.containsKey(artKey)) {
            art.setImageBitmap(cache[artKey])
        } else {
            art.setImageDrawable(null)
            Artwork.load(view.context, track, 160) { bitmap ->
                cache[artKey] = bitmap
                if (view.tag == track.id) art.setImageBitmap(bitmap)
            }
        }
    }

    private fun hasLyrics(track: Track, cache: MutableMap<String, Bitmap?>): Boolean {
        if (track.hasLyricsTag) return true
        return MediaRepository.siblingLrc(track.folder) != null
    }

    enum class Subtitle { ARTIST_ALBUM, ALBUM, FOLDER, ARTIST }
}

object RowColors {
    fun textPrimary(view: View): Int =
        Theme.colors(view.context).textPrimary

    fun textSecondary(view: View): Int =
        Theme.colors(view.context).textSecondary
}

/** Adapter used by every track list screen. */
class TrackListAdapter(
    private val subtitleMode: TrackRow.Subtitle = TrackRow.Subtitle.ARTIST_ALBUM,
    private val onTrack: (Track, Int) -> Unit,
    private val onMore: (Track) -> Unit,
    /**
     * Long-press on a row. This gesture was unused until multi-select existed, so it
     * costs nothing to claim: the row tap and the per-row menu keep working.
     */
    private val onLongPress: ((Track) -> Unit)? = null
) : BaseAdapter() {

    private val items = ArrayList<Track>()
    private val artCache = HashMap<String, Bitmap?>()
    var playingUri: String? = null

    /** The picked set, or null outside selection mode. */
    private var selection: Selection? = null

    /** Draws the picked/not-picked state. Called on every bind while selecting. */
    fun bindSelection(selection: Selection?) {
        this.selection = selection
        notifyDataSetChanged()
    }

    fun submit(list: List<Track>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun updateNowPlaying(uri: String?) {
        playingUri = uri
        notifyDataSetChanged()
    }

    fun tracks(): List<Track> = items.toList()

    /**
     * Optional second line shown instead of the artist/album, keyed by track uri.
     *
     * Search-by-lyric uses this: the row should show *the line that matched*, since
     * that is what the user remembered, not the album it happens to come from.
     */
    private var lyricLines: Map<String, String> = emptyMap()

    fun showLyricLines(lines: Map<String, String>) {
        lyricLines = lines
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Track = items[position]
    override fun getItemId(position: Int): Long = items[position].uri.hashCode().toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = try {
        bindRow(position, convertView, parent)
    } catch (failure: RuntimeException) {
        adapterErrorRow(parent, "TrackListAdapter", position, failure)
    }

    private fun bindRow(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: TrackRow.view(parent)
        view.alpha = 1f
        view.translationY = 0f
        val track = items[position]
        TrackRow.bind(view, track, subtitleMode, artCache, track.uri == playingUri)
        view.findViewById<TextView>(R.id.trackSubtitle).typeface = null
        lyricLines[track.uri]?.let { line ->
            view.findViewById<TextView>(R.id.trackSubtitle).apply {
                text = line
                // Italic and slightly dimmed: it is a lyric, not metadata.
                typeface = android.graphics.Typeface.create(
                    "sans-serif", android.graphics.Typeface.ITALIC
                )
            }
        }
        val picking = selection
        if (picking != null && picking.active) {
            val chosen = picking.contains(track.uri)
            // A tap changes meaning inside selection mode — it picks instead of
            // playing. That is only honest because the header says "3 selected".
            view.setOnClickListener {
                picking.toggle(track.uri)
                notifyDataSetChanged()
            }
            view.setOnLongClickListener(null)
            selectionRow(view, chosen)
        } else {
            view.setOnClickListener { onTrack(track, position) }
            view.setOnLongClickListener(null)
            if (onLongPress != null) {
                view.setOnLongClickListener {
                    onLongPress.invoke(track)
                    true
                }
            }
            plainRow(view)
        }
        view.findViewById<ImageButton>(R.id.trackMore).setOnClickListener { onMore(track) }
        return view
    }

    /**
     * Selection chrome, kept in one place so the recycled row cannot keep the
     * previous song's tick.
     *
     * The ring is a `trackPick` view that exists only in the row layout; the menu
     * glyph hides while selecting, which also honours the one-glyph-per-screen rule.
     */
    private fun selectionRow(view: View, chosen: Boolean) {
        val colors = Theme.colors(view.context)
        val density = view.resources.displayMetrics.density
        val pick = view.findViewById<TextView>(R.id.trackPick)
        pick.visibility = View.VISIBLE
        pick.background = Theme.rounded(
            if (chosen) colors.accent else Theme.withAlpha(colors.textPrimary, 0x22),
            (density * 14f),
            if (chosen) colors.accent else Theme.withAlpha(colors.textPrimary, 0x55)
        )
        pick.text = if (chosen) "\u2713" else ""
        view.findViewById<ImageButton>(R.id.trackMore).visibility = View.GONE
        // The picked row is tinted rather than boxed: a border per row would read as a
        // table, and the tick already says which rows are in.
        view.setBackgroundColor(if (chosen) Theme.withAlpha(colors.accent, 0x1F) else 0)
    }

    /**
     * Puts a row back the way the plain list draws it — including the touch ripple,
     * which `setBackgroundColor` throws away while selecting.
     */
    private fun plainRow(view: View) {
        view.findViewById<TextView>(R.id.trackPick).visibility = View.GONE
        view.findViewById<ImageButton>(R.id.trackMore).visibility = View.VISIBLE
        val value = android.util.TypedValue()
        view.context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        view.setBackgroundResource(value.resourceId)
    }
}

/** Simple two-line row used by albums / artists / folders / playlists. */
class EntryAdapter(
    private val onEntry: (Entry, View) -> Unit,
    private val onMore: ((Entry) -> Unit)? = null
) : BaseAdapter() {

    data class Entry(
        val title: String,
        val subtitle: String,
        val artTrack: Track?,
        val iconRes: Int,
        val count: Int
    )

    private val items = ArrayList<Entry>()
    private val artCache = HashMap<String, Bitmap?>()

    fun submit(list: List<Entry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Entry = items[position]
    override fun getItemId(position: Int): Long = items[position].title.hashCode().toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = try {
        bindRow(position, convertView, parent)
    } catch (failure: RuntimeException) {
        adapterErrorRow(parent, "EntryAdapter", position, failure)
    }

    private fun bindRow(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_track, parent, false)
        val entry = items[position]
        view.findViewById<TextView>(R.id.trackTitle).text = entry.title
        view.findViewById<TextView>(R.id.trackTitle).setTextColor(RowColors.textPrimary(view))
        view.findViewById<TextView>(R.id.trackSubtitle).text = entry.subtitle
        view.findViewById<TextView>(R.id.trackDuration).text = entry.count.toString()
        view.findViewById<TextView>(R.id.trackDuration).setTextColor(RowColors.textSecondary(view))
        view.findViewById<TextView>(R.id.trackBadge).visibility = View.GONE
        val art = view.findViewById<ImageView>(R.id.trackArt)
        art.clipToOutline = true
        art.background = Theme.rounded(Theme.colors(view.context).surfaceAlt, 12f * view.resources.displayMetrics.density)
        val track = entry.artTrack
        view.tag = track?.id
        if (track != null) {
            val artKey = Artwork.key(track, 160)
            if (artCache.containsKey(artKey)) {
                art.setImageBitmap(artCache[artKey])
            } else {
                art.setImageDrawable(null)
                Artwork.load(view.context, track, 160) { bitmap ->
                    artCache[artKey] = bitmap
                    if (view.tag == track.id) art.setImageBitmap(bitmap)
                }
            }
        } else {
            art.setImageResource(entry.iconRes)
            art.setBackgroundColor(Theme.colors(view.context).surfaceAlt)
        }
        view.setOnClickListener { onEntry(entry, view) }
        val more = view.findViewById<ImageButton>(R.id.trackMore)
        if (onMore != null) {
            more.visibility = View.VISIBLE
            more.setOnClickListener { onMore(entry) }
        } else {
            more.visibility = View.GONE
        }
        return view
    }
}

/** Queue rows keep their own layout because they show an index and a remove button. */
class QueueAdapter(
    private val onPlay: (Int) -> Unit,
    private val onRemove: (Int) -> Unit,
    /** Called after a drag has moved a row, with the new index of the playing track. */
    private val onMoved: (from: Int, to: Int) -> Unit = { _, _ -> }
) : BaseAdapter() {

    /** Row currently lifted by a long-press drag, or -1. */
    private var dragging = -1

    /** Where the dragged row would land if the finger lifted now. */
    private var dragTarget = -1

    /** True while a row is lifted, so the host can stop scrolling under it. */
    val isDragging: Boolean get() = dragging >= 0

    /** Index of the lifted row, or -1. */
    val dragFrom: Int get() = dragging

    /**
     * Begins a drag at [index]. The host calls this from a long-press so a normal
     * tap still plays and a drag is a deliberate second gesture.
     */
    fun startDrag(index: Int) {
        if (index !in items.indices) return
        dragging = index
        dragTarget = index
        notifyDataSetChanged()
    }

    /**
     * Moves the drag to the row nearest [y] (in list coordinates), previewing the
     * result by reordering the visible list. The queue itself is only touched once,
     * on [endDrag], so the controller is not rebuilt on every pixel.
     */
    fun dragOver(y: Int, rowHeight: Int): Boolean {
        if (dragging < 0 || rowHeight <= 0) return false
        val target = (y / rowHeight).coerceIn(0, items.lastIndex)
        if (target == dragTarget) return false
        val moved = items.removeAt(dragTarget)
        items.add(target, moved)
        dragTarget = target
        notifyDataSetChanged()
        return true
    }

    /**
     * Commits the drag and reports the move.
     *
     * The indices are captured *before* the drag state is cleared, and handed to
     * [onMoved] as arguments — asking the adapter for them afterwards would read -1,
     * because resetting is what makes the rows rebind without the lift styling.
     */
    fun endDrag() {
        val from = dragging
        val to = dragTarget
        dragging = -1
        dragTarget = -1
        notifyDataSetChanged()
        if (from < 0 || to < 0 || from == to) return
        onMoved(from, to)
    }

    /** Cancels without reporting, used when the list is scrolled or detached. */
    fun cancelDrag() {
        if (dragging < 0) return
        dragging = -1
        dragTarget = -1
        notifyDataSetChanged()
    }

    private val items = ArrayList<Track>()
    var currentIndex: Int = -1

    fun submit(list: List<Track>, current: Int) {
        items.clear()
        items.addAll(list)
        currentIndex = current
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Track = items[position]
    override fun getItemId(position: Int): Long = items[position].uri.hashCode().toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = try {
        bindRow(position, convertView, parent)
    } catch (failure: RuntimeException) {
        adapterErrorRow(parent, "QueueAdapter", position, failure)
    }

    private fun bindRow(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_queue, parent, false)
        val track = items[position]
        val isCurrent = position == currentIndex
        val colors = Theme.colors(view.context)
        val index = view.findViewById<TextView>(R.id.queueIndex)
        index.text = if (isCurrent) "▶" else (position + 1).toString()
        index.setTextColor(if (isCurrent) colors.accent else colors.textSecondary)
        val title = view.findViewById<TextView>(R.id.queueTitle)
        title.text = track.title
        title.setTextColor(if (isCurrent) colors.accent else colors.textPrimary)
        view.findViewById<TextView>(R.id.queueSubtitle).text = track.subtitle
        view.findViewById<ImageButton>(R.id.queueRemove).setOnClickListener { onRemove(position) }
        view.setOnClickListener { onPlay(position) }
        // The lifted row reads as picked up: slightly larger and translucent. Row
        // views are recycled, so this is reset on every bind, not only when lifted.
        val lifted = position == dragging
        view.alpha = if (lifted) 0.6f else 1f
        view.scaleX = if (lifted) 1.02f else 1f
        view.scaleY = if (lifted) 1.02f else 1f
        view.elevation = if (lifted) 8f * view.resources.displayMetrics.density else 0f
        return view
    }
}
