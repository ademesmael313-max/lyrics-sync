# Drag-lift queue and playlist reorder — delivery

## Implementation

- `app/src/main/java/com/lyricssync/app/player/QueueDragMath.kt` — **New**. Pure Kotlin math for scroll-aware targeting, center-crossing moves, current-index mapping, move validation, and occurrence-ID reconciliation.
- `app/src/main/java/com/lyricssync/app/ui/QueueDragHandle.kt` — **New**. Six-dot Views handle with a 48 dp × 40 dp touch target and dynamic TalkBack Move up / Move down actions.
- `app/src/main/java/com/lyricssync/app/ui/QueueDragController.kt` — **New**. Floating bitmap copy, grab-offset tracking, lift/drop animation, variable-height gap geometry, edge auto-scroll, touch ownership, cancellation, and commit/rebind/reveal cleanup.
- `app/src/main/java/com/lyricssync/app/ui/Adapters.kt` — **Modified — QueueAdapter**. Adds occurrence-safe stable IDs and keyed row tags, original-order drag previews, single-commit moves, no-op submit suppression, recycled-row resets, row/handle touch forwarding, structural-change cancellation, and accessibility moves. Other adapters retain their existing non-stable-ID behavior.
- `app/src/main/res/layout/item_queue.xml` and `app/src/main/res/values/ids.xml` — **Modified**. Adds the queue drag handle and `queueRowId` keyed-tag resource.
- `app/src/main/java/com/lyricssync/app/ui/Sheets.kt` — **Modified — QueueSheet**. Wires the controller, refreshes from player callbacks, commits through `player.reorder()` once, blocks sheet swipe while active, and disposes on dismissal. The forced `adapter!!` was removed.
- `app/src/main/java/com/lyricssync/app/ui/PlaylistEditor.kt` — **Modified**. Uses the same controller, saves the adapter’s already-committed order once (rather than moving it a second time), connects row actions to removal/undo, tracks the undo timeout safely, and cleans up on detach.
- `app/src/main/java/com/lyricssync/app/PlayerActivity.kt` — **Modified — queue tab**. Reuses the queue screen, adapter, and controller; commits and remembers reorders; cancels on tab mount and disposes on destruction.
- `app/src/main/java/com/lyricssync/app/ui/LibraryScreens.kt` — **Modified**. Adds an additional-touch-listener chaining hook so queue dragging does not overwrite pull-to-refresh handling.
- `app/src/test/java/com/lyricssync/app/QueueDragMathTest.kt` — **New**. JVM coverage for scrolled coordinates, clamping, center crossings, fast multi-row moves, current-index mapping, duplicate occurrences, invalid moves, and ID allocation collisions.

## Behavior and audit notes

- Queue occurrence identity uses `(track.id, track.uri)` keys while retaining distinct IDs for duplicate rows. QueueAdapter is the only adapter here that opts into stable IDs; its `getItemId()` returns the occurrence ID, not a URI hash.
- The URI/title hash methods in TrackListAdapter and EntryAdapter were audited. Those adapters do not override `hasStableIds()`, so they do not create the queue’s stable-ID recycling contract.
- Adapter moves commit once. PlaylistEditor saves the already-moved rows directly, avoiding the former double move.
- Player queue/track callbacks can both request a refresh. `QueueAdapter.submit()` suppresses an unchanged submission, preventing redundant adapter rebinds without changing global player notification semantics.
- Playlist storage intentionally sanitizes/deduplicates URIs. Playlist removal and undo retain that existing policy; duplicate queue occurrences remain distinct.
- Drag cancellation restores recycled-row visuals, removes the overlay, recycles its bitmap when detached, stops auto-scroll, and consumes the gesture tail to avoid an accidental row tap.

## Validation completed

- Broad non-Compose Kotlin compilation against the Android 36 framework jar exited `0` with warnings only. Temporary app-resource/BuildConfig stubs were used; `ContainerTransformPlayer.kt` was excluded because external Compose artifacts are unavailable in this sandbox.
- Standalone JVM runner: **26 reorder tests passed** — 8 drag-math tests, 8 existing queue-reorder tests, and 10 playlist-edit tests. The runner used temporary JUnit annotation/assertion stubs; this is not a real Gradle JUnit run.
- `item_queue.xml` and `ids.xml` parsed successfully.
- `git diff --check` completed with no errors.

## Not validated here

- A normal Gradle build, Gradle JUnit task, APK installation, emulator run, and phone validation remain outstanding. The Gradle distribution download fails with an SSL handshake error in this environment.
- The standalone compile/test result does not replace device testing of Android touch dispatch, animation, accessibility, or lifecycle behavior.

## Phone checklist

1. Drag by long-press and by the six-dot handle in the queue sheet, queue tab, and playlist editor.
2. Move across the currently playing row and verify playback and the marker stay correct.
3. Include duplicate songs and verify each row remains independently draggable/removable.
4. Drag near both list edges to verify auto-scroll, then cancel with a second finger or tab switch.
5. Disable system animations and verify lift/drop cleanup still completes.
6. Use TalkBack Move up / Move down at both boundaries and during another drag.
7. Remove a playlist row, undo it, and verify its original position and saved order.
8. Dismiss/rotate/destroy each host during a drag and verify no overlay or pressed row remains.
