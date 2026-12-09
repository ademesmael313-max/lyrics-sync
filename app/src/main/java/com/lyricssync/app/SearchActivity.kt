package com.lyricssync.app

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import com.lyricssync.app.demo.DemoContent
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.ui.TrackListAdapter
import com.lyricssync.app.ui.TrackRow
import java.io.File
import java.util.Locale

/** Instant search across title, artist, album and folder. */
class SearchActivity : Activity() {

    private lateinit var player: PlayerController
    private lateinit var adapter: TrackListAdapter
    private lateinit var summary: TextView
    private var library: List<Track> = emptyList()
    private var results: List<Track> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)
        player = PlayerController.get(this)
        Theme.apply(this)
        Theme.watch(this)

        val input = findViewById<EditText>(R.id.searchInput)
        val list = findViewById<ListView>(R.id.searchResults)
        summary = findViewById(R.id.searchSummary)

        library = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
            .ifEmpty { DemoContent.ensureRendered(File(filesDir, "demo")) }

        adapter = TrackListAdapter(TrackRow.Subtitle.ARTIST_ALBUM, { track, index ->
            player.play(results, index, "Search")
            finish()
        }, { track ->
            player.append(listOf(track))
            summary.text = "Added \"${track.title}\" to the queue"
        })
        adapter.updateNowPlaying(player.current()?.uri)
        list.adapter = adapter
        summary.text = "${library.size} songs indexed"

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                query(s?.toString().orEmpty())
            }
        })
        input.requestFocus()
        list.visibility = View.GONE
    }

    private fun query(raw: String) {
        val list = findViewById<ListView>(R.id.searchResults)
        val text = raw.trim().lowercase(Locale.US)
        if (text.isBlank()) {
            results = emptyList()
            adapter.submit(emptyList())
            list.visibility = View.GONE
            summary.text = "${library.size} songs indexed"
            return
        }
        val terms = text.split(' ').filter { it.isNotBlank() }
        results = library.filter { track -> terms.all { track.searchKey.contains(it) } }
        adapter.submit(results)
        list.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
        summary.text = if (results.isEmpty()) {
            "No matches for \"$raw\""
        } else {
            "${results.size} match${if (results.size == 1) "" else "es"} for \"$raw\""
        }
    }
}
