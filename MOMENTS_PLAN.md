# Moments and highlight reel — proposed implementation plan

**Status: proposal only. No Moments source, resource, manifest, or test file has been applied.** The existing Driving mode, timing-wheel, and extra-lyrics proposals remain separate and untouched.

**Inspection result:** no required existing source file is missing from this checkout. The player, service, queue, lyric gestures, seek bars, artwork loader, local stores, manifest, and JUnit 4 setup were inspected. The new APIs listed below are additions, not APIs that are assumed to exist today.

## 1. Short plain-English plan

Add a **Save moment** button to Now Playing and a **Save moment** action to the lyric line editor/toolbar. A save takes the tap position and keeps the audio from **5 seconds before it through 15 seconds after it**, clamped to the real song duration. For Now Playing, the anchor is the current playhead; for a lyric-line save, the anchor is that line's audible timestamp (after the existing saved offset), so the saved clip contains the selected line. It stores a name, the song metadata, the time range, and the lyric text locally; it never edits or copies the audio file.

Open **Moments** from the main menu or Now Playing overflow. Each row shows the cover, song, range, and saved lyric line. The user can rename it, change its start/end times, delete it, move it up/down, or play it. **Play all** plays the saved rows in their stored order, including overlapping rows, and uses a **500 ms equal-power fade** between portions. Unavailable songs are skipped with a visible message rather than crashing or deleting the saved moment.

Highlight playback belongs to `PlayerController` and the existing foreground `PlaybackService`, so it continues with the screen off. Entering highlight mode snapshots the queue, current track, position, origin, repeat, shuffle, speed, and playing state. **Exit highlight** restores that snapshot and position. Normal queue crossfade/preload, resume-point writes, and normal URI-based play counting are suspended while highlight mode is active. A persisted moment-ID guard permits at most one play-history increment per moment.

Line loop and highlight mode are mutually exclusive. Starting a reel disables an active/armed line loop; starting line loop while a reel is active is refused with a message. Closing the Moments screen or turning the screen off does not stop the reel; the explicit Exit action (or the normal playback stop) leaves highlight mode.

### Lyric gesture decision

Long-press is already occupied: `SpotifyLyricsView` uses it for quote selection, and `LyricsActivity` uses the line-editor callback for stamping/re-timing. **Do not replace or compete with that handler.** The proposed alternative is a dedicated **Save moment** button in the line editor and lyric toolbar. It saves the selected/active timed line without changing tap-to-seek, quote selection, stamping, or line-loop gestures. If a gesture-only version is later wanted, it needs a separate interaction design; it is not silently assigned to long-press here.

### Edge rules

- Unknown/zero duration: do not save; ask for a playable track with a known duration.
- Start/end clamps: `[max(0, tap-5000), min(duration, tap+15000)]`; a short song can therefore produce the whole song.
- Editing rejects an empty/inverted range and clamps values to the song boundaries.
- Overlapping moments remain separate rows and play sequentially in saved order; they are not merged or deduplicated.
- A fade is shortened only when a very short clip cannot contain a 500 ms half-fade; ordinary saved ranges use exactly 500 ms.
- Deleted songs remain saved and marked unavailable. A moved song is re-linked only by an exact identity match or a unique filename/title/duration match. Play all skips unresolved rows.
- Empty list: show an empty state and disable Play all.
- System animations off: saving still completes, marks appear immediately, and the flying marker is skipped (a brief static destination marker is optional, never required for correctness).

## 2. Added files and view IDs

### New files

- `app/src/main/java/com/lyricssync/app/moments/Moment.kt` — pure moment/range/reel models and timing math.
- `app/src/main/java/com/lyricssync/app/moments/MomentStore.kt` — local JSON persistence in `SharedPreferences`.
- `app/src/main/java/com/lyricssync/app/MomentsActivity.kt` — programmatic Moments screen, rows, editing, reordering, and playback entry points.
- `app/src/main/java/com/lyricssync/app/ui/MomentSeekBar.kt` — `SeekBar` subclass with soft saved-range marks.
- `app/src/main/java/com/lyricssync/app/ui/MomentMarker.kt` — small save-marker flight with an animations-off fallback.
- `app/src/main/res/drawable/ic_moment.xml` — vector icon; no image asset or library.
- `app/src/test/java/com/lyricssync/app/moments/MomentTest.kt` — JUnit 4 range/reel tests.
- `MOMENTS_PLAN.md` — this proposal.

The Moments screen is built programmatically to avoid adding a second set of layout files. No new XML layout is required. Existing layouts are edited as listed below.

### New view IDs

- `npSaveMoment` in `activity_now_playing.xml` — Save moment button.
- `btnSaveMoment` in `screen_sync.xml` — save the active timed lyric line.
- `lineEdSaveMoment` in `sheet_line_editor.xml` — save the line being edited.

The Moments screen uses local view references rather than resource IDs. Existing IDs `npSeek`, `npBarSeek`, and `seekBar` are retained. No existing ID is renamed or removed.

`app/build.gradle.kts` needs **no dependency change**. `SpotifyLyricsView.kt`, `LyricsStore.kt`, and the existing audio/LRC files need no Moments edit; in particular, the lyric long-press implementation stays untouched.

## 3. Exact changes, file by file

Existing files are not reproduced in full below; apply the stated hunks. The new files are complete in section 4.

### `app/src/main/AndroidManifest.xml`

Register the new screen next to Now Playing; no new permission or service is needed:

```xml
<activity
    android:name=".MomentsActivity"
    android:exported="false"
    android:configChanges="orientation|screenSize|keyboardHidden|uiMode"
    android:launchMode="singleTop" />
```

### `app/src/main/java/com/lyricssync/app/PlayerActivity.kt`

1. Add **Moments** to `showMainMenu` immediately before **Settings**. The resulting indices are:

```kotlin
9 -> startActivity(Intent(this, MomentsActivity::class.java))
10 -> startActivity(Intent(this, SettingsActivity::class.java))
11 -> startActivity(Intent(this, com.lyricssync.app.ui.HelpActivity::class.java))
12 -> {
    player.stopHighlight()
    player.pause()
    PlaybackService.stop(this)
    finish()
}
```

The existing entries at indices 0–8 stay unchanged; the old Settings/Help/Close branches move to 10/11/12.

2. In `rememberQueue`, do not persist the temporary highlight queue:

```kotlin
private fun rememberQueue() {
    if (!prefs.rememberQueue || player.highlightActive) return
    // existing body
}
```

3. Keep mini-player progress updating, but do not save highlight positions or count a normal track play from the temporary queue:

```kotlin
override fun onProgress(positionMs: Long, durationMs: Long) {
    if (durationMs <= 0) {
        miniProgress.progress = 0
        return
    }
    Motion.smoothProgress(miniProgress, ((positionMs * 1000) / durationMs).toInt().coerceIn(0, 1000))
    if (!player.highlightActive) {
        rememberPositionThrottled(positionMs)
        val playing = player.current()
        if (playing != null && positionMs > 3_000L && currentPlayUri != playing.uri) {
            currentPlayUri = playing.uri
            prefs.notePlay(playing.uri)
        }
    }
}
```

The dedicated per-moment guard in `Prefs` is used by the player highlight path instead.

### `app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt`

1. Bind `npSaveMoment` and add its click action:

```kotlin
findViewById<View>(R.id.npSaveMoment).setOnClickListener { saveMoment() }
```

2. Add `saveMoment()`:

```kotlin
private fun saveMoment() {
    val track = current() ?: return toast("Pick a song first")
    if (player.highlightActive) return toast("Exit highlight mode before saving another moment")
    val duration = player.durationMs.takeIf { it > 0L } ?: track.durationMs
    val range = com.lyricssync.app.moments.MomentRanges.capture(player.positionMs, duration)
        ?: return toast("Song duration is not available")
    val lyric = preview.currentLine(player.positionMs).orEmpty()
    val moment = com.lyricssync.app.moments.Moment(
        id = java.util.UUID.randomUUID().toString(),
        trackUri = track.uri,
        trackId = track.id,
        title = track.title,
        artist = track.subtitle,
        album = track.album,
        folder = track.folder,
        albumId = track.albumId,
        durationMs = duration,
        startMs = range.startMs,
        endMs = range.endMs,
        name = lyric.ifBlank { "Moment at ${Lrc.clock(player.positionMs)}" },
        lyricText = lyric,
        lyricStartMs = -1L,
        createdAtMs = System.currentTimeMillis()
    )
    com.lyricssync.app.moments.MomentStore(this).add(moment)
    refreshMomentMarks()
    com.lyricssync.app.ui.MomentMarker.fly(
        this,
        findViewById(R.id.npSaveMoment),
        seek,
        seek.markCenter(moment.startMs)
    )
    toast("Saved ${Lrc.clock(moment.startMs)}–${Lrc.clock(moment.endMs)}")
}
```

`LyricsPreview.currentLine` is a read-only addition described below; it does not change lyric loading or gestures.

3. Add **Moments** to `showOptions` before **More actions**, and route index 2 to `MomentsActivity`; move the existing fallback to index 3.

4. Call the full `refreshMomentMarks()` from `render`, `onTrackChanged`, and immediately after saving. In `updateProgress`, update only the active range (not the stored list) so every progress tick does not reparse preferences:

```kotlin
private fun refreshMomentMarks() {
    val uri = current()?.uri
    val ranges = com.lyricssync.app.moments.MomentStore(this).all()
        .filter { it.trackUri == uri }
        .map { it.range }
    seek.setMoments(ranges)
    (barSeek as? com.lyricssync.app.ui.MomentSeekBar)?.setMoments(ranges)
    val active = player.highlightRange
    seek.setActiveMoment(active)
    (barSeek as? com.lyricssync.app.ui.MomentSeekBar)?.setActiveMoment(active)
}

private fun updateActiveMomentMarks() {
    val active = player.highlightRange
    seek.setActiveMoment(active)
    (barSeek as? com.lyricssync.app.ui.MomentSeekBar)?.setActiveMoment(active)
}
```

### `app/src/main/java/com/lyricssync/app/ui/LyricsPreview.kt`

Add a read-only accessor; do not alter its asynchronous loader:

```kotlin
/** The row currently displayed by the preview, or null when lyrics are not loaded. */
fun currentLine(positionMs: Long): String? {
    if (lines.isEmpty()) return null
    val index = Lrc.indexAt(lines, positionMs)
    val target = if (index >= 0) index else firstTimedIndex()
    return lines.getOrNull(target)?.text
}
```

The Now Playing save button uses this as a text snapshot. The lyric editor's line-specific save additionally stores the audible line timestamp, applying the existing offset convention (`audio = lyric timestamp - saved offset`).

### `app/src/main/java/com/lyricssync/app/LyricsActivity.kt`

1. Leave `syncView.onLineLongPressed` and `SpotifyLyricsView.onLongPress` unchanged.

2. Bind `btnSaveMoment` to the active timed line and `lineEdSaveMoment` inside `showLineEditor` to that specific line:

```kotlin
findViewById<View>(R.id.btnSaveMoment).setOnClickListener { source ->
    val index = Lrc.indexAt(lines, player.positionMs + songOffsetMs)
    saveLineMoment(if (index >= 0) index else activeIndex, source)
}
```

Inside `showLineEditor`, after the restamp listener:

```kotlin
content.findViewById<View>(R.id.lineEdSaveMoment).setOnClickListener { source ->
    if (saveLineMoment(index, source)) Sheets.dismiss(this)
}
```

3. Add the shared save function:

```kotlin
private fun saveLineMoment(index: Int, source: View): Boolean {
    val track = player.current() ?: return false
    val line = lines.getOrNull(index) ?: return false
    if (!line.isTimed || line.text.isBlank()) {
        toast("Choose a timed line with words")
        return false
    }
    if (player.highlightActive) {
        toast("Exit highlight mode before saving another moment")
        return false
    }
    val duration = durationFor(track)
    val audibleLineStart = (line.startMs - songOffsetMs).coerceAtLeast(0L)
    val range = com.lyricssync.app.moments.MomentRanges.capture(audibleLineStart, duration)
        ?: run {
            toast("Song duration is not available")
            return false
        }
    val moment = com.lyricssync.app.moments.Moment(
        id = java.util.UUID.randomUUID().toString(),
        trackUri = track.uri,
        trackId = track.id,
        title = track.title,
        artist = track.subtitle,
        album = track.album,
        folder = track.folder,
        albumId = track.albumId,
        durationMs = duration,
        startMs = range.startMs,
        endMs = range.endMs,
        name = line.text,
        lyricText = line.text,
        lyricStartMs = audibleLineStart,
        createdAtMs = System.currentTimeMillis()
    )
    com.lyricssync.app.moments.MomentStore(this).add(moment)
    refreshMomentMarks()
    com.lyricssync.app.ui.MomentMarker.fly(
        this,
        source,
        seekBar,
        (seekBar as? com.lyricssync.app.ui.MomentSeekBar)?.markCenter(moment.startMs)
    )
    toast("Saved lyric moment")
    return true
}
```

4. Refresh the stored marks on track change/save; in `onTick`, update only `(seekBar as? MomentSeekBar)?.setActiveMoment(player.highlightRange)`. In the loop-button handler, refuse to enable loop mode while `player.highlightActive` is true.

### `app/src/main/res/layout/activity_now_playing.xml`

Add `npSaveMoment` after `npAddQueue`, using the new icon:

```xml
<ImageButton
    android:id="@+id/npSaveMoment"
    android:layout_width="44dp"
    android:layout_height="44dp"
    android:background="?android:attr/selectableItemBackgroundBorderless"
    android:padding="10dp"
    android:src="@drawable/ic_moment"
    android:tint="@color/text_primary"
    android:contentDescription="Save moment" />
```

Change only the tag of `npBarSeek` from `<SeekBar>` to `<com.lyricssync.app.ui.MomentSeekBar>`; its ID and attributes stay the same.

### `app/src/main/res/layout/screen_sync.xml`

Add `btnSaveMoment` beside `btnEditLyrics` with text **Save moment**, and change only the `seekBar` tag to `<com.lyricssync.app.ui.MomentSeekBar>`.

### `app/src/main/res/layout/sheet_line_editor.xml`

Add a full-width `lineEdSaveMoment` button below the existing timing buttons, with text **Save moment**. Do not add a long-press handler.

### `app/src/main/java/com/lyricssync/app/ui/HeatmapSeekBar.kt`

Add imports for `MomentRange` and `PointF`, then add:

```kotlin
private var moments: List<com.lyricssync.app.moments.MomentRange> = emptyList()
private var activeMoment: com.lyricssync.app.moments.MomentRange? = null

fun setMoments(values: List<com.lyricssync.app.moments.MomentRange>) {
    moments = values.filter { it.endMs > it.startMs }
    invalidate()
}

fun setActiveMoment(value: com.lyricssync.app.moments.MomentRange?) {
    activeMoment = value
    invalidate()
}

fun markCenter(timeMs: Long): android.graphics.PointF {
    val duration = durationMs.coerceAtLeast(1L)
    val fraction = timeMs.coerceIn(0L, duration).toFloat() / duration
    return android.graphics.PointF(inset + (width - 2 * inset) * fraction, height - dp(14f))
}
```

In `onDraw`, after the baseline/played track and before the thumb, draw each range as a soft rounded rectangle with alpha `0x30`; draw the active range with alpha `0x55`. Map `startMs/endMs` through the same `left`, `right`, and `durationMs` used by the existing bars. Do not change scrubbing, climax-marker touch handling, or heatmap buckets.

### `app/src/main/java/com/lyricssync/app/player/Queue.kt`

Add a state-restoration method inside `Queue` (it can access the private repeat/shuffle fields):

```kotlin
fun restoreState(
    tracks: List<Track>,
    index: Int,
    origin: String,
    repeat: RepeatMode,
    shuffle: Boolean
) {
    set(tracks, index, origin)
    repeatMode = repeat
    shuffled = shuffle
    rebuildOrder(keep = current())
}
```

No queue ordering behavior changes outside highlight restoration.

### `app/src/main/java/com/lyricssync/app/storage/Prefs.kt`

Add a persistent per-moment guard. The key is separate from the normal URI counter:

```kotlin
fun claimMomentPlay(momentId: String, uri: String): Boolean {
    if (momentId.isBlank() || uri.isBlank()) return false
    val key = "moment_played:$momentId"
    if (prefs.getBoolean(key, false)) return false
    prefs.edit().putBoolean(key, true).apply()
    notePlay(uri)
    return true
}
```

The claim is made only after the moment has actually played for its count threshold. Replaying the same saved moment does not increment again, including after an activity restart.

### `app/src/main/java/com/lyricssync/app/player/PlaybackService.kt`

Keep the existing foreground service and MediaSession. In `onProgress`, guard replay/DJ work while highlight mode is active:

```kotlin
if (!player.highlightActive) {
    if (player.isPlaying) replay.onPosition(positionMs, android.os.SystemClock.elapsedRealtime())
    // existing DJ setup/onProgress block
}
```

Do not create another service, notification, audio-focus request, or MediaPlayer. The existing service keeps the player ticker alive with the screen off.

A real stop is different from closing the screen: in `ACTION_STOP_SERVICE` and `onDestroy`, call `player.stopHighlight()` before `player.pause()`/service shutdown so the saved queue snapshot is restored. The normal Close app branch in `PlayerActivity` must do the same before stopping the service. `PlayerController.release()` must also cancel highlight state before clearing listeners.

### `app/src/main/java/com/lyricssync/app/player/PlayerController.kt`

This is the central playback change. Add the following state and public API, using `HighlightSequence`, `HighlightItem`, `QueueSnapshot`, `MomentRange`, and `HighlightFade` from `moments/Moment.kt`:

```kotlin
var highlightActive: Boolean = false
    private set
var highlightMomentId: String? = null
    private set
var highlightRange: MomentRange? = null
    private set

private var highlightSnapshot: QueueSnapshot? = null
private var highlightSequence: HighlightSequence? = null
private var highlightFadeStartedAt = 0L
private var highlightFadeDurationMs = 0L
private var highlightFadePending = false
private var highlightCountedPosition = Long.MIN_VALUE

fun startHighlight(items: List<HighlightItem>): Boolean
fun stopHighlight()
fun highlightNext()
fun highlightPrevious()
```

Add `import com.lyricssync.app.moments.HighlightFade`, `HighlightItem`, `HighlightSequence`, `MomentRange`, and `QueueSnapshot` to `PlayerController.kt`. The existing completion/ticker/preload paths need these explicit guards:

```kotlin
private fun onCompleted() {
    if (highlightActive) {
        advanceHighlightFromCompletion()
        return
    }
    // existing line-loop, sleep-timer, and normal queue code
}

// At the start of the ordinary ticker, before crossfadeTick():
if (highlightActive) highlightTick() else crossfadeTick()

// Both normal crossfade and preload entry points:
if (highlightActive) return
```

`highlightTick()` owns range-end detection and the highlight fade; `advanceHighlightFromCompletion()` owns the completion fallback. Do not leave either path able to fall through into normal queue advancement.

The implementation rules for those methods are exact integration requirements:

1. **Entry:** if already active, return false. Refuse an empty list. If a normal crossfade is in flight, complete it before taking the snapshot (or decline entry with a message); never snapshot a half-hand-off. Snapshot the current queue and transport state before changing it. Disable/end line loop, cancel normal preload/crossfade, and set `highlightActive` before loading audio. Build the temporary queue from `items.map { it.track }`, origin `Moments`, and load item zero at `item.moment.startMs` with an explicit initial position (do not consume a resume point). The previous line-loop range is deliberately not restored on exit; exit leaves loop mode off rather than unexpectedly restarting an old range.
2. **Loading:** add an internal `loadCurrent(autoPlay: Boolean, initialPositionMs: Long? = null)` parameter. When non-null, seek to that position instead of `consumeResume`; when null, retain every existing caller's behavior. Skip `preloadNext()` and `recordResumePoint()` while highlight is active.
3. **Ticker:** run a 50 ms highlight ticker in the player/service, independently of any activity. At each tick, clamp progress to the current range, detect the end, and start the next transition when `remaining <= fadeDuration`. Do not call normal `crossfadeTick()` or normal queue `nextIndex()` in this mode.
4. **Fade:** use the existing second-player/`incoming` storage only for the highlight transition. Do **not** call `beginOverlap`, `handOverJoin`, or normal `endCrossfade(complete = true)`: those paths move the normal queue and would desynchronize the moment ID. Use a highlight-specific promotion path. The incoming source starts at the next moment's `startMs`; outgoing/incoming gains come from `HighlightFade.outgoingGain/incomingGain` over the computed duration (500 ms normally). At fade completion, promote the incoming player, advance `HighlightSequence`, and clear the fade state. Never let normal queue repeat/shuffle advance the reel.
5. **Completion:** if the current `MediaPlayer` completes before the ticker handles the range end, call the highlight advance path and return; do not fall through to normal queue advancement. At the final range, fade out for the computed duration, pause, and leave highlight mode active with a finished status; the user explicitly exits to restore the snapshot.
6. **Transport:** Next/Previous move between saved portions. Seek while active is clamped to the current moment range. Shuffle/repeat/queue editing is refused while active (or explicitly exits and restores before performing the normal action); it must never silently destroy the snapshot.
7. **Exit:** cancel highlight ticker/fade/incoming audio, clear highlight state, restore `QueueSnapshot` with `Queue.restoreState`, restore the saved speed, and call `loadCurrent(autoPlay = snapshot.wasPlaying, initialPositionMs = snapshot.positionMs)`. If the snapshot queue is empty, stop and notify instead. Restore the previous play state and position; do not consume a resume point or write the temporary queue to `Prefs`.
8. **Counting:** measure elapsed playback within the clip, not the absolute song timestamp. Use a 3,000 ms threshold for clips at least 3,000 ms long; for a shorter clip, count only when it reaches its end. Then call `prefs.claimMomentPlay(moment.id, track.uri)` once. Normal `PlayerActivity` counting is already suspended. Do not count during fade-in before audible playback, and do not write resume points for temporary queue rows.
9. **Gain:** apply highlight fade as a separate multiplier in `applyOutputGains`, not by overwriting `Prefs.volume` with `setVolume`. Clear that multiplier on exit so user volume, replay gain, sleep fade, balance, and equalizer state are not left stuck.
10. **Loop exclusion:** `toggleLoopMode`, `selectLoopLine`, and loop speed changes return/ignore while highlight is active. Starting a reel calls the existing loop-end/cancel path and disarms the mode; no loop range can remain active alongside a highlight range.

The pure sequencing and fade arithmetic is complete in `Moment.kt`; the Android player must wire the hooks above rather than creating a parallel player.

## 4. Full code for new files

### `app/src/main/java/com/lyricssync/app/moments/Moment.kt`

```kotlin
package com.lyricssync.app.moments

import com.lyricssync.app.media.Track
import com.lyricssync.app.player.RepeatMode
import kotlin.math.cos
import kotlin.math.sin

/** A half-open audio range: start is included, end is excluded. */
data class MomentRange(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = if (endMs > startMs) endMs - startMs else 0L

    fun contains(positionMs: Long): Boolean =
        endMs > startMs && positionMs >= startMs && positionMs < endMs

    fun progress(positionMs: Long): Float {
        if (lengthMs <= 0L) return 0f
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return 1f
        return ((positionMs - startMs).toDouble() / lengthMs).toFloat()
    }
}

/** A saved clip plus enough metadata to display it after the song leaves the library. */
data class Moment(
    val id: String,
    val trackUri: String,
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val folder: String,
    val albumId: Long,
    val durationMs: Long,
    val startMs: Long,
    val endMs: Long,
    val name: String,
    val lyricText: String,
    val lyricStartMs: Long,
    val createdAtMs: Long
) {
    val range: MomentRange get() = MomentRange(startMs, endMs)

    fun withRange(value: MomentRange): Moment = copy(startMs = value.startMs, endMs = value.endMs)

    /** A playback/display snapshot; the saved moment remains the source of its range. */
    fun toTrack(): Track = Track(
        id = trackId,
        title = title,
        artist = artist,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        folder = folder,
        uri = trackUri,
        hasLyricsTag = lyricText.isNotBlank()
    )
}

object MomentRanges {
    const val BEFORE_MS = 5_000L
    const val AFTER_MS = 15_000L
    const val FADE_MS = 500L

    /** Capture around a tap, clamped to the known song duration. */
    fun capture(tapMs: Long, durationMs: Long): MomentRange? {
        val duration = durationMs.coerceAtLeast(0L)
        if (duration <= 0L) return null
        val tap = tapMs.coerceIn(0L, duration)
        val start = (tap - BEFORE_MS).coerceAtLeast(0L)
        val end = if (tap > Long.MAX_VALUE - AFTER_MS) Long.MAX_VALUE else tap + AFTER_MS
        return adjust(duration, start, end)
    }

    /** Clamp an edited range, rejecting an empty or inverted result. */
    fun adjust(durationMs: Long, startMs: Long, endMs: Long): MomentRange? {
        val duration = durationMs.coerceAtLeast(0L)
        if (duration <= 0L) return null
        val start = startMs.coerceIn(0L, duration)
        val end = endMs.coerceIn(0L, duration)
        return if (end > start) MomentRange(start, end) else null
    }

    /** A short clip gets a shorter safe fade; normal clips get exactly 500 ms. */
    fun fadeDuration(current: MomentRange, next: MomentRange): Long =
        minOf(FADE_MS, current.lengthMs / 2L, next.lengthMs / 2L).coerceAtLeast(0L)
}

data class HighlightItem(val moment: Moment, val track: Track) {
    val range: MomentRange get() = moment.range
}

/** Immutable snapshot used to undo the temporary highlight queue. */
data class QueueSnapshot(
    val tracks: List<Track>,
    val index: Int,
    val origin: String,
    val repeatMode: RepeatMode,
    val shuffle: Boolean,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val speed: Float
)

/** Saved order is play order, even when two ranges overlap in the same song. */
class HighlightSequence(items: List<HighlightItem>) {
    private val items = items.toList()
    var index: Int = 0
        private set

    val current: HighlightItem? get() = items.getOrNull(index)
    val hasNext: Boolean get() = index + 1 < items.size

    fun advance(): HighlightItem? {
        if (!hasNext) return null
        index++
        return current
    }

    fun rewind(): HighlightItem? {
        if (index <= 0) return current
        index--
        return current
    }
}

/** Equal-power gains for a highlight hand-off, matching the app's existing crossfade feel. */
object HighlightFade {
    fun outgoingGain(elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        val fraction = (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        return cos(fraction * (Math.PI / 2).toFloat()).coerceIn(0f, 1f)
    }

    fun incomingGain(elapsedMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 1f
        val fraction = (elapsedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        return sin(fraction * (Math.PI / 2).toFloat()).coerceIn(0f, 1f)
    }
}
```

### `app/src/main/java/com/lyricssync/app/moments/MomentStore.kt`

```kotlin
package com.lyricssync.app.moments

import android.content.Context
import android.content.SharedPreferences
import com.lyricssync.app.media.Track
import org.json.JSONArray
import org.json.JSONObject

/** Local, dependency-free persistence. List order is the highlight play order. */
class MomentStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("saved_moments", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<Moment> {
        val raw = prefs.getString(KEY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                readMoment(array.optJSONObject(index))
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun add(moment: Moment): List<Moment> {
        val next = all() + moment
        write(next)
        return next
    }

    @Synchronized
    fun update(moment: Moment): Boolean {
        val items = all().toMutableList()
        val index = items.indexOfFirst { it.id == moment.id }
        if (index < 0) return false
        items[index] = moment
        write(items)
        return true
    }

    @Synchronized
    fun delete(id: String): Boolean {
        val items = all()
        val next = items.filterNot { it.id == id }
        if (next.size == items.size) return false
        write(next)
        return true
    }

    @Synchronized
    fun reorder(from: Int, to: Int): Boolean {
        val items = all().toMutableList()
        if (from !in items.indices || to !in items.indices || from == to) return false
        val moved = items.removeAt(from)
        items.add(to, moved)
        write(items)
        return true
    }

    /** Re-link a moved song without losing its name, lyric, order, or creation time. */
    @Synchronized
    fun relink(id: String, track: Track): Boolean {
        val current = all().firstOrNull { it.id == id } ?: return false
        val range = MomentRanges.adjust(track.durationMs, current.startMs, current.endMs) ?: return false
        return update(
            current.copy(
                trackUri = track.uri,
                trackId = track.id,
                folder = track.folder,
                albumId = track.albumId,
                durationMs = track.durationMs,
                startMs = range.startMs,
                endMs = range.endMs
            )
        )
    }

    private fun write(items: List<Moment>) {
        val array = JSONArray()
        items.forEach { array.put(writeMoment(it)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private fun writeMoment(moment: Moment): JSONObject = JSONObject().apply {
        put("id", moment.id)
        put("trackUri", moment.trackUri)
        put("trackId", moment.trackId)
        put("title", moment.title)
        put("artist", moment.artist)
        put("album", moment.album)
        put("folder", moment.folder)
        put("albumId", moment.albumId)
        put("durationMs", moment.durationMs)
        put("startMs", moment.startMs)
        put("endMs", moment.endMs)
        put("name", moment.name)
        put("lyricText", moment.lyricText)
        put("lyricStartMs", moment.lyricStartMs)
        put("createdAtMs", moment.createdAtMs)
    }

    private fun readMoment(json: JSONObject?): Moment? {
        if (json == null) return null
        return runCatching {
            val duration = json.optLong("durationMs", 0L)
            val range = MomentRanges.adjust(
                duration,
                json.optLong("startMs", 0L),
                json.optLong("endMs", 0L)
            ) ?: return null
            Moment(
                id = json.optString("id"),
                trackUri = json.optString("trackUri"),
                trackId = json.optLong("trackId", 0L),
                title = json.optString("title"),
                artist = json.optString("artist"),
                album = json.optString("album"),
                folder = json.optString("folder"),
                albumId = json.optLong("albumId", 0L),
                durationMs = duration,
                startMs = range.startMs,
                endMs = range.endMs,
                name = json.optString("name").ifBlank { "Moment" },
                lyricText = json.optString("lyricText"),
                lyricStartMs = json.optLong("lyricStartMs", -1L),
                createdAtMs = json.optLong("createdAtMs", 0L)
            )
        }.getOrNull()
    }

    private companion object {
        const val KEY = "moments:v1"
    }
}
```

### `app/src/main/java/com/lyricssync/app/ui/MomentSeekBar.kt`

```kotlin
package com.lyricssync.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.widget.SeekBar
import com.lyricssync.app.moments.MomentRange

/** A normal SeekBar with non-interactive, translucent saved-moment marks. */
class MomentSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SeekBar(context, attrs) {
    private var moments: List<MomentRange> = emptyList()
    private var activeMoment: MomentRange? = null
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setMoments(values: List<MomentRange>) {
        moments = values.filter { it.endMs > it.startMs }
        invalidate()
    }

    fun setActiveMoment(value: MomentRange?) {
        activeMoment = value
        invalidate()
    }

    fun markCenter(timeMs: Long): PointF {
        val duration = this.max.coerceAtLeast(1).toLong()
        val fraction = timeMs.coerceIn(0L, duration).toFloat() / duration
        val usable = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        return PointF(paddingLeft + usable * fraction, height / 2f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val duration = this.max.coerceAtLeast(1).toLong()
        if (duration <= 0L || width <= paddingLeft + paddingRight) return
        val usable = width - paddingLeft - paddingRight
        val y = height / 2f
        val radius = 3f * resources.displayMetrics.density
        moments.forEach { range ->
            val left = paddingLeft + usable * (range.startMs.toFloat() / duration).coerceIn(0f, 1f)
            val right = paddingLeft + usable * (range.endMs.toFloat() / duration).coerceIn(0f, 1f)
            markPaint.color = if (range == activeMoment) 0x66FFFFFF.toInt() else 0x30FFFFFF.toInt()
            canvas.drawRoundRect(
                RectF(left, y - radius, right.coerceAtLeast(left + 1f), y + radius),
                radius,
                radius,
                markPaint
            )
        }
        activeMoment?.let { range ->
            val left = paddingLeft + usable * (range.startMs.toFloat() / duration).coerceIn(0f, 1f)
            val right = paddingLeft + usable * (range.endMs.toFloat() / duration).coerceIn(0f, 1f)
            activePaint.color = 0x99FFFFFF.toInt()
            activePaint.strokeWidth = resources.displayMetrics.density
            canvas.drawLine(left, y + radius + 2f, right, y + radius + 2f, activePaint)
        }
    }
}
```

### `app/src/main/java/com/lyricssync/app/ui/MomentMarker.kt`

```kotlin
package com.lyricssync.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.View
import android.view.ViewGroup

/** The small visual confirmation that a saved marker travelled to the seek bar. */
object MomentMarker {
    fun fly(activity: Activity, from: View, target: View, targetPoint: PointF? = null) {
        val root = activity.window.decorView as? ViewGroup ?: return
        if (!from.isAttachedToWindow || !target.isAttachedToWindow) return
        val density = activity.resources.displayMetrics.density
        val size = (12f * density).toInt().coerceAtLeast(1)
        val marker = View(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = size / 2f
                setColor(Theme.colors(activity).accent)
            }
            elevation = 8f * density
        }
        val rootAt = IntArray(2)
        val fromAt = IntArray(2)
        val targetAt = IntArray(2)
        root.getLocationOnScreen(rootAt)
        from.getLocationOnScreen(fromAt)
        target.getLocationOnScreen(targetAt)
        val destination = targetPoint ?: PointF(target.width / 2f, target.height / 2f)
        val startX = fromAt[0] + from.width / 2f - rootAt[0] - size / 2f
        val startY = fromAt[1] + from.height / 2f - rootAt[1] - size / 2f
        val endX = targetAt[0] + destination.x - rootAt[0] - size / 2f
        val endY = targetAt[1] + destination.y - rootAt[1] - size / 2f
        root.addView(marker, ViewGroup.LayoutParams(size, size))
        marker.x = startX
        marker.y = startY

        if (!animationsEnabled(activity)) {
            // The save and the soft mark are already real; motion is not required.
            marker.x = endX
            marker.y = endY
            marker.postDelayed({ root.removeView(marker) }, 120L)
            target.invalidate()
            return
        }

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            addUpdateListener { animation ->
                val fraction = animation.animatedFraction
                marker.x = startX + (endX - startX) * fraction
                marker.y = startY + (endY - startY) * fraction
                marker.alpha = 1f - 0.35f * fraction
                marker.scaleX = 1f - 0.35f * fraction
                marker.scaleY = marker.scaleX
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    root.removeView(marker)
                    target.invalidate()
                }

                override fun onAnimationCancel(animation: Animator) {
                    root.removeView(marker)
                }
            })
        }
        animator.start()
    }

    private fun animationsEnabled(activity: Activity): Boolean =
        Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f && Settings.Global.getFloat(
            activity.contentResolver,
            Settings.Global.TRANSITION_ANIMATION_SCALE,
            1f
        ) != 0f
}
```

### `app/src/main/res/drawable/ic_moment.xml`

```xml
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M12,2l2.9,6.2 6.6,0.8 -4.8,4.5 1.3,6.5L12,16.9 6,20l1.3,-6.5L2.5,9l6.6,-0.8z" />
</vector>
```

### `app/src/main/java/com/lyricssync/app/MomentsActivity.kt`

```kotlin
package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.moments.HighlightItem
import com.lyricssync.app.moments.Moment
import com.lyricssync.app.moments.MomentRanges
import com.lyricssync.app.moments.MomentStore
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.PlaybackService
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.Theme
import java.io.File

/** Saved moments and the entry point for the service-owned highlight reel. */
class MomentsActivity : Activity(), PlayerController.Listener {
    private lateinit var player: PlayerController
    private lateinit var store: MomentStore
    private lateinit var colors: Theme.Colors
    private lateinit var listView: ListView
    private lateinit var emptyView: TextView
    private lateinit var statusView: TextView
    private lateinit var playAllButton: Button
    private lateinit var exitButton: Button
    private lateinit var adapter: MomentAdapter

    private var moments: List<Moment> = emptyList()
    private var resolved: Map<String, Track> = emptyMap()
    private var resolutionGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = PlayerController.get(this)
        store = MomentStore(this)
        colors = Theme.colors(this)
        buildUi()
        adapter = MomentAdapter()
        listView.adapter = adapter
        player.addListener(this)
        Theme.apply(this)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            setBackgroundColor(colors.background)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(text("Moments", 24f, colors.textPrimary))
        titles.addView(text("Saved favorite portions", 13f, colors.textSecondary))
        header.addView(titles)
        playAllButton = button("Play all") { playAll() }
        header.addView(playAllButton)
        root.addView(header)
        exitButton = button("Exit highlight") { exitHighlight() }
        root.addView(exitButton)
        statusView = text(
            "Save a moment from Now Playing or the lyric editor.",
            13f,
            colors.textSecondary
        )
        root.addView(statusView)
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(listView)
        emptyView = text(
            "No moments yet. Save one from Now Playing.",
            16f,
            colors.textSecondary
        )
        emptyView.gravity = Gravity.CENTER
        root.addView(emptyView)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        colors = Theme.colors(this)
        Theme.apply(this)
        refresh()
    }

    private fun refresh() {
        moments = store.all()
        resolved = emptyMap()
        adapter.submit(moments)
        updateEmptyState()
        resolveTracks()
    }

    private fun updateEmptyState() {
        val empty = moments.isEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        listView.visibility = if (empty) View.GONE else View.VISIBLE
        playAllButton.isEnabled = !empty && !player.highlightActive
        exitButton.isEnabled = player.highlightActive
    }

    /** Resolve without deleting unavailable moments; re-link only unambiguous matches. */
    private fun resolveTracks() {
        val generation = ++resolutionGeneration
        val requested = moments
        Thread {
            val library = MediaRepository(this).loadLibrary()
            val found = HashMap<String, Track>()
            val relinks = ArrayList<Pair<Moment, Track>>()
            requested.forEach { moment ->
                val track = findTrack(moment, library)
                if (track != null) {
                    found[moment.id] = track
                    if (track.uri != moment.trackUri || track.id != moment.trackId ||
                        track.folder != moment.folder || track.albumId != moment.albumId
                    ) relinks += moment to track
                }
            }
            runOnUiThread {
                if (generation != resolutionGeneration || isDestroyed) return@runOnUiThread
                relinks.forEach { (moment, track) -> store.relink(moment.id, track) }
                resolved = found
                moments = store.all()
                adapter.submit(moments)
                updateEmptyState()
            }
        }.start()
    }

    private fun findTrack(moment: Moment, library: List<Track>): Track? {
        library.firstOrNull { it.id == moment.trackId && it.uri == moment.trackUri }?.let { return it }
        val sameUri = library.filter { it.uri == moment.trackUri }
        if (sameUri.size == 1 && sameUri.single().durationMs == moment.durationMs) {
            return sameUri.single()
        }
        val fileName = File(moment.folder).name
        val exactName = library.filter {
            File(it.folder).name == fileName && it.title == moment.title &&
                it.durationMs == moment.durationMs
        }
        if (exactName.size == 1) return exactName.single()
        val metadata = library.filter {
            it.title == moment.title && it.artist == moment.artist &&
                it.durationMs == moment.durationMs
        }
        return metadata.singleOrNull()
    }

    private fun playAll() {
        if (player.highlightActive) return toast("Exit the current highlight first")
        val items = moments.mapNotNull { moment ->
            resolved[moment.id]?.let { HighlightItem(moment, it) }
        }
        if (items.isEmpty()) return toast("No available songs to play")
        val skipped = moments.size - items.size
        PlaybackService.start(this)
        if (!player.startHighlight(items)) return toast("Could not start the highlight")
        statusView.text = if (skipped > 0) {
            "Playing ${items.size} saved portions · $skipped unavailable skipped"
        } else {
            "Playing ${items.size} saved portions"
        }
        updateEmptyState()
    }

    private fun playOne(moment: Moment) {
        if (player.highlightActive) return toast("Exit the current highlight first")
        val track = resolved[moment.id] ?: return toast("Song unavailable; saved moment kept")
        PlaybackService.start(this)
        if (player.startHighlight(listOf(HighlightItem(moment, track)))) {
            statusView.text = "Playing ${moment.name}"
        }
        updateEmptyState()
    }

    private fun exitHighlight() {
        player.stopHighlight()
        statusView.text = "Previous queue and position restored"
        updateEmptyState()
    }

    @Deprecated("Framework back handling")
    override fun onBackPressed() {
        if (player.highlightActive) player.stopHighlight()
        super.onBackPressed()
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        adapter.updatePlayback(player.highlightMomentId, player.highlightRange, positionMs)
        if (player.highlightActive) {
            val moment = moments.firstOrNull { it.id == player.highlightMomentId }
            if (moment != null) {
                statusView.text = "${moment.name} · ${Lrc.clock(positionMs)} / ${Lrc.clock(moment.endMs)}"
            }
        }
    }

    override fun onQueueChanged() = updateEmptyState()

    override fun onDestroy() {
        resolutionGeneration++
        player.removeListener(this)
        super.onDestroy()
    }

    private fun edit(moment: Moment) {
        if (player.highlightActive) player.stopHighlight()
        val name = EditText(this).apply {
            setText(moment.name)
            hint = "Moment name"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val start = EditText(this).apply {
            setText(moment.startMs.toString())
            hint = "Start in milliseconds"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val end = EditText(this).apply {
            setText(moment.endMs.toString())
            hint = "End in milliseconds"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val preview = text(
            "${Lrc.clockFine(moment.startMs)} – ${Lrc.clockFine(moment.endMs)}",
            14f,
            colors.textSecondary
        )
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(4))
            addView(name)
            addView(start)
            addView(end)
            addView(preview)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Edit moment")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val startValue = start.text.toString().toLongOrNull()
                val endValue = end.text.toString().toLongOrNull()
                if (startValue == null || endValue == null || startValue < 0L || endValue < 0L) {
                    toast("Enter non-negative start and end times")
                    return@setOnClickListener
                }
                val range = MomentRanges.adjust(moment.durationMs, startValue, endValue)
                if (range == null) {
                    toast("Enter a start before the end, inside the song")
                    return@setOnClickListener
                }
                store.update(
                    moment.copy(
                        name = name.text.toString().trim().ifBlank { "Moment" },
                        startMs = range.startMs,
                        endMs = range.endMs
                    )
                )
                dialog.dismiss()
                refresh()
            }
        }
        dialog.show()
    }

    private fun delete(moment: Moment) {
        if (player.highlightActive) player.stopHighlight()
        AlertDialog.Builder(this)
            .setTitle("Delete moment?")
            .setMessage(moment.name)
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                store.delete(moment.id)
                refresh()
            }
            .show()
    }

    private fun move(id: String, direction: Int) {
        if (player.highlightActive) player.stopHighlight()
        val from = moments.indexOfFirst { it.id == id }
        val to = from + direction
        if (from >= 0 && store.reorder(from, to)) refresh()
    }

    private inner class MomentAdapter : BaseAdapter() {
        private var items: List<Moment> = emptyList()
        private var activeId: String? = null
        private var activeRange: com.lyricssync.app.moments.MomentRange? = null
        private var positionMs: Long = 0L

        fun submit(values: List<Moment>) {
            items = values
            notifyDataSetChanged()
        }

        fun updatePlayback(id: String?, range: com.lyricssync.app.moments.MomentRange?, position: Long) {
            activeId = id
            activeRange = range
            positionMs = position
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Moment = items[position]
        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView ?: newRow()
            val views = row.tag as RowViews
            val moment = getItem(position)
            views.boundId = moment.id
            views.name.text = moment.name
            val track = resolved[moment.id]
            views.song.text = "${moment.title} · ${moment.artist}" +
                if (track == null) " · unavailable" else ""
            views.range.text = "${Lrc.clock(moment.startMs)} – ${Lrc.clock(moment.endMs)}"
            views.lyric.text = moment.lyricText.ifBlank { "No lyric line saved" }
            if (track != null) {
                Artwork.load(this@MomentsActivity, track, 256) { bitmap ->
                    if (views.boundId == moment.id) views.art.setImageBitmap(bitmap)
                }
            } else {
                views.art.setImageResource(R.drawable.bg_art_placeholder)
            }
            val playing = activeId == moment.id
            views.progress.visibility = if (playing) View.VISIBLE else View.GONE
            views.progress.max = 1000
            views.progress.progress = if (playing && activeRange != null) {
                (activeRange!!.progress(positionMs) * 1000).toInt()
            } else 0
            views.play.setOnClickListener { playOne(moment) }
            views.up.setOnClickListener { move(moment.id, -1) }
            views.down.setOnClickListener { move(moment.id, 1) }
            views.edit.setOnClickListener { edit(moment) }
            views.delete.setOnClickListener { delete(moment) }
            row.setOnClickListener { playOne(moment) }
            return row
        }

        private fun newRow(): View {
            val row = LinearLayout(this@MomentsActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
            }
            val top = LinearLayout(this@MomentsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val art = ImageView(this@MomentsActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.bg_art_placeholder)
            }
            top.addView(art)
            val labels = LinearLayout(this@MomentsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(dp(10), 0, dp(6), 0)
            }
            val name = text("", 16f, colors.textPrimary)
            val song = text("", 13f, colors.textSecondary)
            val range = text("", 12f, colors.accent)
            val lyric = text("", 14f, colors.textPrimary).apply { maxLines = 2 }
            listOf(name, song, range, lyric).forEach { labels.addView(it) }
            top.addView(labels)
            val play = button("Play") { }
            top.addView(play)
            row.addView(top)
            val progress = ProgressBar(
                this@MomentsActivity,
                null,
                android.R.attr.progressBarStyleHorizontal
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(3)
                )
                max = 1000
            }
            row.addView(progress)
            val controls = LinearLayout(this@MomentsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val up = button("Up") { }
            val down = button("Down") { }
            val edit = button("Edit") { }
            val delete = button("Delete") { }
            listOf(up, down, edit, delete).forEach { controls.addView(it) }
            row.addView(controls)
            row.tag = RowViews(art, name, song, range, lyric, progress, play, up, down, edit, delete)
            return row
        }
    }

    private class RowViews(
        val art: ImageView,
        val name: TextView,
        val song: TextView,
        val range: TextView,
        val lyric: TextView,
        val progress: ProgressBar,
        val play: Button,
        val up: Button,
        val down: Button,
        val edit: Button,
        val delete: Button
    ) {
        var boundId: String? = null
    }

    private fun text(value: String, size: Float, color: Int): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun button(value: String, action: () -> Unit): Button = Button(this).apply {
        text = value
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
```

### `app/src/test/java/com/lyricssync/app/moments/MomentTest.kt`

```kotlin
package com.lyricssync.app.moments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomentTest {
    private fun moment(id: String, start: Long, end: Long, duration: Long = 180_000L) = Moment(
        id = id,
        trackUri = "content://media/external/audio/media/$id",
        trackId = id.hashCode().toLong(),
        title = "Song $id",
        artist = "Artist",
        album = "Album",
        folder = "/music/Song $id.mp3",
        albumId = 1L,
        durationMs = duration,
        startMs = start,
        endMs = end,
        name = id,
        lyricText = "line $id",
        lyricStartMs = start,
        createdAtMs = 1L
    )

    private fun item(id: String, start: Long, end: Long): HighlightItem {
        val value = moment(id, start, end)
        return HighlightItem(value, value.toTrack())
    }

    @Test
    fun captureUsesFiveSecondsBeforeAndFifteenAfter() {
        assertEquals(MomentRange(55_000L, 75_000L), MomentRanges.capture(60_000L, 180_000L))
    }

    @Test
    fun captureClampsAtTheBeginning() {
        assertEquals(MomentRange(0L, 15_000L), MomentRanges.capture(0L, 180_000L))
        assertEquals(MomentRange(0L, 10_000L), MomentRanges.capture(2_000L, 10_000L))
    }

    @Test
    fun captureClampsAtTheEnd() {
        assertEquals(MomentRange(175_000L, 180_000L), MomentRanges.capture(180_000L, 180_000L))
        assertEquals(MomentRange(0L, 4_000L), MomentRanges.capture(4_000L, 4_000L))
    }

    @Test
    fun unknownDurationCannotCreateAMoment() {
        assertNull(MomentRanges.capture(10_000L, 0L))
        assertNull(MomentRanges.capture(10_000L, -1L))
    }

    @Test
    fun editedRangeIsClampedAndValidated() {
        assertEquals(MomentRange(0L, 10_000L), MomentRanges.adjust(10_000L, -100L, 20_000L))
        assertNull(MomentRanges.adjust(10_000L, 8_000L, 8_000L))
        assertNull(MomentRanges.adjust(10_000L, 9_000L, 8_000L))
    }

    @Test
    fun rangeEndIsExclusiveAndProgressIsBounded() {
        val range = MomentRange(1_000L, 3_000L)
        assertTrue(range.contains(1_000L))
        assertTrue(range.contains(2_999L))
        assertFalse(range.contains(3_000L))
        assertEquals(0f, range.progress(0L), 0.001f)
        assertEquals(0.5f, range.progress(2_000L), 0.001f)
        assertEquals(1f, range.progress(3_000L), 0.001f)
    }

    @Test
    fun overlappingMomentsRemainSeparateAndKeepSavedOrder() {
        val sequence = HighlightSequence(
            listOf(item("first", 10_000L, 30_000L), item("second", 20_000L, 40_000L))
        )
        assertEquals("first", sequence.current?.moment?.id)
        assertEquals("second", sequence.advance()?.moment?.id)
        assertNull(sequence.advance())
        assertEquals("second", sequence.current?.moment?.id)
    }

    @Test
    fun ordinaryTransitionUsesFiveHundredMilliseconds() {
        val current = MomentRange(0L, 20_000L)
        val next = MomentRange(30_000L, 50_000L)
        assertEquals(500L, MomentRanges.fadeDuration(current, next))
        assertEquals(1f, HighlightFade.outgoingGain(0L, 500L), 0.001f)
        assertEquals(0f, HighlightFade.incomingGain(0L, 500L), 0.001f)
        assertEquals(0.7071f, HighlightFade.outgoingGain(250L, 500L), 0.001f)
        assertEquals(0.7071f, HighlightFade.incomingGain(250L, 500L), 0.001f)
        assertEquals(0f, HighlightFade.outgoingGain(500L, 500L), 0.001f)
        assertEquals(1f, HighlightFade.incomingGain(500L, 500L), 0.001f)
    }

    @Test
    fun veryShortRangesCannotProduceNegativeFade() {
        assertEquals(100L, MomentRanges.fadeDuration(MomentRange(0L, 200L), MomentRange(0L, 200L)))
        assertEquals(0L, MomentRanges.fadeDuration(MomentRange(0L, 1L), MomentRange(0L, 1L)))
        assertEquals(0f, HighlightFade.outgoingGain(0L, 0L), 0.001f)
        assertEquals(1f, HighlightFade.incomingGain(0L, 0L), 0.001f)
    }
}
```

## 5. JUnit coverage and validation commands

The test file uses the project's existing JUnit 4 style and no Android runtime or new dependency. It covers normal capture, both song boundaries, short/unknown durations, edited ranges, exclusive ends, overlap order, 500 ms equal-power fades, and very short clips.

When a Java/Gradle environment is available, run:

```text
./gradlew :app:testDebugUnitTest --tests com.lyricssync.app.moments.MomentTest
./gradlew :app:assembleDebug
```

No build or test has been run for this proposal in the current environment.

## 6. Phone testing checklist

### Saving and persistence

- [ ] At 1:00 in a 3:00 song, Save moment stores **0:55–1:15** (20 seconds).
- [ ] At 0:00, the start clamps to 0:00; at the song end, the end clamps to the exact duration.
- [ ] On a song shorter than 20 seconds, the saved range remains valid and covers only the song.
- [ ] Unknown duration produces a message and no partial/corrupt moment.
- [ ] Rename, delete, up/down reorder, and start/end edits survive force-stop and a full app restart.
- [ ] The saved row shows cover, song, range, and lyric text; a missing lyric shows a clear fallback.
- [ ] Empty Moments screen is usable and Play all is disabled.

### Gestures and seek bars

- [ ] Long-press still starts quote selection/line editing exactly as before; it does not save a moment.
- [ ] Tap-to-seek, quote selection, stamping, restamping, and line-loop taps still work.
- [ ] The new Save moment buttons save the active/selected timed line without changing those gestures.
- [ ] A soft mark appears on `npSeek`, `npBarSeek`, and `seekBar` for the current song only.
- [ ] The save marker travels from the button to the seek bar; with animator/transition scales at zero, saving still works without a flight.
- [ ] Scrubbing and the existing climax-marker tap still behave normally with marks present.

### Highlight playback

- [ ] Play all plays only saved portions, in row order, and never plays the unsaved gap between them.
- [ ] Each ordinary hand-off has a 500 ms fade; the next portion starts at its saved start, not at song zero.
- [ ] Overlapping saved ranges play as separate rows in the chosen order.
- [ ] Next/Previous and pause/resume work from the notification and lock screen; seeking stays inside the current portion.
- [ ] Playback continues with the screen off and after leaving/closing the Moments activity.
- [ ] Exit highlight restores the exact previous queue, current song, position, origin, repeat, shuffle, speed, and play/pause state.
- [ ] A deleted song is marked unavailable and skipped without crashing or deleting its saved row; a uniquely moved song re-links and remains playable.
- [ ] Crossfade Overlap/Join settings do not cause normal queue advancement or a second unintended transition during a reel.
- [ ] Line loop cannot be enabled during a reel; starting a reel ends/disarms an existing loop, and exit leaves loop mode off rather than restoring an unexpected old range.
- [ ] Each moment increments play history at most once, including replay and activity recreation; normal restored-queue counting resumes after exit.
- [ ] Pause during a fade, screen-off during a fade, and stopping from the notification leave no stuck decoder, stuck volume, or half-finished queue snapshot.

## 7. Current validation state

- Branch and base were rechecked: `arena/12f98a44-lyrics-sync` at `d731fb6ac6832c5661f36fa4f9abf505a18e1862`.
- No Moments implementation files were written or modified; this document is the requested proposal.
- No Gradle build, JUnit execution, or phone validation has been performed for Moments.
