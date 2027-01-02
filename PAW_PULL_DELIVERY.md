# Paw pull-to-refresh

## Implementation

The slingshot indicator has been replaced by a framework-only Views/Canvas paw
indicator. The existing `ListScreen.setOnRefresh` callback and the original **74 dp**
pull threshold / **118 dp** maximum pull are preserved.

### Files

- `app/src/main/java/com/lyricssync/app/ui/PawPullRefreshIndicator.kt` — full paw,
  toe, fold, gradient, shadow, inset, spinner, and single-animator implementation.
- `app/src/main/java/com/lyricssync/app/ui/PawPullMath.kt` — pure resistance,
  timing, sway, grip, and single-bounce list-spring math.
- `app/src/main/java/com/lyricssync/app/ui/LibraryScreens.kt` — paw integration,
  resisted list/empty-state translation, gesture locking, haptics, drag handoff,
  refresh-settle queries, and teardown.
- `app/src/main/java/com/lyricssync/app/PlayerActivity.kt` — waits for the actual
  paw exit before rebuilding a refreshed tab, avoids stale screen rebuilds, cancels
  refresh animation on tab/activity teardown, and reports failed scans.
- `app/src/main/java/com/lyricssync/app/media/MediaRepository.kt` — adds a
  status-returning library load for refresh failure reporting; the original
  list-returning `loadLibrary()` API remains as a compatibility wrapper.
- `app/src/main/java/com/lyricssync/app/ui/SlingshotRefreshIndicator.kt` — removed;
  it has no remaining callers.
- `app/src/test/java/com/lyricssync/app/PawPullRefreshTest.kt` — JVM regression tests.

### Motion and behavior

- Pull distance is resisted with the original `0.62` factor. The list and empty
  state follow the same offset as the paw.
- Release past threshold settles at **110 dp**. The paw dangles with a **±10 degree**
  sway and relaxing toes.
- A completed scan waits for the **900 ms** minimum paw display, then grips for
  **200 ms** and yanks for **350 ms**. Folds fade and travel with the paw; the list
  returns with one small bounce.
- A below-threshold release or cancelled touch retracts without invoking refresh.
- Threshold and grip each produce one light haptic. New pull gestures are ignored
  during transitions; a long dangle still allows ordinary list scrolling.
- Failed scans still exit and show `Couldn't refresh library`. Long scans continue
  swaying. Hidden/detached screens cancel the animator.
- With system animations disabled, a small Canvas spinner is used instead of the
  paw choreography.

The artwork is intentionally a flat, code-drawn interpretation. A custom paw asset
would be needed only for a closer match to the unavailable reference video.

## Validation performed

- Standalone Android 36 Kotlin compilation of the non-Compose app sources: passed.
- Paw motion JVM tests: **5 passed, 0 failed**.
- `git diff --check`: passed.

Gradle and on-device validation were not run in the sandbox. Use the checklist below
for phone verification.

## Phone testing checklist

1. **Resisted pull:** drag from the true top of a long list. Confirm the list opens a
   space with resistance and the pink paw follows from the top edge. Ordinary taps,
   horizontal movement, and scrolling still belong to the list.
2. **Below threshold:** release before 74 dp. Confirm the paw slips away, the list
   returns to rest, and no scan or refresh callback runs.
3. **Past threshold:** release beyond 74 dp. Confirm one light haptic, a roughly
   110 dp list rest, ±10 degree dangling, and relaxing toes.
4. **Instant scan:** complete a scan immediately. Confirm the paw remains visible for
   at least 900 ms, then grips for 200 ms and yanks for 350 ms with one light grip
   haptic and one small list bounce.
5. **Long scan:** keep a scan running for more than 10 seconds. Confirm continued
   swaying, ordinary list scrolling, and no second pull-to-refresh until the exit ends.
6. **Failure:** force a library-provider/scan failure. Confirm the exit plays and the
   `Couldn't refresh library` message is shown without losing the existing fallback
   library content.
7. **Empty and short lists:** repeat the gesture on an empty library, a filtered empty
   result, and a list with only one or two rows. Confirm the paw and refresh still work.
8. **Cancelled touch and drag:** cancel a pull with `ACTION_CANCEL`, then start a drag
   handle/long-press during a pull. Confirm cancellation is clean and drag events keep
   their existing priority.
9. **Lifecycle:** switch tabs and rotate during release, dangle, grip, and yank.
   Confirm no animator or translated list remains on the old/hidden screen.
10. **System animations off:** disable animator and transition duration scales.
    Confirm the simple spinner fallback, preserved refresh callback, and clean stop.
11. **Themes and display cutout:** repeat in dark, black, and light themes. Confirm
    the paw/folds remain visible and the paw stays clear of the status bar/cutout.
12. **Rendering:** watch for stutter or garbage-collection spikes during a long pull;
    the indicator should use its cached Canvas objects and one reusable animator.
