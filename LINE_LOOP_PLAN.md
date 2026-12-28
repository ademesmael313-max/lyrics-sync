# Line loop — plan, exact old/new code, and phone checklist

## Plain-English plan

1. **Keep the timing rules in pure Kotlin.** `LineLoop.kt` owns selectable endpoints, inclusive row ranges, the 300 ms lead-in, the next strictly increasing timed-row boundary (or song end), repeat count, lyric offsets, duration changes, and the three temporary speeds. Same-word timestamp refreshes recalculate the range without resetting repeats; changed words or an untimed endpoint still end it. It has no Android views.
2. **Keep playback in `PlayerController`.** The player owns the active range and its 25 ms checker, so looping continues with the lyrics screen closed. It coalesces seeks to the latest target, uses API 26+ `MediaPlayer.SEEK_CLOSEST` with the legacy fallback, suppresses crossfade/preload while looping, ends the range on a song change or an outside seek, and preserves it across pause.
3. **Use the existing lyric screen for controls only.** `LyricsActivity` wires the loop button and player callbacks. `SpotifyLyricsView` draws the accent capsule, dims rows outside it, animates extensions, and pulses on restart. Pending pulses survive row reloads, non-animated restores settle the capsule immediately, and reopening re-renders the player-owned range. With loop mode off, a line tap falls through to the original seek/quote behavior. `SyncView.kt` is unchanged.
4. **Make the floating bar small and temporary-speed aware.** It shows the inclusive line range and repeat count, offers 0.5x/0.75x/1x, and restores the user's normal speed when the range ends. The bar and capsule have non-animated fallbacks when system animations are disabled.

## New files and IDs (declared before the code below)

New files:
- `app/src/main/java/com/lyricssync/app/player/LineLoop.kt`
- `app/src/main/res/layout/view_loop_bar.xml`
- `app/src/test/java/com/lyricssync/app/player/LineLoopTest.kt`
- `LINE_LOOP_PLAN.md` (this requested documentation)

New view IDs, all prefixed with `loop`:
- `loopButton` — in `screen_sync.xml`
- `loopBar`, `loopRange`, `loopCount`, `loopClose`, `loopSpeed`, `loopSpeed05`, `loopSpeed075`, `loopSpeed1` — in `view_loop_bar.xml`

Modified files: `LyricsActivity.kt`, `player/PlayerController.kt`, `ui/SpotifyLyricsView.kt`, and `layout/screen_sync.xml`. No existing view ID was renamed or removed; `SyncView.kt`, `Prefs.kt`, and the existing timing classes are unchanged. The new player listener callbacks and loop-specific view/activity methods are new APIs introduced by this feature, not pre-existing APIs.

## Initial implementation: exact file-by-file old/new code (snapshot)

For modified files, the unified diffs below are the exact old/new code from the initial implementation (`--- a/...` is old and `+++ b/...` is new). New files are shown in full with old content explicitly marked absent. Temporary compiler stubs are not part of the app and are not included. The current follow-up changes are summarized separately below; the current source and test files are authoritative.


### `app/src/main/java/com/lyricssync/app/LyricsActivity.kt` — old/new unified diff

```diff
diff --git a/app/src/main/java/com/lyricssync/app/LyricsActivity.kt b/app/src/main/java/com/lyricssync/app/LyricsActivity.kt
index 06637dd..f5e7c25 100644
--- a/app/src/main/java/com/lyricssync/app/LyricsActivity.kt
+++ b/app/src/main/java/com/lyricssync/app/LyricsActivity.kt
@@ -64,6 +64,7 @@ class LyricsActivity : Activity(), PlayerController.Listener {
     private var lines: List<LyricLine> = emptyList()
     private var activeIndex = -1
     private var scrubbing = false
+    private var loopBarVisible = false
 
     /**
      * Interpolates the 250 ms progress tick into a smooth playhead. The sheet
@@ -101,7 +102,7 @@ class LyricsActivity : Activity(), PlayerController.Listener {
         Theme.enter(this, findViewById(R.id.syncRootLayout), delayMs = 0L, riseDp = 0f)
         Theme.pressable(findViewById(R.id.btnPlay), 0.9f)
         Theme.pressable(findViewById(R.id.btnLyricOptions), 0.86f)
-        listOf(R.id.btnBack, R.id.btnShuffle, R.id.btnRepeat)
+        listOf(R.id.btnBack, R.id.btnShuffle, R.id.btnRepeat, R.id.loopButton)
             .forEach { Theme.pressable(findViewById(it), 0.86f) }
         // "Float" in the action row and "Floating" inside the timing panel are
         // the same switch, kept as two entry points for the two places a user
@@ -427,6 +428,21 @@ class LyricsActivity : Activity(), PlayerController.Listener {
                 syncView.jumpTo(Lrc.indexAt(lines, timeMs + songOffsetMs))
             }
         }
+        syncView.onLineTapped = tap@{ index ->
+            if (!player.loopMode) return@tap false
+            val result = player.selectLoopLine(index)
+            if (result.result != com.lyricssync.app.player.LineLoop.TapResult.IGNORED) {
+                syncView.clearSelection()
+            }
+            when (result.result) {
+                com.lyricssync.app.player.LineLoop.TapResult.STARTED -> toast("Loop started")
+                com.lyricssync.app.player.LineLoop.TapResult.EXTENDED -> toast("Loop extended")
+                com.lyricssync.app.player.LineLoop.TapResult.ENDED -> toast("Loop ended")
+                com.lyricssync.app.player.LineLoop.TapResult.IGNORED ->
+                    toast("Choose a timed line with words")
+            }
+            true
+        }
         // Long-press now starts a quote selection (1–4 lines) instead of
         // re-stamping: the stamp button covers that job, the card does not.
         syncView.accentColor = Theme.colors(this).accent
@@ -447,8 +463,114 @@ class LyricsActivity : Activity(), PlayerController.Listener {
                 showLineEditor(index)
             }
         }
+        bindLoopControls()
+    }
+
+    private fun bindLoopControls() {
+        findViewById<View>(R.id.loopButton).setOnClickListener {
+            val enabled = player.toggleLoopMode()
+            if (!enabled) syncView.clearSelection()
+            toast(if (enabled) "Loop mode on · tap a timed line" else "Loop mode off")
+            renderLoopState(animate = false)
+        }
+        findViewById<View>(R.id.loopClose).setOnClickListener {
+            player.endLoop()
+            toast("Loop ended")
+        }
+        listOf(
+            R.id.loopSpeed05 to 0.5f,
+            R.id.loopSpeed075 to 0.75f,
+            R.id.loopSpeed1 to 1f
+        ).forEach { (id, speed) ->
+            findViewById<View>(id).setOnClickListener { player.setLoopSpeed(speed) }
+        }
+        renderLoopState(animate = false)
+    }
+
+    /** Re-renders player-owned state; no playback decision is made here. */
+    private fun renderLoopState(animate: Boolean = true) {
+        if (!::syncView.isInitialized) return
+        val range = player.loopRange
+        if (range == null) syncView.clearLoopRange()
+        else syncView.setLoopRange(range.firstLine, range.lastLine)
+
+        val button = findViewById<ImageButton>(R.id.loopButton)
+        button.setImageResource(if (player.loopMode) R.drawable.ic_repeat_one else R.drawable.ic_repeat)
+        button.setColorFilter(
+            if (player.loopMode) Theme.colors(this).accent else Theme.colors(this).textSecondary
+        )
+        button.contentDescription = if (player.loopMode) "Line loop mode on" else "Line loop mode off"
+        renderLoopBar(animate)
+        renderLoopSpeedChoices()
+    }
+
+    private fun renderLoopBar(animate: Boolean) {
+        val bar = findViewById<View>(R.id.loopBar) ?: return
+        val range = player.loopRange
+        if (range == null) {
+            loopBarVisible = false
+            bar.animate().cancel()
+            bar.visibility = View.GONE
+            bar.alpha = 1f
+            bar.translationY = 0f
+            return
+        }
+        findViewById<TextView>(R.id.loopRange).text =
+            if (range.firstLine == range.lastLine) "Line ${range.firstLine + 1}"
+            else "Lines ${range.firstLine + 1}–${range.lastLine + 1}"
+        findViewById<TextView>(R.id.loopCount).text = "Repeats ${player.loopRepeatCount}"
+
+        if (!loopBarVisible) {
+            bar.visibility = View.VISIBLE
+            if (animate && systemAnimationsEnabled()) {
+                bar.alpha = 0f
+                bar.translationY = 32f * resources.displayMetrics.density
+                bar.animate().alpha(1f).translationY(0f).setDuration(280L)
+                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
+            } else {
+                bar.alpha = 1f
+                bar.translationY = 0f
+            }
+            loopBarVisible = true
+        } else if (!animate) {
+            bar.animate().cancel()
+            bar.alpha = 1f
+            bar.translationY = 0f
+        }
+    }
+
+    private fun renderLoopSpeedChoices() {
+        val colors = Theme.colors(this)
+        listOf(
+            R.id.loopSpeed05 to 0.5f,
+            R.id.loopSpeed075 to 0.75f,
+            R.id.loopSpeed1 to 1f
+        ).forEach { (id, speed) ->
+            val button = findViewById<Button>(id)
+            val selected = kotlin.math.abs(player.loopSpeed - speed) < 0.001f
+            button.setTextColor(if (selected) colors.accent else colors.textSecondary)
+            button.alpha = if (selected) 1f else 0.65f
+        }
     }
 
+    private fun syncLoopLyrics() {
+        val track = player.current()
+        if (track == null) player.setLoopLyrics(emptyList(), 0L, 0L)
+        else player.setLoopLyrics(lines, songOffsetMs, durationFor(track))
+    }
+
+    private fun systemAnimationsEnabled(): Boolean = runCatching {
+        android.provider.Settings.Global.getFloat(
+            contentResolver,
+            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
+            1f
+        ) != 0f && android.provider.Settings.Global.getFloat(
+            contentResolver,
+            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
+            1f
+        ) != 0f
+    }.getOrDefault(true)
+
     // ---------------------------------------------------------------- content
 
     private fun loadForCurrent() {
@@ -459,6 +581,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
             lines = emptyList()
             songOffsetMs = 0L
             syncView.setLines(emptyList())
+            syncLoopLyrics()
+            renderLoopState(animate = false)
             return
         }
         syncView.plainStyle = prefs.plainLyrics
@@ -471,6 +595,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
         source = loaded.second
         activeIndex = -1
         syncView.setLines(lines)
+        syncLoopLyrics()
+        renderLoopState(animate = false)
         refreshMemory()
         renderCounts(track)
         if (songOffsetMs != 0L) {
@@ -504,6 +630,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
         prefs.setLyricOffset(uri, songOffsetMs)
         smooth.reset(player.positionMs)
         syncView.jumpTo(Lrc.indexAt(lines, player.positionMs + songOffsetMs))
+        syncLoopLyrics()
+        renderLoopState(animate = false)
         toast(
             when {
                 songOffsetMs == 0L -> "Lyrics back in step"
@@ -519,6 +647,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
         prefs.clearLyricOffset(uri)
         smooth.reset(player.positionMs)
         syncView.jumpTo(Lrc.indexAt(lines, player.positionMs))
+        syncLoopLyrics()
+        renderLoopState(animate = false)
         toast("Lyric offset cleared")
     }
 
@@ -724,6 +854,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
                         source = found.source
                         timingsEstimated = false
                         syncView.setLines(lines)
+                        syncLoopLyrics()
+                        renderLoopState(animate = false)
                         activeIndex = Lrc.indexAt(lines, player.positionMs)
                         syncView.jumpTo(activeIndex)
                         saveAll(quiet = true)
@@ -866,6 +998,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
                 timingsEstimated = prepared.estimated
                 lines = prepared.lines
                 syncView.setLines(lines)
+                syncLoopLyrics()
+                renderLoopState(animate = false)
                 saveAll()
                 renderCounts(track ?: return@setOnClickListener)
                 dialog.dismiss()
@@ -880,6 +1014,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
     private fun persist(updated: List<LyricLine>) {
         lines = updated.sortedWith(compareBy({ if (it.isTimed) 0 else 1 }, { if (it.isTimed) it.startMs else Long.MAX_VALUE }))
         syncView.setLines(lines)
+        syncLoopLyrics()
+        renderLoopState(animate = false)
         activeIndex = Lrc.indexAt(lines, player.positionMs)
         syncView.jumpTo(activeIndex)
         saveAll(quiet = true)
@@ -990,6 +1126,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
                 timingsEstimated = prepared.estimated
                 lines = prepared.lines
                 syncView.setLines(lines)
+                syncLoopLyrics()
+                renderLoopState(animate = false)
                 saveAll()
                 current?.let { renderCounts(it) }
                 toast("Imported ${lines.size} lines")
@@ -1016,6 +1154,8 @@ class LyricsActivity : Activity(), PlayerController.Listener {
     override fun onResume() {
         super.onResume()
         if (prefs.keepScreenOnLyrics) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
+        syncLoopLyrics()
+        renderLoopState(animate = false)
     }
 
     override fun onPause() {
@@ -1040,9 +1180,20 @@ class LyricsActivity : Activity(), PlayerController.Listener {
         )
     }
 
+    override fun onLoopChanged() {
+        if (!::syncView.isInitialized || isDestroyed) return
+        runOnUiThread { renderLoopState(animate = true) }
+    }
+
+    override fun onLoopRestarted() {
+        if (!::syncView.isInitialized || isDestroyed) return
+        runOnUiThread { syncView.pulseLoop() }
+    }
+
     override fun onProgress(positionMs: Long, durationMs: Long) = onTick(positionMs, durationMs, player.isPlaying)
 
     private fun onTick(positionMs: Long, durationMs: Long, playing: Boolean) {
+        player.setLoopDuration(durationMs)
         mood?.tick()
         // Tell the player when the *next* line starts, so the sleep timer's fade can
         // end on a line instead of mid-word. Cheap: the array is already sorted.
```

### `app/src/main/java/com/lyricssync/app/player/PlayerController.kt` — old/new unified diff

```diff
diff --git a/app/src/main/java/com/lyricssync/app/player/PlayerController.kt b/app/src/main/java/com/lyricssync/app/player/PlayerController.kt
index 5b557ec..f7fb17a 100644
--- a/app/src/main/java/com/lyricssync/app/player/PlayerController.kt
+++ b/app/src/main/java/com/lyricssync/app/player/PlayerController.kt
@@ -6,8 +6,10 @@ import android.media.AudioFocusRequest
 import android.media.AudioManager
 import android.media.MediaPlayer
 import android.net.Uri
+import android.os.Build
 import android.os.Handler
 import android.os.Looper
+import com.lyricssync.app.lrc.LyricLine
 import com.lyricssync.app.media.ReplayGain
 import com.lyricssync.app.media.ReplayGainIndex
 import com.lyricssync.app.media.Track
@@ -30,6 +32,12 @@ class PlayerController(private val context: Context) {
 
         /** A new audio session exists (track change); effects must re-attach. */
         fun onAudioSession(sessionId: Int) {}
+
+        /** The armed state, active range, repeat count or temporary speed changed. */
+        fun onLoopChanged() {}
+
+        /** The player requested a new pass through the active range. */
+        fun onLoopRestarted() {}
     }
 
     /** Where you were in each song, so a long album is resumable. */
@@ -56,6 +64,17 @@ class PlayerController(private val context: Context) {
     private val main = Handler(Looper.getMainLooper())
     private var player: MediaPlayer? = null
 
+    /** The process-wide line-loop state. It has no dependency on an activity or view. */
+    private val lineLoop = LineLoop()
+    private var loopSeekPending = false
+    private var loopSeekTargetMs = 0L
+    private var loopSeekRequestedMs = 0L
+    private var loopSeekStartedAt = 0L
+    private var loopSeekGeneration = 0L
+    private var loopPlayAfterSeek = false
+    private var loopStartSeekSettled = false
+    private var loopRestartNotBefore = 0L
+
     /**
      * The *incoming* player during a crossfade. A crossfade needs two decoders, and
      * the app has always had exactly one `MediaPlayer`; this is the second one, alive
@@ -162,6 +181,111 @@ class PlayerController(private val context: Context) {
         handlers -= listener
     }
 
+    // -------------------------------------------------------------- line loop
+
+    val loopMode: Boolean get() = lineLoop.modeEnabled
+    val loopRange: LineLoop.Range? get() = lineLoop.range
+    val loopRepeatCount: Int get() = lineLoop.repeatCount
+    val loopSpeed: Float get() = lineLoop.temporarySpeed
+    val isLoopActive: Boolean get() = lineLoop.range != null
+
+    /** Keeps the player's timing data current while the lyric screen is open or reopened. */
+    fun setLoopLyrics(lines: List<LyricLine>, offsetMs: Long, durationMs: Long) {
+        val hadRange = lineLoop.range != null
+        val update = lineLoop.updateLyrics(lines, offsetMs, durationMs)
+        if (!hadRange) return
+        if (update.ended) {
+            cancelLoopSeek()
+            applyLoopSpeed()
+            notifyLoopChanged()
+            return
+        }
+        if (update.rangeChanged) {
+            val active = lineLoop.range
+            // An offset correction moves the audio boundaries with the words. If
+            // the playhead is no longer in the corrected range, move it to the new
+            // lead-in instead of leaving a loop which can never restart correctly.
+            if (active != null && !active.contains(positionMs, durationMs)) {
+                requestLoopSeek(active.startMs)
+            }
+            notifyLoopChanged()
+        }
+    }
+
+    fun setLoopDuration(durationMs: Long) {
+        val hadRange = lineLoop.range != null
+        val update = lineLoop.updateDuration(durationMs)
+        if (!hadRange || !update.rangeChanged && !update.ended) return
+        if (update.ended) {
+            cancelLoopSeek()
+            applyLoopSpeed()
+        } else {
+            val active = lineLoop.range
+            if (active != null && !active.contains(positionMs, durationMs)) {
+                requestLoopSeek(active.startMs)
+            }
+        }
+        notifyLoopChanged()
+    }
+
+    fun toggleLoopMode(): Boolean {
+        val hadRange = lineLoop.range != null
+        val enabled = lineLoop.toggleMode()
+        if (!enabled && hadRange) {
+            cancelLoopSeek()
+            applyLoopSpeed()
+        }
+        notifyLoopChanged()
+        return enabled
+    }
+
+    /** Called by the lyric view only when loop mode is armed. */
+    fun selectLoopLine(index: Int): LineLoop.Tap {
+        if (crossfading) {
+            // Overlap has already moved the queue to the incoming track. Finish
+            // that hand-over before interpreting lyric timestamps; seeking the
+            // outgoing player with incoming lyrics would loop the wrong audio.
+            endCrossfade(complete = true)
+        }
+        releaseIncoming()
+        val normal = if (lineLoop.range == null) speedLevel else lineLoop.normalSpeed
+        val tap = lineLoop.selectLine(index, normal)
+        when (tap.result) {
+            LineLoop.TapResult.STARTED, LineLoop.TapResult.EXTENDED -> {
+                val active = tap.range ?: return tap
+                // A loop must never hand over to another song or leave a preload
+                // decoder running beside the looping player.
+                releaseIncoming()
+                requestLoopSeek(active.startMs)
+                applyLoopSpeed()
+                if (isPlaying) startLoopTicker()
+                notifyLoopChanged()
+            }
+            LineLoop.TapResult.ENDED -> {
+                cancelLoopSeek()
+                applyLoopSpeed()
+                notifyLoopChanged()
+            }
+            LineLoop.TapResult.IGNORED -> Unit
+        }
+        return tap
+    }
+
+    /** Close button / explicit end. Loop mode stays armed for another selection. */
+    fun endLoop() {
+        if (!lineLoop.endRange()) return
+        cancelLoopSeek()
+        applyLoopSpeed()
+        notifyLoopChanged()
+    }
+
+    fun setLoopSpeed(speed: Float): Boolean {
+        if (!lineLoop.setTemporarySpeed(speed)) return false
+        applyLoopSpeed()
+        notifyLoopChanged()
+        return true
+    }
+
     // ------------------------------------------------------------------ queue
 
     /** Plays [tracks] starting at [index]; [origin] labels the screen it came from. */
@@ -278,6 +402,9 @@ class PlayerController(private val context: Context) {
 
     fun resume() {
         val track = current() ?: return
+        // A paused device may have been stopped on the nearby frame before a
+        // requested lead-in. Allow one fresh start seek on this resume.
+        loopStartSeekSettled = false
         if (virtualMode) {
             virtualStartedAt = System.currentTimeMillis() - virtualPosition
             isPlaying = true
@@ -292,7 +419,7 @@ class PlayerController(private val context: Context) {
             return
         }
         runCatching {
-            if (mp.currentPosition >= mp.duration - 300) mp.seekTo(0)
+            if (lineLoop.range == null && mp.currentPosition >= mp.duration - 300) seekMediaPlayer(mp, 0L)
             mp.start()
         }
         isPlaying = true
@@ -312,6 +439,7 @@ class PlayerController(private val context: Context) {
             runCatching { player?.pause() }
         }
         isPlaying = false
+        loopPlayAfterSeek = false
         stopTicker()
         abandonFocus()
         notifyState()
@@ -320,6 +448,9 @@ class PlayerController(private val context: Context) {
 
     fun stop() {
         stopTicker()
+        if (lineLoop.range != null) endLoop()
+        cancelLoopSeek()
+        loopPlayAfterSeek = false
         if (crossfading) endCrossfade(complete = false)
         releaseIncoming()
         isPlaying = false
@@ -331,13 +462,31 @@ class PlayerController(private val context: Context) {
     }
 
     fun seekTo(ms: Long) {
+        val duration = durationMs
+        val target = ms.coerceIn(0L, duration.coerceAtLeast(0L))
+        val active = lineLoop.range
+        val loopTargetedSeek = active?.contains(target, duration) == true
+        if (active != null && !loopTargetedSeek) {
+            // A user seek outside the range ends the range, not the armed mode.
+            endLoop()
+        }
         // Seeking out of the fade window means the user does not want the hand-over.
         if (crossfading) endCrossfade(complete = false)
         if (virtualMode) {
-            virtualPosition = ms.coerceIn(0L, virtualDuration)
-            virtualStartedAt = System.currentTimeMillis() - virtualPosition
+            if (!loopTargetedSeek) {
+                virtualPosition = target.coerceIn(0L, virtualDuration)
+                virtualStartedAt = System.currentTimeMillis() - virtualPosition
+            } else {
+                // Use the same coalesced path as a loop restart. In particular, do
+                // not issue a second direct seek while the first one is in flight.
+                requestLoopSeek(target)
+            }
         } else {
-            runCatching { player?.seekTo(ms.coerceIn(0L, durationMs).toInt()) }
+            runCatching {
+                val mp = player ?: return@runCatching
+                if (loopTargetedSeek) requestLoopSeek(target)
+                else seekMediaPlayer(mp, target)
+            }
         }
         notifyProgress()
     }
@@ -360,7 +509,7 @@ class PlayerController(private val context: Context) {
         val saved = resumePoints.position(track.uri)
         val duration = runCatching { mp.duration.toLong() }.getOrDefault(0L)
         if (!ResumePoints.isWorthResuming(saved, duration)) return
-        runCatching { mp.seekTo(saved.toInt()) }
+        runCatching { seekMediaPlayer(mp, saved) }
     }
 
     /**
@@ -392,6 +541,8 @@ class PlayerController(private val context: Context) {
 
     /** Switches to a clock-driven song (no audio file), used by the lyric sync screen. */
     fun useVirtualClock(durationMs: Long, startAt: Long = 0L) {
+        if (lineLoop.range != null) endLoop()
+        cancelLoopSeek()
         releasePlayer()
         virtualMode = true
         virtualDuration = durationMs.coerceAtLeast(30_000L)
@@ -437,7 +588,15 @@ class PlayerController(private val context: Context) {
      * [loadCurrent] does below — MediaPlayer drops it on every new data source.
      */
     fun setSpeed(speed: Float) {
-        speedLevel = speed.coerceIn(0.5f, 2f)
+        val normalized = speed.coerceIn(0.5f, 2f)
+        if (lineLoop.range != null) {
+            // Settings may be changed while a loop is open. Remember the new
+            // normal speed, but do not overwrite the temporary loop choice.
+            lineLoop.setNormalSpeed(normalized)
+            return
+        }
+        speedLevel = normalized
+        lineLoop.setNormalSpeed(normalized)
         applySpeed()
     }
 
@@ -494,6 +653,7 @@ class PlayerController(private val context: Context) {
 
     fun release() {
         stopTicker()
+        endLoopForTrackChange()
         abandonFocus()
         if (crossfading) endCrossfade(complete = false)
         releaseIncoming()
@@ -542,6 +702,7 @@ class PlayerController(private val context: Context) {
             notifyTrack()
             return
         }
+        endLoopForTrackChange()
         releasePlayer()
         audioSessionId = 0
         val mp = prepareFor(track) { onCompleted() }
@@ -593,6 +754,12 @@ class PlayerController(private val context: Context) {
     var onTrackFinished: (() -> Unit)? = null
 
     private fun onCompleted() {
+        if (lineLoop.range != null) {
+            // The final selected line ends at the song boundary, but an active
+            // loop must start another pass rather than advance the queue.
+            restartLoop(fromCompletion = true)
+            return
+        }
         onTrackFinished?.invoke()
         // A song-count sleep timer that expires on this track must not be undone
         // by the automatic advance to the next song.
@@ -610,9 +777,10 @@ class PlayerController(private val context: Context) {
     }
 
     private fun stopAtEnd() {
+        if (lineLoop.range != null) endLoop()
         isPlaying = false
         stopTicker()
-        runCatching { player?.seekTo(0) }
+        runCatching { player?.let { seekMediaPlayer(it, 0L) } }
         virtualPosition = 0L
         notifyState()
         notifyProgress()
@@ -638,9 +806,204 @@ class PlayerController(private val context: Context) {
     private fun startTicker() {
         main.removeCallbacks(ticker)
         main.post(ticker)
+        startLoopTicker()
+    }
+
+    private fun stopTicker() {
+        main.removeCallbacks(ticker)
+        main.removeCallbacks(loopTicker)
     }
 
-    private fun stopTicker() = main.removeCallbacks(ticker)
+    // A 250 ms progress ticker is too coarse for a 300 ms lead-in or a short
+    // lyric. This separate ticker checks playback without publishing 40 UI
+    // updates per second; the ordinary ticker still drives the screen and service.
+    private val loopTicker = object : Runnable {
+        override fun run() {
+            if (!isPlaying || lineLoop.range == null) return
+            checkLoopPosition()
+            if (isPlaying && lineLoop.range != null) main.postDelayed(this, LOOP_TICK_MS)
+        }
+    }
+
+    private fun startLoopTicker() {
+        main.removeCallbacks(loopTicker)
+        if (isPlaying && lineLoop.range != null) main.post(loopTicker)
+    }
+
+    private fun checkLoopPosition() {
+        val active = lineLoop.range ?: return
+        val now = android.os.SystemClock.elapsedRealtime()
+        if (loopSeekPending) {
+            if (now - loopSeekStartedAt < LOOP_SEEK_TIMEOUT_MS) return
+            // Some devices drop a seek-complete callback. Invalidate that request
+            // and retry after a short cooldown rather than seeking on every tick.
+            loopSeekPending = false
+            loopSeekGeneration++
+            loopPlayAfterSeek = false
+            loopRestartNotBefore = now + LOOP_RETRY_MS
+            return
+        }
+        if (now < loopRestartNotBefore) return
+        when (lineLoop.tick(positionMs, durationMs)) {
+            LineLoop.TickResult.RESTART -> {
+                loopStartSeekSettled = false
+                restartLoop()
+            }
+            LineLoop.TickResult.SEEK_START -> {
+                // SEEK_CLOSEST can land a frame before the requested start. Once
+                // that seek has settled, let playback cross the boundary naturally
+                // instead of seeking the same target on every 25 ms tick.
+                if (!loopStartSeekSettled) requestLoopSeek(active.startMs)
+            }
+            LineLoop.TickResult.NONE -> loopStartSeekSettled = false
+        }
+    }
+
+    private fun restartLoop(fromCompletion: Boolean = false) {
+        val active = lineLoop.range ?: return
+        // A completion can arrive while the initial or a user seek is still in
+        // flight. Keep that request, but replace its target with the loop start
+        // and remember that playback must resume after the latest seek completes.
+        if (loopSeekPending && !fromCompletion) return
+        val now = android.os.SystemClock.elapsedRealtime()
+        if (!fromCompletion && now < loopRestartNotBefore) return
+        if (!virtualMode && player == null) return
+
+        if (fromCompletion) {
+            // MediaPlayer is paused by its completion callback. Mark the request
+            // so the seek-complete callback can start it again.
+            isPlaying = true
+            loopPlayAfterSeek = true
+        }
+        lineLoop.restarted()
+        requestLoopSeek(active.startMs, playAfterSeek = fromCompletion)
+        notifyLoopRestarted()
+        if (fromCompletion) {
+            requestFocus()
+            startTicker()
+            notifyState()
+        }
+        notifyProgress()
+    }
+
+    /**
+     * Requests one loop seek. If another seek is already in flight, only the
+     * latest target is retained; its completion callback issues that target once.
+     */
+    private fun requestLoopSeek(targetMs: Long, playAfterSeek: Boolean = false) {
+        if (lineLoop.range == null) return
+        loopStartSeekSettled = false
+        if (!loopSeekPending) loopPlayAfterSeek = playAfterSeek
+        else if (playAfterSeek) loopPlayAfterSeek = true
+        loopSeekTargetMs = targetMs.coerceAtLeast(0L)
+
+        if (virtualMode) {
+            loopSeekGeneration++
+            loopSeekPending = false
+            loopSeekRequestedMs = loopSeekTargetMs
+            loopPlayAfterSeek = false
+            virtualPosition = loopSeekTargetMs.coerceIn(0L, virtualDuration)
+            virtualStartedAt = System.currentTimeMillis() - virtualPosition
+            notifyProgress()
+            return
+        }
+        val mp = player
+        if (mp == null) {
+            loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_RETRY_MS
+            return
+        }
+        if (loopSeekPending) return
+        issueLoopSeek(mp, loopSeekTargetMs)
+    }
+
+    private fun seekMediaPlayer(mp: MediaPlayer, targetMs: Long, accurate: Boolean = false) {
+        // Ordinary transport seeks keep their original behavior. Only loop
+        // seeks opt into the accurate API 26+ closest-frame mode.
+        if (accurate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
+            mp.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST)
+        } else {
+            mp.seekTo(targetMs.toInt())
+        }
+    }
+
+    private fun issueLoopSeek(mp: MediaPlayer, targetMs: Long) {
+        val generation = ++loopSeekGeneration
+        loopSeekPending = true
+        loopSeekRequestedMs = targetMs
+        loopSeekStartedAt = android.os.SystemClock.elapsedRealtime()
+        runCatching {
+            mp.setOnSeekCompleteListener {
+                if (generation == loopSeekGeneration && mp === player) {
+                    onLoopSeekComplete(mp, generation)
+                }
+            }
+            // CLOSEST, rather than CLOSEST_SYNC, is the accurate API 26+
+            // seek mode needed for the 300 ms pre-line boundary.
+            seekMediaPlayer(mp, targetMs, accurate = true)
+        }.onFailure {
+            if (generation == loopSeekGeneration) {
+                loopSeekPending = false
+                loopPlayAfterSeek = false
+                loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_RETRY_MS
+            }
+        }
+    }
+
+    private fun onLoopSeekComplete(mp: MediaPlayer, generation: Long) {
+        if (generation != loopSeekGeneration || mp !== player) return
+        if (loopSeekRequestedMs != loopSeekTargetMs) {
+            // A fast second line tap changed the range while this seek was in
+            // flight. Issue only the newest target, then settle.
+            issueLoopSeek(mp, loopSeekTargetMs)
+            return
+        }
+        loopSeekPending = false
+        loopStartSeekSettled = lineLoop.range?.startMs == loopSeekRequestedMs
+        loopRestartNotBefore = android.os.SystemClock.elapsedRealtime() + LOOP_SETTLE_MS
+        val playAfterSeek = loopPlayAfterSeek
+        loopPlayAfterSeek = false
+        if (playAfterSeek && isPlaying) {
+            runCatching { mp.start() }
+            requestFocus()
+            startTicker()
+            notifyState()
+        }
+        notifyProgress()
+    }
+
+    private fun cancelLoopSeek() {
+        loopSeekGeneration++
+        loopSeekPending = false
+        loopSeekTargetMs = 0L
+        loopSeekRequestedMs = 0L
+        loopPlayAfterSeek = false
+        loopStartSeekSettled = false
+    }
+
+    private fun applyLoopSpeed() {
+        speedLevel = if (lineLoop.range != null) lineLoop.temporarySpeed else lineLoop.normalSpeed
+        applySpeed()
+    }
+
+    /** A new audio session always ends the old range; the mode remains armed. */
+    private fun endLoopForTrackChange() {
+        val hadRange = lineLoop.range != null
+        if (hadRange) {
+            lineLoop.endRange()
+            applyLoopSpeed()
+        }
+        cancelLoopSeek()
+        if (hadRange) notifyLoopChanged()
+    }
+
+    private fun notifyLoopChanged() = handlers.toList().forEach {
+        runCatching { it.onLoopChanged() }
+    }
+
+    private fun notifyLoopRestarted() {
+        handlers.toList().forEach { runCatching { it.onLoopRestarted() } }
+        notifyLoopChanged()
+    }
 
     // ------------------------------------------------------------- crossfade
 
@@ -652,6 +1015,10 @@ class PlayerController(private val context: Context) {
      * the ticker body so the (long) explanation lives with the code it explains.
      */
     private fun crossfadeTick() {
+        if (lineLoop.range != null) {
+            if (crossfading || incoming != null) endCrossfade(complete = false)
+            return
+        }
         val mode = crossfadeMode
         if (mode == Crossfade.Mode.OFF) {
             if (crossfading) endCrossfade(complete = true)
@@ -707,6 +1074,7 @@ class PlayerController(private val context: Context) {
             return
         }
         val track = incomingTrack ?: return
+        endLoopForTrackChange()
         if (!queue.moveTo(nextIndex)) return
         crossfadeStartedAt = android.os.SystemClock.elapsedRealtime()
         crossfadeLengthMs = length
@@ -736,6 +1104,7 @@ class PlayerController(private val context: Context) {
                 main.postDelayed({ runCatching { applyGain(mp, gain) } }, index * 30L)
             }
         }
+        endLoopForTrackChange()
         if (!queue.moveTo(nextIndex)) return
         loadCurrent(autoPlay = true)
     }
@@ -793,6 +1162,7 @@ class PlayerController(private val context: Context) {
      * tick that needs it instead of waiting for a file open.
      */
     fun preloadNext() {
+        if (lineLoop.range != null) return
         if (crossfadeMode != Crossfade.Mode.OVERLAP) return
         if (incoming != null) return
         val next = queue.upcoming(limit = 1).firstOrNull() ?: return
@@ -899,6 +1269,11 @@ class PlayerController(private val context: Context) {
     private fun notifyProgress() = handlers.toList().forEach { it.onProgress(positionMs, durationMs) }
 
     companion object {
+        private const val LOOP_TICK_MS = 25L
+        private const val LOOP_SEEK_TIMEOUT_MS = 1_000L
+        private const val LOOP_SETTLE_MS = 80L
+        private const val LOOP_RETRY_MS = 100L
+
         /** How often a resume position is written. Once every ten seconds is plenty. */
         private const val RESUME_WRITE_MS = 10_000L
 
```

### `app/src/main/java/com/lyricssync/app/ui/SpotifyLyricsView.kt` — old/new unified diff

```diff
diff --git a/app/src/main/java/com/lyricssync/app/ui/SpotifyLyricsView.kt b/app/src/main/java/com/lyricssync/app/ui/SpotifyLyricsView.kt
index 0842ea9..77447be 100644
--- a/app/src/main/java/com/lyricssync/app/ui/SpotifyLyricsView.kt
+++ b/app/src/main/java/com/lyricssync/app/ui/SpotifyLyricsView.kt
@@ -1,5 +1,6 @@
 package com.lyricssync.app.ui
 
+import android.animation.ValueAnimator
 import android.content.Context
 import android.graphics.BlurMaskFilter
 import android.graphics.Canvas
@@ -48,6 +49,12 @@ class SpotifyLyricsView @JvmOverloads constructor(
     /** Called with `line.startMs` when a row is tapped. */
     var onSeekTo: ((Long) -> Unit)? = null
 
+    /**
+     * Optional line-index callback. Returning true consumes the tap; returning
+     * false follows the original quote-selection and onSeekTo behavior exactly.
+     */
+    var onLineTapped: ((Int) -> Boolean)? = null
+
     /** Long-press on a row (the editor uses this to re-stamp a line). */
     var onLineLongPressed: ((Int) -> Unit)? = null
 
@@ -60,6 +67,23 @@ class SpotifyLyricsView @JvmOverloads constructor(
     /** Accent used for the selection highlight. */
     var accentColor: Int = 0xFFE8547C.toInt()
 
+    /** Active player-supplied loop range, in lyric row indices. */
+    private var loopFirstLine = -1
+    private var loopLastLine = -1
+    private var loopCapsuleTop = 0f
+    private var loopCapsuleBottom = 0f
+    private var loopCapsuleAnimator: ValueAnimator? = null
+    private var loopPulseAnimator: ValueAnimator? = null
+    private var loopPulseProgress = 0f
+    private var loopPulseVisible = false
+
+    private val loopCapsulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
+        style = Paint.Style.FILL
+    }
+    private val loopPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
+        style = Paint.Style.FILL
+    }
+
     /** Mood engine: the active line is tinted toward this colour (null = white). */
     private var emphasisColor: Int? = null
 
@@ -261,6 +285,9 @@ class SpotifyLyricsView @JvmOverloads constructor(
                 return true
             }
             val line = lines.getOrNull(index) ?: return true
+            // The activity consumes this only while loop mode is armed. A false
+            // result deliberately falls through to the pre-loop behavior below.
+            if (onLineTapped?.invoke(index) == true) return true
             // While selecting, a tap toggles the row instead of seeking.
             if (isSelecting) {
                 toggleSelection(index)
@@ -311,6 +338,7 @@ class SpotifyLyricsView @JvmOverloads constructor(
     /** Replaces the lyric list. Resets animation state and re-centres. */
     fun setLines(newLines: List<LyricLine>) {
         lines = newLines
+        clearLoopRange()
         selection.clear()
         onSelectionChanged?.invoke(emptyList())
         rowAnim = FloatArray(newLines.size)
@@ -330,6 +358,105 @@ class SpotifyLyricsView @JvmOverloads constructor(
         invalidate()
     }
 
+    /** Shows one soft capsule around the player-supplied inclusive row range. */
+    fun setLoopRange(firstLine: Int, lastLine: Int) {
+        if (firstLine !in lines.indices || lastLine !in lines.indices) {
+            clearLoopRange()
+            return
+        }
+        val first = minOf(firstLine, lastLine)
+        val last = maxOf(firstLine, lastLine)
+        val changed = first != loopFirstLine || last != loopLastLine
+        loopFirstLine = first
+        loopLastLine = last
+        if (!changed) {
+            invalidate()
+            return
+        }
+        animateLoopCapsule(animate = true)
+        invalidate()
+    }
+
+    fun clearLoopRange() {
+        loopFirstLine = -1
+        loopLastLine = -1
+        loopCapsuleAnimator?.cancel()
+        loopCapsuleAnimator = null
+        loopPulseAnimator?.cancel()
+        loopPulseAnimator = null
+        loopPulseVisible = false
+        loopCapsuleTop = 0f
+        loopCapsuleBottom = 0f
+        invalidate()
+    }
+
+    /** Runs a short highlight along the capsule after each player restart. */
+    fun pulseLoop() {
+        if (!loopRangeActive || !systemAnimationsEnabled()) return
+        loopPulseAnimator?.cancel()
+        loopPulseProgress = 0f
+        loopPulseVisible = true
+        val animator = ValueAnimator.ofFloat(0f, 1f)
+        animator.duration = 420L
+        animator.interpolator = android.view.animation.DecelerateInterpolator()
+        animator.addUpdateListener {
+            loopPulseProgress = it.animatedFraction
+            loopPulseVisible = it.animatedFraction < 1f
+            invalidate()
+        }
+        loopPulseAnimator = animator
+        animator.start()
+    }
+
+    private val loopRangeActive: Boolean
+        get() = loopFirstLine in lines.indices && loopLastLine in lines.indices &&
+            loopFirstLine <= loopLastLine
+
+    private fun animateLoopCapsule(animate: Boolean) {
+        loopCapsuleAnimator?.cancel()
+        loopCapsuleAnimator = null
+        if (!loopRangeActive || rowTop.size != lines.size || width == 0) {
+            loopCapsuleTop = 0f
+            loopCapsuleBottom = 0f
+            return
+        }
+        val targetTop = rowTop[loopFirstLine]
+        val targetBottom = rowTop[loopLastLine] + rowHeight[loopLastLine]
+        val hadCapsule = loopCapsuleBottom > loopCapsuleTop
+        val fromTop = if (hadCapsule) loopCapsuleTop else targetTop
+        val fromBottom = if (hadCapsule) loopCapsuleBottom else targetTop
+        loopCapsuleTop = fromTop
+        loopCapsuleBottom = fromBottom
+        if (!animate || !systemAnimationsEnabled()) {
+            loopCapsuleTop = targetTop
+            loopCapsuleBottom = targetBottom
+            return
+        }
+        val animator = ValueAnimator.ofFloat(0f, 1f)
+        animator.duration = 220L
+        animator.interpolator = android.view.animation.DecelerateInterpolator()
+        animator.addUpdateListener {
+            val fraction = it.animatedFraction
+            loopCapsuleTop = fromTop + (targetTop - fromTop) * fraction
+            loopCapsuleBottom = fromBottom + (targetBottom - fromBottom) * fraction
+            invalidate()
+        }
+        loopCapsuleAnimator = animator
+        animator.start()
+    }
+
+    private fun systemAnimationsEnabled(): Boolean = runCatching {
+        android.provider.Settings.Global.getFloat(
+            context.contentResolver,
+            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
+            1f
+        ) != 0f && android.provider.Settings.Global.getFloat(
+            context.contentResolver,
+            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE,
+            1f
+        ) != 0f
+    }.getOrDefault(true)
+
     /**
      * Updates the playhead. Cheap: a binary search over the line start times,
      * and the row springs are only re-targeted when the active index changes.
@@ -513,6 +640,7 @@ class SpotifyLyricsView @JvmOverloads constructor(
             rowTop = FloatArray(0)
             rowHeight = FloatArray(0)
             rowWrapped = ArrayList()
+            animateLoopCapsule(animate = false)
             return
         }
         val available = width - dp(HORIZONTAL_PADDING_DP) * 2f
@@ -539,6 +667,7 @@ class SpotifyLyricsView @JvmOverloads constructor(
         rowHeight = heights
         rowWrapped = wrapped
         clampScroll()
+        animateLoopCapsule(animate = false)
     }
 
     private fun rowY(index: Int): Float = rowTop.getOrElse(index) { 0f }
@@ -779,6 +908,10 @@ class SpotifyLyricsView @JvmOverloads constructor(
         val left = dp(HORIZONTAL_PADDING_DP)
         val available = width - left * 2f
 
+        if (loopRangeActive && rowTop.size == lines.size) {
+            drawLoopCapsule(canvas, left, available, centre)
+        }
+
         // Before the first sung line the sheet used to sit silent with no reason
         // given. A streaming player tells you why: the lyrics are about to start.
         // The flat style does not explain itself; it just shows the words.
@@ -831,9 +964,11 @@ class SpotifyLyricsView @JvmOverloads constructor(
             // gave both the same grey, so "already sung" and "not yet" were only
             // distinguishable by position on screen.
             val passed = lines[index].isTimed && lines[index].startMs < playheadMs
-            val dim = if (plainStyle) 1f else focusOpacity.getOrElse(index) { 0.20f }
+            val inLoop = loopRangeActive && index in loopFirstLine..loopLastLine
+            val loopDim = if (loopRangeActive && !inLoop) 0.32f else 1f
+            val dim = (if (plainStyle) 1f else focusOpacity.getOrElse(index) { 0.20f }) * loopDim
             val alpha = if (plainStyle) {
-                (if (passed) 0x9A else 0x86)
+                ((if (passed) 0x9A else 0x86) * loopDim).roundToInt().coerceIn(0, 255)
             } else {
                 (dim * 255f).roundToInt().coerceIn(0, 255)
             }
@@ -904,7 +1039,8 @@ class SpotifyLyricsView @JvmOverloads constructor(
                 // The unsung part is drawn solid, not in the idle grey: the active
                 // line is one line, and half of it fading out would make the fill look
                 // like it is deleting the words rather than colouring them in.
-                paint.color = (0xFF shl 24) or (paint.color and 0x00FFFFFF)
+                val fillAlpha = if (loopRangeActive) alpha else 0xFF
+                paint.color = (fillAlpha shl 24) or (paint.color and 0x00FFFFFF)
                 fillPaint.textSize = size
                 fillPaint.typeface = BOLD_FACE
                 fillPaint.shader = LinearGradient(
@@ -934,6 +1070,31 @@ class SpotifyLyricsView @JvmOverloads constructor(
         }
     }
 
+    /** Draws the range behind the words, plus the optional restart pulse. */
+    private fun drawLoopCapsule(canvas: Canvas, left: Float, available: Float, centre: Float) {
+        val top = centre + scrollY + loopCapsuleTop
+        val bottom = centre + scrollY + loopCapsuleBottom
+        val box = android.graphics.RectF(
+            left - dp(8f),
+            top - dp(4f),
+            left + available + dp(8f),
+            bottom + dp(4f)
+        )
+        loopCapsulePaint.color = Theme.withAlpha(accentColor, 0x28)
+        canvas.drawRoundRect(box, dp(18f), dp(18f), loopCapsulePaint)
+        if (!loopPulseVisible) return
+        val pulseY = box.top + box.height() * loopPulseProgress.coerceIn(0f, 1f)
+        val pulseAlpha = (0x30 + 0x90 * (1f - loopPulseProgress)).toInt().coerceIn(0, 255)
+        loopPulsePaint.color = Theme.withAlpha(accentColor, pulseAlpha)
+        val pulse = android.graphics.RectF(
+            box.left + dp(6f),
+            pulseY - dp(4f),
+            box.right - dp(6f),
+            pulseY + dp(4f)
+        )
+        canvas.drawRoundRect(pulse, dp(4f), dp(4f), loopPulsePaint)
+    }
+
     /**
      * The instrumental mark: three dots on a wide baseline. Unplayed dots are
      * faint, the ones the music has passed are lit, which is exactly the cue a
@@ -1040,6 +1201,7 @@ class SpotifyLyricsView @JvmOverloads constructor(
 
     override fun onAttachedToWindow() {
         super.onAttachedToWindow()
+        animateLoopCapsule(animate = false)
         if (activeIndex >= 0 || !autoFollow) ensureFrames()
     }
 
@@ -1047,6 +1209,11 @@ class SpotifyLyricsView @JvmOverloads constructor(
         running = false
         lastFrameMs = 0L
         removeCallbacks(tick)
+        loopCapsuleAnimator?.cancel()
+        loopCapsuleAnimator = null
+        loopPulseAnimator?.cancel()
+        loopPulseAnimator = null
+        loopPulseVisible = false
         super.onDetachedFromWindow()
     }
 
@@ -1056,10 +1223,18 @@ class SpotifyLyricsView @JvmOverloads constructor(
             running = false
             lastFrameMs = 0L
             removeCallbacks(tick)
-        } else if (clock != null) {
-            // Coming back to the screen: resume interpolation immediately rather than
-            // waiting for the first tick after the screen was hidden.
-            ensureFrames()
+            loopCapsuleAnimator?.cancel()
+            loopCapsuleAnimator = null
+            loopPulseAnimator?.cancel()
+            loopPulseAnimator = null
+            loopPulseVisible = false
+        } else {
+            animateLoopCapsule(animate = false)
+            if (clock != null) {
+                // Coming back to the screen: resume interpolation immediately rather than
+                // waiting for the first tick after the screen was hidden.
+                ensureFrames()
+            }
         }
     }
 
```

### `app/src/main/res/layout/screen_sync.xml` — old/new unified diff

```diff
diff --git a/app/src/main/res/layout/screen_sync.xml b/app/src/main/res/layout/screen_sync.xml
index cdb8152..f2ee2da 100644
--- a/app/src/main/res/layout/screen_sync.xml
+++ b/app/src/main/res/layout/screen_sync.xml
@@ -105,6 +105,15 @@
                     android:gravity="center_vertical" />
             </LinearLayout>
 
+            <ImageButton
+                android:id="@+id/loopButton"
+                android:layout_width="42dp"
+                android:layout_height="42dp"
+                android:background="?android:attr/selectableItemBackgroundBorderless"
+                android:src="@drawable/ic_repeat"
+                android:tint="@color/text_secondary"
+                android:contentDescription="Line loop mode" />
+
             <ImageButton
                 android:id="@+id/btnLyricOptions"
                 android:layout_width="42dp"
@@ -428,4 +437,7 @@
             android:layout_marginStart="8dp"
             android:text="@string/quote_create" />
     </LinearLayout>
+
+    <!-- Player-owned line loop controls. The included root supplies loopBar. -->
+    <include layout="@layout/view_loop_bar" />
 </FrameLayout>
```

### `app/src/main/java/com/lyricssync/app/player/LineLoop.kt` — new file (old: absent)

```kotlin
package com.lyricssync.app.player

import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs

/**
 * Pure Kotlin state and timing rules for a lyric line loop.
 *
 * This class deliberately has no Android imports. [PlayerController] owns when a
 * restart is performed; this class owns the range, repeat count and temporary
 * speed so those rules can be tested on a desktop JVM.
 *
 * A range contains every row between its two endpoint indices, including blank
 * and untimed rows. Only a timed row with words can be an endpoint; any timed
 * row can be the next-line timing boundary. Duplicate or non-increasing stamps
 * are skipped so they cannot turn a loop into a zero-length restart. The audio
 * timeline is the lyric timeline minus [offsetMs], matching LyricsActivity's clock.
 */
class LineLoop {

    data class Range(
        val firstLine: Int,
        val lastLine: Int,
        val startMs: Long,
        /** Null means the song end, but its duration is not known yet. */
        val endMs: Long?,
        val endsWithSong: Boolean
    ) {
        val lineCount: Int get() = lastLine - firstLine + 1

        fun resolvedEndMs(durationMs: Long): Long =
            endMs ?: durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE

        /** The end is exclusive, so a seek exactly to it is outside the loop. */
        fun contains(positionMs: Long, durationMs: Long): Boolean {
            val end = resolvedEndMs(durationMs)
            return end > startMs && positionMs >= startMs && positionMs < end
        }
    }

    enum class TapResult { STARTED, EXTENDED, ENDED, IGNORED }
    enum class TickResult { NONE, RESTART, SEEK_START }

    data class Tap(val result: TapResult, val range: Range?)
    data class Update(val rangeChanged: Boolean, val ended: Boolean)

    var modeEnabled: Boolean = false
        private set
    var range: Range? = null
        private set
    var repeatCount: Int = 0
        private set
    var normalSpeed: Float = 1f
        private set
    var temporarySpeed: Float = 1f
        private set

    private var lines: List<LyricLine> = emptyList()
    private var offsetMs = 0L
    private var durationMs = 0L
    private var endpointLines: Pair<LyricLine, LyricLine>? = null

    /** Arms/disarms line selection. Disarming also ends an active range. */
    fun toggleMode(): Boolean {
        modeEnabled = !modeEnabled
        if (!modeEnabled) endRange()
        return modeEnabled
    }

    /**
     * Supplies the current lyric timeline to the player. The player retains this
     * data when the activity is gone, so a restart does not depend on a view.
     */
    fun updateLyrics(
        newLines: List<LyricLine>,
        newOffsetMs: Long,
        newDurationMs: Long
    ): Update {
        val previous = range
        val previousEndpoints = endpointLines
        lines = newLines.toList()
        offsetMs = newOffsetMs
        durationMs = newDurationMs.coerceAtLeast(0L)
        if (previous == null) return Update(rangeChanged = false, ended = false)
        val sameFirst = lines.getOrNull(previous.firstLine) == previousEndpoints?.first
        val sameLast = lines.getOrNull(previous.lastLine) == previousEndpoints?.second
        if (!sameFirst || !sameLast) {
            // A valid replacement at the same row index is still a different
            // lyric. Do not silently carry the old audio range onto new words.
            endRange()
            return Update(rangeChanged = true, ended = true)
        }

        val updated = calculateRange(
            lines = lines,
            firstLine = previous.firstLine,
            lastLine = previous.lastLine,
            offsetMs = offsetMs,
            durationMs = durationMs
        )
        if (updated == null) {
            endRange()
            return Update(rangeChanged = true, ended = true)
        }
        range = updated
        return Update(rangeChanged = updated != previous, ended = false)
    }

    /** Recalculates a song-end boundary when MediaPlayer reports its duration. */
    fun updateDuration(newDurationMs: Long): Update {
        val normalized = newDurationMs.coerceAtLeast(0L)
        if (normalized == durationMs) return Update(rangeChanged = false, ended = false)
        return updateLyrics(lines, offsetMs, normalized)
    }

    /**
     * Handles one line tap while loop mode is armed.
     *
     * A tap inside an existing range ends it. A tap outside extends the range to
     * the nearest outer endpoints; a first valid tap starts a new range. Invalid
     * rows leave an existing range untouched.
     */
    fun selectLine(index: Int, normalSpeed: Float): Tap {
        if (!modeEnabled) return Tap(TapResult.IGNORED, range)
        val current = range
        if (current != null && index in current.firstLine..current.lastLine) {
            endRange()
            return Tap(TapResult.ENDED, null)
        }
        if (!isSelectable(lines, index)) return Tap(TapResult.IGNORED, current)

        val first = current?.firstLine?.let { minOf(it, index) } ?: index
        val last = current?.lastLine?.let { maxOf(it, index) } ?: index
        val updated = calculateRange(
            lines = lines,
            firstLine = first,
            lastLine = last,
            offsetMs = offsetMs,
            durationMs = durationMs
        ) ?: return Tap(TapResult.IGNORED, current)

        if (current == null) {
            this.normalSpeed = normalizeSpeed(normalSpeed)
            // A loop always has an explicit temporary speed. The saved normal
            // speed is restored by endRange(), including after a track change.
            temporarySpeed = 1f
        }
        range = updated
        endpointLines = lines[first] to lines[last]
        repeatCount = 0
        return Tap(if (current == null) TapResult.STARTED else TapResult.EXTENDED, updated)
    }

    /** Ends only the active range; loop mode remains armed for another selection. */
    fun endRange(): Boolean {
        val hadRange = range != null
        range = null
        endpointLines = null
        repeatCount = 0
        temporarySpeed = normalSpeed
        return hadRange
    }

    /** Changes the saved normal speed without overwriting an active temporary choice. */
    fun setNormalSpeed(speed: Float) {
        normalSpeed = normalizeSpeed(speed)
        if (range == null) temporarySpeed = normalSpeed
    }

    /** Accepts only the three choices offered by the floating bar. */
    fun setTemporarySpeed(speed: Float): Boolean {
        if (range == null) return false
        val choice = SPEED_CHOICES.firstOrNull { abs(it - speed) < 0.001f } ?: return false
        temporarySpeed = choice
        return true
    }

    /**
     * Checks a player position. [RESTART] is returned at the exclusive end;
     * [SEEK_START] is returned while playback is before the 300 ms lead-in.
     */
    fun tick(positionMs: Long, durationMs: Long = this.durationMs): TickResult {
        val current = range ?: return TickResult.NONE
        val end = current.resolvedEndMs(durationMs)
        if (end <= current.startMs) return TickResult.NONE
        if (positionMs >= end) return TickResult.RESTART
        if (positionMs < current.startMs) return TickResult.SEEK_START
        return TickResult.NONE
    }

    /** Called by the player when it actually requests a restart seek. */
    fun restarted() {
        if (range != null && repeatCount < Int.MAX_VALUE) repeatCount++
    }

    companion object {
        const val LEAD_MS = 300L
        val SPEED_CHOICES: List<Float> = listOf(0.5f, 0.75f, 1f)

        fun isSelectable(lines: List<LyricLine>, index: Int): Boolean =
            index in lines.indices && lines[index].isTimed && lines[index].text.isNotBlank()

        /**
         * Calculates an audio-timeline range. [offsetMs] has the same sign as
         * LyricsActivity.songOffsetMs: audio start = lyric start - offset.
         */
        fun calculateRange(
            lines: List<LyricLine>,
            firstLine: Int,
            lastLine: Int,
            offsetMs: Long = 0L,
            durationMs: Long = 0L
        ): Range? {
            val first = minOf(firstLine, lastLine)
            val last = maxOf(firstLine, lastLine)
            if (!isSelectable(lines, first) || !isSelectable(lines, last)) return null

            val firstAudio = audioStart(lines[first], offsetMs)
            val lastAudio = audioStart(lines[last], offsetMs)
            if (lastAudio < firstAudio) return null
            val start = (firstAudio - LEAD_MS).coerceAtLeast(0L)

            // Blank rows may be inside the range and may mark the next timed
            // boundary. Untimed rows are skipped. Strictly increasing timestamps
            // prevent duplicate stamps from causing a zero-length loop.
            var nextTimedStart: Long? = null
            for (index in last + 1 until lines.size) {
                if (!lines[index].isTimed) continue
                val candidate = audioStart(lines[index], offsetMs)
                if (candidate > lastAudio) {
                    nextTimedStart = candidate
                    break
                }
            }

            val knownDuration = durationMs.coerceAtLeast(0L)
            val next = nextTimedStart
            val end: Long?
            val endsWithSong: Boolean
            when {
                next != null && (knownDuration <= 0L || next < knownDuration) -> {
                    end = next
                    endsWithSong = false
                }
                knownDuration > 0L -> {
                    end = knownDuration
                    endsWithSong = true
                }
                else -> {
                    end = null
                    endsWithSong = true
                }
            }

            val resolvedEnd = end ?: Long.MAX_VALUE
            if (resolvedEnd <= start) return null
            // A malformed stamp beyond the end of the song must not produce a
            // range which starts before the song but ends before its last line.
            if (endsWithSong && knownDuration > 0L && knownDuration <= lastAudio) return null
            return Range(first, last, start, end, endsWithSong)
        }

        private fun audioStart(line: LyricLine, offsetMs: Long): Long =
            (line.startMs - offsetMs).coerceAtLeast(0L)

        private fun normalizeSpeed(speed: Float): Float = speed.coerceIn(0.5f, 2f)
    }
}
```

### `app/src/main/res/layout/view_loop_bar.xml` — new file (old: absent)

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/loopBar"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:layout_gravity="bottom"
    android:layout_marginStart="16dp"
    android:layout_marginEnd="16dp"
    android:layout_marginBottom="180dp"
    android:background="@drawable/bg_popup_card"
    android:orientation="vertical"
    android:paddingStart="14dp"
    android:paddingTop="10dp"
    android:paddingEnd="8dp"
    android:paddingBottom="8dp"
    android:visibility="gone">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:gravity="center_vertical"
        android:orientation="horizontal">

        <TextView
            android:id="@+id/loopRange"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:textColor="@color/text_primary"
            android:textSize="13sp"
            android:text="Line 1" />

        <TextView
            android:id="@+id/loopCount"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginStart="8dp"
            android:textColor="@color/text_secondary"
            android:textSize="12sp"
            android:text="Repeats 0" />

        <ImageButton
            android:id="@+id/loopClose"
            android:layout_width="40dp"
            android:layout_height="40dp"
            android:background="?android:attr/selectableItemBackgroundBorderless"
            android:contentDescription="End line loop"
            android:padding="10dp"
            android:src="@drawable/ic_close"
            android:tint="@color/text_secondary" />
    </LinearLayout>

    <LinearLayout
        android:id="@+id/loopSpeed"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:layout_marginTop="4dp"
        android:orientation="horizontal">

        <Button
            android:id="@+id/loopSpeed05"
            style="@style/Button.SyncChip"
            android:layout_width="0dp"
            android:layout_height="36dp"
            android:layout_weight="1"
            android:minHeight="36dp"
            android:padding="0dp"
            android:text="0.5x"
            android:textSize="12sp" />

        <Button
            android:id="@+id/loopSpeed075"
            style="@style/Button.SyncChip"
            android:layout_width="0dp"
            android:layout_height="36dp"
            android:layout_marginStart="6dp"
            android:layout_weight="1"
            android:minHeight="36dp"
            android:padding="0dp"
            android:text="0.75x"
            android:textSize="12sp" />

        <Button
            android:id="@+id/loopSpeed1"
            style="@style/Button.SyncChip"
            android:layout_width="0dp"
            android:layout_height="36dp"
            android:layout_marginStart="6dp"
            android:layout_weight="1"
            android:minHeight="36dp"
            android:padding="0dp"
            android:text="1x"
            android:textSize="12sp" />
    </LinearLayout>
</LinearLayout>
```

### `app/src/test/java/com/lyricssync/app/player/LineLoopTest.kt` — new file (old: absent)

```kotlin
package com.lyricssync.app.player

import com.lyricssync.app.lrc.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineLoopTest {

    private fun lines(vararg pairs: Pair<Long, String>): List<LyricLine> =
        pairs.map { LyricLine(it.first, it.second) }

    private fun armedLoop(lyrics: List<LyricLine>, durationMs: Long = 30_000L): LineLoop =
        LineLoop().apply {
            toggleMode()
            updateLyrics(lyrics, 0L, durationMs)
        }

    @Test
    fun rangeStartsThreeHundredMsEarlyAndEndsAtNextTimedLine() {
        val lyrics = lines(1_000L to "one", 4_000L to "two", 9_000L to "three")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 30_000L)!!

        assertEquals(700L, range.startMs)
        assertEquals(4_000L, range.endMs)
        assertFalse(range.endsWithSong)
        assertTrue(range.contains(700L, 30_000L))
        assertTrue(range.contains(3_999L, 30_000L))
        assertFalse(range.contains(4_000L, 30_000L))
    }

    @Test
    fun secondTapExtendsAcrossEveryRowBetweenTheEndpoints() {
        val loop = armedLoop(
            lines(1_000L to "one", 3_000L to "", 5_000L to "two", 9_000L to "three")
        )

        assertEquals(LineLoop.TapResult.STARTED, loop.selectLine(0, 1.5f).result)
        val extended = loop.selectLine(2, 1.5f)

        assertEquals(LineLoop.TapResult.EXTENDED, extended.result)
        assertEquals(0, extended.range!!.firstLine)
        assertEquals(2, extended.range.lastLine)
        assertEquals(3, extended.range.lineCount)
        assertEquals(700L, extended.range.startMs)
        assertEquals(9_000L, extended.range.endMs)
        assertEquals(0, loop.repeatCount)
    }

    @Test
    fun tappingInsideEndsTheRangeAndRestoresNormalSpeed() {
        val loop = armedLoop(lines(1_000L to "one", 4_000L to "two", 9_000L to "three"))
        loop.selectLine(0, 1.5f)
        assertTrue(loop.setTemporarySpeed(0.5f))

        val ended = loop.selectLine(0, 1.5f)

        assertEquals(LineLoop.TapResult.ENDED, ended.result)
        assertNull(loop.range)
        assertEquals(1.5f, loop.temporarySpeed, 0.001f)
        assertTrue(loop.modeEnabled)
    }

    @Test
    fun lastLineUsesSongEndAndWaitsForAnUnknownDuration() {
        val lyrics = lines(1_000L to "one", 9_000L to "last")
        val unknown = LineLoop.calculateRange(lyrics, 1, 1, durationMs = 0L)!!
        assertNull(unknown.endMs)
        assertTrue(unknown.endsWithSong)

        val known = LineLoop.calculateRange(lyrics, 1, 1, durationMs = 12_000L)!!
        assertEquals(12_000L, known.endMs)
        assertTrue(known.endsWithSong)
    }

    @Test
    fun durationUpdateResolvesSongEndWithoutResettingTheRange() {
        val loop = armedLoop(lines(1_000L to "one", 9_000L to "last"), durationMs = 0L)
        loop.selectLine(1, 1f)
        loop.restarted()
        assertNull(loop.range!!.endMs)

        val update = loop.updateDuration(12_000L)

        assertTrue(update.rangeChanged)
        assertFalse(update.ended)
        assertEquals(12_000L, loop.range!!.endMs)
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun duplicateTimestampsDoNotCreateAZeroLengthBoundary() {
        val lyrics = lines(1_000L to "one", 1_000L to "duplicate", 3_000L to "next")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 10_000L)!!

        assertEquals(700L, range.startMs)
        assertEquals(3_000L, range.endMs)
        assertTrue(range.endMs!! > range.startMs)
    }

    @Test
    fun blankAndUntimedRowsAreContainedButCannotBeEndpoints() {
        val lyrics = lines(
            1_000L to "one",
            -1L to "draft",
            2_000L to "",
            4_000L to "two",
            8_000L to "three"
        )
        val loop = armedLoop(lyrics)

        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(1, 1f).result)
        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(2, 1f).result)
        loop.selectLine(0, 1f)
        val extended = loop.selectLine(3, 1f)

        val active = extended.range!!
        assertEquals(0, active.firstLine)
        assertEquals(3, active.lastLine)
        assertEquals(8_000L, active.endMs)
    }

    @Test
    fun aBlankTimedRowCanBeTheNextBoundaryButNotAnEndpoint() {
        val lyrics = lines(1_000L to "one", 2_000L to "", 4_000L to "two")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 10_000L)!!
        assertEquals(2_000L, range.endMs)

        val loop = armedLoop(lyrics)
        assertEquals(LineLoop.TapResult.IGNORED, loop.selectLine(1, 1f).result)
        assertNull(loop.range)
    }

    @Test
    fun veryShortPositiveRangeIsNotCollapsed() {
        val lyrics = lines(0L to "short", 1L to "next", 2_000L to "later")
        val range = LineLoop.calculateRange(lyrics, 0, 0, durationMs = 2_000L)!!

        assertEquals(0L, range.startMs)
        assertEquals(1L, range.endMs)
        assertTrue(range.endMs!! > range.startMs)
    }

    @Test
    fun timingOffsetChangeRecalculatesRangeWithoutResettingRepeats() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two", 9_000L to "three"))
        loop.selectLine(0, 1f)
        loop.restarted()

        val update = loop.updateLyrics(
            lines(1_000L to "one", 5_000L to "two", 9_000L to "three"),
            newOffsetMs = 1_000L,
            newDurationMs = 30_000L
        )

        assertTrue(update.rangeChanged)
        assertFalse(update.ended)
        assertEquals(0L, loop.range!!.startMs)
        assertEquals(4_000L, loop.range!!.endMs)
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun anEditedUnselectableEndpointEndsTheRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(1, 1.25f)
        loop.setTemporarySpeed(0.75f)

        val update = loop.updateLyrics(
            lines(1_000L to "one", -1L to "draft"),
            0L,
            30_000L
        )

        assertTrue(update.ended)
        assertNull(loop.range)
        assertEquals(1.25f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun replacingAnEndpointWithDifferentWordsEndsTheOldRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1f)

        val update = loop.updateLyrics(
            lines(1_000L to "replacement", 5_000L to "two"),
            0L,
            30_000L
        )

        assertTrue(update.ended)
        assertNull(loop.range)
    }

    @Test
    fun temporarySpeedChoicesAreValidatedAndRestored() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1.5f)

        assertEquals(1f, loop.temporarySpeed, 0.001f)
        assertTrue(loop.setTemporarySpeed(0.5f))
        assertTrue(loop.setTemporarySpeed(0.75f))
        assertFalse(loop.setTemporarySpeed(1.25f))
        assertEquals(0.75f, loop.temporarySpeed, 0.001f)

        loop.endRange()
        assertEquals(1.5f, loop.normalSpeed, 0.001f)
        assertEquals(1.5f, loop.temporarySpeed, 0.001f)
    }

    @Test
    fun tickReportsRestartAndStartSeekAtTheRangeBoundaries() {
        val loop = armedLoop(lines(1_000L to "one", 4_000L to "two"))
        loop.selectLine(0, 1f)

        assertEquals(LineLoop.TickResult.SEEK_START, loop.tick(699L))
        assertEquals(LineLoop.TickResult.NONE, loop.tick(700L))
        assertEquals(LineLoop.TickResult.NONE, loop.tick(3_999L))
        assertEquals(LineLoop.TickResult.RESTART, loop.tick(4_000L))
        loop.restarted()
        assertEquals(1, loop.repeatCount)
    }

    @Test
    fun disablingModeEndsAnActiveRange() {
        val loop = armedLoop(lines(1_000L to "one", 5_000L to "two"))
        loop.selectLine(0, 1f)

        assertFalse(loop.toggleMode())
        assertNull(loop.range)
        assertFalse(loop.modeEnabled)
    }
}
```

## Current follow-up audit

The current working-tree diff changes only these implementation/test files, plus this report:

- `player/LineLoop.kt`: same-word endpoint timestamp refreshes now recalculate the range; changed words or an untimed endpoint still end it.
- `player/PlayerController.kt`: a track load synchronizes the loop model's saved normal speed with the loaded player speed.
- `LyricsActivity.kt`: non-animated restores are passed to the capsule, and restart rendering happens before pulse delivery.
- `ui/SpotifyLyricsView.kt`: capsule restoration can be non-animated, a pending restart pulse is retained until rows are available, and `@JvmOverloads` preserves the existing Java call signatures.
- `player/LineLoopTest.kt`: adds same-word refresh, untimed-endpoint, backward-extension, and normal-speed-restoration tests.

The exact old/new unified patch is the current `git diff` for those files. No libraries, dependency files, or view IDs were added or changed.

## JUnit range-calculation tests

`LineLoopTest.kt` contains 21 JUnit tests covering the 300 ms lead-in, forward and backward extension across blank/untimed rows, ending by tapping inside or disabling mode, song-end and duration updates, duplicate timestamps, blank timed boundaries, very short positive ranges, offset changes, same-word timestamp refreshes, invalid endpoint edits/replacement, speed choices/restoration, tick boundaries, and repeat counting.

These are ordinary JUnit 4 tests. Java is unavailable in this sandbox, so they have **not** been compiled or executed here. They can be run by Gradle in a normal Android development environment with:

```bash
./gradlew testDebugUnitTest --tests 'com.lyricssync.app.player.LineLoopTest'
```

## Validation performed

- `git diff --check`: passed.
- All layout XML files parsed successfully; the loop ID reference check found no missing IDs.
- The edited loop API call sites and the 21 JUnit test declarations were checked statically.
- No project dependency or library files were changed.

A full Gradle/Android build, JUnit run, APK build, and phone validation were **not** performed in this sandbox because Java and ADB are unavailable. Static checks are not a substitute for those runtime checks.

## Phone testing checklist

- [ ] **Loop mode off:** tap a lyric line and confirm it seeks exactly as before; long-press quote selection/editing still works.
- [ ] **Start and extend:** enable the loop button, tap a timed line with words, then tap a second line outside the range. Confirm the first range starts 300 ms early and the second includes every row between the endpoints.
- [ ] **End:** tap any row inside the active range and confirm it ends; repeat using the close button. Confirm close leaves loop mode armed for another selection, while toggling the loop button off disarms it.
- [ ] **Fast taps:** tap two different lines quickly while the first seek is still completing. Confirm only the latest range/target wins, with no repeated-seek stutter or wrong range.
- [ ] **Repeats and pulse:** let several passes finish. Confirm the repeat counter increases once per restart, the capsule pulses briefly, and the last selected line restarts at song end without advancing the queue.
- [ ] **Crossfade:** with crossfade enabled, confirm it does not hand over while a range is active; also tap a line during an already-running overlap and confirm the loop applies to the same audio/lyric track.
- [ ] **Pause and screen off:** pause and resume; confirm range, repeat count, and temporary speed survive. Lock the phone/screen off and confirm audio keeps looping without the lyrics screen.
- [ ] **Reopen:** leave and reopen the lyrics screen; confirm the player range, floating bar, capsule, and dimming return without losing the loop.
- [ ] **Speed restoration:** set a normal speed such as 1.25x or 1.5x, choose 0.5x, 0.75x, and 1x during a loop, then end it. Confirm the exact normal speed returns. Change the normal speed while looping and confirm it is remembered without overwriting the temporary choice.
- [ ] **Seeking and songs:** seek outside the range and confirm the range ends but loop mode stays armed; seek inside and confirm the ticker does not override it. Change songs and confirm the old range ends.
- [ ] **Timing edge cases:** verify untimed/blank rows cannot be endpoints, a timed blank row can be the next boundary, duplicate timestamps do not create a zero-length loop, very short positive ranges remain valid, and +/− lyric offsets recalculate the audio boundaries.
- [ ] **Edits and duration:** replace an endpoint with different words or make it untimed and confirm the old range ends; load lyrics before duration is known and confirm the song-end boundary is recalculated when duration arrives.
- [ ] **Animations disabled:** turn off animator/transition scales in system settings. Confirm the bar and capsule appear immediately, extensions still work, and no pulse/animation is required for functionality.
- [ ] **Seek API:** on API 26+ confirm accurate closest-frame seeking at the 300 ms lead-in; on an older device confirm the legacy seek fallback remains usable.
