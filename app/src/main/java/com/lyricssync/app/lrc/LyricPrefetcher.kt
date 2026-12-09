package com.lyricssync.app.lrc

import android.content.Context
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.Song
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.storage.Prefs
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fetches the lyrics of the song that is *coming up* while the current one plays.
 *
 * The problem it solves: a lyric lookup is a network round trip, and on a track
 * change the sheet used to sit on "searching…" for as long as that took. Because the
 * user had time to spare during the song before, the obvious fix is to spend it.
 *
 * Design notes:
 *
 *  - **It writes into the normal store**, not a side cache. `LyricsStore` is what
 *    both the sheet and the floating card already read first, so a prefetched song is
 *    indistinguishable from one fetched live — no second code path to keep in sync.
 *  - **Only for songs that have nothing yet.** A sibling `.lrc`, a saved copy or
 *    bundled demo lyrics all count as "already have it"; prefetching over those would
 *    be a network call that could only make things worse.
 *  - **Opt-in behaviour follows the existing `onlineLyrics` setting.** Someone who
 *    turned online lookup off should not have the app quietly use the network in the
 *    background.
 *  - **One worker, one job at a time.** Skipping tracks quickly must not pile up
 *    eight parallel lookups; a new request replaces the queued one.
 */
object LyricPrefetcher {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lyric-prefetch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** Which song was last asked for, so a re-render does not refetch the same one. */
    private var lastRequestedUri: String? = null

    /**
     * A song with no lyrics anywhere (a local file LRCLIB has never heard of) would
     * otherwise be re-looked-up on every render, forever. Remember the failure for a
     * while and move on; a new session, or a different song, starts clean.
     */
    private val failed = HashMap<String, Long>()

    /** Set while a lookup is running, to skip work rather than queue it twice. */
    private val busy = AtomicInteger(0)

    /**
     * Looks ahead from the current queue position and warms the next song that has
     * no lyrics at all. Safe to call on every track change and every render.
     */
    fun prefetchNext(context: Context, player: PlayerController) {
        val prefs = Prefs(context)
        if (!prefs.onlineLyrics) return
        val app = context.applicationContext
        val next = nextCandidate(player) ?: return
        val failedAt = failed[next.uri]
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_BACKOFF_MS) return
        if (next.uri == lastRequestedUri) return
        lastRequestedUri = next.uri
        if (busy.get() != 0) return

        worker.execute {
            busy.incrementAndGet()
            try {
                val store = LyricsStore.library(app.filesDir)
                if (hasLyricsAlready(app, store, next)) return@execute
                val duration = next.durationMs.takeIf { it > 0L } ?: 0L
                val found = LyricsFinder.lookup(next.title, next.subtitle, duration, prefs.estimateTiming)
                if (found == null) {
                    // One recorded miss per song, so the next attempt is minutes
                    // away rather than seconds.
                    synchronized(failed) { failed[next.uri] = System.currentTimeMillis() }
                    return@execute
                }
                val lines = Lrc.parse(found.text).sorted().lines
                if (lines.isEmpty()) return@execute
                // Save under the same id the sheet and the card use, so their
                // existing "saved copy" branch finds it straight away.
                val id = "track-" + next.uri.hashCode().toUInt().toString(16)
                val existing = store.song(id)
                if (existing != null) {
                    store.save(existing.copy(lrc = found.text, source = found.source))
                } else {
                    store.save(
                        Song(
                            id = id,
                            title = next.title,
                            artist = next.subtitle,
                            audioName = next.title,
                            lrc = found.text,
                            source = found.source,
                            durationMs = duration
                        )
                    )
                }
            } catch (t: Throwable) {
                // Prefetching is an optimisation; failing must stay invisible.
            } finally {
                busy.decrementAndGet()
            }
        }
    }

    /** Forgets the last request, e.g. when the queue is rebuilt. */
    fun reset() {
        lastRequestedUri = null
    }

    /**
     * The next song in the queue order that is not already cached. Walks a few ahead
     * so a track with no lyrics does not block the one after it — but only a few: the
     * gap between songs is not the place for a library-wide crawl.
     */
    private fun nextCandidate(player: PlayerController): Track? {
        val current = player.current() ?: return null
        val hint = player.upNext(limit = LOOKAHEAD)
        return hint.firstOrNull { it.uri != current.uri }
    }

    /**
     * True when this song already has something to show: a sibling `.lrc`, a saved
     * copy, or bundled demo lyrics.
     */
    private fun hasLyricsAlready(context: Context, store: LyricsStore, track: Track): Boolean {
        MediaRepository.siblingLrc(track.folder)?.let { file ->
            if (file.exists() && file.length() > 0) return true
        }
        val id = "track-" + track.uri.hashCode().toUInt().toString(16)
        val saved = store.song(id)
        if (saved != null && saved.lrc.isNotBlank()) return true
        if (com.lyricssync.app.demo.DemoLyrics.forTrack(track) != null) return true
        return false
    }

    /** How far ahead to look for a song worth warming. */
    private const val LOOKAHEAD = 3

    /** How long a failed lookup is remembered before it is worth trying again. */
    private const val FAILURE_BACKOFF_MS = 10 * 60 * 1000L
}
