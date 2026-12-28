# Driving mode — review plan

## Plan

Add a portrait/landscape, offline Kotlin/XML Driving mode screen on the existing shared player. It shows the song title and artist, one current lyric row (up to three displayed rows), and large Previous, Play/Pause, and Next text buttons. Swipe left/right for next/previous and tap the central content for play/pause. Buttons and actions produce one short haptic. A single text Exit button closes only the screen.

The black/white UI has no icons, queue, menus, lyric-fill animation, particles, or moving decoration. The first opening shows a parked-setup and eyes-on-the-road reminder. Settings > Screen > “Hide lyrics in Driving mode” defaults to on and hides the lyric view completely while leaving title/artist visible.

The screen keeps `FLAG_KEEP_SCREEN_ON` only while open/resumed and playing. Driving mode uses the existing `PlayerController` and `PlaybackService`; it does not create a competing audio session or change Bluetooth, notification, or audio-focus behavior. No libraries, permissions, or network requests are added.

New files and IDs are listed below. Existing edits are exactly the four small diffs in `git diff`.

## New files

- `DRIVING_MODE_PLAN.md` — this review document with the plan, full code, diffs, and checklist.
- `app/src/main/java/com/lyricssync/app/DrivingModeActivity.kt`
- `app/src/main/java/com/lyricssync/app/driving/DrivingModeLogic.kt`
- `app/src/test/java/com/lyricssync/app/DrivingModeLogicTest.kt`
- `app/src/main/res/layout/activity_driving_mode.xml`
- `app/src/main/res/layout-land/activity_driving_mode.xml`
- `app/src/main/res/drawable/bg_driving_button.xml`
- `app/src/main/res/drawable/bg_driving_exit.xml`

New view IDs, in both layouts: `drivingRoot`, `drivingGestureArea`, `drivingTitle`, `drivingArtist`, `drivingExit`, `drivingLyric`, `drivingPrevious`, `drivingPlay`, `drivingNext`.

New preference key: `driving_hide_lyrics` (default `true`). New Now Playing menu entry: “Driving mode”.

## Exact existing-file changes

These are the complete patches to existing tracked files; the new files below are not included in this diff.

```diff
diff --git a/app/src/main/AndroidManifest.xml b/app/src/main/AndroidManifest.xml
index 8069be7..e5fc26e 100644
--- a/app/src/main/AndroidManifest.xml
+++ b/app/src/main/AndroidManifest.xml
@@ -58,6 +58,11 @@
             android:configChanges="orientation|screenSize|keyboardHidden|uiMode"
             android:launchMode="singleTop" />

+        <activity
+            android:name=".DrivingModeActivity"
+            android:exported="false"
+            android:launchMode="singleTop" />
+
         <activity
             android:name=".LyricsActivity"
             android:exported="false"
diff --git a/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt b/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
index 19589cf..444cc43 100644
--- a/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
+++ b/app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt
@@ -699,6 +699,7 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
         val entries = listOf(
             "Song info" to R.drawable.ic_info,
             "Add to queue" to R.drawable.ic_plus,
+            "Driving mode" to R.drawable.ic_play,
             "More actions" to R.drawable.ic_more
         )
         com.lyricssync.app.ui.GlassMenu.show(this, findViewById(R.id.npMore), null, entries) { index ->
@@ -708,6 +709,7 @@ class NowPlayingActivity : Activity(), PlayerController.Listener {
                     player.append(listOf(track))
                     toast("Added to queue")
                 }
+                2 -> startActivity(Intent(this, DrivingModeActivity::class.java))
                 else -> TrackSheet.show(this, track, player, player.sleepTimer)
             }
         }
diff --git a/app/src/main/java/com/lyricssync/app/SettingsActivity.kt b/app/src/main/java/com/lyricssync/app/SettingsActivity.kt
index b7f73cf..47dce8a 100644
--- a/app/src/main/java/com/lyricssync/app/SettingsActivity.kt
+++ b/app/src/main/java/com/lyricssync/app/SettingsActivity.kt
@@ -791,6 +791,11 @@ class SettingsActivity : Activity() {
             "Stops the display sleeping while the lyrics sheet is open",
             prefs.keepScreenOnLyrics
         ) { prefs.keepScreenOnLyrics = it },
+        SettingRow.Toggle(
+            "Hide lyrics in Driving mode",
+            "Show only the song title and artist while driving. On by default",
+            prefs.drivingHideLyrics
+        ) { prefs.drivingHideLyrics = it },
         SettingRow.Section("Resume"),
         SettingRow.Toggle(
             "Remember the queue",
diff --git a/app/src/main/java/com/lyricssync/app/storage/Prefs.kt b/app/src/main/java/com/lyricssync/app/storage/Prefs.kt
index fe7937f..ce61cbe 100644
--- a/app/src/main/java/com/lyricssync/app/storage/Prefs.kt
+++ b/app/src/main/java/com/lyricssync/app/storage/Prefs.kt
@@ -323,6 +323,11 @@ class Prefs(private val context: Context) {
         get() = prefs.getBoolean("keep_awake_lyrics", true)
         set(value) = prefs.edit().putBoolean("keep_awake_lyrics", value).apply()

+    /** Hide the lyric row in Driving mode; title and artist remain visible. */
+    var drivingHideLyrics: Boolean
+        get() = prefs.getBoolean("driving_hide_lyrics", true)
+        set(value) = prefs.edit().putBoolean("driving_hide_lyrics", value).apply()
+
     var followLyrics: Boolean
         get() = prefs.getBoolean(KEY_FOLLOW_LYRICS, true)
         set(value) = prefs.edit().putBoolean(KEY_FOLLOW_LYRICS, value).apply()
```

## Full new-file code

The following are the complete contents of every new feature file.

### `app/src/main/java/com/lyricssync/app/DrivingModeActivity.kt`

```kotlin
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
```

### `app/src/main/java/com/lyricssync/app/driving/DrivingModeLogic.kt`

```kotlin
package com.lyricssync.app.driving

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs

/** Small, Android-free rules used by the Driving mode screen. */
object DrivingModeLogic {

    private const val MIN_SWIPE_VELOCITY = 1_000f

    enum class Swipe { NONE, NEXT, PREVIOUS }

    /**
     * Returns only the lyric row at the playhead. Before the first stamped row,
     * on an instrumental/blank row, or for wholly untimed lyrics, returns null.
     * The activity decides whether to show an empty row or a no-lyrics message.
     */
    fun currentLine(lines: List<LyricLine>, positionMs: Long): LyricLine? {
        // Lrc.indexAt expects timed rows in timeline order. Driving mode can also
        // receive a partially stamped sheet, so ignore drafts and sort by stamp
        // rather than letting an untimed row confuse the binary search.
        val timed = lines.filter { it.isTimed }.sortedBy { it.startMs }
        if (timed.isEmpty()) return null
        val index = Lrc.indexAt(timed, positionMs)
        return timed.getOrNull(index)?.takeIf { it.text.isNotBlank() }
    }

    /** Left is next; right is previous. Vertical or slow gestures do nothing. */
    fun swipeDirection(velocityX: Float, velocityY: Float): Swipe {
        if (abs(velocityX) < MIN_SWIPE_VELOCITY) return Swipe.NONE
        if (abs(velocityX) <= abs(velocityY)) return Swipe.NONE
        return if (velocityX < 0f) Swipe.NEXT else Swipe.PREVIOUS
    }

    /** The flag belongs to this activity only, and only while playback is live. */
    fun shouldKeepScreenOn(modeOpen: Boolean, resumed: Boolean, playing: Boolean): Boolean =
        modeOpen && resumed && playing
}
```

### `app/src/test/java/com/lyricssync/app/DrivingModeLogicTest.kt`

```kotlin
package com.lyricssync.app

import com.lyricssync.app.driving.DrivingModeLogic
import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingModeLogicTest {

    private val lines = listOf(
        LyricLine(1_000L, "First line"),
        LyricLine(5_000L, "Second line"),
        LyricLine(9_000L, "")
    )

    @Test
    fun currentLineIsOnlyTheRowAtThePlayhead() {
        assertEquals("First line", DrivingModeLogic.currentLine(lines, 1_000L)?.text)
        assertEquals("Second line", DrivingModeLogic.currentLine(lines, 5_000L)?.text)
        assertNull(DrivingModeLogic.currentLine(lines, 999L))
        assertNull(DrivingModeLogic.currentLine(lines, 9_000L))
    }

    @Test
    fun untimedAndEmptyLyricsHaveNoCurrentLine() {
        assertNull(DrivingModeLogic.currentLine(emptyList(), 5_000L))
        assertNull(DrivingModeLogic.currentLine(listOf(LyricLine(-1L, "Plain text")), 5_000L))
    }

    @Test
    fun mixedAndUnsortedRowsStillUseTheCurrentTimedLine() {
        val mixed = listOf(
            LyricLine(-1L, "Draft"),
            LyricLine(5_000L, "Later"),
            LyricLine(1_000L, "First")
        )
        assertEquals("First", DrivingModeLogic.currentLine(mixed, 2_000L)?.text)
        assertEquals("Later", DrivingModeLogic.currentLine(mixed, 6_000L)?.text)
        assertNull(DrivingModeLogic.currentLine(mixed, 999L))
    }

    @Test
    fun leftIsNextAndRightIsPrevious() {
        assertEquals(DrivingModeLogic.Swipe.NEXT, DrivingModeLogic.swipeDirection(-1_400f, 100f))
        assertEquals(DrivingModeLogic.Swipe.PREVIOUS, DrivingModeLogic.swipeDirection(1_400f, -100f))
        assertEquals(DrivingModeLogic.Swipe.NONE, DrivingModeLogic.swipeDirection(500f, 0f))
        assertEquals(DrivingModeLogic.Swipe.NONE, DrivingModeLogic.swipeDirection(-1_400f, -1_500f))
    }

    @Test
    fun screenStaysOnOnlyForOpenResumedPlayingMode() {
        assertTrue(DrivingModeLogic.shouldKeepScreenOn(modeOpen = true, resumed = true, playing = true))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(true, true, false))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(true, false, true))
        assertEquals(false, DrivingModeLogic.shouldKeepScreenOn(false, true, true))
    }
}
```

### `app/src/main/res/layout/activity_driving_mode.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/drivingRoot"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#FF000000"
    android:clickable="true"
    android:fitsSystemWindows="true"
    android:keepScreenOn="false"
    android:orientation="vertical"
    android:padding="8dp">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:gravity="center_vertical"
        android:orientation="horizontal">

        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:orientation="vertical"
            android:paddingEnd="8dp">

            <TextView
                android:id="@+id/drivingTitle"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:autoSizeMaxTextSize="34sp"
                android:autoSizeMinTextSize="22sp"
                android:autoSizeStepGranularity="2sp"
                android:autoSizeTextType="uniform"
                android:ellipsize="end"
                android:fontFamily="sans-serif-medium"
                android:maxLines="2"
                android:textColor="#FFFFFFFF"
                android:textSize="30sp" />

            <TextView
                android:id="@+id/drivingArtist"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:autoSizeMaxTextSize="24sp"
                android:autoSizeMinTextSize="18sp"
                android:autoSizeStepGranularity="2sp"
                android:autoSizeTextType="uniform"
                android:ellipsize="end"
                android:maxLines="1"
                android:textColor="#FFE0E0E0"
                android:textSize="22sp" />
        </LinearLayout>

        <Button
            android:id="@+id/drivingExit"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:background="@drawable/bg_driving_exit"
            android:minWidth="96dp"
            android:minHeight="48dp"
            android:autoSizeMaxTextSize="20sp"
            android:autoSizeMinTextSize="16sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:maxLines="1"
            android:text="Exit"
            android:textAllCaps="false"
            android:textColor="#FF000000"
            android:textSize="20sp" />
    </LinearLayout>

    <FrameLayout
        android:id="@+id/drivingGestureArea"
        android:layout_width="match_parent"
        android:layout_height="0dp"
        android:layout_weight="1"
        android:clickable="true">

        <TextView
            android:id="@+id/drivingLyric"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_gravity="center"
            android:autoSizeMaxTextSize="52sp"
            android:autoSizeMinTextSize="28sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:lineSpacingExtra="4dp"
            android:maxLines="3"
            android:textAlignment="center"
            android:textColor="#FFFFFFFF"
            android:textSize="44sp" />
    </FrameLayout>

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="horizontal"
        android:paddingTop="8dp">

        <Button
            android:id="@+id/drivingPrevious"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="24sp"
            android:autoSizeMinTextSize="18sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Previous"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="24sp" />

        <Button
            android:id="@+id/drivingPlay"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="24sp"
            android:autoSizeMinTextSize="18sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Play"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="24sp" />

        <Button
            android:id="@+id/drivingNext"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="24sp"
            android:autoSizeMinTextSize="18sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Next"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="24sp" />
    </LinearLayout>
</LinearLayout>
```

### `app/src/main/res/layout-land/activity_driving_mode.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/drivingRoot"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#FF000000"
    android:clickable="true"
    android:fitsSystemWindows="true"
    android:keepScreenOn="false"
    android:orientation="vertical"
    android:padding="6dp">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:gravity="center_vertical"
        android:orientation="horizontal">

        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:orientation="vertical"
            android:paddingEnd="8dp">

            <TextView
                android:id="@+id/drivingTitle"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:autoSizeMaxTextSize="30sp"
                android:autoSizeMinTextSize="20sp"
                android:autoSizeStepGranularity="2sp"
                android:autoSizeTextType="uniform"
                android:ellipsize="end"
                android:fontFamily="sans-serif-medium"
                android:maxLines="2"
                android:textColor="#FFFFFFFF"
                android:textSize="28sp" />

            <TextView
                android:id="@+id/drivingArtist"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:autoSizeMaxTextSize="20sp"
                android:autoSizeMinTextSize="16sp"
                android:autoSizeStepGranularity="2sp"
                android:autoSizeTextType="uniform"
                android:ellipsize="end"
                android:maxLines="1"
                android:textColor="#FFE0E0E0"
                android:textSize="18sp" />
        </LinearLayout>

        <Button
            android:id="@+id/drivingExit"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:background="@drawable/bg_driving_exit"
            android:minWidth="96dp"
            android:minHeight="48dp"
            android:autoSizeMaxTextSize="20sp"
            android:autoSizeMinTextSize="16sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:maxLines="1"
            android:text="Exit"
            android:textAllCaps="false"
            android:textColor="#FF000000"
            android:textSize="20sp" />
    </LinearLayout>

    <FrameLayout
        android:id="@+id/drivingGestureArea"
        android:layout_width="match_parent"
        android:layout_height="0dp"
        android:layout_weight="1"
        android:clickable="true">

        <TextView
            android:id="@+id/drivingLyric"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_gravity="center"
            android:autoSizeMaxTextSize="40sp"
            android:autoSizeMinTextSize="24sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:lineSpacingExtra="2dp"
            android:maxLines="3"
            android:textAlignment="center"
            android:textColor="#FFFFFFFF"
            android:textSize="36sp" />
    </FrameLayout>

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="horizontal"
        android:paddingTop="6dp">

        <Button
            android:id="@+id/drivingPrevious"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="22sp"
            android:autoSizeMinTextSize="16sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Previous"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="22sp" />

        <Button
            android:id="@+id/drivingPlay"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="22sp"
            android:autoSizeMinTextSize="16sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Play"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="22sp" />

        <Button
            android:id="@+id/drivingNext"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_margin="2dp"
            android:layout_weight="1"
            android:background="@drawable/bg_driving_button"
            android:autoSizeMaxTextSize="22sp"
            android:autoSizeMinTextSize="16sp"
            android:autoSizeStepGranularity="2sp"
            android:autoSizeTextType="uniform"
            android:ellipsize="end"
            android:gravity="center"
            android:maxLines="2"
            android:minWidth="96dp"
            android:minHeight="96dp"
            android:padding="4dp"
            android:stateListAnimator="@null"
            android:text="Next"
            android:textAllCaps="false"
            android:textColor="#FFFFFFFF"
            android:textSize="22sp" />
    </LinearLayout>
</LinearLayout>
```

### `app/src/main/res/drawable/bg_driving_button.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#FF202020" />
    <stroke
        android:width="2dp"
        android:color="#FFFFFFFF" />
    <corners android:radius="16dp" />
</shape>
```

### `app/src/main/res/drawable/bg_driving_exit.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#FFFFFFFF" />
    <corners android:radius="12dp" />
</shape>
```

## Parked testing checklist
Run these only while parked, with a safe setup and the vehicle stationary.

### Build and unit checks

- [ ] On a Java-enabled Android checkout, run `./gradlew :app:testDebugUnitTest :app:assembleDebug`.
- [ ] Confirm `DrivingModeLogicTest` passes, including first-line, blank/untimed lyrics, swipe direction/velocity, and screen-on rules.
- [ ] Confirm both layouts compile and all eight IDs resolve in portrait and landscape.

### Screen and controls

- [ ] Open Now Playing > overflow > Driving mode. Confirm the parked/eyes-on-road reminder appears only on first opening in a new activity instance.
- [ ] Confirm large title/artist and one very large current lyric row, never more than three rows.
- [ ] Confirm Previous, Play/Pause, and Next are each at least 96 dp and are clearly labeled text buttons.
- [ ] Confirm one clear Exit text button returns to Now Playing without stopping playback.
- [ ] Tap each transport button and the central lyric area; confirm one action and one short haptic per action. Tapping the title or artist must not toggle playback.
- [ ] Swipe left for Next and right for Previous; confirm one action/haptic and no accidental central tap.
- [ ] Verify short vertical or slow swipes do not change tracks.
- [ ] Confirm black background, high-contrast text/buttons, and no icons, queue, menus, particles, decorative motion, or word-by-word fill.

### Lyrics and display

- [ ] With “Hide lyrics in Driving mode” on (default), confirm the lyric view is completely absent while title and artist remain.
- [ ] Turn the setting off and confirm the current timed lyric appears and updates.
- [ ] Test a track with no lyrics: confirm “No lyrics”; test wholly untimed lyrics: confirm “No synced lyrics” without crashing.
- [ ] Test a very long title and a long lyric line; confirm ellipsizing/three-row limit and no controls being pushed off-screen.
- [ ] Test small screens and the largest system font setting; confirm text remains readable/ellipsized and all controls remain reachable.
- [ ] Rotate between portrait and landscape while playing; confirm state, lyric, controls, and screen-on behavior survive without duplicate actions.

### Playback and existing behavior

- [ ] Play/pause from Driving mode and confirm the existing playback notification updates.
- [ ] Confirm Bluetooth media next/previous/play/pause still works while Driving mode is open.
- [ ] Confirm notification controls still work and Driving mode does not create a second audio session.
- [ ] Start and pause playback, and confirm `FLAG_KEEP_SCREEN_ON` is set only while the activity is open/resumed and playing.
- [ ] Exit, leave the activity in the background, pause, or empty the queue; confirm the screen-on flag is cleared in each case.
- [ ] Answer an incoming phone call; confirm existing audio-focus/phone behavior is preserved and no Driving mode action competes with it.
- [ ] Clear the queue while Driving mode is open; confirm “Nothing playing” / “Queue is empty”, disabled transport controls, and no crash.
- [ ] Confirm no new permissions were requested and no network connection is needed for stored/local/demo lyrics.

## Validation status

- XML parsing, view-ID consistency, 96 dp transport attributes, three-row lyric limit, and `git diff --check` passed in this sandbox.
- Gradle build and JVM tests were not run: this sandbox has no Java runtime and reports `JAVA_HOME is not set and no java command could be found in your PATH`.
- No emulator or phone was available, so the parked device checklist remains to be run.
