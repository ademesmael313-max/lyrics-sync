package com.lyricssync.app.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.media.ReplayGain
import com.lyricssync.app.media.ReplayGainIndex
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

        /** The armed state, active range, repeat count or temporary speed changed. */
        fun onLoopChanged() {}

        /** The player requested a new pass through the active range. */
        fun onLoopRestarted() {}
    }

    /** Where you were in each song, so a long album is resumable. */
    val resumePoints = ResumePoints(context)

    /** Set by the screens that mean "start this from the top", consumed on load. */
    private var playFromStart = false

    /** Restored settings, needed by the sleep timer's fade toggle. */
    private val prefs = com.lyricssync.app.storage.Prefs(context)

    /** The transition the user picked (Overlap / Join / Off). */
    private val crossfadeMode: Crossfade.Mode
        get() = runCatching { Crossfade.Mode.valueOf(prefs.crossfadeMode) }
            .getOrDefault(Crossfade.Mode.OFF)

    private val crossfadeMs: Long
        get() = Crossfade.durationMs(crossfadeMode, prefs.crossfadeSeconds)

    /** True while two players are handing over, so the UI can say "next up". */
    val isCrossfading: Boolean get() = crossfading

    private val handlers = ArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    /** The process-wide line-loop state. It has no dependency on an activity or view. */
    private val lineLoop = LineLoop()
    /** True while the Timing sheet is previewing a draft range. */
    private var loopPreview = false
    private var loopSeekPending = false
    private var loopSeekTargetMs = 0L
    private var loopSeekRequestedMs = 0L
    private var loopSeekStartedAt = 0L
    private var loopSeekGeneration = 0L
    private var loopPlayAfterSeek = false
    private var loopStartSeekSettled = false
    private var loopRestartNotBefore = 0L

    /**
     * The *incoming* player during a crossfade. A crossfade needs two decoders, and
     * the app has always had exactly one `MediaPlayer`; this is the second one, alive
     * only for the duration of a hand-over and released immediately after.
     */
    private var incoming: MediaPlayer? = null
    private var incomingTrack: Track? = null
    private var crossfadeStartedAt = 0L
    private var crossfadeLengthMs = 0L
    private var crossfading = false

    /**
     * While true the current track is being previewed and its position is frozen, so
     * a screen whose clock is driven by the player's state never advances past it —
     * the sheet cannot run ahead of the song while the user is reading.
     */
    private var holding = false

    /**
     * Pauses or resumes playback *without* asking for audio focus.
     *
     * Used by the library-permission panel: that panel is momentary, not a real
     * pause, and routing it through [pause] would abandon focus, tell the media
     * session the user stopped, and take the notification out of the lock screen
     * twice in ten seconds for a dialog. The position is kept where it was.
     */
    fun holdWhile(hold: Boolean) {
        if (hold == holding) return
        val mp = player ?: run { holding = hold; return }
        holding = hold
        runCatching { if (hold) mp.pause() else mp.start() }
        if (hold) stopTicker() else startTicker()
        isPlaying = !hold && runCatching { mp.isPlaying }.getOrDefault(false)
        notifyState()
    }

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

    // -------------------------------------------------------------- line loop

    val loopMode: Boolean get() = lineLoop.modeEnabled
    val loopRange: LineLoop.Range? get() = lineLoop.range
    val loopRepeatCount: Int get() = lineLoop.repeatCount
    val loopSpeed: Float get() = lineLoop.temporarySpeed
    val isLoopActive: Boolean get() = lineLoop.range != null

    /** Pause automatic loop seeks while a transactional timing draft is visible. */
    fun setLoopPreview(enabled: Boolean) {
        loopPreview = enabled
        if (!enabled && isPlaying && lineLoop.range != null) startLoopTicker()
    }

    /** Keeps the player's timing data current while the lyric screen is open or reopened. */
    fun setLoopLyrics(lines: List<LyricLine>, offsetMs: Long, durationMs: Long) {
        val hadRange = lineLoop.range != null
        val update = lineLoop.updateLyrics(
            lines,
            offsetMs,
            durationMs,
            preserveRangeOnInvalid = loopPreview
        )
        if (!hadRange) return
        if (update.ended) {
            cancelLoopSeek()
            applyLoopSpeed()
            notifyLoopChanged()
            return
        }
        if (update.rangeChanged) {
            val active = lineLoop.range
            // An offset correction moves the audio boundaries with the words. If
            // the playhead is no longer in the corrected range, move it to the new
            // lead-in instead of leaving a loop which can never restart correctly.
            if (!loopPreview && active != null && !active.contains(positionMs, durationMs)) {
                requestLoopSeek(active.startMs)
            }
            notifyLoopChanged()
        }
    }

    fun setLoopDuration(durationMs: Long) {
        val hadRange = lineLoop.range != null
        val update = lineLoop.updateDuration(durationMs, preserveRangeOnInvalid = loopPreview)
        if (!hadRange || !update.rangeChanged && !update.ended) return
        if (update.ended) {
            cancelLoopSeek()
            applyLoopSpeed()
        } else {
            val active = lineLoop.range
            if (!loopPreview && active != null && !active.contains(positionMs, durationMs)) {
                requestLoopSeek(active.startMs)
            }
        }
        notifyLoopChanged()
    }

    fun toggleLoopMode(): Boolean {
        val hadRange = lineLoop.range != null
        val enabled = lineLoop.toggleMode()
        if (!enabled && hadRange) {
            cancelLoopSeek()
            applyLoopSpeed()
        }
        notifyLoopChanged()
        return enabled
    }

    /** Called by the lyric view only when loop mode is armed. */
    fun selectLoopLine(index: Int): LineLoop.Tap {
        if (crossfading) {
            // Overlap has already moved the queue to the incoming track. Finish
            // that hand-over before interpreting lyric timestamps; seeking the
            // outgoing player with incoming lyrics would loop the wrong audio.
            endCrossfade(complete = true)
        }
        releaseIncoming()
        val normal = if (lineLoop.range == null) speedLevel else lineLoop.normalSpeed
        val tap = lineLoop.selectLine(index, normal)
        when (tap.result) {
            LineLoop.TapResult.STARTED, LineLoop.TapResult.EXTENDED -> {
                val active = tap.range ?: return tap
                // A loop must never hand over to another song or leave a preload
                // decoder running beside the looping player.
                releaseIncoming()
                requestLoopSeek(active.startMs)
                applyLoopSpeed()
                if (isPlaying) startLoopTicker()
                notifyLoopChanged()
            }
            LineLoop.TapResult.ENDED -> {
                cancelLoopSeek()
                applyLoopSpeed()
                notifyLoopChanged()
            }
            LineLoop.TapResult.IGNORED -> Unit
        }
        return tap
    }

    /** Close button / explicit end. Loop mode stays armed for another selection. */
    fun endLoop() {
        if (!lineLoop.endRange()) return
        cancelLoopSeek()
        applyLoopSpeed()
        notifyLoopChanged()
    }

    fun setLoopSpeed(speed: Float): Boolean {
        if (!lineLoop.setTemporarySpeed(speed)) return false
        applyLoopSpeed()
        notifyLoopChanged()
        return true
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
        if (crossfading) endCrossfade(complete = false)
        val index = queue.nextIndex() ?: return stopAtEnd()
        queue.moveTo(index)
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    fun previous() {
        if (crossfading) endCrossfade(complete = false)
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
        if (crossfading) endCrossfade(complete = false)
        val destination = queue.destination(steps) ?: return
        queue.moveTo(destination)
        virtualMode = false
        loadCurrent(autoPlay = true)
    }

    fun jumpTo(index: Int) {
        if (crossfading) endCrossfade(complete = false)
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

    fun removeAt(index: Int): Boolean {
        val wasCurrent = index == queue.currentIndex()
        if (!queue.removeAt(index)) return false
        if (queue.isEmpty) {
            stop()
        } else if (wasCurrent) {
            loadCurrent(autoPlay = isPlaying)
        }
        notifyQueue()
        return true
    }

    /** Removes by occurrence ID, never by a URI or a stale row position. */
    fun removeOccurrence(occurrenceId: Long): Boolean {
        val index = queue.indexOfOccurrence(occurrenceId)
        return index >= 0 && removeAt(index)
    }

    /** Restores a queue occurrence without reloading or restarting playback. */
    fun restoreAt(index: Int, track: Track, occurrenceId: Long? = null): Boolean {
        if (!queue.insertAt(index, track, occurrenceId)) return false
        notifyQueue()
        return true
    }

    fun restoreOccurrence(removal: QueueRemoval): Boolean =
        restoreAt(removal.restoreIndex, removal.track, removal.occurrenceId)

    /** Selects a restored occurrence after a batch undo without restarting it unnecessarily. */
    fun restoreCurrentOccurrence(occurrenceId: Long): Boolean {
        val index = queue.indexOfOccurrence(occurrenceId)
        if (index < 0) return false
        val changed = queue.currentIndex() != index
        if (!queue.moveTo(index)) return false
        if (changed) loadCurrent(autoPlay = isPlaying)
        notifyQueue()
        return true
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
        // A paused device may have been stopped on the nearby frame before a
        // requested lead-in. Allow one fresh start seek on this resume.
        loopStartSeekSettled = false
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
            if (lineLoop.range == null && mp.currentPosition >= mp.duration - 300) seekMediaPlayer(mp, 0L)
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
        // A paused hand-over would leave two players parked mid-fade.
        if (crossfading) endCrossfade(complete = false)
        if (virtualMode) {
            virtualPosition = positionMs
        } else {
            runCatching { player?.pause() }
        }
        isPlaying = false
        loopPlayAfterSeek = false
        stopTicker()
        abandonFocus()
        notifyState()
        notifyProgress()
    }

    fun stop() {
        stopTicker()
        if (lineLoop.range != null) endLoop()
        cancelLoopSeek()
        loopPlayAfterSeek = false
        if (crossfading) endCrossfade(complete = false)
        releaseIncoming()
        isPlaying = false
        runCatching { player?.stop() }
        runCatching { player?.reset() }
        virtualPosition = 0L
        notifyState()
        notifyProgress()
    }

    fun seekTo(ms: Long) {
        val duration = durationMs
        val target = ms.coerceIn(0L, duration.coerceAtLeast(0L))
        val active = lineLoop.range
        val loopTargetedSeek = active?.contains(target, duration) == true
        if (active != null && !loopTargetedSeek) {
            // A user seek outside the range ends the range, not the armed mode.
            endLoop()
        }
        // Seeking out of the fade window means the user does not want the hand-over.
        if (crossfading) endCrossfade(complete = false)
        if (virtualMode) {
            if (!loopTargetedSeek) {
                virtualPosition = target.coerceIn(0L, virtualDuration)
                virtualStartedAt = System.currentTimeMillis() - virtualPosition
            } else {
                // Use the same coalesced path as a loop restart. In particular, do
                // not issue a second direct seek while the first one is in flight.
                requestLoopSeek(target)
            }
        } else {
            runCatching {
                val mp = player ?: return@runCatching
                if (loopTargetedSeek) requestLoopSeek(target)
                else seekMediaPlayer(mp, target)
            }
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
        runCatching { seekMediaPlayer(mp, saved) }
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
        if (lineLoop.range != null) endLoop()
        cancelLoopSeek()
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
     * ReplayGain level factor, 1 while levelling is off or the song has no tags.
     *
     * Kept as its own multiplier for the same reason as [fadeLevel]: it belongs to the
     * *song*, not to the user's volume setting, so a song change must not write it
     * into [volumeLevel] (the volume slider would then move by itself) and turning
     * levelling off must restore the original level without touching anything else.
     */
    private var levelFactor = 1f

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
        val normalized = speed.coerceIn(0.5f, 2f)
        if (lineLoop.range != null) {
            // Settings may be changed while a loop is open. Remember the new
            // normal speed, but do not overwrite the temporary loop choice.
            lineLoop.setNormalSpeed(normalized)
            return
        }
        speedLevel = normalized
        lineLoop.setNormalSpeed(normalized)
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

    /** Single place that turns volume, balance, ducking and levelling into the two gains. */
    private fun applyOutputGains() {
        val base = volumeLevel * duckFactor * fadeLevel * levelFactor
        val left = base * (if (balanceLevel > 0f) 1f - balanceLevel else 1f)
        val right = base * (if (balanceLevel < 0f) 1f + balanceLevel else 1f)
        runCatching { player?.setVolume(left, right) }
    }

    // ---------------------------------------------------------- replay gain

    /** The track's playback level multiplier, 1 when levelling is off or untagged. */
    private fun levelFor(track: Track?): Float {
        if (track == null) return 1f
        if (!prefs.replayGain) return 1f
        val basis = if (prefs.replayGainAlbum) ReplayGain.Basis.ALBUM else ReplayGain.Basis.TRACK
        return ReplayGainIndex.linear(track.uri, track.albumId, basis)
    }

    /**
     * Re-applies the level to the playing song, for when the setting changes while
     * something is playing. Does not need a reload: only a gain multiplier moves.
     */
    fun refreshReplayGain() {
        levelFactor = levelFor(current())
        applyOutputGains()
    }

    /** Remembered position for a track, 0 when there is none worth using. */
    fun resumePositionOf(uri: String): Long = resumePoints.position(uri)

    fun release() {
        stopTicker()
        endLoopForTrackChange()
        abandonFocus()
        if (crossfading) endCrossfade(complete = false)
        releaseIncoming()
        releasePlayer()
        EqEngine.release()
        handlers.clear()
    }

    // ----------------------------------------------------------------- internals

    /**
     * A prepared, silent `MediaPlayer` for [track], or null when the file cannot be
     * opened. One place builds players, so the crossfade's second decoder is wired
     * exactly like the first one.
     */
    private fun prepareFor(track: Track, onCompletion: (() -> Unit)? = null): MediaPlayer? {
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
            if (onCompletion != null) mp.setOnCompletionListener { onCompletion() }
            mp.prepare()
        }.isSuccess
        if (!prepared) {
            runCatching { mp.release() }
            return null
        }
        return mp
    }

    private fun loadCurrent(autoPlay: Boolean) {
        val track = queue.current()
        if (track == null) {
            stop()
            notifyTrack()
            return
        }
        endLoopForTrackChange()
        releasePlayer()
        audioSessionId = 0
        val mp = prepareFor(track) { onCompleted() }
        if (mp == null) {
            // Broken file: skip ahead instead of dying silently.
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
        // The loaded player and the loop model must agree on the saved normal
        // speed. The next loop captures this value, and ending a loop restores it.
        lineLoop.setNormalSpeed(speedLevel)
        duckFactor = 1f
        levelFactor = levelFor(track)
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
        // With overlap on, the next song is opened now rather than at the moment it
        // is needed: the crossfade has to start on a tick, and a file open on that
        // tick drops the first beat.
        main.post { runCatching { preloadNext() } }
    }

    /** Called when a track reaches its end (also by sleep-timer bookkeeping). */
    var onTrackFinished: (() -> Unit)? = null

    private fun onCompleted() {
        if (lineLoop.range != null) {
            // The final selected line ends at the song boundary, but an active
            // loop must start another pass rather than advance the queue.
            restartLoop(fromCompletion = true)
            return
        }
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
        if (lineLoop.range != null) endLoop()
        isPlaying = false
        stopTicker()
        runCatching { player?.let { seekMediaPlayer(it, 0L) } }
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
            // The hand-over runs before the UI hears about progress, so the seek bar
            // and the queue never describe a song that is already fading out.
            runCatching { crossfadeTick() }
            notifyProgress()
            recordResumePoint()
            main.postDelayed(this, 250L)
        }
    }

    private fun startTicker() {
        main.removeCallbacks(ticker)
        main.post(ticker)
        startLoopTicker()
    }

    private fun stopTicker() {
        main.removeCallbacks(ticker)
        main.removeCallbacks(loopTicker)
    }

    // A 250 ms progress ticker is too coarse for a 300 ms lead-in or a short
    // lyric. This separate ticker checks playback without publishing 40 UI
    // updates per second; the ordinary ticker still drives the screen and service.
    private val loopTicker = object : Runnable {
        override fun run() {
            if (!isPlaying || lineLoop.range == null) return
            checkLoopPosition()
            if (isPlaying && lineLoop.range != null) main.postDelayed(this, LOOP_TICK_MS)
        }
    }

    private fun startLoopTicker() {
        main.removeCallbacks(loopTicker)
        if (isPlaying && lineLoop.range != null) main.post(loopTicker)
    }

    private fun checkLoopPosition() {
        if (loopPreview) return
        val active = lineLoop.range ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (loopSeekPending) {
            if (now - loopSeekStartedAt < LOOP_SEEK_TIMEOUT_MS) return
            // Some devices drop a seek-complete callback. Invalidate that request
            // and retry after a short cooldown rather than seeking on every tick.
            loopSeekPending = false
            loopSeekGeneration++
            loopPlayAfterSeek = false
            loopRestartNotBefore = now + LOOP_RETRY_MS
            return
        }
        if (now < loopRestartNotBefore) return
        when (lineLoop.tick(positionMs, durationMs)) {
            LineLoop.TickResult.RESTART -> {
                loopStartSeekSettled = false
                restartLoop()
            }
            LineLoop.TickResult.SEEK_START -> {
                // SEEK_CLOSEST can land a frame before the requested start. Once
                // that seek has settled, let playback cross the boundary naturally
                // instead of seeking the same target on every 25 ms tick.
                if (!loopStartSeekSettled) requestLoopSeek(active.startMs)
            }
            LineLoop.TickResult.NONE -> loopStartSeekSettled = false
        }
    }

    private fun restartLoop(fromCompletion: Boolean = false) {
        val active = lineLoop.range ?: return
        // A completion can arrive while the initial or a user seek is still in
        // flight. Keep that request, but replace its target with the loop start
        // and remember that playback must resume after the latest seek completes.
        if (loopSeekPending && !fromCompletion) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!fromCompletion && now < loopRestartNotBefore) return
        if (!virtualMode && player == null) return

        if (fromCompletion) {
            // MediaPlayer is paused by its completion callback. Mark the request
            // so the seek-complete callback can start it again.
            isPlaying = true
            loopPlayAfterSeek = true
        }
        lineLoop.restarted()
        requestLoopSeek(active.startMs, playAfterSeek = fromCompletion)
        notifyLoopRestarted()
        if (fromCompletion) {
            requestFocus()
            startTicker()
            notifyState()
        }
        notifyProgress()
    }

    /**
     * Requests one loop seek. If another seek is already in flight, only the
     * latest target is retained; its completion callback issues that target once.
     */
    private fun requestLoopSeek(targetMs: Long, playAfterSeek: Boolean = false) {
        if (lineLoop.range == null) return
        loopStartSeekSettled = false
        if (!loopSeekPending) loopPlayAfterSeek = playAfterSeek
        else if (playAfterSeek) loopPlayAfterSeek = true
        loopSeekTargetMs = targetMs.coerceAtLeast(0L)

        if (virtualMode) {
            loopSeekGeneration++
            loopSeekPending = false
            loopSeekRequestedMs = loopSeekTargetMs
            loopPlayAfterSeek = false
            virtualPosition = loopSeekTargetMs.coerceIn(0L, virtualDuration)
            virtualStartedAt = System.currentTimeMillis() - virtualPosition
            notifyProgress()
            return
        }
        val mp = player
        if (mp == null) {
            loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_RETRY_MS
            return
        }
        if (loopSeekPending) return
        issueLoopSeek(mp, loopSeekTargetMs)
    }

    private fun seekMediaPlayer(mp: MediaPlayer, targetMs: Long, accurate: Boolean = false) {
        // Ordinary transport seeks keep their original behavior. Only loop
        // seeks opt into the accurate API 26+ closest-frame mode.
        if (accurate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST)
        } else {
            mp.seekTo(targetMs.toInt())
        }
    }

    private fun issueLoopSeek(mp: MediaPlayer, targetMs: Long) {
        val generation = ++loopSeekGeneration
        loopSeekPending = true
        loopSeekRequestedMs = targetMs
        loopSeekStartedAt = android.os.SystemClock.elapsedRealtime()
        runCatching {
            mp.setOnSeekCompleteListener {
                if (generation == loopSeekGeneration && mp === player) {
                    onLoopSeekComplete(mp, generation)
                }
            }
            // CLOSEST, rather than CLOSEST_SYNC, is the accurate API 26+
            // seek mode needed for the 300 ms pre-line boundary.
            seekMediaPlayer(mp, targetMs, accurate = true)
        }.onFailure {
            if (generation == loopSeekGeneration) {
                loopSeekPending = false
                loopPlayAfterSeek = false
                loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_RETRY_MS
            }
        }
    }

    private fun onLoopSeekComplete(mp: MediaPlayer, generation: Long) {
        if (generation != loopSeekGeneration || mp !== player) return
        if (loopSeekRequestedMs != loopSeekTargetMs) {
            // A fast second line tap changed the range while this seek was in
            // flight. Issue only the newest target, then settle.
            issueLoopSeek(mp, loopSeekTargetMs)
            return
        }
        loopSeekPending = false
        loopStartSeekSettled = lineLoop.range?.startMs == loopSeekRequestedMs
        loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_SETTLE_MS
        val playAfterSeek = loopPlayAfterSeek
        loopPlayAfterSeek = false
        if (playAfterSeek && isPlaying) {
            runCatching { mp.start() }
            requestFocus()
            startTicker()
            notifyState()
        }
        notifyProgress()
    }

    private fun cancelLoopSeek() {
        loopSeekGeneration++
        loopSeekPending = false
        loopSeekTargetMs = 0L
        loopSeekRequestedMs = 0L
        loopPlayAfterSeek = false
        loopStartSeekSettled = false
    }

    private fun applyLoopSpeed() {
        speedLevel = if (lineLoop.range != null) lineLoop.temporarySpeed else lineLoop.normalSpeed
        applySpeed()
    }

    /** A new audio session always ends the old range; the mode remains armed. */
    private fun endLoopForTrackChange() {
        val hadRange = lineLoop.range != null
        if (hadRange) {
            lineLoop.endRange()
            applyLoopSpeed()
        }
        cancelLoopSeek()
        if (hadRange) notifyLoopChanged()
    }

    private fun notifyLoopChanged() = handlers.toList().forEach {
        runCatching { it.onLoopChanged() }
    }

    private fun notifyLoopRestarted() {
        handlers.toList().forEach { runCatching { it.onLoopRestarted() } }
        notifyLoopChanged()
    }

    // ------------------------------------------------------------- crossfade

    /**
     * Progress tick hook for the crossfade.
     *
     * Called from the same 250 ms ticker that drives the UI, so the transition
     * advances on the clock the rest of the app already trusts. Kept separate from
     * the ticker body so the (long) explanation lives with the code it explains.
     */
    private fun crossfadeTick() {
        if (lineLoop.range != null) {
            if (crossfading || incoming != null) endCrossfade(complete = false)
            return
        }
        val mode = crossfadeMode
        if (mode == Crossfade.Mode.OFF) {
            if (crossfading) endCrossfade(complete = true)
            return
        }
        val mp = player ?: return
        if (virtualMode || !isPlaying) return
        val duration = durationMs
        if (duration <= 0L) return
        val remaining = duration - positionMs
        val length = crossfadeMs

        if (!crossfading) {
            // Overlap starts the hand-over early and lets both songs run. Join cuts the
            // current one and starts the next on the same tick, so it never needs a
            // second player at all — that is the difference between the two modes.
            val next = queue.nextIndex(auto = true)
            if (mode == Crossfade.Mode.JOIN) {
                if (remaining <= length && next != null) {
                    handOverJoin(next)
                }
                return
            }
            if (!Crossfade.shouldStart(
                    mode = mode,
                    remainingMs = remaining,
                    transitionMs = length,
                    trackMs = duration,
                    alreadyRunning = false,
                    hasNext = next != null
                )
            ) return
            beginOverlap(next ?: return, length)
            return
        }

        // --- mid overlap
        val elapsed = android.os.SystemClock.elapsedRealtime() - crossfadeStartedAt
        val outGain = Crossfade.outgoingGain(elapsed, crossfadeLengthMs)
        val inGain = Crossfade.incomingGain(elapsed, crossfadeLengthMs)
        applyGain(mp, outGain)
        incoming?.let { applyGain(it, inGain, incomingTrack) }
        if (Crossfade.finished(elapsed, crossfadeLengthMs)) endCrossfade(complete = true)
    }

    /** Starts the second player on the next track, quietly, and moves the queue. */
    private fun beginOverlap(nextIndex: Int, length: Long) {
        val mp = incoming
        if (mp == null) {
            // Previewing and preparing the next song costs a decoder and a file open;
            // doing it on the tick that needs it would drop the first beat, so it is
            // prepared as soon as the queue knows what is next (see preloadNext).
            return
        }
        val track = incomingTrack ?: return
        endLoopForTrackChange()
        if (!queue.moveTo(nextIndex)) return
        crossfadeStartedAt = android.os.SystemClock.elapsedRealtime()
        crossfadeLengthMs = length
        crossfading = true
        runCatching {
            mp.setVolume(0f, 0f)
            mp.start()
        }
        // The queue now points at the new song; the *outgoing* audio keeps playing
        // under it until the fade completes, which is why the swap of `player` and
        // `incoming` happens at the end rather than here.
        notifyTrack()
    }

    /**
     * Join mode: the current song is cut and the next one starts at once.
     *
     * No second decoder is involved. The outgoing player is faded over ~90 ms while
     * the new one is already loading, which is enough to stop the click at the cut
     * without shortening the song any further than the setting says.
     */
    private fun handOverJoin(nextIndex: Int) {
        val mp = player
        if (mp != null) {
            // Three quick steps down; releasing at full volume is the click.
            listOf(0.55f, 0.22f, 0f).forEachIndexed { index, gain ->
                main.postDelayed({ runCatching { applyGain(mp, gain) } }, index * 30L)
            }
        }
        endLoopForTrackChange()
        if (!queue.moveTo(nextIndex)) return
        loadCurrent(autoPlay = true)
    }

    /**
     * Completes a crossfade: the incoming player becomes the current one, and the
     * outgoing one is released.
     */
    private fun endCrossfade(complete: Boolean) {
        val inMp = incoming
        val outMp = player
        if (!crossfading) {
            releaseIncoming()
            return
        }
        crossfading = false
        crossfadeStartedAt = 0L
        crossfadeLengthMs = 0L
        if (inMp != null && complete) {
            player = inMp
            incoming = null
            incomingTrack = null
            audioSessionId = runCatching { inMp.audioSessionId }.getOrDefault(0)
            // The preloaded player was built without a completion listener — a
            // preload must not be able to advance the queue on its own. Now that it
            // is the current song it has to be able to, or the queue stops dead at
            // the end of the first crossfaded track.
            runCatching { inMp.setOnCompletionListener { onCompleted() } }
            // The promoted player is now the current song, so its own reading applies.
            levelFactor = levelFor(current())
            applyGain(inMp, 1f)
            EqEngine.onSession(context, audioSessionId)
            handlers.toList().forEach { runCatching { it.onAudioSession(audioSessionId) } }
            // The outgoing player is faded out, then freed. Releasing it before its
            // gain reaches zero is an audible click on most devices.
            outMp?.let { old ->
                applyGain(old, 0f)
                main.postDelayed({ runCatching { old.stop(); old.reset(); old.release() } }, 120L)
            }
            applySpeed()
            notifyTrack()
            notifyProgress()
            notifyState()
        } else {
            // Cancelled mid-fade: the outgoing song carries on, so its gain has to
            // come back to full or it stays stuck at whatever the fade reached.
            outMp?.let { applyGain(it, 1f) }
            releaseIncoming()
            notifyState()
        }
    }

    /**
     * Prepares the next song's player ahead of time, so the crossfade can start on the
     * tick that needs it instead of waiting for a file open.
     */
    fun preloadNext() {
        if (lineLoop.range != null) return
        if (crossfadeMode != Crossfade.Mode.OVERLAP) return
        if (incoming != null) return
        val next = queue.upcoming(limit = 1).firstOrNull() ?: return
        if (queue.repeatMode == RepeatMode.ONE) return
        val mp = runCatching { prepareFor(next) }.getOrNull() ?: return
        runCatching { mp.setVolume(0f, 0f) }
        incoming = mp
        incomingTrack = next
    }

    /** Releases the preloaded player, e.g. when the queue changed underneath it. */
    fun cancelPreload() {
        releaseIncoming()
    }

    private fun releaseIncoming() {
        val mp = incoming ?: return
        incoming = null
        incomingTrack = null
        runCatching {
            mp.stop()
            mp.reset()
            mp.release()
        }
    }

    /**
     * Volume for one player, keeping the user's own level and the sleep fade intact.
     *
     * [track] only matters when it differs from the current song: during a crossfade
     * the two players are two different files, and level two songs against one gain
     * and the whole point (they should be equally loud) is lost.
     */
    private fun applyGain(mp: MediaPlayer, gain: Float, track: Track? = null) {
        val level = when {
            track == null -> levelFactor
            current()?.sameAs(track) == true -> levelFactor
            else -> levelFor(track)
        }
        val base = volumeLevel * duckFactor * fadeLevel * level * gain.coerceIn(0f, 1f)
        val left = base * (if (balanceLevel > 0f) 1f - balanceLevel else 1f)
        val right = base * (if (balanceLevel < 0f) 1f + balanceLevel else 1f)
        runCatching { mp.setVolume(left, right) }
    }

    private fun releasePlayer() {
        // The incoming player is separate state: a track change during a preload must
        // not leave a second decoder running with nothing pointing at it.
        releaseIncoming()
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
        private const val LOOP_TICK_MS = 25L
        private const val LOOP_SEEK_TIMEOUT_MS = 1_000L
        private const val LOOP_SETTLE_MS = 80L
        private const val LOOP_RETRY_MS = 100L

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
