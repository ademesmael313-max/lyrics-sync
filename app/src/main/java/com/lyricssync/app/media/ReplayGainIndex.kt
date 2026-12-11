package com.lyricssync.app.media

import android.content.Context
import com.lyricssync.app.storage.Prefs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads the ReplayGain tags of every file in the library once, in the background, and
 * answers "what gain does this song want?" for the player.
 *
 * The values themselves are tiny (a double per song, a double per album), so they live
 * in memory rather than in [Prefs]: unlike a genre, a gain has to be available on the
 * tick a track loads, and it is worthless after the app is killed. A pass over a large
 * library therefore repeats at launch, which is why it is the *cheapest* kind of pass:
 * it reads a 256 KB window per file, only for files it has not already answered for,
 * and on the same low-priority single worker [TagIndex] uses.
 *
 * Keyed by URI for the track gain. The album gain is keyed by MediaStore album id,
 * because the same album tag is repeated in every one of its files and the point of
 * album mode is that the whole album moves together.
 */
object ReplayGainIndex {

    /** track gain in dB, keyed by track URI; absent means "no tag here". */
    private val trackGain = ConcurrentHashMap<String, Double>()

    /** album gain in dB, keyed by album id. */
    private val albumGain = ConcurrentHashMap<Long, Double>()

    /** URIs already looked at, including the ones with no tag, so they are not re-read. */
    private val seen = ConcurrentHashMap<String, Boolean>()

    private val found = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "replaygain").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** Called on the main thread after a pass, with how many songs carried a tag. */
    var onFinished: ((found: Int) -> Unit)? = null

    val isRunning: Boolean get() = running.get()

    /** How many songs in the library have a usable gain, after the last pass. */
    fun count(): Int = found.get()

    /**
     * Starts a pass when levelling is on and one is not already running.
     *
     * Repeated calls are free (the guard plus [seen]), which is what lets both the
     * library screen and the Settings toggle call it without coordinating.
     */
    fun start(context: Context, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val prefs = Prefs(context.applicationContext)
        if (!prefs.replayGain) return
        if (!running.compareAndSet(false, true)) return
        worker.execute {
            try {
                for (track in tracks) {
                    val uri = track.uri
                    if (uri.isBlank() || seen.putIfAbsent(uri, true) != null) continue
                    val readings = readingsOf(track)
                    val trackDb = readings.first
                    val albumDb = readings.second
                    if (trackDb != null) {
                        trackGain[uri] = trackDb
                        found.incrementAndGet()
                    }
                    if (albumDb != null && track.albumId > 0L) {
                        albumGain.putIfAbsent(track.albumId, albumDb)
                    }
                }
            } catch (t: Throwable) {
                // Levelling is a comfort feature; a bad file must not take the app down.
            } finally {
                running.set(false)
                android.os.Handler(android.os.Looper.getMainLooper()).post { onFinished?.invoke(found.get()) }
            }
        }
    }

    /** Reads one file's gain tags. Split out so it can be called directly by a test. */
    fun readingsOf(track: Track): Pair<Double?, Double?> {
        val path = MediaRepository.pathOf(track) ?: return null to null
        val file = java.io.File(path)
        if (!file.exists() || file.length() == 0L) return null to null
        // ID3v2 first: taggers that write MP3 put ReplayGain in a TXXX frame, which the
        // ID3 reader exposes by its description, so the usual key lookup works.
        val id3 = runCatching { TagReader.readId3(file) }.getOrDefault(emptyMap())
        val fromId3 = ReplayGain.readings(id3)
        if (fromId3.first != null || fromId3.second != null) return fromId3
        // Then the plain-text tag blocks: Vorbis comments and APE tags.
        return ReplayGain.readings(ReplayGain.fromFile(file))
    }

    /**
     * The gain for one song, in dB, before clamping; 0 when it has none.
     *
     * [basis] comes from the preference and decides whether a song follows its own
     * level or its album's. Falling back the other way matters: a file tagged only
     * with an album gain is common in albums ripped with album mode on.
     */
    fun gainDb(uri: String, albumId: Long, basis: ReplayGain.Basis): Double =
        ReplayGain.pick(
            track = trackGain[uri]?.let { ReplayGain.Reading(it, ReplayGain.Source.TRACK) },
            album = albumGain[albumId]?.let { ReplayGain.Reading(it, ReplayGain.Source.ALBUM) },
            basis = basis
        ) ?: 0.0

    /** Amplitude multiplier for a song; 1.0 when it has no tag or levelling is off. */
    fun linear(uri: String, albumId: Long, basis: ReplayGain.Basis): Float =
        ReplayGain.linear(gainDb(uri, albumId, basis))

    /**
     * Test seam: install a reading without touching a file.
     *
     * Public rather than internal only because the unit tests are compiled as a
     * separate module here; nothing in the app calls it.
     */
    fun put(uri: String, albumId: Long, trackDb: Double?, albumDb: Double?) {
        seen[uri] = true
        if (trackDb != null) {
            trackGain[uri] = trackDb
            found.incrementAndGet()
        }
        if (albumDb != null && albumId > 0L) albumGain.putIfAbsent(albumId, albumDb)
    }

    fun clear() {
        trackGain.clear()
        albumGain.clear()
        seen.clear()
        found.set(0)
    }
}
