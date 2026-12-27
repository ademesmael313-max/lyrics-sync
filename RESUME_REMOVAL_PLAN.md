# Resume removal — exact implementation plan

**Status: plan only.** This is a reconstructed plan based on the current checkout; the original untracked document was not available to recover. No Android source, resource, test, manifest, build, or phone change has been made for this removal. The file lists and behavior below are proposals to review and apply later, not claims that the code has been changed, compiled, or tested.

## 1. Goal and scope

Remove the per-song **resume where you left off** feature and the unused saved queue-position value. After the change, selecting or restoring a song starts from the beginning, while the app still restores the previous queue, selected queue index, origin, shuffle, and repeat state when **Remember the queue** is enabled.

This plan deliberately does **not** remove ordinary pause/resume, seeking, crossfade, line looping, play counting, playlists, favorites, lyrics, or queue restoration.

### Non-goals

- Do not remove the `resume()` method used by the pause button; that is playback control, not saved-position restoration.
- Do not remove `rememberQueue`, `queue`, `queue_index`, `queue_origin`, `shuffle`, or `repeat`.
- Do not delete music, imports, demos, lyrics, exports, artwork, bookmarks, or play history.
- Do not silently destroy a user's old saved positions during an upgrade. Use the migration behavior in section 4.

## 2. Current behavior and storage audit

| Area | Current implementation | Removal consequence |
|---|---|---|
| Per-song positions | `player/ResumePoints.kt` uses `shared_prefs/resume_points.xml`, key `points`, lines `uri|positionMs`, capped at 400 | Delete the store and its reader/writer after the migration decision |
| Resume rules/tests | `ResumePoints.isWorthResuming()` and `app/src/test/.../ResumePointsTest.kt` | Delete with the feature; retain unrelated crossfade tests |
| Playback preference | `Prefs.resumePlayback`, stored as `lyrics_sync.resume_playback`, default true | Remove the property and stop reading/writing the key |
| Saved queue position | `Prefs.lastQueuePosition`, stored as `lyrics_sync.queue_pos`; `PlayerActivity.rememberPositionThrottled()` writes it | Remove the property/key and the position write. It has no restore reader in this checkout |
| Playback controller | `PlayerController.resumePoints`, `playFromStart`, `playFromStartNext()`, `consumeResume()`, `recordResumePoint()`, `resumePositionOf()` | Remove the resume-only API and calls; keep normal transport and queue methods |
| Progress ticker | `PlayerController` ticker calls `recordResumePoint()` every 250 ms, throttled to 10 seconds for writes | Remove only the resume write; keep progress notifications and play counting |
| Track rows | `ui/Adapters.kt` reads `ResumePoints` and shows `trackResume`; `item_track.xml` defines that view | Remove the marker binding and view; do not change the duration or other row content |
| Settings | Audio → Resume has a toggle and “Forget resume points”; Advanced → Resume has “Remember the queue” | Remove the per-song controls; retain and relabel queue restoration |
| Explicit play calls | `PlayerActivity`, `SearchActivity`, `TrackSheet`, and `QueueSheet` call `playFromStartNext()` | Remove the now-unneeded calls; direct playback already starts at zero when no resume seek is performed |
| Queue restoration | `PlayerActivity.restoreQueue()` restores queue/index/origin/shuffle/repeat but does not read `queue_pos` | Preserve this behavior; only remove position persistence |

The current `restoreQueue()` does not apply `lastQueuePosition`, so removing that value will not change the selected queue row. The per-song `consumeResume()` is the path that currently seeks to a saved position.

## 3. Required behavior after removal

| Action | Required result |
|---|---|
| Tap a song in the library, search, queue, playlist, or song menu | Start that song at 0 ms |
| Start the next song automatically or through a crossfade | Start at 0 ms; never seek to an old per-song position |
| Reopen the app with Remember the queue enabled | Restore the queue and selected index/origin/shuffle/repeat; start the selected song at 0 ms |
| Pause and press play again | Continue the current player position normally; this is not a saved-position feature |
| Seek manually | Honor the seek and normal playback behavior |
| Open a track row | Show no “▸ saved position” marker |
| Open Settings → Audio | No per-song Resume toggle or Forget resume points row |
| Open Settings → Advanced | Keep Remember the queue, with wording that says queue and selected song, not position |
| Upgrade an existing installation | Preserve queue data and ask before deleting legacy resume data; never delete unrelated preferences |

## 4. Migration and legacy data

Removing code alone would leave stale XML keys and could make future backups confusing. Use a one-time, explicit cleanup rather than deleting data silently.

1. On the first launch after the removal build, detect the legacy `resume_playback` or `queue_pos` keys and/or the `resume_points` store.
2. Show a one-time notice explaining that per-song resume positions are no longer used and asking whether to remove the legacy saved positions. The notice must state that queue restoration and play history will not be deleted.
3. If the user cancels or does not respond, leave the legacy values untouched but inert. Do not repeatedly prompt on every launch; record a separate local “cleanup asked” marker only if the migration UI needs it.
4. If the user confirms, remove `resume_playback` and `queue_pos` from `lyrics_sync` and clear the `resume_points` store. Do not call `SharedPreferences.clear()` on `lyrics_sync`, because that would delete unrelated settings.
5. If the user later wants to remove the inert legacy values, provide the same action under Advanced → Data rather than silently deleting them during backup/restore.
6. A backup made before migration may contain the old values. The backup implementation must either migrate them explicitly or report them as legacy/pending; it must not apply them as though resume were still supported.

The migration marker and cleanup action are implementation details to keep local and versioned. They are not a reason to retain the old resume reader/writer in the playback path.

## 5. Exact proposed file changes

| File | Proposed change |
|---|---|
| `app/src/main/java/com/lyricssync/app/player/ResumePoints.kt` | **Delete** after the legacy-data migration is in place. |
| `app/src/test/java/com/lyricssync/app/ResumePointsTest.kt` | **Delete** with the removed rules; do not leave tests for a deleted API. |
| `app/src/main/java/com/lyricssync/app/player/PlayerController.kt` | Remove `resumePoints`, `playFromStart`, `playFromStartNext()`, `consumeResume()`, `recordResumePoint()`, `lastResumeWrite`, `resumePositionOf()`, and `RESUME_WRITE_MS`. Remove their calls from `loadCurrent()` and the ticker. Keep `resume()`, `seekTo()`, queue, crossfade, line-loop, and progress behavior. |
| `app/src/main/java/com/lyricssync/app/storage/Prefs.kt` | Remove `resumePlayback`, `lastQueuePosition`, and `KEY_QUEUE_POS`. Keep queue IDs/index/origin and `rememberQueue`. Add only the narrow legacy-cleanup support needed by the migration; do not clear the whole store. |
| `app/src/main/java/com/lyricssync/app/PlayerActivity.kt` | Remove all `playFromStartNext()` calls. Change the throttled progress callback so it updates only the queue index, not `queue_pos` (rename it to make that distinction clear). Keep `rememberQueue()` and `restoreQueue()`. |
| `app/src/main/java/com/lyricssync/app/SearchActivity.kt` | Remove both `playFromStartNext()` calls; leave search playback and recent-query behavior intact. |
| `app/src/main/java/com/lyricssync/app/ui/TrackSheet.kt` | Remove the Play now `playFromStartNext()` call; leave the other song-menu actions intact. |
| `app/src/main/java/com/lyricssync/app/ui/Sheets.kt` | Remove the queue-row `playFromStartNext()` call; leave queue jump/remove/reorder behavior intact. |
| `app/src/main/java/com/lyricssync/app/ui/Adapters.kt` | Remove the `ResumePoints` read, `resumePlayback` check, and `trackResume` visibility/text binding. |
| `app/src/main/res/layout/item_track.xml` | Remove the `trackResume` TextView and its resume comment. Keep the duration and selection/menu views. |
| `app/src/main/java/com/lyricssync/app/SettingsActivity.kt` | Remove Audio → Resume toggle and Forget resume points row. Change the Playback category subtitle to remove “resume.” Rename the Advanced queue section to make clear that only queue/selected-song restoration remains. |
| `app/src/test/java/com/lyricssync/app/CrossfadeTest.kt` | Keep the test that incoming crossfade audio starts at zero; update its wording if desired so it no longer refers to a resume feature. |
| `README.md` | Remove the old per-song resume instructions and replace them with the new start-at-the-beginning behavior. Document that queue restoration still preserves queue/index/origin/shuffle/repeat. |
| `BACKUP_RESTORE_PLAN.md` | **When the removal is implemented**, update the storage audit and proposed backup transform to remove `resume_points`, `resume_playback`, and `queue_pos` handling, or explicitly classify them as legacy data. Do not change it merely because this plan exists. |

No manifest activity, service, permission, new layout ID, or new dependency is needed. The existing `ResumePoints` file and test are the only files that should be deleted outright.

## 6. Implementation order

1. Add the one-time legacy-data notice/cleanup and its tests first, so an upgrade cannot lose queue or unrelated settings.
2. Remove the `PlayerController` resume API and calls, then remove the now-dead `playFromStartNext()` call sites.
3. Remove the preference properties and the queue-position write while preserving queue-index persistence.
4. Remove the track-row marker and Settings controls; relabel queue restoration.
5. Delete `ResumePoints.kt` and `ResumePointsTest.kt` only after all references are gone.
6. Update README and, during the future backup implementation, the backup format/transform.
7. Run the full JVM suite and build, then perform the phone checks below.

## 7. Tests and verification

### JVM/static checks

- [ ] `ResumePointsTest.kt` is gone and no source or test imports `ResumePoints`.
- [ ] No production reference remains to `resumePlayback`, `lastQueuePosition`, `KEY_QUEUE_POS`, `playFromStartNext`, `consumeResume`, or `recordResumePoint`.
- [ ] `PlayerActivity.restoreQueue()` still restores queue IDs, selected index, origin, shuffle, and repeat.
- [ ] `CrossfadeTest` and the existing queue/play-log/recommendations tests still pass.
- [ ] Run `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` when implementing. These are proposed commands, not results claimed here.

### Phone/emulator checks

- [ ] Play a song past 10 seconds, stop, reopen the app, and verify the selected song starts at 0 rather than at the old position.
- [ ] Repeat with Remember the queue enabled and verify the same queue, selected index, origin, shuffle, and repeat are restored.
- [ ] Tap library, search, playlist, and queue rows; each starts at the beginning.
- [ ] Pause and press play; playback continues from the current player position.
- [ ] Verify no resume marker appears below track durations and no resume controls appear in Settings.
- [ ] Upgrade from a build containing saved positions. Cancel the cleanup notice and verify old values remain untouched; confirm cleanup and verify only the legacy resume values are removed.
- [ ] Verify bookmarks, playlists, play counts/history, lyrics, covers, imports, and audio files are unchanged by cleanup.
- [ ] Test a crossfade and line loop to ensure removing resume writes did not alter their timing behavior.

## 8. Validation status

This document is a reconstructed implementation plan only. No resume-removal code has been applied, no new test has been run, and no phone/emulator validation has occurred.
