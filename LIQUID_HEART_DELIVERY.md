# Liquid heart favorite button

## Implementation

The Now Playing heart is now a framework-only custom View. It uses one cached
heart `Path`, clipped Canvas waves, and a single reusable `ValueAnimator`.
No Compose, image asset, or new library was added.

### New files

- `app/src/main/java/com/lyricssync/app/ui/LiquidHeartView.kt` — complete View,
  Canvas drawing, touch/accessibility behavior, haptics, reversal, and teardown.
- `app/src/main/java/com/lyricssync/app/ui/LiquidHeartMath.kt` — pure Kotlin
  timing/easing helpers for the fill, outline, swell, waves, and droplets.
- `app/src/test/java/com/lyricssync/app/LiquidHeartTest.kt` — five JVM tests.

### Exact existing-file changes

- `app/src/main/res/layout/activity_now_playing.xml`
  - Replaces the `npLike` `ImageButton` with `LiquidHeartView`.
  - Makes the touch area **48 dp × 48 dp**, with 8 dp padding.
  - Starts with the `Add to favorites` accessibility label; the View updates it
    to `Remove from favorites` when favored.
  - Leaves the weighted, ellipsized title column intact for long titles and
    small screens.

- `app/src/main/java/com/lyricssync/app/NowPlayingActivity.kt`
  - Changes `like` to `LiquidHeartView` and binds `onFavoriteToggle` to the
    existing `Prefs.toggleBookmark()` logic.
  - Removes the old image tint and separate `Motion.pop()` heart animation.
  - Makes `renderLike()` bind storage state immediately on opening, track
    changes, and resume; an empty queue clears the heart.
  - Observes bookmark changes from other process-local surfaces. The heart's
    own tap is identified as its echo; menu and floating-viewer changes update
    immediately.
  - Stops/snaps the heart on pause, finish, destroy, and configuration changes;
    configuration changes also rebuild its layout and rebind theme state. The
    bookmark listener is unregistered on destroy.

- `app/src/main/java/com/lyricssync/app/storage/Prefs.kt`
  - Preserves the original `toggleBookmark(track)` API as a wrapper.
  - Adds an optional source-aware overload and `addBookmarkListener()` so all
    surfaces still share the same URI bookmark set and toggle logic.

- `app/src/main/java/com/lyricssync/app/ui/Theme.kt`
  - Recolors the heart outline from the active theme during live theme
    repaints. Crimson and pink liquid colors remain consistent in all themes.

## Motion behavior

- Empty: transparent background with a theme-aware outlined heart.
- Like: **1800 ms** total. Liquid reaches the top at **900 ms**, with two
  counter-rolling crimson/pink waves clipped inside the heart. The outline
  fades and the heart swells to **1.08** during **700–1000 ms**. Seven drops
  burst during **950–1700 ms**, then shrink away outside the heart clip.
- Full: exact solid **#E4083F**, with no visible outline.
- Unlike: **400 ms** drain with one gentle wave; the outline returns and no
  droplets are emitted.
- A tap saves immediately. A second tap reverses from the current liquid level.
- One light haptic is sent on tap and another when the heart becomes full.
- System animator/transition scales of zero switch instantly. Track changes,
  opening, resume, and leaving the screen do not leave a hidden animation.

## Validation performed

- Standalone Android 36 Kotlin compilation: **140 non-Compose sources passed**.
  This excludes the pre-existing AndroidX/Compose-dependent
  `ContainerTransformPlayer.kt`; it is not a full Gradle build.
- Liquid heart JVM tests: **5 passed, 0 failed**.
- Resource XML parsing, `git diff --check`, new-file whitespace checks, and the
  heart drawing call-graph allocation check passed.

No phone/emulator runtime test was available in the sandbox.

## Phone testing checklist

1. **Initial state:** open Now Playing with an unliked song. Confirm a clean
   outline, transparent background, correct label, and no arrival animation.
2. **Like timing:** tap once. Confirm liquid rises from the bottom tip to the
   top by about 900 ms, with two differently phased waves.
3. **Outline and swell:** confirm the outline fades and the heart reaches about
   1.08 scale during 700–1000 ms, then settles to 1.0.
4. **Droplets:** confirm seven round drops of different sizes fan from the top
   curves during 950–1700 ms, fall slightly, shrink, and vanish outside the
   heart without being clipped by the heart path.
5. **Full state and haptics:** confirm one light tap haptic, one full haptic,
   and an exact solid crimson heart with no outline at rest.
6. **Unlike:** tap the full heart. Confirm a roughly 400 ms bottom drain, one
   gentle wave, returning outline, no droplets, and immediate storage removal.
7. **Rapid reversal:** tap during fill and again during drain. Confirm each
   reversal starts from the current liquid level, rapid taps do not queue
   animations, and the saved favorite always matches the final tap.
8. **Song change:** change songs during fill, drain, and droplet burst. Confirm
   the old animation/drops stop and the new song's saved state appears instantly.
9. **External sync:** toggle favorites from the song sheet, Lyrics screen menu,
   and floating lyrics viewer while Now Playing is open and while it is paused.
   Confirm the heart and accessibility label stay synchronized.
10. **Animation scale off:** disable animator and transition duration scales.
    Confirm likes and unlikes switch instantly without drops or a running
    animator.
11. **Layout/accessibility:** test a long title and a small phone. Confirm the
    title ellipsizes, the heart remains a 48 dp touch target, and TalkBack
    announces `Add to favorites` or `Remove from favorites` correctly.
12. **Themes:** repeat empty, liquid, and full states in dark, black, and light
    themes. Confirm outline contrast and consistent crimson/pink liquid.
13. **Lifecycle:** rotate or leave Now Playing during each animation phase.
    Confirm no animator continues hidden and reopening shows the stored state.
14. **Rendering:** profile a long like/unlike sequence for dropped frames or
    allocation spikes; drawing should reuse its cached paths, paints, and drops.
