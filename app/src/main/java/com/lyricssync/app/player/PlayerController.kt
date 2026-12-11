package com.lyricssync.app.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.lyricssync.app.media.Track
import java.io.File

/**
 * MediaPlayer wrapper that serves both the music player and the lyrics feature.
 *
 * It owns the only MediaPlayer in the app, exposes the small surface both
 * screens need, and reports state through a single listener so the UI, the
 * notification and the lyric sheet all stay in sync.
 */
class PlayerController(private val context: Context) {

    interface Listener {
        fun onTrackChanged(track: Track?) {}
        fun onStateChanged(playing: Boolean) {}
        fun onProgress(positionMs: Long, durationMs: Long) {}
        fun onQueueChanged() {}

        /** A new audio session exists (track change); effects must re-attach. */
        fun onAudioSession(sessionId: Int) {}
    }

    /** Where you were in each song, so a long album is resumable. */
    val resumePoints = ResumePoints(context)

    /** Set by the screens that mean "start this from the top", consumed on load. */
    private var playFromStart = false

    /** Restored settings, needed by the sleep timer's fade toggle. */
    private val prefs = com.lyricssync.app.storage.Prefs(context)

    private val handlers = ArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    /**
     * Audio session of the current [MediaPlayer]. The equalizer must be attached
     * to this session — attaching it to session 0 (the old code) builds an
     * Equalizer that is not wired to any output, so every band change was lost.
     */
    var audioSessionId: Int = 0
        private set
    private var focusRequest: AudioFocusRequest? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val queue = Queue()

    /**
     * One sleep timer for the whole app. It used to be created per screen, so a
     * timer armed from Settings was a different object with an empty callback
     * and never paused anything.
     */
    val sleepTimer = SleepTimer(
        onExpire = { pause() },
        // The fade multiplies the output gain rather than calling setVolume directly,
        // so it layers under ducking and the user's own volume instead of fighting them.
        onFade = { level ->
            fadeLevel = level.coerceIn(0f, 1f)
            applyOutputGains()
        },
        // A line from the lyric sheet, when one is loaded: the fade ends on the line
        // instead of mid-word. Null means the timer just fades on its own clock.
        onLineBoundary = { lineBoundaryMs },
        fadeEnabled = { prefs.sleepFadeOut }
    )

    var isPlaying: Boolean = false
        private set

    /** When set, playback is driven by the paused clock (used for videos/external songs). */
    var virtualMode: Boolean = false
        private set

    private var virtualPosition = 0L
    private var virtualStartedAt = 0L
    var virtualDuration: Long = 240_000L

    val durationMs: Long
        get() = if (virtualMode) virtualDuration else (player?.duration?.toLong() ?: 0L)

    val positionMs: Long
        get() {
            if (virtualMode) {
                return if (isPlaying) {
                    (System.currentTimeMillis() - virtualStartedAt).coerceIn(0L, virtualDuration)
                } else {
                    virtualPosition
                }
            }
            return runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
        }

    fun current(): Track? = queue.current()

    /** Plays the next track (used by the sleep timer to stop gracefully). */
    fun skipNext() = next()

    fun addListener(listener: Listener) {
        if (listener !in handlers) handlers += listener
    }

    fun removeListener(listener: Listener) {
        handlers -= listener
    }

    // ------------------------------------------------------------------ queue

    /** Plays [tracks] starting at [index]; [origin] labels the screen it came from. */
    fun play(tracks: List<Track>, index: Int, origin: String = "") {
        queue.set(tracks, index, origin)
        virtualMode = false
        loadCurrent(autoPlay = true)
        notifyQueue()
    }

    fun playTrack(track: Track, from: List<Track> = listOf(track), origin: String = "") {
        val index = from.indexOfFirst { it.sameAs(track) }.coerceAtLeast(0)
        play(if (from.isEmpty()) listOf(track) else from, index, origin)
    }

    fun next() {
        val index = queue.nextIndex() ?: return stopAtEnd()
        queue.moveTo(index)
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    fun previous() {
        // Standard behaviour: restart the song unless we are in the first 3 s.
        if (positionMs > 3_000L) {
            seekTo(0)
            return
        }
        val index = queue.previousIndex() ?: return seekTo(0)
        queue.moveTo(index)
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    /**
     * Moves [steps] songs forward (positive) or back (negative) in one go, and starts
     * playing.
     *
     * Different from calling [next] repeatedly: the destination comes from the same
     * ordered walk the queue controls already use, so shuffle and repeat behave
     * identically, and the songs in between are never started — each of which would
     * fire a listener callback, load an audio file and write a resume point.
     *
     * Deliberately does **not** apply [previous]'s "restart if past 3 seconds" rule: a
     * swipe down means "the song before this one", not "start this one again". When
     * there is nothing in that direction it does nothing, which is what makes a swipe
     * past the end of the queue safe.
     */
    fun skip(steps: Int) {
        if (steps == 0) return
        val destination = queue.destination(steps) ?: return
        queue.moveTo(destination)
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    fun jumpTo(index: Int) {
        if (!queue.moveTo(index)) return
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    fun enqueueNext(tracks: List<Track>) {
        queue.insertNext(tracks)
        notifyQueue()
    }

    fun append(tracks: List<Track>) {
        queue.append(tracks)
        notifyQueue()
    }

    fun removeAt(index: Int) {
        val wasCurrent = index == queue.currentIndex()
        if (!queue.removeAt(index)) return
        if (queue.isEmpty) {
            stop()
        } else if (wasCurrent) {
            loadCurrent(autoPlay = isPlaying)
        }
        notifyQueue()
    }

    /**
     * Moves a queue row. Playback is **not** interrupted: reordering is a change to
     * what comes next, and reloading the current track just to show a moved row
     * would restart the song the user is listening to.
     */
    fun reorder(from: Int, to: Int) {
        if (from == to) return
        queue.reorder(from, to)
        notifyQueue()
    }

    fun toggleShuffle(): Boolean {
        val on = queue.toggleShuffle()
        notifyQueue()
        return on
    }

    fun cycleRepeat(): RepeatMode {
        val mode = queue.cycleRepeat()
        notifyQueue()
        return mode
    }

    // -------------------------------------------------------------- transport

    fun toggle() = if (isPlaying) pause() else resume()

    fun resume() {
        val track = current() ?: return
        if (virtualMode) {
            virtualStartedAt = System.currentTimeMillis() - virtualPosition
            isPlaying = true
            requestFocus()
            startTicker()
            notifyState()
            return
        }
        val mp = player
        if (mp == null) {
            loadCurrent(autoPlay = true)
            return
        }
        runCatching {
            if (mp.currentPosition >= mp.duration - 300) mp.seekTo(0)
            mp.start()
        }
        isPlaying = true
        requestFocus()
        startTicker()
        notifyState()
        onTrackMaybeChanged(track)
    }

    fun pause() {
        if (!isPlaying) return
        if (virtualMode) {
            virtualPosition = positionMs
        } else {
            runCatching { player?.pause() }
        }
        isPlaying = false
        stopTicker()
        abandonFocus()
        notifyState()
        notifyProgress()
    }

    fun stop() {
        stopTicker()
        isPlaying = false
        runCatching { player?.stop() }
        runCatching { player?.reset() }
        virtualPosition = 0L
        notifyState()
        notifyProgress()
    }

    fun seekTo(ms: Long) {
        if (virtualMode) {
            virtualPosition = ms.coerceIn(0L, virtualDuration)
            virtualStartedAt = System.currentTimeMillis() - virtualPosition
        } else {
            runCatching { player?.seekTo(ms.coerceIn(0L, durationMs).toInt()) }
        }
        notifyProgress()
    }

    /**
     * Starts the next load of the current track from the beginning.
     *
     * Used by the places where tapping a song clearly means "play it", not "continue
     * it" — a search result, a queue row, a playlist entry.
     */
    fun playFromStartNext() {
        playFromStart = true
    }

    /** Resumes if there is a saved position worth using. */
    private fun consumeResume(track: Track, mp: MediaPlayer) {
        val forceTop = playFromStart
        playFromStart = false
        if (forceTop || !prefs.resumePlayback) return
        val saved = resumePoints.position(track.uri)
        val duration = runCatching { mp.duration.toLong() }.getOrDefault(0L)
        if (!ResumePoints.isWorthResuming(saved, duration)) return
        runCatching { mp.seekTo(saved.toInt()) }
    }

    /**
     * Remembers the position of the current track while it plays.
     *
     * Called from the ticker, which already runs four times a second, rather than
     * writing on every progress event from every screen: the store is shared
     * preferences, and a write per frame would be absurd. Throttled to
     * [RESUME_WRITE_MS].
     */
    private fun recordResumePoint() {
        if (!prefs.resumePlayback) return
        val track = current() ?: return
        if (virtualMode) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastResumeWrite < RESUME_WRITE_MS) return
        lastResumeWrite = now
        val position = positionMs
        val duration = durationMs
        resumePoints.save(track.uri, position, duration)
    }

    private var lastResumeWrite = 0L

    /** The next [limit] tracks in play order; see [Queue.upcoming]. */
    fun upNext(limit: Int = 3): List<com.lyricssync.app.media.Track> = queue.upcoming(limit)

    fun nudge(deltaMs: Long) = seekTo(positionMs + deltaMs)

    /** Switches to a clock-driven song (no audio file), used by the lyric sync screen. */
    fun useVirtualClock(durationMs: Long, startAt: Long = 0L) {
        releasePlayer()
        virtualMode = true
        virtualDuration = durationMs.coerceAtLeast(30_000L)
        virtualPosition = startAt
        isPlaying = false
        notifyState()
        notifyProgress()
    }

    private var volumeLevel = 1f
    private var balanceLevel = 0f
    private var duckFactor = 1f

    /** Sleep-timer fade, 1 while awake. Kept apart from [volumeLevel] so it restores. */
    private var fadeLevel = 1f

    /**
     * Where the next lyric line starts, in ms from the current track's beginning,
     * or -1 when nothing is loaded. The lyric screen keeps this up to date so the
     * sleep fade can end on a line rather than in the middle of a word.
     */
    var lineBoundaryMs: Long = -1L

    /** 0.5x – 2.0x, applied to every newly prepared player. */
    private var speedLevel = 1f

    /**
     * Playback speed.
     *
     * Slow speeds are genuinely useful for a lyrics app: 0.75x to read along with a
     * language you are learning, 1.5x to skim an album. `PlaybackParams` needs
     * API 23 and the speed must also be re-applied after the player is reset, which
     * [loadCurrent] does below — MediaPlayer drops it on every new data source.
     */
    fun setSpeed(speed: Float) {
        speedLevel = speed.coerceIn(0.5f, 2f)
        applySpeed()
    }

    val speed: Float get() = speedLevel

    private fun applySpeed() {
        val mp = player ?: return
        // Audio-only, pitch preserved: a chipmunk vocal would be useless here.
        runCatching {
            mp.playbackParams = mp.playbackParams.setSpeed(speedLevel)
        }
    }

    fun setVolume(level: Float) {
        volumeLevel = level.coerceIn(0f, 1f)
        applyOutputGains()
    }

    /** -1 is all left, 0 is centred, +1 is all right. */
    fun setBalance(balance: Float) {
        balanceLevel = balance.coerceIn(-1f, 1f)
        applyOutputGains()
    }

    /** Single place that turns volume, balance and ducking into the two gains. */
    private fun applyOutputGains() {
        val base = volumeLevel * duckFactor * fadeLevel
        val left = base * (if (balanceLevel > 0f) 1f - balanceLevel else 1f)
        val right = base * (if (balanceLevel < 0f) 1f + balanceLevel else 1f)
        runCatching { player?.setVolume(left, right) }
    }

    /** Remembered position for a track, 0 when there is none worth using. */
    fun resumePositionOf(uri: String): Long = resumePoints.position(uri)

    fun release() {
        stopTicker()
        abandonFocus()
        releasePlayer()
        EqEngine.release()
        handlers.clear()
    }

    // ----------------------------------------------------------------- internals

    private fun loadCurrent(autoPlay: Boolean) {
        val track = queue.current()
        if (track == null) {
            stop()
            notifyTrack()
            return
        }
        releasePlayer()
        audioSessionId = 0
        val mp = MediaPlayer()
        val prepared = runCatching {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            val uri = Uri.parse(track.uri)
            if (uri.scheme == null || uri.scheme == "file") {
                val file = File(track.folder.ifBlank { track.uri })
                if (file.exists()) mp.setDataSource(file.absolutePath) else mp.setDataSource(track.uri)
            } else {
                mp.setDataSource(context, uri)
            }
            mp.setOnCompletionListener { onCompleted() }
            mp.prepare()
        }.isSuccess
        if (!prepared) {
            // Broken file: skip ahead instead of dying silently.
            runCatching { mp.release() }
            notifyTrack()
            if (queue.size > 1) main.post { next() } else stop()
            return
        }
        player = mp
        audioSessionId = runCatching { mp.audioSessionId }.getOrDefault(0)
        // Volume, balance and the equalizer are re-applied to every new session,
        // so they survive track changes even with the equalizer screen closed.
        val store = com.lyricssync.app.storage.Prefs(context)
        volumeLevel = store.volume
        balanceLevel = store.eqBalance
        speedLevel = store.playbackSpeed
        duckFactor = 1f
        applyOutputGains()
        EqEngine.onSession(context, audioSessionId)
        handlers.toList().forEach { runCatching { it.onAudioSession(audioSessionId) } }
        notifyTrack()
        notifyProgress()
        // MediaPlayer forgets the speed whenever its source changes.
        applySpeed()
        // Resume where this song was left, unless the caller asked for the top: a tap
        // on a library row means "play this song", not "continue this song". The
        // queue restore at launch does want the saved position, and it does not call
        // playFromStartNext(), so the two cases fall out of the same flag.
        consumeResume(track, mp)
        if (autoPlay) {
            runCatching { mp.start() }
            isPlaying = true
            requestFocus()
            startTicker()
            notifyState()
        } else {
            isPlaying = false
            notifyState()
        }
    }

    /** Called when a track reaches its end (also by sleep-timer bookkeeping). */
    var onTrackFinished: (() -> Unit)? = null

    private fun onCompleted() {
        onTrackFinished?.invoke()
        // A song-count sleep timer that expires on this track must not be undone
        // by the automatic advance to the next song.
        if (sleepTimer.onSongFinished()) {
            stopAtEnd()
            return
        }
        val index = queue.nextIndex(auto = true)
        if (index == null) {
            stopAtEnd()
        } else {
            queue.moveTo(index)
            loadCurrent(autoPlay = true)
        }
    }

    private fun stopAtEnd() {
        isPlaying = false
        stopTicker()
        runCatching { player?.seekTo(0) }
        virtualPosition = 0L
        notifyState()
        notifyProgress()
    }

    private fun onTrackMaybeChanged(track: Track) {
        // Hook for notification refresh; the service listens to onTrackChanged.
        if (current()?.sameAs(track) != true) notifyTrack()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            notifyProgress()
            recordResumePoint()
            main.postDelayed(this, 250L)
        }
    }

    private fun startTicker() {
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    private fun stopTicker() = main.removeCallbacks(ticker)

    private fun releasePlayer() {
        val mp = player ?: return
        runCatching {
            mp.stop()
            mp.reset()
            mp.release()
        }
        player = null
    }

    private fun requestFocus() {
        if (focusRequest != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                        // "Duck for notifications" was stored and drawn for ages but
                        // never read: the music either ducked always or, here, would
                        // have ducked with the setting switched off. Honour it now.
                        val store = com.lyricssync.app.storage.Prefs(context)
                        if (store.duckAudio) {
                            duckFactor = 0.25f
                            applyOutputGains()
                        }
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        duckFactor = 1f
                        applyOutputGains()
                    }
                }
            }
            .build()
        runCatching { audioManager.requestAudioFocus(request) }
        focusRequest = request
    }

    private fun abandonFocus() {
        focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        focusRequest = null
    }

    private fun notifyTrack() = handlers.toList().forEach { it.onTrackChanged(current()) }
    private fun notifyState() = handlers.toList().forEach { it.onStateChanged(isPlaying) }
    private fun notifyQueue() = handlers.toList().forEach {
        it.onQueueChanged()
        it.onTrackChanged(current())
    }
    private fun notifyProgress() = handlers.toList().forEach { it.onProgress(positionMs, durationMs) }

    companion object {
        /** How often a resume position is written. Once every ten seconds is plenty. */
        private const val RESUME_WRITE_MS = 10_000L

        @Volatile
        private var instance: PlayerController? = null

        /** Process-wide player so every screen and the service share one session. */
        fun get(context: Context): PlayerController =
            instance ?: synchronized(this) {
                instance ?: PlayerController(context.applicationContext).also { instance = it }
            }
    }
}
