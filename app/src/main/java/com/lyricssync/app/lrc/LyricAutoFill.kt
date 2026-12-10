package com.lyricssync.app.lrc

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.Song
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fills in the lyrics a library is missing, quietly, after it loads.
 *
 * The app already had a one-song-at-a-time version of this: open a song with no
 * lyrics and it looks them up. That leaves the other six hundred songs empty until
 * you happen to play each one, which is not a library feature, it is a chore. This
 * runs the same lookups ([LyricsFinder]) while nothing is happening.
 *
 * Rules it follows, all of them chosen so the user never has to notice it:
 *
 *  - **Only songs with nothing.** Anything with a sibling `.lrc`, a stored copy or
 *    written demo lyrics is skipped before a request is made.
 *  - **One worker, gently paced.** [LyricsCoverage.PAUSE_MS] between songs, at most
 *    [LyricsCoverage.MAX_PER_PASS] per pass, and a new pass never starts on top of a
 *    running one.
 *  - **Failures are remembered for days.** A local file LRCLIB has never heard of
 *    is not retried on every launch.
 *  - **Saves where the app already looks.** Same store id as the sheet and the
 *    floating card, so an auto-filled song opens with lyrics and no second code
 *    path exists to keep in sync.
 *  - **Silent.** No notification, no dialog, no progress bar. The only output is a
 *    toast at the end of a pass that actually changed something, and a count in
 *    Settings.
 */
object LyricAutoFill {

    /** Called on the main thread when a pass ends, with what it managed. */
    var onFinished: ((LyricsCoverage.Result) -> Unit)? = null

    /** Called on the main thread after each song, for an open progress sheet. */
    var onProgress: ((done: Int, total: Int, title: String) -> Unit)? = null

    private val running = AtomicBoolean(false)

    /** Set by [stop]; the loop checks it between songs, never mid-request. */
    private val cancelled = AtomicBoolean(false)

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lyric-autofill").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private val main = Handler(Looper.getMainLooper())

    /** True while a pass is walking the library. */
    val isRunning: Boolean get() = running.get()

    /**
     * Starts a pass if one is not already going. Safe to call from every library
     * load: the guard makes repeat calls free, and the small delay keeps the fill
     * from competing with the library query it was triggered by.
     */
    fun start(context: Context, delayMs: Long = 4_000L) {
        val prefs = Prefs(context)
        if (!prefs.autoFillLyrics || !prefs.onlineLyrics) return
        if (!running.compareAndSet(false, true)) return
        cancelled.set(false)
        val app = context.applicationContext
        main.postDelayed({ worker.execute { runPass(app, prefs) } }, delayMs)
    }

    /** Asks the current pass to stop after the song it is on. */
    fun stop() {
        cancelled.set(true)
    }

    private fun runPass(app: Context, prefs: Prefs) {
        var saved = 0
        var missing = 0
        try {
            val store = LyricsStore.library(app.filesDir)
            val library = runCatching { MediaRepository(app).loadLibrary() }.getOrDefault(emptyList())
            if (library.isEmpty()) {
                finish(LyricsCoverage.Result(0, 0, cancelled.get()))
                return
            }
            // One read of the store, then a set lookup per song: a pass over a big
            // library must not re-read a folder per track.
            val storedIds = runCatching {
                store.songs().filter { it.lrc.isNotBlank() }.map { it.id }.toSet()
            }.getOrDefault(emptySet())
            val demo = com.lyricssync.app.demo.DemoLyrics.writtenTitles
            val failures = prefs.lyricFillFailures()
            val now = System.currentTimeMillis()
            val queue = LyricsCoverage.candidates(
                songs = library.map {
                    LyricsCoverage.Candidate(
                        uri = it.uri,
                        title = it.title,
                        artist = it.subtitle,
                        durationMs = it.durationMs,
                        path = it.folder
                    )
                },
                storedIds = storedIds,
                siblingExists = { path -> MediaRepository.siblingLrc(path)?.let { it.exists() && it.length() > 0 } == true },
                demoTitles = demo,
                failedAt = failures,
                now = now
            ).take(LyricsCoverage.MAX_PER_PASS)

            if (queue.isEmpty()) {
                prefs.lyricFillFinishedAt = now
                finish(LyricsCoverage.Result(0, 0, cancelled.get()))
                return
            }

            queue.forEachIndexed { index, song ->
                if (cancelled.get()) return@forEachIndexed
                main.post { onProgress?.invoke(index, queue.size, song.title) }
                val found = runCatching {
                    LyricsFinder.lookup(song.title, song.artist, song.durationMs, prefs.estimateTiming)
                }.getOrNull()
                if (found == null || !LyricsCoverage.worthSaving(found.text)) {
                    missing += 1
                    prefs.noteLyricFillFailure(song.uri)
                } else {
                    saved += runCatching { save(app, store, song, found) }.getOrDefault(false)
                        .let { if (it) 1 else 0 }
                    if (saved > 0) prefs.clearLyricFillFailure(song.uri)
                }
                main.post { onProgress?.invoke(index + 1, queue.size, song.title) }
                Thread.sleep(LyricsCoverage.PAUSE_MS)
            }
            prefs.lyricFillFinishedAt = System.currentTimeMillis()
            finish(LyricsCoverage.Result(saved, missing, cancelled.get()))
        } catch (t: Throwable) {
            // A background convenience must never crash the player.
            finish(LyricsCoverage.Result(saved, missing, true))
        } finally {
            running.set(false)
        }
    }

    /** Writes one found document into the store under the id the sheet reads. */
    private fun save(
        app: Context,
        store: LyricsStore,
        song: LyricsCoverage.Candidate,
        found: FoundLyrics
    ): Boolean {
        val id = LyricsCoverage.storeId(song.uri)
        val lines = Lrc.parse(found.text).sorted().lines
        if (lines.isEmpty()) return false
        val existing = store.song(id)
        if (existing != null) {
            store.save(existing.copy(lrc = found.text, source = found.source))
            return true
        }
        store.save(
            Song(
                id = id,
                title = song.title,
                artist = song.artist,
                audioName = song.title,
                lrc = found.text,
                source = found.source,
                durationMs = song.durationMs
            )
        )
        return true
    }

    private fun finish(result: LyricsCoverage.Result) {
        main.post { onFinished?.invoke(result) }
    }

    /** Convenience for the caller that only wants "which of these still need work". */
    fun needsLyrics(track: Track, storedIds: Set<String>): Boolean =
        LyricsCoverage.storeId(track.uri) !in storedIds &&
            MediaRepository.siblingLrc(track.folder) == null
}
