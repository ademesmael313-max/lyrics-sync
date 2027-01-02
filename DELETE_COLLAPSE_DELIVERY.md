# Delete-collapse animation and undo

## Behavior implemented

- Queue-sheet, queue-tab, playlist-row/menu, and confirmed multi-select removal use occurrence-based commits. Removal changes only the in-memory queue or saved playlist; it never deletes a media file or other phone content.
- Each visible row uses one `ValueAnimator` for its 750 ms timeline:
  - 0–150 ms: soft-red background overlay and remove-icon tint fade in; one light haptic.
  - 150–300 ms: hold.
  - 300–750 ms: row height reaches zero while the content folds with `scaleY`; a soft crease shadow appears. List layout and resizable sheet height use the same per-frame height delta, so following rows move without a separate jump.
- The data commit happens once, at animation end. A second tap on the same collapsing occurrence is consumed. Off-screen rows and disabled system animations commit immediately.
- Queue and playlist rows have stable occurrence IDs independent of URI. Duplicate songs can be removed and restored independently.
- Undo restores the occurrence beside its surviving neighboring occurrences and runs the same motion in reverse, even after earlier rows were removed. Confirmed multi-select removal has batch undo in reverse commit order.
- Recycled rows restore height, transforms, alpha, background, icon tint, content scale, and shadow state. Sheet/list teardown and activity destruction finish pending work without animation. A drag on another row is cancelled cleanly if a collapse commits underneath it, preventing stale drag indices.
- In the queue sheet, the undo bar overlays the list container with bottom spacing instead of consuming list height. Zero-height structural commits skip host-delta animation.
- Full-screen hosts stay fixed. The queue sheet can resize smoothly and keeps a non-list minimum height; wrap-content hosts return to `WRAP_CONTENT` when idle.

## File-by-file changes

| File | Change |
|---|---|
| `app/src/main/java/com/lyricssync/app/player/Queue.kt` | Added parallel stable occurrence IDs, ID-based remove/insert, ID preservation through reorder, and duplicate-safe current-occurrence handling. |
| `app/src/main/java/com/lyricssync/app/player/QueueRemoval.kt` | New removal record and pure timing/index math for color, hold, fold, height, scale, alpha, and current-index mapping. |
| `app/src/main/java/com/lyricssync/app/player/PlayerController.kt` | `removeAt` now reports success; added occurrence-based remove/restore and restored-current selection without unnecessary playback reloads. |
| `app/src/main/java/com/lyricssync/app/player/PlaylistEdit.kt` | Added single-occurrence remove/insert and duplicate-preserving editor normalization; legacy sanitisation remains available. |
| `app/src/main/java/com/lyricssync/app/storage/Prefs.kt` | Added optional `preserveOccurrences` playlist saving. The default remains the existing URI-deduplicating behavior for other callers. |
| `app/src/main/java/com/lyricssync/app/ui/Adapters.kt` | Added occurrence-aware remove/restore callbacks, collapse markers, stale-drag cancellation, ID-based row menus, and complete recycled-row visual resets. |
| `app/src/main/java/com/lyricssync/app/ui/QueueDeleteController.kt` | New Views-only animator/undo coordinator, including lifecycle completion, system-animation checks, recycled-row reapplication, single undo, and batch undo. |
| `app/src/main/java/com/lyricssync/app/ui/QueueUndoBar.kt` | New lightweight Views-only undo strip with a four-second timeout and transform reset. |
| `app/src/main/java/com/lyricssync/app/ui/Sheets.kt` | Wired queue-sheet removal/undo, occurrence refreshes, teardown, and resizable sheet host. |
| `app/src/main/java/com/lyricssync/app/PlayerActivity.kt` | Wired queue-tab removal/undo and confirmed bulk occurrence removal/batch undo; finishes collapse work during tab/activity teardown. |
| `app/src/main/java/com/lyricssync/app/ui/PlaylistEditor.kt` | Uses local occurrence IDs and occurrence-preserving saves for remove, reorder, and reverse-motion undo. |
| `app/src/main/res/layout/item_queue.xml` | Added the foldable row-content container and crease-shadow view while retaining the existing remove and drag controls. |
| `app/src/main/res/layout/sheet_queue.xml` | Added a list container so the queue undo bar overlays the list without changing row/layout height. |
| `app/src/test/java/com/lyricssync/app/QueueRemovalTest.kt` | New JUnit tests for duplicates, quick removals and undo ordering, first/last/only rows, batch restoration, reorder identity, playlist occurrence edits, and timing boundaries. |
| `app/src/test/java/com/lyricssync/app/QueueTest.kt` | Added duplicate shuffle/current-occurrence and insertion-before-current regression coverage. |
| `DELETE_COLLAPSE_DELIVERY.md` | This file-by-file delivery note and phone validation checklist. |

`QueueDragController.kt` was not rewritten; its existing lift/drop implementation remains in use.

## Validation performed

- Android 36 standalone Kotlin compilation of the non-Compose app sources: **passed**.
- Standalone JVM run of queue, playlist, drag-math, and new removal tests: **46 tests passed, 0 failed**.
- `item_queue.xml` and `sheet_queue.xml` XML parsing: **passed**.
- `git diff --check`: **passed**.

The Gradle wrapper could not download Gradle because the sandbox TLS connection was terminated. The standalone test runner used temporary JUnit-compatible stubs, so this is not a real Gradle/JUnit or device validation. No dependencies were added to the project.

## Phone testing checklist

1. **Queue row edges:** remove first, middle, and last rows. Confirm the color/hold/fold timeline, one light haptic, rows below moving together, and exactly one queue removal.
2. **Duplicates:** put the same song in two queue positions. Remove each quickly; tap the collapsing row again. Confirm the second tap is ignored and each commit removes only its own occurrence.
3. **Undo:** remove an earlier row, then undo a later duplicate and reopen the queue. Confirm the same occurrence returns beside the correct surviving rows and the other duplicate remains.
4. **Playlist duplicates:** create/import a playlist containing the same URI twice. Remove one row, undo, save/close/reopen, and confirm only one occurrence was removed/restored.
5. **Last row:** remove the only queue song and the only playlist song. Confirm the empty state and undo restoration. Verify no audio file disappears from the phone.
6. **Scrolled lists:** remove visible first/last rows while scrolled, then remove an off-screen row through a menu/bulk action. Confirm recycled rows have no red tint, fixed height, folded content, or shadow left behind.
7. **Playback changes:** change the current song during a collapse. Confirm the animation does not retarget another row and existing current-song removal behavior is preserved.
8. **Drag interaction:** start dragging another row during a collapse. Confirm the drag is cancelled cleanly at the structural commit, with no stale-index reorder or wrong deletion; normal drag lift/drop still works afterward.
9. **Lifecycle:** close the queue sheet and rotate the phone during collapse. Confirm removal completes immediately without a leftover animator or visual artifact.
10. **System animations off:** set animator and transition duration scale to zero. Confirm removal and undo are instantaneous.
11. **Bulk removal:** confirm a multi-select queue removal. Verify every selected occurrence commits once and batch undo restores the original order, including duplicates and the empty-queue current-row case.
12. **Sheet sizing:** remove several rows in the queue sheet. Confirm smooth shrinkage without the header disappearing, no list/host-height jump for zero-height commits, and the undo bar overlaying the list without pushing the last row behind it; full-screen queue and playlist hosts should remain fixed.

The written timeline was used because no reference video was attached. A reference video can still be supplied for frame-by-frame visual comparison.
