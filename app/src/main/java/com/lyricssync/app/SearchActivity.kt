package com.lyricssync.app

import android.app.Activity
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
            // One tap plays and drops back to the player, like a search should.
            PlaybackService.start(this)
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

        val genres = com.lyricssync.app.ui.Grouping.genres(this, library)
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
        results = library.filter { track -> terms.all { track.searchKey.contains(it) } }
        adapter.submit(results)
        if (results.isEmpty()) {
            list.visibility = View.GONE
            showNoMatches(raw.trim())
        } else {
            if (list.visibility != View.VISIBLE) {
                list.visibility = View.VISIBLE
                list.alpha = 0f
                list.animate().alpha(1f).setDuration(180L).start()
            }
            list.setSelection(0)
            // Each narrowing of the query cascades the rows again, so the list
            // reads as re-assembling rather than just changing its contents.
            Motion.revealList(list, maxRows = 8, stepMs = 26L)
        }
        // Count rolls over instead of snapping to the new number.
        val label = if (results.isEmpty()) {
            "No matches for \"${raw.trim()}\""
        } else {
            "${results.size} match${if (results.size == 1) "" else "es"} for \"${raw.trim()}\""
        }
        Motion.swapText(summary, label, durationMs = 90L)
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
