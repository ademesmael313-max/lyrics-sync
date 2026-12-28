package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.lyricssync.app.driving.DrivingModeLogic
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import com.lyricssync.app.lrc.LyricsSync
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.PlaybackService
import com.lyricssync.app.storage.Prefs

/**
 * A deliberately small, dark screen for a parked-driver glance.
 *
 * This activity only observes the process-wide [PlayerController] and reuses the
 * existing [PlaybackService] for transport actions. It does not request audio
 * focus or create a second player, so Bluetooth, notification and existing
 * audio-focus behavior stay in one place.
 */
class DrivingModeActivity : Activity(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: Prefs
    private lateinit var store: LyricsStore

    private lateinit var root: View
    private lateinit var gestureArea: View
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var lyricView: TextView
    private lateinit var previousButton: Button
    private lateinit var playButton: Button
    private lateinit var nextButton: Button

    private var rawLines: List<LyricLine> = emptyList()
    private var lines: List<LyricLine> = emptyList()
    private var loadedTrackUri: String? = null
    private var lyricsLoading = false
    private var lyricGeneration = 0
    private var resumed = false
    private var screenOnFlagSet = false
    private lateinit var gestureDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_driving_mode)

        player = PlayerController.get(this)
        prefs = Prefs(this)
        store = LyricsStore.library(filesDir)

        root = findViewById(R.id.drivingRoot)
        gestureArea = findViewById(R.id.drivingGestureArea)
        titleView = findViewById(R.id.drivingTitle)
        artistView = findViewById(R.id.drivingArtist)
        lyricView = findViewById(R.id.drivingLyric)
        previousButton = findViewById(R.id.drivingPrevious)
        playButton = findViewById(R.id.drivingPlay)
        nextButton = findViewById(R.id.drivingNext)

        bindControls()
        player.addListener(this)
        setControlsEnabled(player.current() != null)
        updatePlayState(player.isPlaying)
        if (savedInstanceState == null) showSafetyReminder()
    }

    private fun bindControls() {
        previousButton.setOnClickListener { performAction { player.previous() } }
        playButton.setOnClickListener { performAction { player.toggle() } }
        nextButton.setOnClickListener { performAction { player.next() } }
        findViewById<Button>(R.id.drivingExit).setOnClickListener {
            root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            finish()
        }

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // Tapping the central content is the accessible alternative to
                // the Play/Pause button; the buttons remain available to TalkBack.
                performAction { player.toggle() }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                when (DrivingModeLogic.swipeDirection(velocityX, velocityY)) {
                    DrivingModeLogic.Swipe.NEXT -> performAction { player.next() }
                    DrivingModeLogic.Swipe.PREVIOUS -> performAction { player.previous() }
                    DrivingModeLogic.Swipe.NONE -> Unit
                }
                return true
            }
        })
        // Only the central content area handles gestures. The title, artist and
        // transport buttons never turn a stray tap into a playback action.
        gestureArea.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun showSafetyReminder() {
        AlertDialog.Builder(this)
            .setTitle("Drive safely")
            .setMessage("Set up Driving mode only while parked.\n\nKeep your eyes on the road.")
            .setPositiveButton("I understand", null)
            .setCancelable(false)
            .show()
    }

    /** One haptic and one player action for a button, tap, or swipe. */
    private fun performAction(action: () -> Unit) {
        if (player.current() == null) return
        // Reuse the existing service so notification, Bluetooth and MediaSession
        // behavior remains identical to the rest of the player.
        PlaybackService.start(this)
        root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        action()
        updatePlayState(player.isPlaying)
        updateScreenOn()
    }

    private fun setControlsEnabled(enabled: Boolean) {
        previousButton.isEnabled = enabled
        playButton.isEnabled = enabled
        nextButton.isEnabled = enabled
    }

    private fun updatePlayState(playing: Boolean) {
        playButton.text = if (playing) "Pause" else "Play"
        playButton.contentDescription = playButton.text
    }

    private fun renderTrack(track: Track?, force: Boolean = false) {
        if (track == null) {
            lyricGeneration++
            lyricsLoading = false
            loadedTrackUri = null
            rawLines = emptyList()
            lines = emptyList()
            titleView.text = "Nothing playing"
            artistView.text = "Queue is empty"
            lyricView.text = ""
            lyricView.visibility = if (prefs.drivingHideLyrics) View.GONE else View.VISIBLE
            setControlsEnabled(false)
            updatePlayState(false)
            return
        }

        titleView.text = prefs.displayTitle(track.uri, track.title)
        artistView.text = prefs.displayArtist(track.uri, track.subtitle)
        setControlsEnabled(true)
        if (!force && loadedTrackUri == track.uri) {
            renderLyric(player.positionMs)
            return
        }
        loadLyrics(track)
    }

    /** Reads the same local sources as the normal lyric preview, off the UI thread. */
    private fun loadLyrics(track: Track) {
        loadedTrackUri = track.uri
        rawLines = emptyList()
        lines = emptyList()
        if (prefs.drivingHideLyrics) {
            lyricsLoading = false
            lyricGeneration++
            lyricView.visibility = View.GONE
            return
        }

        lyricsLoading = true
        lyricView.visibility = View.VISIBLE
        lyricView.text = "Loading lyrics…"
        val generation = ++lyricGeneration
        Thread {
            val loaded = readLyrics(track)
            runOnUiThread {
                if (generation != lyricGeneration || isDestroyed) return@runOnUiThread
                rawLines = loaded
                lyricsLoading = false
                prepareLines(track)
                renderLyric(player.positionMs)
            }
        }.start()
    }

    private fun readLyrics(track: Track): List<LyricLine> {
        var raw: List<LyricLine>? = null
        runCatching {
            MediaRepository.siblingLrc(track.folder)?.let { file ->
                Lrc.parse(file.readText()).sorted().lines.takeIf { it.isNotEmpty() }
            }
        }.getOrNull()?.let { raw = it }
        if (raw == null) {
            runCatching {
                val id = "track-" + track.uri.hashCode().toUInt().toString(16)
                store.song(id)?.lrc?.takeIf { it.isNotBlank() }
                    ?.let { Lrc.parse(it).sorted().lines.takeIf { lines -> lines.isNotEmpty() } }
            }.getOrNull()?.let { raw = it }
        }
        if (raw == null) {
            runCatching { com.lyricssync.app.demo.DemoLyrics.forTrack(track) }
                .getOrNull()?.let { demo ->
                    raw = Lrc.parse(demo).sorted().lines.takeIf { it.isNotEmpty() }
                }
        }
        return raw.orEmpty()
    }

    private fun prepareLines(track: Track) {
        val duration = player.durationMs.takeIf { it > 0L } ?: track.durationMs
        lines = LyricsSync.prepare(rawLines, duration, prefs.estimateTiming).lines
    }

    private fun renderLyric(positionMs: Long) {
        if (prefs.drivingHideLyrics) {
            lyricView.visibility = View.GONE
            return
        }
        if (player.current() == null) {
            lyricView.text = ""
            lyricView.visibility = View.VISIBLE
            return
        }
        lyricView.visibility = View.VISIBLE
        lyricView.text = when {
            lyricsLoading -> "Loading lyrics…"
            rawLines.isEmpty() -> "No lyrics"
            lines.none { it.isTimed } -> "No synced lyrics"
            else -> DrivingModeLogic.currentLine(lines, positionMs)?.text?.trim().orEmpty()
        }
    }

    private fun updateScreenOn() {
        val shouldKeepOn = DrivingModeLogic.shouldKeepScreenOn(
            modeOpen = !isFinishing && !isDestroyed,
            resumed = resumed,
            playing = player.isPlaying
        )
        if (shouldKeepOn == screenOnFlagSet) return
        screenOnFlagSet = shouldKeepOn
        if (shouldKeepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun clearScreenOn() {
        if (!screenOnFlagSet) return
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screenOnFlagSet = false
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Re-read the preference and local lyrics after a settings visit or rotation.
        renderTrack(player.current(), force = true)
        updatePlayState(player.isPlaying)
        updateScreenOn()
    }

    override fun onPause() {
        resumed = false
        lyricGeneration++
        lyricsLoading = false
        clearScreenOn()
        super.onPause()
    }

    override fun onTrackChanged(track: Track?) {
        renderTrack(track)
        updatePlayState(player.isPlaying)
        updateScreenOn()
    }

    override fun onStateChanged(playing: Boolean) {
        updatePlayState(playing)
        updateScreenOn()
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        // If duration arrived after the first read, estimate plain lyrics now.
        if (durationMs > 0L && rawLines.isNotEmpty() && prefs.estimateTiming && lines.none { it.isTimed }) {
            player.current()?.let { track ->
                if (loadedTrackUri == track.uri) prepareLines(track)
            }
        }
        renderLyric(positionMs)
        updateScreenOn()
    }

    override fun onQueueChanged() {
        renderTrack(player.current())
        updatePlayState(player.isPlaying)
        updateScreenOn()
    }

    override fun onDestroy() {
        lyricGeneration++
        resumed = false
        player.removeListener(this)
        clearScreenOn()
        super.onDestroy()
    }
}
