package com.lyricssync.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.lyricssync.app.demo.DemoContent
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.lrc.LyricIndex
import com.lyricssync.app.lrc.LyricSearch
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.PlaybackService
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.Discover
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.ui.TrackListAdapter
import com.lyricssync.app.ui.TrackRow
import java.io.File
import java.util.Locale

/**
 * Instant search across title, artist, album and folder.
 *
 * The screen used to be an input over a list: empty until you typed, and blank —
 * not empty, *blank* — when nothing matched. It now has three states:
 *
 *  - **Idle** (no query): recent searches as tappable pills, a shelf of artists to
 *    start from, and genre shortcuts. Something to reach for.
 *  - **Results**: rows that fade in per keystroke, and a count that rolls over
 *    instead of snapping.
 *  - **No matches**: a real empty state with a glyph and a suggestion, not a gap.
 *
 * Typing is debounced by [DEBOUNCE_MS] so a fast typist does not filter a 5,000
 * song library on every keypress. Search phrases are remembered (max
 * [MAX_RECENT]) and can be cleared.
 */
class SearchActivity : Activity() {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var adapter: TrackListAdapter
    private lateinit var summary: TextView
    private lateinit var list: ListView
    private lateinit var discover: ScrollView
    private lateinit var discoverBody: LinearLayout
    private lateinit var input: EditText
    private lateinit var clear: View

    private lateinit var lyricIndex: LyricIndex

    /** Set while the results list is showing songs found by their lyrics. */
    private var lyricHits: Map<String, LyricSearch.Hit> = emptyMap()

    /** The banner above the results, present only in the two lyric-result states. */
    private var banner: LinearLayout? = null

    private var library: List<Track> = emptyList()
    private var results: List<Track> = emptyList()

    /** Last query actually filtered, so a no-op keystroke costs nothing. */
    private var lastQuery = ""

    /** True while the idle column holds real discover sections, not a dead end. */
    private var discoverIsIdle = true
    private val main = Handler(Looper.getMainLooper())
    private val debounce = Runnable { runQuery(input.text.toString()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        player = PlayerController.get(this)
        prefs = Prefs(this)
        Theme.apply(this)
        Theme.watch(this)

        input = findViewById(R.id.searchInput)
        list = findViewById(R.id.searchResults)
        summary = findViewById(R.id.searchSummary)
        clear = findViewById(R.id.searchClear)
        discover = findViewById(R.id.searchDiscover)
        discoverBody = findViewById(R.id.searchDiscoverBody)

        library = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
            .ifEmpty { DemoContent.ensureRendered(File(filesDir, "demo")) }

        adapter = TrackListAdapter(TrackRow.Subtitle.ARTIST_ALBUM, { track, index ->
            // A song found by its lyrics opens the sheet at the matched line. That is
            // the whole point of remembering the words: you want to see the line, not
            // land at the top of the song.
            val hit = lyricHits[track.uri]
            if (hit != null) {
                PlaybackService.start(this)
                player.playFromStartNext()
                player.play(results, index, "Lyrics")
                prefs.noteRecentQuery(lastQuery)
                startActivity(
                    Intent(this, LyricsActivity::class.java)
                        .putExtra(LyricsActivity.EXTRA_HIGHLIGHT, hit.lineIndex)
                )
                finish()
                return@TrackListAdapter
            }
            // One tap plays and drops back to the player, like a search should.
            PlaybackService.start(this)
            player.playFromStartNext()
            player.play(results, index, "Search")
            prefs.noteRecentQuery(if (lastQuery.isBlank()) track.title else lastQuery)
            finish()
        }, { track ->
            player.append(listOf(track))
            Motion.swapText(summary, "Added \"${track.title}\" to the queue")
        })
        adapter.updateNowPlaying(player.current()?.uri)
        list.adapter = adapter
        summary.text = "${library.size} songs indexed"
        lyricIndex = LyricIndex(this)

        findViewById<View>(R.id.searchBack).setOnClickListener { finish() }
        clear.setOnClickListener {
            input.setText("")
            Motion.pop(clear, 0.9f)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                // Show or hide the × as soon as there is something to clear.
                val show = text.isNotEmpty()
                if ((clear.visibility == View.VISIBLE) != show) {
                    clear.visibility = if (show) View.VISIBLE else View.GONE
                    clear.alpha = if (show) 0f else 1f
                    if (show) clear.animate().alpha(1f).setDuration(140L).start()
                }
                main.removeCallbacks(debounce)
                main.postDelayed(debounce, DEBOUNCE_MS)
            }
        })
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH) {
                main.removeCallbacks(debounce)
                runQuery(input.text.toString())
                if (lastQuery.isNotBlank() && results.isNotEmpty()) prefs.noteRecentQuery(lastQuery)
                true
            } else false
        }
        input.requestFocus()
        list.visibility = View.GONE

        // Header rises, input follows a beat later, so the screen assembles.
        Motion.riseIn(findViewById(R.id.searchHeaderRow), riseDp = 10f)
        Motion.riseIn(discover, delayMs = 90L, riseDp = 16f)
        buildDiscover()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(debounce)
    }

    // ------------------------------------------------------------- discover

    /**
     * The idle state: recent searches, artists, genres. Rebuilt rather than
     * cached because it depends on history that changes while the app is open.
     */
    private fun buildDiscover() {
        discoverIsIdle = true
        discoverBody.removeAllViews()
        val recent = prefs.recentQueries()
        if (recent.isNotEmpty()) {
            val header = Discover.section(this, "Recent searches")
            val clearAll = TextView(this).apply {
                text = "Clear"
                textSize = 12f
                setTextColor(Theme.colors(this@SearchActivity).accent)
                setPadding(Discover.dp(this@SearchActivity, 10), 0, 0, 0)
                isClickable = true
                setOnClickListener {
                    prefs.clearRecentQueries()
                    buildDiscover()
                }
            }
            (header as LinearLayout).addView(clearAll)
            discoverBody.addView(header)
            discoverBody.addView(Discover.chips(this, recent.take(8)) { phrase ->
                input.setText(phrase)
                input.setSelection(phrase.length)
                main.removeCallbacks(debounce)
                runQuery(phrase)
                prefs.noteRecentQuery(phrase)
            })
            discoverBody.addView(Discover.gap(this, 22))
        }

        // Artists, with a cover so the shelf is visual rather than a word list.
        val artists = library
            .filter { it.artist.isNotBlank() }
            .groupBy { it.artist }
            .map { (name, tracks) ->
                name to (tracks.firstOrNull { it.albumId > 0L } ?: tracks.first())
            }
            .sortedByDescending { (name, _) -> library.count { it.artist == name } }
            .take(8)
        if (artists.isNotEmpty()) {
            discoverBody.addView(Discover.section(this, "Start with an artist"))
            discoverBody.addView(Discover.artistRow(this, artists) { name ->
                input.setText(name)
                input.setSelection(name.length)
                main.removeCallbacks(debounce)
                runQuery(name)
                prefs.noteRecentQuery(name)
            })
            discoverBody.addView(Discover.gap(this, 22))
        }

        // Real genre tags where the background pass has read them, and the
        // name-based guess only for songs whose file carries none.
        val tags = com.lyricssync.app.storage.Prefs(this)
        val rules = if (!tags.splitTags) com.lyricssync.app.media.TagSplit.Rules.NONE
            else com.lyricssync.app.media.TagSplit.Rules.fromNames(tags.tagSeparators)
        val genres = com.lyricssync.app.ui.Grouping.genres(this, library, tags.genreEntries(), rules)
            .sortedByDescending { it.tracks.size }
            .take(6)
            .map { it.name }
        if (genres.isNotEmpty()) {
            discoverBody.addView(Discover.section(this, "Browse by genre"))
            discoverBody.addView(Discover.chips(this, genres) { name ->
                input.setText(name)
                input.setSelection(name.length)
                main.removeCallbacks(debounce)
                runQuery(name)
            })
        }

        if (recent.isEmpty() && artists.isEmpty() && genres.isEmpty()) {
            discoverBody.addView(
                Discover.emptyState(
                    this,
                    "\uD83D\uDD0D",
                    "Nothing indexed yet",
                    "Allow music access and your songs, artists and albums appear here."
                )
            )
        }
    }

    // --------------------------------------------------------------- query

    private fun runQuery(raw: String) {
        val text = raw.trim().lowercase(Locale.US)
        if (text == lastQuery) return
        lastQuery = text
        clearBanner()
        lyricHits = emptyMap()
        adapter.showLyricLines(emptyMap())
        if (text.isBlank()) {
            results = emptyList()
            adapter.submit(emptyList())
            Motion.fade(list, false, 120L)
            // Coming back from a no-match dead end, the idle column has to be rebuilt.
            if (!discoverIsIdle) {
                discoverIsIdle = true
                buildDiscover()
            }
            Motion.fade(discover, true, 200L)
            Motion.swapText(summary, "${library.size} songs indexed")
            return
        }
        Motion.fade(discover, false, 120L)
        val terms = text.split(' ').filter { it.isNotBlank() }
        val meta = library.filter { track -> terms.all { track.searchKey.contains(it) } }

        // Lyrics are searched alongside the metadata, not after a failure. Someone
        // typing "tumbling down" is not making a mistake with a song title; they are
        // remembering the words. The index reads local files only, so this stays a
        // search box and does not become network traffic.
        showMetadataResults(meta, raw)
        if (LyricSearch.isSearchable(raw)) searchLyrics(raw, meta)
    }

    /** Shows the metadata matches, if any, then leaves the row free for a banner. */
    private fun showMetadataResults(meta: List<Track>, raw: String) {
        results = meta
        adapter.submit(meta)
        if (meta.isEmpty()) {
            list.visibility = View.GONE
            showNoMatches(raw.trim())
        } else {
            showList()
            val label = "${meta.size} match${if (meta.size == 1) "" else "es"} for \"${raw.trim()}\""
            Motion.swapText(summary, label, durationMs = 90L)
        }
    }

    private fun showList() {
        if (list.visibility != View.VISIBLE) {
            list.visibility = View.VISIBLE
            list.alpha = 0f
            list.animate().alpha(1f).setDuration(180L).start()
        }
        list.setSelection(0)
        Motion.revealList(list, maxRows = 8, stepMs = 26L)
    }

    /**
     * Runs the lyric index, then shows whichever of the two result sets is right:
     * songs only, lyrics only, or both — in which case the metadata matches stay and
     * the lyric matches sit under a tappable banner.
     */
    private fun searchLyrics(raw: String, metaMatches: List<Track>) {
        val query = raw.trim()
        lyricIndex.ensure(library) { sources ->
            // A slower keystroke may have replaced the query while the disk was read.
            if (!isFinishing && lastQuery == query.lowercase(Locale.US)) {
                val hits = LyricSearch.search(sources, query)
                if (hits.isNotEmpty()) applyLyricHits(hits, query, metaMatches)
            }
        }
    }

    private fun applyLyricHits(
        hits: List<LyricSearch.Hit>,
        query: String,
        metaMatches: List<Track>
    ) {
        val byUri = library.associateBy { it.uri }
        val found = hits.mapNotNull { hit -> byUri[hit.trackKey]?.let { it to hit } }
        if (found.isEmpty()) return
        val hitByUri = found.associate { (track, hit) -> track.uri to hit }

        if (metaMatches.isEmpty()) {
            // Nothing by name, but the words are there: the lyric results *are* the
            // results, showing the line that matched under each title.
            lyricHits = hitByUri
            results = found.map { it.first }
            adapter.showLyricLines(found.associate { (track, hit) -> track.uri to LyricSearch.snippet(hit.line, query) })
            adapter.submit(results)
            showList()
            Motion.fade(discover, false, 120L)
            val label = "${found.size} song${if (found.size == 1) "" else "s"} by their lyrics"
            Motion.swapText(summary, label, durationMs = 90L)
            showBanner(
                "Found in the lyrics",
                "No title matches \"$query\" — these songs contain it",
                null
            )
            return
        }

        // Both kinds matched: keep the named songs and offer the lyric ones below.
        showBanner(
            "${found.size} more song${if (found.size == 1) "" else "s"} contain \"$query\"",
            "Tap to also search the lyrics",
            found.size
        ) {
            lyricHits = hitByUri
            results = found.map { it.first }
            adapter.showLyricLines(found.associate { (track, hit) -> track.uri to LyricSearch.snippet(hit.line, query) })
            adapter.submit(results)
            showList()
            Motion.swapText(summary, "${found.size} song${if (found.size == 1) "" else "s"} by their lyrics", durationMs = 90L)
        }
    }

    /**
     * The strip above the results.
     *
     * [onTap] null means it is a label, not a button: when the lyric results *are*
     * what is being shown there is nothing to switch to, so it must not look
     * pressable.
     */
    private fun showBanner(title: String, detail: String, count: Int?, onTap: (() -> Unit)? = null) {
        banner?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val colors = Theme.colors(this)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = Theme.rounded(
                Theme.withAlpha(colors.accent, if (onTap != null) 0x22 else 0x14),
                14f * density,
                Theme.withAlpha(colors.accent, 0x33)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val side = dp(16)
                setMargins(side, dp(4), side, dp(8))
            }
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        text.addView(TextView(this).apply {
            this.text = title
            textSize = 13.5f
            setTextColor(colors.textPrimary)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        text.addView(TextView(this).apply {
            this.text = detail
            textSize = 11.5f
            setTextColor(colors.textSecondary)
        })
        strip.addView(text)
        if (count != null) {
            strip.addView(TextView(this).apply {
                this.text = "\u266A"
                textSize = 16f
                setTextColor(colors.accent)
            })
        }
        if (onTap != null) {
            strip.isClickable = true
            strip.setOnClickListener {
                onTap()
                Motion.pop(strip, 0.97f)
                strip.animate().alpha(0.6f).setDuration(220L).start()
            }
            Theme.pressable(strip, 0.98f)
        }
        strip.alpha = 0f
        strip.translationY = -8f * density
        strip.animate().alpha(1f).translationY(0f).setDuration(220L).start()

        // The banner lives directly under the summary line, above the list.
        (summary.parent as? android.view.ViewGroup)?.let { parent ->
            val at = parent.indexOfChild(summary) + 1
            parent.addView(strip, at)
        }
        banner = strip
    }

    private fun clearBanner() {
        banner?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        banner = null
    }

    /** Replaces the idle column with a no-matches message and the query echoed. */
    private fun showNoMatches(query: String) {
        discoverIsIdle = false
        discoverBody.removeAllViews()
        discoverBody.addView(
            Discover.emptyState(
                this,
                "\u266A",
                "No matches for \"$query\"",
                "Try fewer words, or an artist name."
            )
        )
        // Nearby artists give the dead end somewhere to go.
        val near = library
            .filter { it.searchKey.contains(query.split(' ').firstOrNull().orEmpty().take(3)) }
            .distinctBy { it.subtitle }
            .take(6)
            .map { it.subtitle to it }
        if (near.isNotEmpty()) {
            discoverBody.addView(Discover.gap(this, 4))
            discoverBody.addView(Discover.section(this, "Did you mean"))
            discoverBody.addView(Discover.artistRow(this, near) { name ->
                input.setText(name)
                input.setSelection(name.length)
                main.removeCallbacks(debounce)
                runQuery(name)
            })
        }
        Motion.fade(discover, true, 200L)
    }

    private companion object {
        /** Long enough to swallow a fast typist, short enough to feel instant. */
        const val DEBOUNCE_MS = 140L
    }
}
