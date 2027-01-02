package com.lyricssync.app.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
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
import com.lyricssync.app.player.QueueDragMath
import com.lyricssync.app.player.QueueRemoval
import com.lyricssync.app.player.QueueRemovalMath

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
    private val onRemove: (QueueRemoval) -> Boolean,
    /** Called once after the adapter has committed a move, with its original indices. */
    private val onMoved: (from: Int, to: Int) -> Unit = { _, _ -> },
    private val removeContentDescription: String = "Remove from queue"
) : BaseAdapter() {

    /** Original row index while a drag is active, or -1. The item list is not preview-mutated. */
    private var dragging = -1
    private var dragTarget = -1

    val isDragging: Boolean get() = dragging >= 0
    private val interactionActive: Boolean get() = isDragging || rowTransform != null
    val dragFrom: Int get() = dragging
    val dragTargetIndex: Int get() = dragTarget

    /** Applies the controller's temporary translation whenever a row is rebound. */
    var rowTransform: ((position: Int, view: View) -> Unit)? = null

    /** Reapplies an active collapse after ListView recycles or rebinds a row. */
    var rowVisualizer: ((occurrenceId: Long, position: Int, view: View) -> Unit)? = null

    /** Optional animated removal host; null uses the immediate commit path. */
    var onRemoveRequest: ((position: Int, row: View?) -> Boolean)? = null

    /** Handle events are forwarded to the host's floating-copy controller. */
    var onHandleTouch: ((handle: QueueDragHandle, position: Int, event: MotionEvent) -> Boolean)? = null

    /** Row events let a long-press drag keep receiving moves after ListView hands off. */
    var onRowTouch: ((position: Int, event: MotionEvent) -> Boolean)? = null
    var onRowLongClick: ((position: Int, row: View) -> Boolean)? = null

    /** Called after an external submit replaces the order while a drag is active. */
    var onStructureChanged: (() -> Unit)? = null

    private val items = ArrayList<Track>()
    private val rowIds = ArrayList<Long>()
    private val collapsingIds = HashSet<Long>()
    private var nextRowId = 1L
    private var committingRemoval = false
    var currentIndex: Int = -1

    val hasCollapsingRows: Boolean get() = collapsingIds.isNotEmpty()
    fun isCollapsing(occurrenceId: Long): Boolean = occurrenceId in collapsingIds
    fun hasOccurrence(occurrenceId: Long): Boolean = occurrenceId in rowIds

    /** Marks a row without rebinding it; the animator owns all visual state. */
    fun markCollapsing(occurrenceId: Long, requireExisting: Boolean = true): Boolean {
        if (requireExisting && occurrenceId !in rowIds) return false
        return collapsingIds.add(occurrenceId)
    }

    fun unmarkCollapsing(occurrenceId: Long) {
        collapsingIds.remove(occurrenceId)
    }

    /** Begins a handle or long-press drag without changing the underlying order. */
    fun startDrag(index: Int) {
        if (index !in items.indices || interactionActive || isCollapsing(rowIds[index])) return
        dragging = index
        dragTarget = index
        notifyDataSetChanged()
    }

    /**
     * Fixed-height compatibility entry point. Callers must supply the actual first
     * visible position and child top; the controller uses center-based hit testing
     * for variable heights and off-screen rows instead.
     */
    fun dragOver(
        y: Int,
        rowHeight: Int,
        firstVisiblePosition: Int = 0,
        firstChildTop: Int = 0
    ): Boolean {
        if (dragging < 0 || rowHeight <= 0) return false
        val target = QueueDragMath.fixedRowTarget(
            y, rowHeight, firstVisiblePosition, firstChildTop, items.size
        )
        return dragTo(target)
    }

    /** Updates only the preview target; rows are translated by the drag controller. */
    fun dragTo(target: Int): Boolean {
        if (dragging < 0 || target !in items.indices || target == dragTarget) return false
        dragTarget = target
        return true
    }

    /**
     * Commits the preview once and reports the original from/to indices.
     * The controller keeps its transform lock through the drop animation; ordinary
     * callers use the default and clear it immediately.
     */
    fun endDrag(preserveTransform: Boolean = false) {
        val from = dragging
        val to = dragTarget
        if (from < 0) return
        if (!preserveTransform) rowTransform = null
        val moved = from == to || moveItems(from, to)
        dragging = -1
        dragTarget = -1
        notifyDataSetChanged()
        if (moved && from != to) onMoved(from, to)
    }

    /** Cancels without reporting or changing the underlying order. */
    fun cancelDrag() {
        val wasActive = dragging >= 0 || rowTransform != null
        dragging = -1
        dragTarget = -1
        rowTransform = null
        if (wasActive) notifyDataSetChanged()
    }

    /** Immediate reorder used by the handle's Move up / Move down accessibility actions. */
    fun moveRow(from: Int, to: Int): Boolean {
        if (interactionActive || !QueueDragMath.canMove(from, to, items.size) ||
            isCollapsing(rowIds[from])
        ) return false
        rowTransform = null
        if (!moveItems(from, to)) return false
        notifyDataSetChanged()
        onMoved(from, to)
        return true
    }

    private fun moveItems(from: Int, to: Int): Boolean {
        val movedItems = QueueDragMath.move(items, from, to) ?: return false
        val movedIds = QueueDragMath.move(rowIds, from, to) ?: return false
        items.clear()
        items.addAll(movedItems)
        rowIds.clear()
        rowIds.addAll(movedIds)
        currentIndex = QueueDragMath.movedIndexAfterMove(currentIndex, from, to)
        return true
    }

    /** Requests an animated removal, or commits immediately when no host is installed. */
    fun requestRemoval(position: Int, row: View? = null): Boolean {
        val occurrenceId = rowIds.getOrNull(position) ?: return false
        return requestRemoval(occurrenceId, row)
    }

    /** ID-based entry point for row menus whose position may have changed. */
    fun requestRemoval(occurrenceId: Long, row: View? = null): Boolean {
        val position = rowIds.indexOf(occurrenceId)
        if (position < 0) return false
        if (isCollapsing(occurrenceId)) return true
        val requestHandler = onRemoveRequest
        if (requestHandler != null) return requestHandler.invoke(position, row)
        return commitRemoval(occurrenceId) != null
    }

    /**
     * Removes the exact occurrence and lets the host commit the same index once.
     * The host callback is synchronous; a rejected callback restores the row.
     */
    fun commitRemoval(occurrenceId: Long, restoreIndex: Int = -1): QueueRemoval? {
        val index = rowIds.indexOf(occurrenceId)
        if (index < 0) return null
        // A drag may have started on another row while this collapse was running.
        // Its position-based lift cannot survive a structural commit safely.
        if (dragging >= 0 || rowTransform != null) {
            cancelDrag()
            onStructureChanged?.invoke()
        }
        val before = items.toList()
        val beforeIds = rowIds.toList()
        val beforeCurrent = currentIndex
        val wasCollapsing = occurrenceId in collapsingIds
        val track = items[index]
        val requestedPosition = if (restoreIndex >= 0) {
            restoreIndex.coerceIn(0, before.size)
        } else {
            index
        }
        val removal = QueueRemoval(
            occurrenceId, index, track, before, requestedPosition, beforeIds
        )
        items.removeAt(index)
        rowIds.removeAt(index)
        collapsingIds.remove(occurrenceId)
        currentIndex = QueueRemovalMath.currentIndexAfterRemoval(beforeCurrent, index, items.size)
        val afterItems = items.toList()
        val afterIds = rowIds.toList()
        notifyDataSetChanged()
        val accepted = try {
            committingRemoval = true
            onRemove(removal)
        } catch (_: Throwable) {
            false
        } finally {
            committingRemoval = false
        }
        if (!accepted) {
            // Do not overwrite a newer host refresh if the callback rejected after
            // changing the queue. In the ordinary no-change case, roll back exactly.
            if (items == afterItems && rowIds == afterIds) {
                items.clear()
                items.addAll(before)
                rowIds.clear()
                rowIds.addAll(beforeIds)
                currentIndex = beforeCurrent
                if (wasCollapsing) collapsingIds.add(occurrenceId)
                notifyDataSetChanged()
            }
            return null
        }
        return removal
    }

    /** Restores the same occurrence ID for an undo unfold. */
    fun restoreRemoval(removal: QueueRemoval, useCommitIndex: Boolean = false): Boolean {
        if (removal.occurrenceId in rowIds) return false
        val index = if (useCommitIndex) {
            removal.index.coerceIn(0, items.size)
        } else {
            QueueRemovalMath.restorationIndex(removal, rowIds).coerceIn(0, items.size)
        }
        val oldSize = items.size
        val currentId = rowIds.getOrNull(currentIndex)
        items.add(index, removal.track)
        rowIds.add(index, removal.occurrenceId)
        if (removal.occurrenceId >= nextRowId && removal.occurrenceId < Long.MAX_VALUE) {
            nextRowId = removal.occurrenceId + 1
        }
        val restoredCurrentIndex = currentId?.let { rowIds.indexOf(it) } ?: -1
        currentIndex = if (restoredCurrentIndex >= 0) {
            restoredCurrentIndex
        } else {
            QueueRemovalMath.currentIndexAfterInsertion(currentIndex, index, oldSize)
        }
        notifyDataSetChanged()
        return true
    }

    /** Rolls back a restored row if the host rejects its persistence callback. */
    fun discardRestoredRemoval(removal: QueueRemoval) {
        val index = rowIds.indexOf(removal.occurrenceId)
        if (index < 0) return
        items.removeAt(index)
        rowIds.removeAt(index)
        currentIndex = QueueRemovalMath.currentIndexAfterRemoval(currentIndex, index, items.size)
        notifyDataSetChanged()
    }

    fun submit(list: List<Track>, current: Int, occurrenceIds: List<Long>? = null) {
        // Repair the invariant before matching. In particular, an initially empty
        // adapter must allocate IDs when its first rows arrive.
        val repairedIds = rowIds.size != items.size
        if (repairedIds) {
            rowIds.clear()
            repeat(items.size) { rowIds.add(nextRowId++) }
        }
        val oldItems = items.toList()
        val oldIds = rowIds.toList()
        val oldCurrent = currentIndex
        val suppliedIds = occurrenceIds?.takeIf {
            it.size == list.size && it.toSet().size == list.size
        }
        val update = if (suppliedIds != null) {
            QueueDragMath.OccurrenceIdUpdate(suppliedIds, nextRowId)
        } else {
            QueueDragMath.reconcileOccurrenceIds(
                oldItems.map { it.id to it.uri },
                oldIds,
                list.map { it.id to it.uri },
                nextRowId
            )
        }
        nextRowId = update.nextId
        suppliedIds?.maxOrNull()?.let { highest ->
            if (highest < Long.MAX_VALUE) nextRowId = maxOf(nextRowId, highest + 1)
        }
        // A current-track refresh or another committed removal must not cancel
        // unrelated collapse animations. IDs that no longer exist simply finish
        // without deleting a different occurrence.
        collapsingIds.retainAll(update.ids.toSet())
        val structureChanged = repairedIds || update.ids != oldIds
        val itemsChanged = oldItems != list
        val current = current.takeIf { it in list.indices } ?: -1
        val currentChanged = oldCurrent != current
        if (!structureChanged && !itemsChanged && !currentChanged) return

        // A host callback can synchronously refresh after the adapter has already
        // applied the same removal. Keep that refresh from cancelling a drag or
        // reconciling duplicate IDs a second time.
        if (committingRemoval && list == items && suppliedIds == rowIds) {
            currentIndex = current
            notifyDataSetChanged()
            return
        }

        if (dragging >= 0 && structureChanged) {
            // A structural external change invalidates the gesture. The controller
            // is notified after the new data is installed, so cancellation cannot
            // commit indices from the old list.
            dragging = -1
            dragTarget = -1
            rowTransform = null
        }
        items.clear()
        items.addAll(list)
        rowIds.clear()
        rowIds.addAll(update.ids)
        currentIndex = current
        notifyDataSetChanged()
        if (structureChanged) onStructureChanged?.invoke()
    }

    fun occurrenceIds(): List<Long> = rowIds.toList()
    fun tracks(): List<Track> = items.toList()

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Track = items[position]
    override fun getItemId(position: Int): Long = rowIds[position]
    override fun hasStableIds(): Boolean = true

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = try {
        bindRow(position, convertView, parent)
    } catch (failure: RuntimeException) {
        adapterErrorRow(parent, "QueueAdapter", position, failure)
    }

    private fun bindRow(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(parent?.context)
            .inflate(R.layout.item_queue, parent, false)
        // A recycled view may still own an animator from the previous drag.
        view.animate().cancel()
        resetRowVisuals(view)
        val track = items[position]
        val occurrenceId = rowIds[position]
        fun currentPosition(): Int = rowIds.indexOf(occurrenceId)
        // Occurrence identity also lets the drag controller wait for a real rebind.
        // Use a keyed tag so this does not steal the root view's general-purpose tag.
        view.setTag(R.id.queueRowId, occurrenceId)
        val isCurrent = position == currentIndex
        val colors = Theme.colors(view.context)
        val index = view.findViewById<TextView>(R.id.queueIndex)
        index.text = if (isCurrent) "▶" else (position + 1).toString()
        index.setTextColor(if (isCurrent) colors.accent else colors.textSecondary)
        val title = view.findViewById<TextView>(R.id.queueTitle)
        title.text = track.title
        title.setTextColor(if (isCurrent) colors.accent else colors.textPrimary)
        view.findViewById<TextView>(R.id.queueSubtitle).text = track.subtitle

        val remove = view.findViewById<ImageButton>(R.id.queueRemove)
        remove.contentDescription = removeContentDescription
        remove.imageTintList = ColorStateList.valueOf(
            if (isCurrent) colors.accent else colors.textSecondary
        )
        remove.setOnClickListener {
            val current = currentPosition()
            if (current >= 0 && !interactionActive && !isCollapsing(occurrenceId)) {
                requestRemoval(current, view)
            }
        }
        view.setOnClickListener {
            val current = currentPosition()
            if (current >= 0 && !interactionActive && !isCollapsing(occurrenceId)) onPlay(current)
        }
        view.setOnLongClickListener {
            val current = currentPosition()
            if (current < 0 || isCollapsing(occurrenceId)) {
                false
            } else {
                onRowLongClick?.invoke(current, view) ?: false
            }
        }
        view.setOnTouchListener { _, event ->
            onRowTouch?.invoke(position, event) ?: false
        }

        val handle = view.findViewById<QueueDragHandle>(R.id.queueDragHandle)
        handle.setDotColor(if (isCurrent) colors.accent else colors.textSecondary)
        handle.contentDescription = "Reorder ${track.title}"
        fun handleMove(delta: Int): () -> Boolean = {
            val current = currentPosition()
            val moved = current >= 0 && moveRow(current, current + delta)
            if (moved) handle.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            moved
        }
        handle.canMoveUp = {
            !interactionActive && !isCollapsing(occurrenceId) && currentPosition() > 0
        }
        handle.canMoveDown = {
            val current = currentPosition()
            !interactionActive && !isCollapsing(occurrenceId) &&
                current >= 0 && current < items.lastIndex
        }
        handle.onMoveUp = handleMove(-1)
        handle.onMoveDown = handleMove(1)
        handle.setOnTouchListener { _, event ->
            val current = currentPosition()
            if (current < 0 || isCollapsing(occurrenceId)) {
                false
            } else {
                onHandleTouch?.invoke(handle, current, event) ?: false
            }
        }

        rowVisualizer?.invoke(occurrenceId, position, view)
        if (position == dragging && rowTransform != null) view.alpha = 0f
        rowTransform?.invoke(position, view)
        return view
    }

    /** Restores every visual property, including rows recycled during a collapse. */
    fun resetRowVisuals(view: View) {
        view.visibility = View.VISIBLE
        view.isPressed = false
        view.isSelected = false
        view.isActivated = false
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.rotation = 0f
        view.rotationX = 0f
        view.rotationY = 0f
        view.translationX = 0f
        view.translationY = 0f
        view.elevation = 0f
        view.translationZ = 0f
        val params = view.layoutParams
        if (params != null && params.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            view.layoutParams = params
        }
        val backgroundValue = TypedValue()
        if (view.context.theme.resolveAttribute(
                android.R.attr.selectableItemBackground, backgroundValue, true
            ) && backgroundValue.resourceId != 0
        ) {
            view.setBackgroundResource(backgroundValue.resourceId)
        } else {
            view.setBackgroundColor(0)
        }
        view.findViewById<View>(R.id.queueRowContent)?.let { content ->
            content.alpha = 1f
            content.scaleY = 1f
            content.pivotY = 0f
        }
        view.findViewById<View>(R.id.queueDeleteShadow)?.let { shadow ->
            shadow.alpha = 0f
            shadow.visibility = View.GONE
            shadow.background = android.graphics.drawable.ColorDrawable(0)
        }
        view.findViewById<ImageButton>(R.id.queueRemove)?.let { remove ->
            remove.clearColorFilter()
            remove.imageTintList = ColorStateList.valueOf(Theme.colors(view.context).textSecondary)
        }
    }
}
