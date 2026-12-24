# Lyrics Sync — offline music player with synced lyrics

An Android music player in the spirit of **Musicolet**: local files only, no ads, no accounts, and
no network use unless you switch it on yourself. It browses your device library, plays through a
foreground service with lockscreen/notification controls, finds cover art automatically, and keeps the
original **tap-to-stamp lyrics** feature attached to the real player.

Open the folder in **Android Studio** and press Run — the app itself has zero third-party dependencies
(the only test dependency is JUnit, for the JVM unit tests).

## Player features

| Area | What it does |
|---|---|
| **Library tabs** | Musicolet-style nine-slot bottom row: Queue · Play · Folder · Albums · Artists · Genres · Playlists · Search · More |
| **Mini player** | Always-on bar above the tabs with art, title, play/pause, next and a progress line |
| **Now Playing** | Big rounded artwork with a glass lyric pill, three-stop gradient wash from the cover, icon action row, transport row with volume/EQ, seek |
| **Queue** | Its own tab: jump-to-track, remove, shuffle, clear, save the queue as a playlist |
| **Search** | Instant filtering across title, artist, album and folder |
| **Playlists & bookmarks** | Created from the queue or any song's menu; stored locally |
| **Audio import** | System file picker copies audio into the app so it survives the original file moving |
| **Sleep timer** | Stop after N minutes (with countdown) or after N songs |
| **Equalizer** | Full-screen ten-band equalizer with presets, custom curves, A/B bypass, auto headroom, bass, surround, preamp, volume and channel balance |
| **Settings** | Full-screen list like Musicolet: Interface, Audio, Song library and tags, Lyrics and artwork, Playback, Advanced |
| **Background playback** | Foreground service + `MediaSession`: notification, lockscreen, Bluetooth and Android Auto controls, audio-focus ducking, pause on headphone unplug |
| **Lyrics** | A `.lrc` next to the audio file is detected automatically; the lyric sheet follows the playing song, can stamp/nudge/import/export, and can fetch timed lyrics online |
| **Floating lyrics** | A big draggable lyric card on top of other apps, like Musixmatch: wrapped current line, next line dimmed, word-by-word fill, close bubble, text options |
| **Album artwork** | Automatic cover discovery per album, per-album cover manager, optional online lookup |

**Offline by default** — the app works fully with no network. The only network code is the optional
artwork lookup, which is off until you enable it in **Settings → Artwork** (the app asks for
confirmation and explains what is sent before it is switched on).

## Automatic album artwork

Every song resolves a cover in this order, first hit wins:

1. **Your choice** — a cover you picked, or one the automatic scan assigned. Stored once per album
   (`Track.albumKey`), so every track of the album shows the same art, even across folders.
2. **Folder image** — `cover`, `folder`, `albumart`, `album art`, `front`, `artwork`, `album`,
   `thumb` or `folderart` (`.jpg/.jpeg/.png/.webp`) next to the audio file.
3. **MediaStore album art** — the art Android itself indexed for the album.
4. **Embedded tag art** — the picture inside the file's ID3/FLAC tags.
5. **Sibling image** — any other image in the track's folder.

On every launch (when enabled) the scanner walks the library, matches images by file name against the
song title, and lets an album borrow a cover that was only found in one of its other folders. It never
overwrites a cover you set yourself.

**Managing covers:** menu → *Album artwork…* (also by tapping the big art in Now Playing) opens the
artwork manager: it shows how many albums have art, runs *Find missing covers*, and lists every album
with **Choose image / Clear / Use embedded** actions. Clearing falls back to the automatic sources, so
"no art" is only ever the result of having no candidate at all.

**Online lookup (opt-in):** when enabled, missing covers are searched on MusicBrainz and downloaded from
the Cover Art Archive (`front-500`), one request at a time with a short pause between lookups. Requests
carry only the artist/album/track names. Leaving the toggle off means the app never touches the network.

## Automatic lyrics (online)

**Local is still first.** A sibling `.lrc` wins, then the copy the app saved earlier — no network at
all in that path. Online lookup only runs when you turn it on in **Settings → Lyrics** (or accept the
prompt shown by *Find lyrics*).

When it runs, `lrc/LyricsFinder.kt` asks, in order:

1. **LRCLIB exact** — `GET lrclib.net/api/get?track_name=…&artist_name=…&duration=…`, matched against
   the track's real length so remixes and covers don't collide.
2. **LRCLIB search** — `api/search?q=…`, then every hit is scored: title match, artist match, duration
   within 2 s / 5 s / 12 s. Best score wins; instrumentals are skipped.
3. **Lyrics.ovh** — plain text for songs LRCLIB lacks.

Song names are cleaned first (`Song (Remastered 2011) [Official Video] - Live` → `Song`), accents are
folded, and only timed lines are kept. The result is saved next to the audio file **and** in the app's
own store with its source label, so the second run is offline and instant.

**Second by second:** the sheet and the floating card both drive off `Lrc.indexAt(lines, positionMs)`
against the player's playhead, refreshed every ~160 ms — the highlighted line changes exactly when its
timestamp is reached, the same way the lyrics view works with a hand-written `.lrc`.

If a source only has plain text, the lines are spread evenly across the song length (6 % intro, 90 %
body) and the sheet labels them **"estimated timing"** instead of pretending they are synced.

## Plain lyrics still sync

A pasted sheet, a plain-text online result or a half-stamped `.lrc` has no per-line times of its own, so
it used to sit on the first line forever. `lrc/LyricsSync` now fills the missing stamps in before the
sheet is shown: real timestamps are always kept, and each run of untimed lines is spread between the
stamps on either side (intro and outro bounds for the first and last blocks), sharing the time by
character count so a long line gets longer to sing than a short one (`Lrc.autoTimed`).

Nothing is written to disk — the estimate is recomputed from the song length on every load — and the
sheet's source label says **auto sync** so an estimate is never mistaken for a real `.lrc`. The floating
card and the home-screen widget use the same helper, and the three bundled demo songs ship with lyrics,
so a fresh install shows the sheet moving before any library permission is granted.

## Floating lyric card (Musixmatch style)

*Floating lyrics* in the lyric sheet (long-press the lyric button on Now Playing too, or Settings →
Lyrics) starts `LyricPopupService`:

- a `TYPE_APPLICATION_OVERLAY` card — drag it anywhere by its handle, tap the words to open the full
  sheet, `×` (or the round bubble at the card's edge) to close it with a shrink-and-fade, the corner
  grip to make it taller/shorter (the height is remembered), the search icon to look lyrics up again;
- current line large and bright, the next line dimmed underneath, thin progress rail with the accent;
- a "specialUse" foreground service with a silent, minimal notification so Android keeps it alive;
- needs **Display over other apps**; the app sends you to that system screen the first time and the
  card simply doesn't appear if you decline.

Both features are opt-in, disclosed in-app, and can be switched off at any time. The app never sends
anything except the song title, artist and length during a lyrics lookup, and the album/artist/album
names during an artwork lookup.

## Haptic bass engine

Settings → Audio → **Haptic bass engine** turns kick drums into motor pulses:

- `Visualizer` attached to the player's own `audioSessionId` at max capture rate;
- `haptics/BassAnalysis` is pure JVM maths: only the **20–120 Hz** bins count, and a hit needs the
  band energy above a **dynamic threshold** (slow average × 1.35 with a 0.06 floor), a **rise** over
  the recent floor (×1.18) and **no hit in the last 110 ms** — so a sustained sub-bass note or a
  steady 808 does not buzz, only the transient does;
- a second gate compares *new* energy in the bass band against the rest of the spectrum (a kick puts
  most of its rise low, a hat or speech does not), which keeps vocals from triggering the motor;
- API 31+ uses `VibrationEffect.startComposition()` with `PRIMITIVE_THUD` + a short `PRIMITIVE_CLICK`;
  API 26–30 falls back to a 28 ms `createOneShot` with a scaled amplitude. Strength scales with how far
  above the threshold the kick was, times the **Haptic intensity** slider;
- the visualizer is released the moment playback pauses or stops, and on service destroy — no capture
  thread survives a pause. It needs **RECORD_AUDIO** (Android counts `Visualizer` as capture even
  though it only reads this app's output) and **VIBRATE**; declining both switches it back off.

## Most replayed seekbar

`ui/HeatmapSeekBar` replaces the Now Playing scrubber with a YouTube-style heatmap:

- 100 buckets per song, one hit per second of forward playback — and **an extra hit whenever the
  playhead jumps backwards**, so the part you keep replaying grows fastest;
- the bars are drawn on a canvas above the rail: translucent grey for the rest of the song, an accent
  glow on the hottest bucket, a diamond marker and **tap the marker to snap to that climax**;
- the thumb springs up while dragging and a floating timestamp pill follows the finger (clamped to the
  view, so it never clips at the edges);
- history is stored **locally** per song URI, capped at 400 songs — recorded by `PlaybackService` so it
  counts listens from the widget and the floating card too, not just this screen.

`ReplayHeatmap` keeps its 100 counters in `SharedPreferences` as a JSON array. The requested Room table
was not possible in this build (the project resolves no dependencies at all), so the storage is a plain
preference file — same data, one file per device, no migration needed.

## Lyric quote studio

Long-press a lyric line in the full sheet to **start a selection** (up to **4 lines** — tap to toggle,
the bar counts them), then **Share** for one tap or **Edit** for the studio:

- `quote/QuoteCardRenderer` paints a **9:16** card at any resolution from the same code, so the
  270×480 preview and the export cannot drift. Every dimension is a fraction of the canvas, which is
  why the 1080×1920 export has nothing cropped;
- three styles: **Glass** (blurred cover, frosted panel, hairline border), **Vinyl** (record, grooves,
  cover as the label, warm paper panel with dark ink) and **Mesh** (three radial blooms of the cover's
  palette);
- font-size slider (60–160 %), left or centred alignment, optional progress rule, album art, artist,
  title and a `LYRICS SYNC` watermark;
- **Share card** renders at 1080×1920, writes a PNG to `cache/quotes` and hands it to the system share
  sheet through the app's own `QuoteFileProvider` (`com.lyricssync.app.quotes`, read-only, path-safe).

Type is platform `sans-serif` bold: no font files are bundled and none can be fetched in this build, so
Montserrat / Plus Jakarta are approximated rather than embedded.

## DJ filter crossfade

Settings → Audio → **Filter crossfade**. In the **last 7 seconds** of a track that will hand over,
`player/DjCrossfade` attaches an `Equalizer` to the *current* audio session and sweeps the **60 Hz** and
**230 Hz** bands down to **−15 dB** (mid band at 55 % depth, `progress²` easing), so the outgoing track
loses its bass and thins out; the last second also trims the player's volume to 25 %.

At the drop the bands are **restored to the levels they had before the sweep** and the effect is
disabled and released, so the next track starts with a flat EQ and full bass — the drop lands as a drop
rather than a continuation. The sweep runs on the main looper and every audio-effect call is wrapped: a
device that refuses a band degrades to the volume trim instead of throwing, and a session change
flattens and releases the old equalizer before a new one is created, so two effects never fight.

## See-through lyrics

The floating card can drop its panel and keep its words — the "transparency" mode:

- **Solid** the original frosted glass · **Clear** the fill falls to a whisper, the
  lyrics stay solid (the default) · **Ghost** no fill at all, just a hairline
  outline and the text.
- A plain translucent panel would let a white page bleed through and make the lyric
  unreadable, so the fade is paired with a **scrim behind the text only**
  (`ui/CardScrim`): a soft dark plate that tracks the lyric block and feathers out at
  its edges. Contrast is kept while the panel disappears.
- **Fade while playing** takes the whole card down to a watermark during playback
  (20–45 %, your pick) and brings it back the moment the song pauses. A tap while it
  is faded restores it early instead of navigating away.
- Three ways to change it: **long-press the card** (cycles solid → clear → ghost),
  the **⋮ menu** and the **A sheet**, or Settings → Interface → *See-through card*.
  Changes apply to an already-open card immediately — `Prefs` sends an internal
  broadcast and the service restyles itself.

### One rule that bug taught

A screen that hosts the player must not be able to stop it. The mood badge was first
written with only a `(Context)` constructor and inflated from XML, so opening the lyric
sheet threw `InflateException` and — because the `MediaPlayer` lives in the same process
— the music died with the screen. Custom views now always take
`(Context, AttributeSet)`, `bindMood()` is wrapped so a decorative layer can only fail
quietly, and the same rule killed the card's `AlertDialog`s (a Service has no window
token, so its ⋮ menu is now drawn inside the overlay instead).

## Mood engine

The lyric sheet is a **living surface**: its glow, accent and lyric colour follow the
song's emotional energy (`mood/MoodEngine`, `mood/MoodBackdrop`, `mood/MoodShell`).

| Mood | Look | Breath |
| --- | --- | --- |
| Melancholy | deep indigo / royal violet, drifting snow | 7 s |
| Calm | teal, slow drifting snow | 5 s |
| Neutral | graphite dust | 4 s |
| Energetic | crimson / amber-black, fast rising sparks | 1.5 s |

- Detection runs on the player's own audio session: low/mid/high band energy from the
  FFT plus waveform loudness, smoothed with a 0.18 s average so one snare cannot flip
  the mood. A new class must hold for 1.4 s before the UI switches.
- The bloom **breathes** on a sine of the mood's period and is flooded by live energy,
  so a drop visibly brightens the room. Colours cross-fade over a third of a second.
- The **active lyric line is recoloured** to the mood's tint, eased in by the same
  spring that raises the row.
- A **"Mood detected"** badge sits under the header with a four-dot **legend** showing
  which mode is live.
- Without the audio capture permission the engine reads the **cover art** instead
  (dark + desaturated → melancholy, bright + saturated → energy), and the badge says
  "Mood" rather than "Mood detected". It also uses the cover's palette for the bloom,
  so the glow always belongs to the record. Toggle in Settings → Interface → *Living
  UI*. Now Playing gets the same layer plus a mood-tinted title.

## Lyric memories

Each lyric line counts how many times it has been sung through
(`player/LyricMemory`, stored as bounded JSON in preferences):

- the active line grows a **"Played here before ×47"** pill with a clock glyph; a line
  needs two passes before it appears, so a first listen is not nostalgia;
- one **memory photo** can be pinned per track — pick it from the sheet, and it peeks
  in from the margin as a **feathered thumbnail** (`ui/MemoryChip`) that opens on tap
  and can be replaced on long-press. The grant is persisted, so it survives a reboot;
- Now Playing shows a quiet **"×N through the lyrics"** suffix and opens the memory
  photo on a long-press of the vinyl.

## One-tap lyric stories

The quote studio is now a story-card generator:

- selecting lines offers **Share** (one tap: render with story defaults, straight into
  the system share sheet) and **Edit** (the studio);
- the card adds the story chrome from the reference: a **neon gradient underline**
  under the quote, a handful of **sparkles**, an Instagram-style **top handle** and a
  **"Share this moment"** pill at the bottom edge;
- the most repeated word in the selection is detected and offered as the **hook**, and
  is drawn in the accent colour inside the line;
- underline, sparkles and frame are individually switchable in the studio.

## Project layout

```
app/src/main/java/com/lyricssync/app/
  PlayerActivity.kt          library tabs, mini player, menus, import, playlists
  NowPlayingActivity.kt      full-screen player, palette from artwork, transport
  SearchActivity.kt          instant search
  LyricsActivity.kt          lyric sheet bound to the real player (stamp / nudge / import / export)
  SyncView.kt                custom painted karaoke lyric view
  LyricsStore.kt             lyric documents on disk
  demo/DemoContent.kt        synthesised demo tracks (WAV) so a fresh install plays something
  lrc/Lrc.kt                 LRC parser / writer / index lookup (pure Kotlin)
  lrc/LyricsFinder.kt        online timed-lyrics lookup: LRCLIB, scoring, timing estimation
  LyricPopupService.kt       floating lyric card over other apps
  LyricPopupView.kt          the wrapped lyric line it draws (word-by-word aware)
  widget/LyricsWidgetProvider.kt  home-screen widget: song, artist, current line
  ui/LyricOptionsSheet.kt    the "A" sheet: word-by-word, font size, background
  media/Track.kt             Track model + MediaStore row mapping
  media/MediaRepository.kt   MediaStore queries, imports, sibling .lrc/cover lookup
  art/ArtStore.kt            assigned covers on disk, folder-image and tag-art discovery
  art/ArtScanner.kt          library-wide auto-assign pass + optional online lookup
  player/PlayerController.kt the single MediaPlayer, audio focus, queue transport
  player/Queue.kt            order, repeat/shuffle, insert/remove
  player/PlaybackService.kt  foreground service, MediaSession, notification, lockscreen
  player/SleepTimer.kt       minutes / song-count timers
  player/ReplayHeatmap.kt    most-replayed buckets (SharedPreferences JSON) + recorder
  player/DjCrossfade.kt      last-7-seconds EQ sweep with a clean drop
  haptics/BassAnalysis.kt    pure-JVM bass-band energy, spectral flux/share, peak detector
  haptics/HapticBassEngine.kt  Visualizer → thump, primitives on API 31+, one-shot below
  quote/QuoteCardRenderer.kt 9:16 story card painter (glass / vinyl / mesh)
  quote/QuoteStudioSheet.kt  selection sheet: preview, styles, size, alignment, share
  quote/QuoteFileProvider.kt read-only cache/quotes provider for ACTION_SEND
  ui/HeatmapSeekBar.kt       canvas heatmap scrubber with a tappable climax marker
  ui/CardTransparency.kt     see-through card: fill levels, scrim behind the text
  ui/LyricsPreview.kt        the player's lyric card + related shelf
  ui/MemoryChip.kt           "played here before" pill + feathered memory photo
  mood/MoodEngine.kt         audio + artwork mood detection, smoothed and debounced
  mood/MoodBackdrop.kt       breathing gradient, blooms and mood particles
  mood/MoodShell.kt          binds a screen to the engine: backdrop, tint, legend
  player/LyricMemory.kt      per-line play counts and the per-track memory photo
  storage/Prefs.kt           theme, queue restore, playlists, bookmarks, sleep settings, EQ curve
  ui/Adapters.kt             track / entry / queue list adapters
  ui/Artwork.kt              album art decoding + palette extraction
  ui/LibraryScreens.kt       list scaffolding and grouping (albums/artists/folders)
  ui/Sheets.kt               queue and sleep bottom sheets
  EqualizerActivity.kt       full-screen equalizer: bands, presets and tone controls
  ui/Motion.kt               shared motion vocabulary: entrances, press pops, breathing, eased bars
  player/EqEngine.kt         ten ISO bands mapped to device bands, persisted effects
  ui/Theme.kt                runtime dark/black/light theming
  ui/TrackSheet.kt           per-song menu (play next, queue, playlist, bookmark, info)
  ui/ArtworkSheet.kt         album-artwork manager (scan, pick, clear, online toggle)
  ui/SettingsAdapter.kt      row model + adapter for the Settings screen
  SettingsActivity.kt        full-screen settings: categories, toggles, pickers
app/src/test/java/com/lyricssync/app/   LRC + queue/media unit tests (JVM, no device)
apk/                                   prebuilt signed debug APK
```

## Build

```bash
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # 56 JVM tests: LRC engine, queue rules, media mapping, artwork and lyric-lookup rules
./gradlew :app:assembleRelease      # unsigned; sign with your own keystore to ship
```

Toolchain: Gradle 8.14.3 wrapper · AGP 8.7.3 · Kotlin 2.2.20 · `compileSdk 36` · `minSdk 26`.
If Studio complains about the AGP version, use **Tools → AGP Upgrade Assistant**; no source change is
needed.

### Install the bundled APK

```bash
adb install -r apk/lyrics-sync-3.8.1-debug.apk
```

Built from this source tree (aapt2 → D8 → apksigner, v2+v3 signed with a throwaway debug key) and
verified with `apksigner verify` and `aapt2 dump badging`. For distribution, build a release with
your own keystore.

`tools/sandbox-build.sh` is the exact Gradle-free recipe used for that APK: aapt2 → Kotlin 2.5 →
D8 → `zip` → apksigner, with `R.java` turned into an `R` object so no `javac` is needed. It exists so
the build is reproducible without an SDK; day to day, `./gradlew assembleDebug` is still the way.

## Search

Instant search across title, artist, album and folder, with three distinct states
instead of one input over a list.

- **Idle** (empty query): your recent search phrases as tappable pills with a
  `Clear` action, a round-cover shelf of **artists** to start from, and genre
  shortcuts pulled from the library's own folders/genres. Nothing about the screen
  is decorative-only — every pill runs the search it names.
- **Results**: filtering is debounced by 140 ms so a fast typist does not walk a
  5,000-song library on every keypress. Each narrowing of the query cascades the
  rows back in with `Motion.revealList`, and the count line cross-fades
  (`N matches for "…"`) rather than snapping.
- **No matches**: a real empty state — glyph, the query echoed back, and a
  `Did you mean` shelf of artists whose names overlap the query, so a dead end
  still has somewhere to go.
- Animation: the header rises in, the discover column follows 90 ms later, artist
  tiles cascade 55 ms apart, the `×` fades in only once there is something to
  clear, and back-arrow / `×` / pill taps all pop under the finger.
- Recent searches persist in SharedPreferences (max 8, de-duplicated
  case-insensitively) and are recorded on tap-to-play and on the IME search key.

## Equalizer animation

The equalizer is ten sliders, so the animation budget went into the graph, not the
chrome.

- **A live curve** (`ui/EqCurveView.kt`) sits above the towers and draws exactly
  what the sliders show, as a Catmull-Rom spline rather than a polyline — a flow
  line, not a bar chart. It is filled to the 0 dB line, so boosts rise above it and
  cuts hang below.
- **The colour comes from the shape.** A gain-weighted centroid over the ten bands
  decides how warm or cool the gradient is: a bass-heavy curve runs amber → rose, a
  treble-heavy one teal → violet, and both are pulled slightly towards the theme
  accent. The blend is interpolated over ~380 ms, so the colour *drifts* as you
  drag instead of flipping at a threshold. Flat sits neutral.
- **A travelling dot** parks on the loudest band, easing to its new home whenever
  the curve changes, with a halo that breathes on a 1.9 s cycle — the graph is never
  still, even when you are not touching it.
- **Dragging is exact, presets are smooth.** A finger on a tower calls
  `snapTo()` so the line tracks the sound with no lag; tapping a preset eases all
  ten bands *and* the curve over 460 ms.
- **The Room knobs sweep.** Opening the Room page turns bass, surround and balance
  to their saved positions over 520 ms with a staggered 90 ms offset and a slight
  overshoot, like a detented knob settling. The sweep is cosmetic — a `roomSweeping`
  guard stops the intermediate values reaching the engine, so the bass does not
  wobble on its way to where it already was.
- Opening the screen rises the content in and then animates the towers and the
  curve up from flat, so the saved curve is *drawn* in front of you.

## Settings motion

- **Rows cascade on arrival.** Opening a page staggers its visible rows in, each
  rising 10 dp and fading up 34 ms after the one above it, capped at 14 rows so a
  long page still finishes fast. The memory of *what has already cascaded* is kept
  per view (`WeakHashMap`), so typing in the settings search re-renders the list
  without replaying the animation under your fingers.
- **Sticky section labels** (`ui/SectionStickyHeader.kt`). A floating label rides
  the top of the list naming the section you are inside. It stays hidden while the
  real heading is still on screen, fades in when that heading scrolls under it, and
  when the next section arrives the old label slides up and out while the new one
  slides in from below — a swap, not a blink. It also *consumes* the next heading
  mid-drag, so a section change is legible while you are still scrolling.
- **Spring toggles.** Every switch squashes to 0.94 on touch-down and springs back
  through `OvershootInterpolator(3.4f)` on release, so the state change is felt as
  well as seen.
- **Depth is animated.** Drilling into a page slides the rows in from the right and
  lifts the title; coming back mirrors it. The hierarchy is felt rather than
  inferred from the title text.

## Lyrics open in step, and no play counter over the words

Two fixes in 3.11.1.

**The "Played here before ×N" pill is gone.** It was drawn under the active lyric
line, and there was a second copy in the memory chip, so a play tally sat on top of
the words you were trying to read. Both are removed. The lyric-memory *photo* — a
picture pinned to a line, which is a memory rather than a statistic — is untouched.

**Opening the lyrics now lands on the right line.** The sheet did not follow the
music on entry, for three compounding reasons:

1. `PlayheadSmoother` was never seeded. It started at 0 ms with `playing` false and
   only learned the real position from the player's 250 ms progress tick — and a
   **paused song never sends one**. Opened during playback, the sheet animated up
   from the top of the song at normal speed until it caught up.
2. `SpotifyLyricsView.jumpTo()` was called before the view had measured its rows, so
   `rowTop` was empty and the jump did nothing.
3. The seek bar drove the player without telling the smoother, so its interpolation
   kept running from the old position until the next tick.

Fixes: a new `PlayheadSmoother.sync(position, isPlaying)` sets both halves of the
state, called from `seedPlayhead()` on open, on every track change and from the first
tick — retrying for a few frames while the view measures itself. `jumpTo()` now
records a `pendingJump` that `onSizeChanged` applies once the rows exist. And
`setPosition()` treats a reported position more than 700 ms from the drawn playhead as
a seek: it takes the value and *snaps* the scroll rather than gliding twenty rows.

## Active lyric focus transition (3.32.0)

The current lyric is now the focal point: full-opacity, crisp white, 1.05× scale and
bold; the immediately adjacent lines ease to 45% opacity, 1× scale and 1 dp blur; lines
farther away settle at 20%, 0.96× and 2.5 dp blur. All three properties use per-row
low-bouncy springs, driven by index distance rather than viewport position. Flat lyric
style remains flat by design.

Auto-follow now springs the active row's **centre** to 30% of the viewport height, with
bounds that preserve that focal point at the first and last lines. The existing timed
word highlight now uses a left-to-right linear gradient keyed to line progress.

This checkout uses a custom Canvas lyric view, not Compose/LazyColumn, so the behavior
is integrated directly into `SpotifyLyricsView` without adding a second lyrics UI or a
Compose dependency. Focus target math is isolated in `ActiveLyricFocus` and unit tested.

**Build:** 71 / 3.32.0. `ActiveLyricFocusTest`: 4 tests.

## Full-height player window fix (3.31.3)

The reported issue was not just a missing ListView refresh: the entire player chrome was
confined to the top portion of the display on every launch. The player activity now
explicitly requests match-parent window bounds before inflating its weighted vertical
layout, so the list host gets the space between the header and the bottom controls and
the navigation/mini-player stay anchored at the actual bottom of the app window.

**Build:** 70 / 3.31.3.

## Blank Songs viewport fix (3.31.2)

The Songs screen now re-notifies its populated adapter after the list has attached to
its host and requests a fresh layout. This guards against devices that miss the initial
ListView observer update while the header already reflects the loaded library count —
the exact failure mode where the screen said “29 songs” but showed only empty space.

Build **69 / 3.31.2**.

## Pull-to-refresh edge-case fixes (3.31.1)

- Empty library and filtered-no-results screens keep their empty message visible while
  leaving the underlying list touchable, so a pull can recover after adding files.
- Releasing below threshold now retracts the tether and button with a short elastic fade
  instead of hiding the indicator on its first frame.
- Successful scans keep the current screen attached for the refresh indicator’s settling
  motion, then rebuild only if the user is still on that tab/filter. This prevents a
  screen swap from cutting off the slingshot animation and avoids delayed refresh work
  unexpectedly replacing a screen the user has navigated to.

Build **68 / 3.31.1**. Full suite: **313 passed / 0 failed**.

## Springy slingshot pull-to-refresh (3.31.0)

Pull down from the top of the **Songs, Albums, Artists, Folders, Genres, or Playlists**
list to rescan the local library. A short elastic Bezier tether grows above the list;
after the threshold it gives a haptic tick, snaps the refresh button upward, and spins
while MediaStore is read. A 420 ms elastic ease settles the icon when the scan completes.

The pull is damped and content follows by only a small fraction of the finger travel;
ordinary scrolling, taps, and long-presses stay with the list. It only arms at the true
scroll top, and refresh updates filtered rows by uri so stale MediaStore objects are not
left attached to the visible list. Queue is intentionally excluded: refreshing songs
should not disturb the user's play order.

**Build:** 67 / 3.31.0.

## Liquid bottom-navigation bubble (3.30.0)

The active library destination now travels inside one emerald liquid capsule instead of
popping a separate pill into each slot. Switching tabs stretches a thin curved bridge
from the old icon, surges the capsule to its new home, throws a few tiny cyan/green
impact droplets, and lands with a restrained overshoot spring. The active glyph turns
white inside the glow; its label stays emerald underneath.

The storyboard uses four destinations with a horizontal icon-and-label capsule. This
app has nine compact destinations, so the same fluid motion wraps just the **icon** and
keeps labels below: that keeps every target and label legible on narrow phones without
forcing a cramped horizontal pill or hiding destinations. Search and More remain actions
and do not steal the active-tab indicator.

**Build:** 66 / 3.30.0.

## Liquid-morph toggles (3.29.0)

Every app toggle now uses `LiquidToggle`, a small custom Canvas switch rather than a
platform widget. A tap squashes the control on press, then plays a 550 ms OFF↔ON fluid
morph: a soft gray thumb stretches in anticipation, a narrow liquid neck connects its
old and new positions, emerald/cyan fluid rushes into the track, and tiny droplets bloom
at impact before the bright thumb settles. Tapping the track or dragging the thumb also
works; disabled toggles dim cleanly.

This replaces switches in **Settings**, tag-splitting preferences, lyric options, and the
equalizer (including automatic headroom), so the interaction feels consistent wherever
a toggle appears. The component announces itself as an accessible switch, reports its
checked state, and keeps its state change callback independent from the animation.

**Build:** 65 / 3.29.0.

## Directional screen transitions (3.28.0)

Switching between library tabs now has a spatial direction instead of replacing one
screen with a generic fade. The incoming screen enters from the right when navigating
forward (left when going back); the previous screen shifts away, dims, and recedes very
slightly in scale with a subtle 3D tilt. The two screens overlap during the handoff, so
the transition has a sense of depth without a hard cut.

Same-tab updates — rescans, queue refreshes, and filter rebuilds — keep the gentler
content reveal. They are updates, not navigation, so they do not replay the full slide.

**Build:** 64 / 3.28.0.

## Origin-aware menus (3.27.0)

The floating glass menu now opens from the control that invoked it, rather than always
appearing at the same screen corner. It aligns to the nearest edge of the anchor, stays
inside display bounds, and flips above the button when there is not enough room below.

The opening animation uses the button's exact point inside the menu as its transform
pivot: it scales and settles out of that origin, so the menu feels connected to the tap.
Long menus still scroll within the remaining visible space.

**Build:** 63 / 3.27.0.

## Multi-select in the library (3.26.0)

Every bulk job used to be one song at a time: twelve tracks into a playlist meant twelve
dialogs, and clearing the queue meant one "…" tap per row.

**Long-press a song** to start selecting. The header becomes **"3 selected"**, taps now
pick instead of play, and the filter glyph is replaced by an ✕ (the two are never on
screen together, so the header keeps exactly one action in that corner). Back leaves
selection before it leaves the list.

The per-row `…` glyph hides while selecting and a **tick** takes its place, so there is
still one glyph per screen. Picked rows are tinted rather than boxed — a border per row
reads as a table.

Tap the **count** in the header to open the actions:

- **Play 3 songs** · **Play next** · **Add to queue**
- **Add to playlist…** — existing or new
- **Share 3 songs** — as text lines, `Title — Artist`
- **Remove 3 from queue** — only offered when the list *is* the queue, and it names the
  count before it does anything

### The decisions behind it
- **Selection is stored as uris, not positions or objects.** A song keeps its identity
  when the list is re-sorted or filtered. This is the one rule that prevents a bulk
  "remove" from acting on a song the user cannot see.
- **Prune on every filter change.** Changing the filter rebuilds the list, so anything
  picked that is no longer visible is dropped, and if that empties the set the mode ends.
- **Unpicking the last song ends the mode.** A mode with an empty selection has no
  actions and no meaning, and would quietly swallow every tap.
- **"Select all" only adds.** A second press must not clear what was hand-picked; that is
  what makes a select-all feel like a trap. (There is no range-pick: `ListView` has no
  modifier key, so toggle plus select-all is the honest version.)
- **Long-press was free.** `TrackListAdapter` only claimed a tap and a per-row menu, so
  the gesture costs nothing and steals nothing.

`ui/Selection.kt` holds the set and its rules as plain Kotlin, tested without a device.

**Tests:** `SelectionTest` 11, full suite **313 passed / 0 failed**. Build 62 / 3.26.0.

## Trending, for you, and your artists (3.25.0)

Three shelves, because they are three different questions:

- **Trending on this device** — what you have had on repeat lately. That is the honest
  local reading of "trending": there is no server here, and inventing a chart out of
  nothing would be a lie. Weighted to the last **two weeks**, with a bonus for songs in
  your recently-played list, so the shelf actually moves instead of only reordering
  when a counter changes.
- **For you** — songs near what you already play, that you have **not** played yet. This
  is the shelf that surfaces the track you own and have never touched.
- **Your artists** — one row per artist you liked or play heavily, expanded into their
  songs, most-played first.

### The rules that decide whether it is useful
- **The recommendation must not be the seed.** "For you" excludes every song you have
  played or liked. A shelf that repeats trending is not a recommendation, it is the same
  list twice.
- **A bookmark is a statement about a song, not an album.** Album affinity runs on
  *plays* only. With the bookmark weight included, one favourite made every other track
  on its album look like a match — which is how "for you" turns into "track 2 of an album
  you tapped once". (Found by a test, not by looking at it.)
- **Artist affinity beats album affinity** (×0.6), because owning one song from an album
  is a weaker signal than playing that artist's catalogue.
- **A bookmarked artist outranks a heavily-played one.** Bookmarking is an explicit
  statement; plays are an inference. A single play of one song is not a preference — the
  artist shelf needs at least two.
- **Two windows, on purpose:** 14 days for "what you are playing", 365 for "what you
  like". A song you loved in March belongs in the second, not the first.

### Where it lives in the app
The **Play tab** opens with a compact header — trending covers, your artists, and a
"See everything for you" line — as a real `ListView` header, so it scrolls away instead
of eating a fixed band of the screen. The full three-shelf sheet opens from **More →
For you**. Tapping a cover plays that song with the shelf queued behind it.

Everything is local: nothing is uploaded and no network is used. The ranking lives in
`recs/Recommendations.kt` as pure functions, so it is tested without a device.

**Tests:** `RecommendationsTest` 16, full suite **302 passed / 0 failed**. Build 61 / 3.25.0.

## The full-screen sheet was running on a dead frame loop (3.24.1)

The report: *"make sure the full-screen viewer shows the lyric verse equal to the music
and bolds the current verse — not the preview, not the floating card, the full screen
viewer."*

It was not one bug, it was two, and both were in the sheet's animation engine:

### 1. The frame runnable was never posted
`ensureFrames()` set its guard flag and called `postInvalidateOnAnimation()` — which
schedules a **draw**, not the frame runnable — and nothing anywhere called
`postOnAnimation(tick)`. So `stepNow()` never ran. Everything inside it was dead code:
the playhead interpolation, the per-row emphasis spring, the auto-scroll spring. The
sheet still painted, which is why it looked fine; it just never advanced anything on its
own.

### 2. The active row only changed on a seek
With the frame loop dead, the sheet's position came only from the player's 250 ms tick —
and `setPosition()` adopted a new active index **only when the reported position had
moved more than 700 ms** since the last one. That guard exists to distinguish "this is a
seek" from "this is a tick", but it was gating the index itself rather than only the
scroll decision. Normal playback ticks are 250 ms apart, so while a song played the bold
line never moved at all. It only moved when you dragged the seek bar, which is precisely
"the current verse is not bold".

Both are fixed: `ensureFrames()` posts the runnable, `setPosition()` always adopts the
computed index and uses the jump only to decide whether to snap the scroll, and the
frame loop stops cleanly on detach/hide and resumes on show.

### What that gives back
- the bold **travels** between verses on a spring instead of appearing;
- the sheet scrolls continuously rather than snapping in 700 ms steps;
- the word-by-word fill runs at the speed of the audio rather than in quarter-second
  chunks;
- a seek (bar drag or tapping a line) now also moves the sheet's own clock immediately
  via `clockNow()`, so a seek while paused no longer leaves the words behind.

`PlayheadSmootherTest` pins the two properties the sheet depends on — it must move
forward between ticks, and it must never run backwards — plus an end-to-end check that
every verse in a 4-line sheet takes its turn as the bold one over a normal playback
walk.

**Tests:** `PlayheadSmootherTest` 5, full suite **287 passed / 0 failed**. Build 60 / 3.24.1.

## Six floating-card styles, previewed (3.24.0)

The floating card had two knobs — *transparency* and *text size* — that really answered
one question badly: what kind of object is floating over your other apps? "Solid" and
"Ghost" were never two settings, they were two answers. So they are styles now, six of
them, each deciding the panel, the border, the typeface and how many lines are shown.

| Style | Panel | Border | Type | Lines |
|---|---|---|---|---|
| **Glass** | frosted | travelling aurora | medium | three |
| **Ghost** | none | hairline | medium | three |
| **Letterbox** | solid bar | none | medium | one |
| **Cassette** | warm dark | accent frame | serif | three |
| **Terminal** | almost none | accent frame | mono | three |
| **Studio** | none | none | light | one |

### What makes this more than a colour swatch
- **The picker draws the styles, it does not name them.** Six rows of *Glass, Ghost,
  Letterbox…* would be meaningless until seen, so each row is a live thumbnail painted
  by the same rules the real card uses — same fill alpha, same border, same typeface,
  same three lyric lines at the same relative sizes. A style cannot be added and then be
  missing from the picker, because the picker reads the list.
- **Transparency still works, as a modifier.** It can only make a style *lighter*, never
  heavier: `min()`, not `max()`. "Solid" must not be able to turn a Ghost into a glass
  panel — that is what neither name means — but it can deepen a Letterbox.
- **A style with no panel always keeps a scrim.** The one way a feature like this can
  make the app worse is putting words straight on top of the page you are reading, so
  `Studio` and `Ghost` carry a stronger plate behind the text than the old default, and
  a test asserts no fill-less style has a weak scrim.
- **Two families of style, not six random ones.** Glass and Ghost are *karaoke*: three
  lines, word fill, a card you glance at. Letterbox, Cassette, Terminal and Studio are
  *reading*: no word fill — colouring words inside a serif or a mono fights the type —
  and they behave like a subtitle track.
- **Only aurora animates.** The frame loop stops for every other style, so an idle
  Letterbox costs nothing; the old shell redrew forever whether or not anything moved.
- **An upgrade keeps its look.** The old three levels map to Glass / Studio / Ghost by
  appearance, derived once and then stored, and a test pins that mapping — a wrong entry
  there changes people's screens on update.

One tap from the card's own menu cycles the style, because the card is where you notice
you want a different one; Settings → **Floating card style** opens the full picker.

**Tests:** `CardStyleTest` 11, full suite **282 passed / 0 failed**. Build 59 / 3.24.0.

## Asking for the music library, properly (3.23.0)

Two reports in one: *"tap sync library, if there is no permission, ask"* and *"make the
permission ask modern"*. The second was easier than the first, because the first turned
out to be a real bug with three parts.

### Why it seemed to never ask
1. **The ask only ever happened on launch.** Dismiss it once and every library screen —
   albums, artists, genres, a scan, search — quietly showed nothing. An empty *Albums*
   list is indistinguishable from *you have no albums*, so the app looked broken rather
   than unpermitted.
2. **"Scan library" never checked anything.** It re-rendered the demo rows and announced
   "Scanning your library…", so the one control with *scan* in its name was the least
   honest about it.
3. **The second refusal is permanent and the app didn't know.** Android stops showing its
   own sheet after two denials; the old dialog kept offering **Allow**, which then did
   nothing at all — forever. That is "it never asks again", exactly.

Now: anything that needs the library asks for it — each library tab, search, scan, and
the demo-mode header line. Launch shows it once, never again unless something was
tapped that needs it. And when Android will no longer show its sheet, the panel says so
and its button becomes **Open app settings** instead of a dead **Allow**.

### The panel
A rising glass card, not a platform dialog: a drawn ring artwork in the theme accent
(there are four accents; a PNG would be wrong in three of them), the title, one sentence
about what is read, then three scannable facts — *reads / never sent / without it* — one
accent button, and **Not now** underneath. Tapping the scrim is also "not now": a panel
that traps you until you answer is what this was written to remove.

**The song pauses while it is up.** The lyric sheet follows a clock; reading four lines
scroll past while deciding whether to grant access is not a decision anybody wants. This
uses `PlayerController.holdWhile()` rather than the normal `pause()` — a momentary panel
should not abandon audio focus or take the notification out of the lock screen twice in
ten seconds — and every exit from the panel restores playback.

Settings gained a **Music library access** row that reports *Allowed* / *Not allowed* /
*Blocked · tap to open settings*, so the state is visible somewhere other than a silence.

**Tests:** suite **271 passed / 0 failed** (unchanged; this release is UI and permission
flow, verified by build). Build 58 / 3.23.0.

## The bold line lands on the wrong lyric (3.22.0)

The report was "the active line doesn't bold properly". The bold itself was always
there — `sans-serif` `BOLD` against `NORMAL`, a 5.5 % scale spring, pure white against
`#60FFFFFF`. What was wrong was **which line** got it, and in a sheet that changes line
every few seconds, a bold on the wrong row reads as "the highlighting is broken".

### Three separate causes, found by writing the times down as tests

**1. The bold started before singing did.** `indexAt` returns the last stamp that has
passed, so line one is "active" from 0:00 until the first line arrives — a bold line
sitting under a thirty-second intro, claiming the song is being sung when it has not
started. The sheet now shows **no active line during an intro** and the row stays an
ordinary idle weight.

**2. A blank "♪" row swallowed the lyric before it.** Instrumental markers are rows with
a timestamp and no words. Skipping them in the search (the obvious fix) walked the cursor
*backwards past a written line* — which is why, mid-verse, the bold could disappear
entirely. The row is now found by its stamp and the bold falls back to the last line with
words, which is what that stamp actually means.

**3. A tagger's correction was rendered as a line change.** When a sheet is 3 s out, the
correction leaves two stamps a fraction of a second apart, and the sheet flashed a line
nobody could read. A line that is replaced within 1.4 s no longer steals the bold; the
line being read keeps it.

All three now live in one place, `lrc/ActiveLine.kt`, Android-free, and are covered by
`ActiveLineTest` — including the two bugs my own first draft introduced, which the tests
caught before the build did.

### What was actually missing from the look
- **Three weights, not two.** Idle rows are `sans-serif-medium` and only the active row
  is bold, so the bold one is the only heavy weight in the sheet. The old sheet mixed
  bold and normal, which reads as inconsistent rather than as emphasis.
- **Past and future are no longer the same grey.** Lines already sung keep more contrast
  than the ones still coming, instead of both being `#60FFFFFF` and distinguishable only
  by their position on screen.
- **Word-by-word now works in the sheet**, not just the floating card, which was
  backwards: the sheet is where you read along. The sung portion of the active line is
  filled in the accent colour at word boundaries across the wrapped block, so a
  two-row line lights up across its line break. It follows the existing
  **Word by word** switch.
- **The floating card's preview line uses the same rules** — the next thing that is
  *sung*, never a "♪" row.

**Tests:** `ActiveLineTest` 8, full suite **271 passed / 0 failed**. Build 57 / 3.22.0.

## Volume levelling from ReplayGain tags (3.21.0)

The last item on the list, and the one that needed the smallest amount of new code and
the largest amount of restraint.

The app now reads `REPLAYGAIN_TRACK_GAIN` / `REPLAYGAIN_ALBUM_GAIN` — the values
ReplayGain, mp3gain, foobar2000, Quod Libet and Picard have been writing into files since
2001 — and uses them to play the library at a consistent level. Off by default: a player
that quietly changes how your music sounds is the thing people complain about.

**What it does not do: analyse audio.** Computing ReplayGain means decoding the file,
running the equal-loudness filter, RMS over 50 ms windows and a histogram curve — seconds
per song, over an entire library, before it does anything at all. Reading the tags a
tagger already wrote is a 256 KB read per file, needs no dependency, and gives exactly the
same number. A song with no tags plays exactly as mastered, which is what the app did
before this existed.

### The details that decide whether it sounds right
- **Track vs. album mode.** Track mode makes every song equally loud, which flattens a
  quiet piano interlude into the chorus after it. Album mode moves a whole album together
  so that contrast survives — that is the mode people who care about this use. Track gain
  still wins in track mode and album gain wins in album mode, with the other as fallback,
  because a file tagged only with an album gain is common.
- **Clamped to −18 … +12 dB.** A tag asking for +40 dB clips the output into distortion;
  one asking for −40 dB silences the song. Both are corrupt data far more often than real
  mastering, so the reading is clamped, not obeyed.
- **A broken tag is null, not zero.** Zero means "leave this song alone". A tag reading
  `-inf`, `nan` or `loud` must not be read as an instruction to not change anything, or
  worse as a real number — so the parser returns null and the song plays untouched.
- **Localised decimals parse.** `-1,5 dB` from a tagger running in a comma-decimal locale
  is a real thing, and it used to be the difference between "this works" and "this does
  nothing" on a German or French machine.
- **Loudness-only files are converted.** ReplayGain 2.0 tools often write only
  `REPLAYGAIN_TRACK_LOUDNESS` (BS.1770 LUFS). The gain is one subtraction from the −18 LUFS
  target, so those files level too.
- **The gain is its own multiplier.** It sits beside volume, ducking and the sleep fade
  rather than being written into the volume value — otherwise the volume slider would move
  by itself between songs, and turning levelling off would leave the last song's offset
  behind.
- **Both sides of a crossfade are levelled.** The outgoing and incoming players are two
  different files; levelling only the one the queue points at would make the hand-over
  louder in one half than the other, which is the exact problem it exists to fix.

`Song info` shows the readings the file carries, but only when it carries them — a row of
`[unknown]` under every untagged song reads as a fault rather than as "this file has none".

**Where it lives:** `media/ReplayGain.kt` (parsing, picking, dB maths — Android-free),
`media/ReplayGainIndex.kt` (the background pass and the per-URI / per-album cache),
`PlayerController.levelFactor`, Settings → **Volume levelling**.

**Tests:** `ReplayGainTest` 15, full suite **263 passed / 0 failed**.

## Crossfade: two songs, one hand-over (3.20.0)

The app has had a **DJ filter sweep** — the last seven seconds high-passed away so the
next track drops in clean — but never two songs playing at the same time. That is what
a crossfade is, and it is the one item on the list the app was genuinely missing rather
than doing badly.

### Two modes, because they are different things
- **Overlap** — a real crossfade. The next song starts *early*, on top of the last few
  seconds of the current one, both fading across a configurable 3–20 s. The current
  song is never shortened: its remaining time is the bed the next one is laid on.
- **Join** — the current song is cut `n` seconds early and the next starts immediately,
  with a ~90 ms fade on the way out so there is no click. One decoder, no overlap.
- **Off** — songs end, then the next starts, as before.

### What had to be built
`PlayerController` owned **one** `MediaPlayer`, and a crossfade needs two. So:

- A **preload**: with overlap on, the next track is opened and prepared (silent,
  paused) as soon as a track settles, because the hand-over has to start on a tick and
  a file open on that tick drops the first beat.
- A **promotion path** at the end of the fade: the incoming player becomes the current
  one, gets a completion listener (a preloaded player deliberately has none), inherits
  the audio session and re-applies speed; the outgoing one is faded to zero and only
  then released, since releasing at volume is an audible click.
- **Cancellation everywhere it matters**: pause, stop, release, next, previous, skip,
  jumpTo, seek and a queue change all end a fade cleanly — and restore the outgoing
  song to full volume rather than leaving it stuck at whatever the fade reached.

### The rules, and why they are in one place
All the timing lives in `player/Crossfade.kt`, free of Android:

- **Equal-power gains**, not linear. Two correlated signals at 50 % do not sum to the
  same loudness, so a linear crossfade has an audible dip in the middle; `cos`/`sin`
  keeps the mix level. The test asserts both curves are 0.7071 at the midpoint.
- **A song shorter than the transition is left alone.** Fading a four-second track from
  its first second sounds like a fault, not a mix.
- **The incoming song always starts at 0**, ignoring resume points: starting the next
  track forty seconds in, where it was left last week, would delete the first verse of
  the fade.

**One transition at a time.** The DJ sweep and the crossfade cannot both run — sweeping
the bass out of a song that is already handing over is the "two effects fighting"
sound. The DJ sweep takes priority: switching it on turns the crossfade off, and
switching a crossfade mode on turns the sweep off, both stated in the Settings copy.
`PlaybackService` also checks at runtime, so a stale preference pair cannot fire both.

`CrossfadeTest` adds 16 tests: window timing, the short-track rule, equal-power curves
and their monotonicity, zero-length guards, and the start-at-zero rule.

## Most played by period, and your listening as CSV (3.19.0)

"Most played" was one lifetime number per song. A track played twelve times in 2019
outranked whatever is on repeat this week, and it always would: the counter had no
dates in it, so the *when* was gone the moment it was written.

### The dated log
`stats/PlayLog.kt` records each play against a **day**, not a timestamp:

```
20798:content://media/external/audio/media/1234:2
20798:content://media/external/audio/media/999:1
20801:content://media/external/audio/media/1234:3
```

`epochDay:uri:count`, pruned to a rolling five years on every write. A day is the
finest granularity any period needs, a song played eleven times in an evening costs
one line that grows a digit rather than eleven lines, and a library of a few hundred
songs stays well inside a `SharedPreferences` value. Malformed lines are skipped,
never fatal, and a clock that jumps into the future does not leave a play dated
tomorrow sitting in the log.

### Four periods
The **Most played** chip now opens a period switcher instead of a pre-sorted list:

- **Past week** — seven days, today included
- **Past 12 months** — a rolling 365
- **This year** — 1 January of the calendar year, not 365 days back
- **Past 5 years** — the whole log

Each is a separate ranking, with its own totals. A period with no plays says so; it
does not quietly fall back to all-time, because an empty week is a true answer.
`Recap` and the "Your listening" screen keep using the lifetime counter — they are
about the whole relationship with the library, not a window.

### CSV export
Three tables, because they answer three questions and a spreadsheet user wants them
apart rather than glued into one wide sheet:

| file | rows |
|---|---|
| `lyrics-sync-songs-YYYY-MM-DD.csv` | one per song, a column per period, plus total |
| `lyrics-sync-artists-YYYY-MM-DD.csv` | the same summed per artist |
| `lyrics-sync-history-YYYY-MM-DD.csv` | the raw log: day, year, title, artist, plays |

Escaping is real RFC 4180 — a title with a comma or a quote is quoted and its quotes
doubled, and a newline inside a field is flattened so it cannot split a row. A broken
CSV is silent: the file opens, the columns are just wrong afterwards.

Files are written to the app's own `exports/` folder and handed to the share sheet,
because writing into shared Downloads needs a `MediaStore` permission conversation
and then the user cannot find the file. **Settings → Listening data** has the switch
for a weekly automatic copy (written on launch once the interval has passed — no
WorkManager, no background wake-up) and an "Export now" row.

`PlayLogTest` (19) and `ListeningCsvTest` (11) cover the boundaries a statistic lives
or dies by: the first and last day of a window, the first of January, leap days,
pruning, the entry cap, and every escaping case.

## Multi artists and real genres (3.18.0)

A tag is one string, but it often means several names. `Drake feat. Rihanna` filed a
song under an artist called literally that; `Rock; Alternative` was one genre; and the
Genres tab had no genres at all — it guessed from album, folder and song names, so a
file that happened to live in `Music/Rock/` was "Rock" whatever its tags said.

**Splitting (`media/TagSplit.kt`).** One file, several artist pages. The rules are
pure text, and most of the design is about *not* splitting:

| field | default | why |
|---|---|---|
| `A; B` | splits | unambiguous |
| `A feat. B` | splits | unambiguous |
| `A & B` | **stays whole** | `Simon & Garfunkel` is one artist |
| `A, B` | **stays whole** | `Tyler, The Creator` |
| `A/B` | **stays whole** | `AC/DC` |

Every separator can be turned on in **Settings → Tags**, and the sheet shows what each
one would do to a real example before you enable it. Even when a separator is on, the
false positives stay out: a comma does not split before an article (`Tyler, The
Creator`) or when a piece contains `&` (`Earth, Wind & Fire`), and a slash does not
split acronyms (`AC/DC`, `R&B`). Duplicates collapse case- and accent-insensitively,
so `Drake; drake` is one artist.

The Artists tab builds one row per *name*, so a featured artist gets their own page and
the song appears under both. Turning splitting off restores the old single field
everywhere at once.

**Real genres (`media/TagIndex.kt`).** After the library loads, a low-priority pass
reads `TCON` (ID3v2, through the reader that already existed for Song info) or
`genre=` (Vorbis/FLAC) out of each file and stores it by URI. The Genres tab then groups
by the tag, and a song can be in several genres. Only songs whose file carries no genre
fall back to the old name-guessing, and the header says which case you are looking at
(`12 songs with a genre tag in the file` vs `No genre tags in your files yet — these
names are inferred from folders`) instead of presenting a guess as a tag.

ID3's numeric genre codes (`(17)`, `17`, `RX`, `CR`) are resolved through the standard
genre table on the way in, so a file tagged with a number shows `Rock`, not `17`.

`TagSplitTest` adds 24 tests, mostly negative cases: everything above that must not
split. Full suite **202 passed / 0 failed**.

## Swipe the cover to change songs (3.17.0)

Swipe **up on the album cover** for the next song, **down** for the previous one.

The gesture is on the artwork, not the page, and that is the whole design decision.
Now Playing already owns a downward drag — it closes the sheet — and the lyric sheet
owns vertical scrolling. A third vertical gesture anywhere on the page would be a
guess at what the finger meant. The sleeve is empty of vertical gestures, so there it
is unambiguous.

Two things had to be built rather than wired:

- **`ui/CoverSwipeLayout`** — a `FrameLayout` around the cover. An `OnTouchListener`
  on the image is not enough, because the `ScrollView` above can claim the same
  vertical drag and because a listener only sees events no child consumed. This
  claims the drag in `onInterceptTouchEvent` (a parent is *offered* the gesture
  first), only after the touch slop and only when the movement is clearly vertical,
  and then asks the `ScrollView` to stop intercepting so one gesture is never split
  between "the page scrolled a bit" and "the song changed". Taps and long-presses on
  the cover still reach the image, because nothing is claimed until the finger moves.
- **`DragLayout.excludeStart`** — Now Playing's close-drag is higher in the tree, so
  it would win a downward swipe on the cover every time. It now asks, once on the
  press, whether the gesture started on the cover, and stands down if so.

**The gesture is proportional, not per-swipe** (`ui/SwipePicker`). Travel is divided
by the cover's own height and every whole cover crossed is one song, rounded to
nearest — so a flick that goes nowhere changes nothing and a long deliberate drag can
skip three. The jump then goes through `Queue.destination(steps)`, which walks the
same order `nextIndex()`/`previousIndex()` do: shuffle and repeat-queue behave
identically, the songs in between are never started, and pulling past the end of a
non-looping queue lands on the last reachable song instead of doing nothing.

While the finger is down the cover lifts with the drag — one cover of travel moves it
one cover, then damping takes over — fades slightly, and a small pill on the sleeve
names the song it is pointing at (`↑ Title`, or `×3 · Title` for a long drag). Release
sends the cover off the way the finger was going and the new one settles back in.

A swipe down means "the song before this one" — it does **not** inherit the transport
button's "restart if past 3 seconds" rule, which would make the gesture do something
different depending on where in the song you are.

Covered by `SwipePickerTest` (11 tests) and `QueueJumpTest` (14 tests): thresholds,
multi-song drags, clamping at both ends of the queue, repeat wrapping, `peek()`
never moving the marker, and a jump landing exactly where walking step by step does.

## A flat lyric sheet, and lyrics that fill themselves in (3.16.0)

Two changes, both about the same complaint: the lyric screen was putting on a
performance instead of showing the words, and it only ever fetched lyrics for the song
you happened to be playing.

### The sheet is plain now

The old full-screen viewer was a piece of theatre. Rows sprang up in scale as they
became active, each one faded with its distance from the middle of the screen, a mood
engine tinted the active line and breathed a glow behind it, the blurred artwork
cross-faded underneath, and a pulsing capsule counted down to the first line. It read
as a demo of an animation, not as lyrics.

`SpotifyLyricsView.plainStyle` keeps everything that makes the sheet *work* — the
timing, the scroll, tap-a-line-to-seek, long-press selection, the per-song lyric
offset, the remembered playhead — and removes everything that decorates it:

- **No scaling.** Every row is drawn at the same size; the active line is not 5.5 %
  larger.
- **No distance fade.** Rows do not dim toward the edges of the screen.
- **A flat background.** Solid surface colour, no blurred cover, no palette blooms.
  The `MoodBackdrop`, its badge and its legend are not attached at all.
- **One accent.** The active line is the accent colour; the rest is one grey.
- **No cues.** The "♪ Lyrics start in 0:07" capsule and the pulsing instrumental dots
  are not drawn. A blank line is a gap, as it is on paper.

It is a switch, not a hard-coded change: **Lyrics sheet → Plain lyrics**, also in
Settings. Turn it off and the animated sheet is exactly as it was — the mood engine
setting is untouched, so nothing is lost by trying it.

### Lyrics fill themselves in

Before this, lyrics arrived one song at a time: play a song with no `.lrc`, and *that*
song gets looked up. The other six hundred waited to be played. `lrc/LyricAutoFill.kt`
runs the same lookups for the whole library, quietly, a few seconds after the library
loads.

What it will not do:

- **Touch a song that already has lyrics.** A sibling `.lrc`, a saved copy in the app
  store or bundled demo lyrics all count, and are checked *before* a request is made.
- **Hammer the API.** One worker, 1.2 s between songs, at most 60 per pass, and a new
  pass never starts on top of a running one.
- **Retry a miss on every launch.** A failed lookup is remembered for three days —
  a local file LRCLIB has never heard of would otherwise be re-requested forever.
- **Save junk.** A result needs at least two timed lines to be kept, the same bar the
  rest of the app uses for "this actually scrolls".
- **Show itself.** No notification, no dialog. A pass that changed something ends with
  one toast naming the count; a pass that found nothing says nothing.

Filled lyrics are saved under the same store id the sheet and the floating card read,
so a song opens with lyrics and nothing else has to know they were fetched in the
background. **More → Add missing lyrics** opens a sheet with live progress and a Stop
that is honoured after the current song; Settings has the switch and a "last fill"
line. It follows the existing **Online lyrics** opt-in — the fill *is* an online
lookup, so it never runs behind someone who turned the network off.

The rules live in `lrc/LyricsCoverage.kt`, framework-free and covered by
`LyricsCoverageTest` (16 tests): candidate selection, the failure memory window,
"worth saving", and the exact summary wording.

## Import and export real playlists (3.15.0)

The Playlists screen had an **"Import playlist"** button whose entire behaviour was a
toast: *"Copy an .m3u file into Music/Playlists"*. Nothing in the app read that folder,
and no code anywhere parsed an `.m3u`. The button explained a feature that did not exist.

Now it opens the file picker and imports the file, and **Export** writes one back.

Reading is forgiving in the specific ways real playlists are broken (`media/M3u.kt`):

- **`#EXTM3U`, `#EXTINF` and every other `#` line** are directives, never filenames —
  including `#EXT-X-…` lines that arrive from HLS streams.
- **A UTF-8 BOM** is stripped. Otherwise `#EXTM3U` looks like a filename that does not
  exist and the first entry is lost.
- **CRLF** and **Windows `\` separators** are normalised, because half the `.m3u` files
  in the world were written on a PC.
- **Relative paths** resolve against the playlist's own folder, so a folder of music
  plus its playlist stays portable.
- **`#EXTINF` hints are used as a fallback match.** A playlist copied from another
  machine has paths that mean nothing here — `/Users/someone/Music/01.mp3` — but the
  artist and title in the hint still find the song. Exact path first, then file name,
  then the hint.
- **Unmatched entries are counted, not dropped silently**: the toast says
  *"Imported "Name" · 12 songs (3 not found)"*.

A dash inside a title does not split the hint twice (`Artist - Song - Live` keeps
`Song - Live` as the title), an `#EXTINF` applies to exactly one file line, and an
existing playlist with the same name is never overwritten — the import becomes
`Name (2)`.

Export writes extended M3U: absolute paths, and an `#EXTINF` line carrying artist and
title so the file is still legible as text.

## Find the songs you have twice (3.14.1)

Nothing in the app looked for duplicates. A library scanned from two folders — `Music/`
and a backup, or an album that was re-ripped — played doubles, and the only way to
notice was spotting the same title while scrolling.

**More → Duplicate songs** lists every song stored more than once, with each copy's
folder, bitrate and size, the keeper marked, and one button at the bottom naming how
many files it will delete. Nothing is removed without a confirmation that repeats the
count.

Matching (`media/Duplicates.kt`) is **conservative**, because a false positive offers to
delete a song you only have one of. Copies must agree on all of:

- **title**, after stripping case, punctuation and bracketed qualifiers — the
  `(Remastered 2011)` suffix is exactly what makes a re-rip a duplicate;
- **artist** — the same title by two artists is a cover, not a copy;
- **length**, within 2 seconds — a VBR re-encode shifts the reported duration slightly,
  while a live version is minutes away and stays separate.

The keeper is the highest-bitrate copy, then the longest, then the largest file, then a
tie-break on the URI. Two bugs in this came out of the tests: an apostrophe was
normalised to a space so `Don't Stop Me Now` would never have matched `dont stop me
now`, and without the URI tie-break two identical files compared equal and *which copy
gets kept* depended on the order the library was read.

Deletion reports what actually happened — files on a read-only card are counted and
said out loud rather than silently skipped.

## Playlists you can actually edit (3.14.0)

A playlist could be created, added to one song at a time, and deleted. Nothing else.
There was no way to **remove** a song from one, reorder it, or rename it —
`Prefs.playlistTracks` was read in five places and written in two: "add this one song"
and "replace the entire list". A playlist was either right the first time or it had to
be thrown away and rebuilt.

**Long-press a playlist to edit it** (or Playlists → ⋯ → Edit playlist):

- **`✕` removes a song**, and leaves an **Undo** strip for four seconds. The remove
  glyph sits where the song menu used to, and a mis-tap there is the classic way to
  lose something in these apps. Undo restores the *whole previous order*, not the song
  appended at the end.
- **Long-press a row to drag it**, using the same gesture machinery as the queue.
- **Rename** from the pencil in the header, refusing empty names and duplicates. The
  tracks move with the name — it copies then deletes rather than leaving the songs
  orphaned under the old key.
- **Every edit saves immediately.** There is no Save button to forget, and no state to
  lose by backing out.

The edge cases are pure functions (`player/PlaylistEdit.kt`): removing the last song
returns an empty list rather than "no change" — otherwise the removal would never be
saved — a drag that lands where it started returns nothing so the list is not rewritten
for an accidental long-press, and a reorder is asserted to be a permutation, so no
entry can be dropped.

## Resume each song where you left it (3.13.1)

The app remembered the last queue and the track you were on, so reopening started the
right *song* — at zero. A forty-track album, or anything long, had to be found again
by hand every time.

Now a position is kept per track and restored when it loads.

The rules are pure (`player/ResumePoints.kt`) and tested, because "resume" is only
helpful if it is right:

- **Under 10 seconds is the start.** You have not resumed anything at 6 s; starting
  partway through the intro is worse than starting at zero.
- **Within 5 seconds of the end is finished.** A song that resolves the instant it
  opens is not a resume. This boundary was off by one at first — the guard used `>`
  so exactly `duration − 5 s` slipped through — and a test caught it.
- **Unknown duration keeps the position.** If the length has not arrived yet, throwing
  the position away would lose it for every track whose metadata is slow, so it is
  kept.
- **400 tracks, most recent first**, in one prefs string of `uri|ms` lines.

Tapping a row still means *play this song*, so library taps, search results, queue
jumps and "Play now" all clear the saved position first — resume applies to restoring
a session, not to deliberate choices. Rows with a saved position show a small
**"▸ 2:31"** under the duration, so starting mid-song is never a surprise.

`Settings → Resume` has the toggle and a "Forget resume points" action.

## Drag the queue into the order you want (3.13.0)

The queue could be played, removed from, shuffled and saved — but not reordered. If
you wanted song 9 next, the only way was to delete everything around it.

**Long-press a row to lift it, then drag.** Rows swap under your finger. The lifted
row goes translucent with a shadow so it reads as picked up, and the list does not
scroll while you carry it.

Two things made this more than a swipe handler:

- **`Queue.moveTo` does not move anything.** Despite the name it is "jump to index" —
  it was already used by next/previous. A real `reorder(from, to)` was added, and it
  returns the **new index of the playing track**, because dragging a row across the
  current one renumbers it. Get that wrong and the "now playing" arrow points at the
  wrong song, which is worse than having no drag at all.
- **Playback is not interrupted.** Reordering changes what comes *next*; reloading the
  current track to reflect a moved row would restart the song you are listening to.

The drag is previewed in the adapter and committed once, on release, so the controller
is not rebuilt on every pixel of movement.

## The sleep timer fades instead of cutting (3.12.1)

The sleep timer called `pause()` and nothing else. Playback stopped mid-word, and
you woke up never having heard the end of whatever was playing.

Now expiring starts a **12-second fade** and pauses at the bottom of it. There is no
label on screen and no button to press — it simply stops the way a song ends.

- The fade **multiplies the player's own output gain** rather than calling
  `setVolume`, so it layers underneath ducking and your volume setting instead of
  overwriting them. Clearing the timer restores the level, so a cancelled fade never
  leaves the player quiet.
- When the lyric sheet is open it **ends on a line boundary**, within a ±3.5 s
  window. That window is clamped on purpose: the aim is a graceful ending, not a
  later bedtime.
- **Song-count timers fade too** — the fade starts during the last song rather than
  after it.
- The curve is a cube root, which sounds like settling. A `1 - p²` curve was written
  first and measured at **0.75 volume halfway through** — six seconds left and still
  three quarters loud. The test caught it; the curve now reaches ~0.16 at halfway.
- The sheet shows "Fading out…" while it runs instead of freezing at "in 0 min".

`Settings → Sleep timer → Fade out before stopping` turns it off, read at expire time
so the switch applies to the next timer rather than the next launch.

## Search by the words you remember (3.12.0)

Search used to match a song's **title, artist, album and folder** — everything
except the words of the song. That is the one thing this app is named after, and it
was unreachable: if you remember *"and the walls kept tumbling down"* and not the
title, there was nothing to type.

The search box now takes a lyric line. Type words; if they are in a song's local
lyrics, that song appears.

- **It reads only files already on the device** — a `.lrc` beside the audio, or the
  copy in the app's own store. Nothing is fetched, so the search box does not become
  network traffic.
- **The matched line is the subtitle** of each result, italicised, so you can see
  *why* a song is there, and long lines are cut around the match rather than before
  it.
- **Tapping a result plays it and opens the lyric sheet at that exact line**, with a
  ring briefly drawn around the row so the jump explains itself.
- **Both kinds of result can appear.** Title matches stay on top; a strip under them
  offers "3 more songs contain …" and switches to the lyric results. When only the
  lyrics match, the strip is a label rather than a button, because there is nothing
  to switch to.

Matching (`lrc/LyricSearch.kt`) is pure Kotlin with no Android in it, so the rules
are unit-tested rather than eyeballed:

- case, punctuation **and accents** are folded, so `cafe` finds `café`;
- apostrophes join words, so `dont stop` finds `Don't stop`;
- a line matches if it contains the query, or contains every query word in order
  with only a short gap between them — which is how `walls tumbling` finds
  `the walls kept tumbling`;
- the query must be at least **four** letters: three was tested and returned nearly
  every song in the library, which reads as a broken search rather than a broad one;
- one hit per song, so a repeated chorus does not fill the list with the same track.

`LyricIndex` reads the files on a background thread and caches them; the first search
pays for the disk read, later ones are instant. Nothing is scanned until you search.

## Volume reads as volume, and Info is back (3.11.7)

Two things went wrong in the 3.11.4 tidy-up, and both were my fault.

**The volume glyph was a home-made slider, and it was drawn wrong.** Two concentric
circles with no `fillType` — in a vector path the default is `nonZero`, so the inner
circle did not cut a hole, it filled over the outer one. The icon was a solid blob
with a line through it. It is the standard speaker-with-waves again, which is the
glyph every phone uses for this and needs no explaining.

**Taking Info out was a mistake.** Collapsing it into the options menu made the row
tidy and made the app worse: song info is the thing people press on a now-playing
screen, and it should not be two taps deep. The row is now five single-purpose
buttons — **queue · volume · info · equalizer · options** — and the header's own
three-dot button, which opened the same menu as the row's, is gone. One action
glyph per screen is the rule that actually keeps a row clean; the earlier problem was
two *menu* glyphs, not four buttons.

So the row is back to five, and this time every one of them means one thing.

## The mood badge stops drawing over the header (3.11.6)

"Mood detected" was added to the root `FrameLayout` of Now Playing at
`TOP|CENTER_HORIZONTAL` with a 26 dp top margin. That is the same band the header
uses — the centred "Playing from / Songs" block — so the two wrote on top of each
other, and the longer the origin name the worse the overlap.

The badge is no longer an overlay. It is a row of the scrolling column, between the
header and the artwork, right-aligned: the rows above and below lay themselves out
around it, so it cannot collide with anything no matter how long either string is.
The cover's top margin drops from 16 dp to 10 dp, so the badge occupies the gap
rather than adding one.

The lyric sheet had the identical bug in a different place: its badge floated at
`top|end` with a 76 dp margin, landing on the first lyric line and, once the mood
legend grew, on the header text too. It is a row of that column now as well.

## Swipe gestures that actually work (3.11.5)

The mini player could not be swiped and Now Playing could not be dragged away —
both had the same underlying bug, and both are fixed by one new container,
`ui/DragLayout.kt`.

**An `OnTouchListener` on a parent cannot see drags that start on its children.**
The mini player card's swipe-up was attached with `setOnTouchListener`. Android only
consults that listener when **no child consumed the press**, and every child of that
card — artwork, title block, play, lyrics, next — is clickable. So the gesture worked
only if you happened to start it on the card's 8 dp of padding, and everywhere else
it was swallowed and the bar felt stuck. A parent can only steal a gesture in
`onInterceptTouchEvent`, which is what `DragLayout` does.

`DragLayout` claims a press only after the touch slop, only when the movement is
vertically dominant (1.3×), and only in the direction its owner allows. Children get
a cancel when it takes over, so no button is left pressed.

**Now Playing gained the gesture it never had.** It could be opened by swiping the
mini player up, but the only way back was the small chevron in the corner. Drag the
sheet down and it follows your finger and dims; past 110 dp it closes with the same
downward transition it was opened with, short of that it springs back. The drag is
only claimed when the page is already scrolled to the top, so normal scrolling is
untouched.

**The More menu can scroll.** It is the longest menu in the app — nine rows — and it
is anchored under a button near the top of the screen. On a short screen the last
entries ran off the bottom with no way to reach them. Its panel now lives in a
`ScrollView` capped to the room actually left below the anchor.

## The Now Playing action row, cleaned up (3.11.4)

The row of small buttons under the artwork read as messy, and it was right: it had
**five** buttons and a spacer, and *two of them opened a menu* — a round "info" glyph
and a vertical-dots glyph, each wired to a slightly different sheet. Two different
glyphs for one job is the mess; the spacer then pushed the rest to the edges so the
icons sat in two clumps with a hole in the middle.

Now it is **four buttons of equal weight**, each taking an equal share of the width:
**Queue · Volume · Equalizer · ⋮**. There is no spacer, so the row is balanced rather
than edge-aligned.

- **Info and More are one button.** Its menu opens with *Song info*, then *Add to
  queue*, then *More actions* (sleep timer, tags, playlist, delete…) — the three
  things the two old buttons and the separate `+` used to offer, in one place.
- **The volume button got its own glyph.** It was drawing a cropped **volume-up
  speaker**: the path started at `x=7` instead of `x=3`, so it was 14 units wide
  beside neighbours of 16–20, and it was centred at **14, not 12** — two density-
  independent pixels right of every other icon in the row. That single misalignment
  is most of why the row looked wrong. It is now the standard speaker path
  (`x 3..21`, centred exactly on `12,12`), and the button in the row uses a
  **slider** glyph instead, so it no longer repeats a speaker that sits next to a
  transport row and reads like "mute".

Every icon in the row was re-measured against its 24-unit viewport: the five that
remain are all centred on `12,12`.

## The volume control, rebuilt (3.11.3)

It used to be an `AlertDialog` with a stock `SeekBar` dropped inside it — a blue-grey
system widget in a black box, with no sense of how loud "73" was.

Now it is a glass card with a **vertical column that fills from the bottom**
(`ui/VolumeSheet.kt`), so the amount of colour *is* the amount of volume:

- The fill rises with a vertical gradient into the accent colour and carries a thin
  white cap at the current level, which glows while your finger is on the column.
- **The read-out counts** rather than snapping, and turns grey at silence.
- **A mute button turns the column** to zero and back, with an overshoot and the
  level animated — not a jump.
- **Dragging anywhere on the column works**; you never have to find a thumb. A tick
  is felt every 5%.
- On release the fill **springs a hair past** where you left it and settles, so the
  value reads as having clicked into place.
- Pips at 25 / 50 / 75% make the level legible at a glance.
- The card scales up out of nothing and the column fills from zero on open, so the
  control demonstrates its own level before you touch it.

Player volume is separate from the phone's own volume, and the caption on the card
says so — that distinction is not obvious and was worth stating.

## Crash fixes and a real share sheet (3.11.2)

**Tapping a setting closed the app.** `ui/SectionStickyHeader` — added with the
sticky section labels — declared only a `(Context)` constructor. Android's XML
inflater needs `(Context, AttributeSet)`, so `activity_settings.xml` threw
`InflateException` the moment the screen was opened. It now has the standard
`@JvmOverloads` constructor. Every custom view declared in a layout was audited for
this; it was the only one missing it.

**The centre "Play" slot in the bottom bar did nothing.** `wireTabs()` looped over
every tab except `Tab.NOW`, so that slot never got a click listener. All ten are
wired now and `onNav()` decides what each means.

**Sharing is now text, image or PDF** (`recap/RecapShare.kt`):

- A sheet rises from the bottom with the three formats as tiles; the tiles cascade in
  60 ms apart after the sheet lands. It replaces a bare "text only" chooser.
- **Image** renders the recap into a 1080×1080 card (`renderCard`) — the numbers, the
  top three with bars, the quoted favourite line — rather than a screenshot, so no
  status bar or scroll position comes along.
- **PDF** wraps the same card in a hand-written one-page PDF (`recap/PdfPage.kt`):
  catalog, pages, page, content stream and a Flate-compressed **RGB** image (PDF has
  no alpha channel — feeding it RGBA draws garbage), with byte-exact xref offsets.
  No library, because this build has no Maven access.
- The share button now uses a proper share glyph instead of the lyrics icon, and pops
  under the finger.
- `QuoteFileProvider.getType()` used to return `"image/png"` for **every** URI. It
  now derives the type from the file name, so a shared PDF is announced as
  `application/pdf` — before this, receivers were told a PDF was an image and some
  refused it.

## Your listening (the recap)

Menu → **Your listening**. A page built entirely from what the app already recorded
— play counts, the recently-played list, and each song's replay heatmap — because
those three things were being collected and never shown back.

- **Headline**: total plays, with the number rolling up from zero over 900 ms rather
  than appearing.
- **Most played artist**, summed across *all* their songs rather than the single
  biggest track, plus what share of the library has ever been played.
- **Most played**: the top five with hand-drawn bars (`BarView`) that grow from their
  baseline on an overshoot, each 90 ms after the previous one.
- **The line you replay**: the hottest 1% slice of the song you go back to most,
  resolved to the actual lyric line playing at that moment. This is why it reads the
  saved lyrics — a real line, never a placeholder.
- **It refuses to fake anything.** Under 10 plays it says "not much to recap yet" and
  tells you how many more instead of drawing empty charts. Plays of deleted files
  count in the total (they happened) but cannot be named, so they stay out of the
  lists. A song with no heat data has no "replay" card at all.
- **Share as text** (`RecapText`), not an image: text survives every messaging app and
  cannot drift out of sync with the screen the way a second layout would.
- Motion: cards cascade in 70 ms apart like a receipt printing, and the whole thing
  re-renders if you play something and come back.

The ranking maths lives in `recap/RecapRanking.kt` with no Android types at all, so it
is covered by `app/src/test/.../RecapTest.kt` — totals, artist sums, "most replayed is
not most played", blank-artist handling and the empty-library divide-by-zero case.

## Lyrics for the next song, before you press next

A lyric lookup is a network round trip, and it always used to happen at the worst
moment: the instant the track changed, while you were looking at the sheet.

- **`lrc/LyricPrefetcher.kt`** looks a few songs ahead (`Queue.upcoming`, which
  respects shuffle and repeat and stops rather than wrapping a non-looping queue) and
  warms the first one that has **nothing at all** — no sibling `.lrc`, no saved copy,
  no bundled demo text. Songs that already have lyrics are never fetched.
- **It writes into the normal `LyricsStore`**, under the same `track-<hash>` id the
  sheet and the floating card already read. A prefetched song is indistinguishable
  from one fetched live, so there is no second cache to keep in sync and no new code
  path to go stale.
- **It follows the existing `onlineLyrics` setting.** If you turned online lookup off,
  nothing uses the network in the background either.
- **One daemon thread, one job at a time**, and a new request replaces the queued one —
  skipping through eight tracks does not launch eight lookups.
- **Failures are remembered for 10 minutes** (`FAILURE_BACKOFF_MS`). A local file
  LRCLIB has never heard of would otherwise be re-attempted on every render, forever.
- Wired into both surfaces: the lyrics sheet's track change and the floating card's
  ticker, since the card is often the only thing running with the app in the
  background.

## Lyrics that remember their own timing

A global nudge fixes one song and breaks the next. Every song whose timing is off
is now corrected once and stays corrected.

- **Per-song offset, stored by URI** (`Prefs.lyricOffset` / `setLyricOffset`), clamped
  to ±30 s. Positive means *the lyrics appear later* than the file says.
- **The ± buttons correct the lyrics, not the audio.** They used to `seek()` the
  player, which moved the music under a sheet that stayed put — the opposite of what
  "the timing is off" means. They now shift the offset by the lyric nudge step
  (Settings → Lyrics, 10–250 ms), and the button labels say `+50 ms` instead of `+10s`.
  **Long-press either one to clear the correction.**
- **Applied at the clock, not by rewriting lines.** `LyricsActivity` binds
  `syncView.clock = { smooth.advance() + songOffsetMs }`, so the highlight, the scroll
  and the word-by-word fill all move together and survive reloading the same lyrics.
  The value is mirrored into a field, so the per-frame lambda never touches
  SharedPreferences.
- **The floating lyric card uses the same offset**, so the sheet and the popup can
  never disagree.
- **It is always visible, never a mystery.** A corrected song shows
  `· +500 ms` next to its source label, so a deliberately shifted sheet cannot look
  like a bug — and the number itself tells you it is adjustable.

## Making the existing settings true

A small release that added almost nothing to look at, because several controls
already on screen were not connected to anything.

- **The playback notification now asks for permission.** `POST_NOTIFICATIONS` was
  declared in the manifest but never requested at runtime, so on Android 13+ the
  notification — which *is* the lock-screen player — silently never appeared. It is
  asked once (`Prefs.notificationPermissionAsked` remembers), skipped below API 33,
  and a refusal is respected rather than re-prompted.
- **"Pause when headphones are unplugged" works.** The service already received
  `ACTION_AUDIO_BECOMING_NOISY` and called `pause()` unconditionally; the toggle was
  stored and drawn but never read. It is now the thing that decides.
- **"Duck for notifications" works.** The audio-focus handler ducked to 25% on every
  transient focus loss regardless of the setting. It now checks the preference
  first, so the music stays at full level when ducking is off.
- **Playback speed is real.** The Audio category advertised "playback speed" with no
  speed handling anywhere in the app. `PlayerController.setSpeed()` applies
  `PlaybackParams` (pitch preserved) at 0.75× / 1× / 1.25× / 1.5× / 2×, re-applies it
  after every `MediaPlayer` prepare — a new data source drops it — and Settings →
  Audio exposes it. Restored on launch, so a track started from the widget plays at
  the rate you chose.
- **The lyrics sheet holds the screen on.** There was no `FLAG_KEEP_SCREEN_ON`
  anywhere, so the one screen you read without touching the phone was the one that
  dimmed. On by default, switchable in Settings → Playback, and cleared in `onPause`.

## Mini player gestures

The bar at the bottom of the library is now a handle, not just a shortcut.

- **Swipe up to expand.** The card follows your finger at 70% of the drag (a
  rubber-band feel), grows by 2% and dims as it rises, then launches Now Playing
  with a bottom-up transition (`R.anim.slide_up_in`). The threshold is 42 dp with a
  vertical-dominance check (`|dy| > |dx| × 1.4`), so a horizontal flick still
  belongs to whatever is underneath and taps still reach the buttons — a drag only
  counts once it passes the touch slop.
- **Swipe down to dismiss.** Past 34 dp the bar slides out; keep it under and it
  springs back on `OvershootInterpolator(2.4f)`. Dismissal is per-song, not
  permanent: the bar returns on the next track change (or on `onResume`), so it can
  never be lost for good.
- **Coming back matches going out.** When Now Playing was opened by a swipe, leaving
  it plays `R.anim.slide_down_out`, so up-and-down read as one gesture in two
  directions rather than a swipe and an unrelated back press.

## Now Playing motion

- **The related shelf cascades.** It is filled from a MediaStore scan after the
  first frame, so it arrives on its own beat: the heading fades up 8 dp, then each
  cover rises 16 dp and settles with `OvershootInterpolator(1.4f)`, 70 ms after the
  one before it. Left-to-right, like the shelf is being laid out by hand.
- **Cover parallax.** The artwork is drawn 6% larger than its frame and drifts
  against the scroll (`0.16 ×` the scroll distance, clamped so it never exposes the
  frame), easing out of full opacity as it leaves — it reads as sitting *behind* the
  text rather than on the same sheet.
- **The cover can be tilted.** Dragging on the artwork shifts the image inside its
  frame by up to ~3% like a lenticular card, and it springs back on release through
  `OvershootInterpolator(1.6f)` so it settles instead of staying skewed.
- **The seek thumb grows under your finger.** Touching the replay heatmap lifts the
  whole bar 1.5 dp, springs the thumb from 1× to 1.32× and widens its halo; release
  settles it back over 180 ms. (It already grew to 1.25×; this makes the touch
  readable at a glance and matches the lift used elsewhere in the app.)

## Now Playing

Redesigned as a streaming player: one scroll column, a bigger cover, and the
controls grouped the way Spotify lays them out.

- header: collapse chevron · **"Playing from playlist" over the queue name** ·
  overflow. The queue name is now a two-line label instead of an all-caps capsule.
- a **full-width square cover** (was a spinning record with a 1×1 cover), with the
  glass ★ lyric chip on its lower-left corner. Long-press the cover for its
  replace menu; if the track has a memory photo, a long-press opens that instead.
- **title left, actions right**: title / artist / album on the left, ♡ and ＋ on the
  right — the reference's shape, not a centred block with a row of square buttons.
- a plain seek line with `0:13` · `3:44` under it, then one transport row:
  shuffle · previous · **76 dp light play button** · next · repeat.
- one quiet **icon row**: queue · info ⋯ volume · EQ · ⋮
- a **Lyrics preview card**: current line in medium weight, the next three in grey,
  and a white `Show lyrics` capsule. If the song has no lyrics the card offers
  `Add lyrics` instead of going blank. Lines resolve exactly like the sheet
  (sibling `.lrc` → app store → demo), are read off the main thread, and the card
  blanks on a track change so the previous song's words never linger.
- a **related shelf**: up to four covers from the same album, then the same artist,
  titled *More from …*. Tapping one plays it.
- The pinned mini bar is kept for the lyrics sheet but hidden on this screen: it
  duplicated the transport directly above it.

## Music player and lyrics preview

The two screens people actually live in, brought to the streaming-player idiom.

**Player** — cover-led rather than control-led: a square sleeve with real margins,
titles on the left with ♡/＋ beside them, one slim seek line, a five-button
transport, and the album palette washing the background. No stacked shortcut row of
full-width buttons, no dark rounded squares competing with the artwork.

**Lyrics preview** (`ui/LyricsPreview`) — the card under the transport that shows
where you are in the song without leaving the player:

- the sung line is `sans-serif-medium` white, the next three lines grey beneath it;
- it updates on the progress tick but only touches the views when the line
  actually changes, and it keeps its own `Lrc.indexAt` lookup;
- a generation counter drops late background loads, so switching songs quickly can
  never paint the wrong lyrics;
- `Show lyrics` opens the full sheet; with no lyrics it becomes `Add lyrics`.

**Related** — same album first, then the same artist, as cover tiles. Built with
plain views because it is at most four tiles that never scroll horizontally.

## The floating lyric card

`ui/PopupLyricsView` is no longer three lines of static type. It is a small live
canvas, and the card around it is a drawn shell rather than a bitmap panel.

**The words**

- **Word-by-word fill** — the sung part of the line is painted in the accent
  colour, the rest stays white. The split is two clipped draws of the same text, so
  it is exact at any font size, and a soft glint rides the boundary. Driven by the
  line's own elapsed time (this line's start → the next line's start).
- **Light sweep** — a band crosses the line once (≈380 ms) every time a new line
  arrives, so a change reads as the text being written rather than swapped.
- **Rolling window** — the previous line sits above at 20 %, the next below at 40 %,
  both sliding on a critically damped spring; the whole block is centred on its
  real height, so a two-line card and a five-line card both sit right.
- **Emphasis** — the new line grows 4.5 % and settles with a touch of overshoot.

**The card**

- `ui/PopupCardShell` draws the panel: rounded 26 dp corners (a window child cannot
  be rounded by the system, which is why the old rectangular background left four
  hard corners on screen), a vertical glass gradient, and an **aurora border** — a
  gradient that travels around the outline on a 6.2 s loop.
- The panel carries a **radial bloom** in the song's accent colour, so the light
  behind the words swells with the music.
- The accent is taken from **the album cover's palette**, lifted ~42 % so it glows;
  one load per track.
- `ui/PulseDot` is the header's live indicator: it pulses in time with the energy
  and stops when the song pauses.
- A few **dust motes** drift upward behind the words, positioned from fixed seeds so
  they never clump. Nine of them; their motion is a pure function of the clock.

**Where the energy comes from**

The card owns a quiet `MoodEngine` (no listener, just the band energy) attached to
the player's audio session, so the bloom and the dot follow the actual waveform.
Without capture permission, or on a device that refuses a visualizer, a slow
synthetic swell takes over — a still card looks broken, which is what the old one
did between line changes.

Everything is time-integrated from the wall clock, so a dropped frame changes
nothing about speed, and the frame loop stops when nothing is moving.

See-through levels, auto-fade and the long-press cycle are unchanged.

## Keeping the sheet in sync

Three separate things could put the lyric sheet out of step with the music. All
three are fixed; the floating card shared one of them.

**1. The sheet froze on a drag.** `onTick` returned early while the seek bar was
being dragged, and that guard wrapped the lyric update as well as the bar. A drag
that never delivered its stop event — an accidental back gesture, a lost touch —
left the sheet frozen for good. Only the bar is guarded now; the lyrics always
follow the playhead.

**2. It stepped four times a second.** The player reports progress every 250 ms,
and the sheet was drawn only when a tick arrived. `player/PlayheadSmoother`
interpolates between ticks and eases toward each new one: it never runs backwards
while playing, snaps rather than glides on a seek or a pause, and freezes when the
song does. `SpotifyLyricsView.clock` takes it, so a line change lands on the beat
instead of up to 250 ms late. Everything is wall-clock based, so a dropped frame
does not change the speed.

**3. Some sheets could never move at all.** `LyricsSync.prepare` used to return
early — with no estimate at all — when `durationMs` was 0, which is exactly what
the player reports in the first moments after a track change. The sheet then sat
pinned on line 1 while the song played on. Now:

- a duration of 0 is treated as "not known yet", not "no timing possible";
- the sheet and the card **retry once** on the first tick that has a real length;
- a half-stamped file is estimated for its unstamped lines (it used to be skipped
  and left with a partial timeline);
- a sheet where every line carries the *same* timestamp is treated as broken and
  re-estimated, instead of pinning the whole song to one instant.

If a sheet is still untimed and the length never arrives, the card says `untimed`
rather than pretending to follow.

## Spotify-style lyrics

`ui/SpotifyLyricsView` is a measured row list, not a karaoke canvas:

- **Typography** — 30 sp sans-serif; the active line is pure `#FFFFFF` **bold and
  scaled 1.055×**, inactive lines are `#60FFFFFF` at normal weight and dim further
  with distance from the centre. Mood filtering can tint the active line.
- **Spring, not tween** — every row integrates its own position and velocity per
  frame (k = 190, c = 22), so a line grows into place with a slight settle, and the
  colour cross-fade rides the same spring value.
- **Instrumental marks** — an empty line is an instrumental beat, drawn as three
  dots that **fill as the music passes them**, with a slow shimmer on the dot
  currently playing. This is the cue that stops the sheet looking frozen during a
  break. The frame loop stays awake while a dot is lit.
- **"Lyrics start in 0:07"** — while a song runs before its first line and the
  intro is longer than 4 s, a small capsule at the top says so and counts down.
- **Index / auto-scroll / touch** — binary search over `startMs` per tick, a
  critically damped spring (k = 120, c = 24) glides the active row to centre and
  never overshoots, drag or flick takes over instantly, a row tap seeks to its
  start, and 3.2 s after release the sheet springs back to the active line.

The header is now what the reference shows: a chevron-down, the cover, the title
with `Artist · source` under it (with `/N timed` appended only when the timing is
incomplete), and an overflow. The mood legend still lives under those two lines.

The foot of the sheet is a plain **seek line, two clocks, and a five-button
transport** on the background itself — the frosted panel is gone. The timing tools
(`-10s` · Stamp · `+10s`) and Import/Floating moved behind a **Sync** chip, so the
lyric stays the only thing competing for attention.

## Vinyl record

`ui/VinylView` still exists — it is what the floating card and the widget draw —
but Now Playing now shows a plain square sleeve instead of the spinning platter.
The reason is in the reference: a streaming player leads with the artwork, and a
record that occupies the whole cover competes with the palette wash.

## Song info

Info opens a full metadata sheet, not a six-line alert:

- **header** — cover, file name, `Internal storage › Music › Telegram`
- **Tags** — title, album, artist, album-artist, composer, genre, lyricist, track/disc number,
  year, comment, copyright, encoding software, cover and lyric source. Values come from MediaStore
  where it has them and otherwise straight out of the file's **ID3v2 header** (`media/TagReader`).
  Rows the app can rewrite carry a ✎.
- **Audio** — duration, bitrate, sample rate, bits per sample, format, encoding (`MPEG-1 Layer 3`),
  channels, size, MIME type. The MPEG values are read from the first audio frame in the file.
- **Library** — date added, date modified, date last played, play count, full path.
- Sticky **Edit tags** / **Done** bar, values selectable so they can be copied.

The same sheet opens from Now Playing's ⓘ, from a long-press on any song, and from "Song info".

## Lyric sheet

**Long-press a line** starts a quote selection (1–4 lines, tap to add or remove);
a floating bar offers *Clear*, *Share* and *Edit* — see **One-tap lyric stories**.

The sheet is laid out like a streaming lyric screen rather than a debugging tool:

- **header** — chevron-down · cover · title with `Artist · local .lrc` beneath ·
  overflow menu (this is where word-by-word, font size, floating card and the rest
  now live), with the mood legend under the title.
- **the lyric** — full width, the active row bold and bright, the rows above and
  below fading with distance. Instrumental stretches show filling dots.
- **the foot** — a slim seek line, `0:13` · `3:44`, then shuffle · previous ·
  68 dp play · next · repeat, all directly on the artwork wash. A quiet row of
  chips underneath: **Sync**, **Edit**, **Find lyrics**, and **Float**.
- **Sync** folds open the timing tools (`-10s` · **Stamp line** · `+10s`) plus
  Import `.lrc` and Floating. Collapsed by default, because stamping is a task you
  enter on purpose, not a permanent row of buttons on a listening screen.

## Glass menu and motion

The **More** button no longer opens a platform popup (which cannot be translucent and always paints an
opaque rectangle). `ui/GlassMenu` draws a frosted card — translucent gradient, hairline highlight,
24 dp radius, dimmed scrim — anchored under the button, scaling out of it with a slight overshoot and
shrinking away on dismiss. Rows: Equalizer · Sleep timer · Scan library · Album artwork · Import audio ·
Settings · Help and info · Close app. "Help and info" opens a real `HelpActivity` (the old menu had no
help at all).

Every bottom sheet (`Sheets.show`) now rises from the bottom edge over 260 ms with its children
staggered 30 ms apart, and shrinks back down when you tap outside instead of vanishing. Tab swaps fade
and rise; nav tabs, menu rows and icon buttons have springy press feedback.

## Floating card

The card is a flat slate panel (`#F2333740`, 14 dp radius) rather than the earlier glass gradient: the
reference has no stroke and no gradient, so the lyric reads as the only bright thing on screen.

| Part | Behaviour |
|---|---|
| Header (title · artist) | drag to move · tap to open the full lyric sheet · drag **down** to minimise |
| ○ ring, ⋮ | sync-state marker and the overflow menu |
| Lyric | bold, left-aligned, near-white; type steps 25 → 37 sp as the card grows, block vertically centred |
| Lyric | three lines: past at 20 %, current crisp white, next at 40 % — rolls upward on each line change |
| `A` (bottom-left) | step Small / Normal / Large with a confirmation toast |
| ⬍ (bottom-centre) | drag up/down to resize freely, tap to tween between the short and tall shapes |
| `+` (bottom-right) | look the lyrics up again |
| grey `×` bubble | floats below the card's left corner, closes with shrink-and-fade |

The window reserves 68 dp below the card for the bubble, so the card can never be dragged to a height
that pushes the `×` off screen — height changes also clamp `y` so the bubble stays reachable.

## Filters, not pills

The song list used to open with a **grid of seven pills** — Shuffle all, Recently
added, A → Z, Most played, Recently played, Favorites, Lyrics — occupying three
rows before the first song, on every single open.

They now live behind a **filter glyph in the header** (`ui/FiltersSheet`):

- the list starts with music: title, subline, then songs;
- one tap opens a bottom card with the same seven choices, the current one tinted
  in the accent, plus **All songs** at the top to clear the filter;
- the glyph only exists on the Songs list. Queue, Albums, Artists, Folders,
  Genres and Playlists hide it, because the header filter never applied to them.

Nothing was dropped: every action the pills offered is in the card, *Lyrics for
this song* included.

## Bottom row

Nine tabs in the reference order, with the middle slot doing what its label says:

| Slot | Tab | Opens |
| --- | --- | --- |
| 1 | Queue | the plays-in-waiting list |
| 2 | **Play** | **Now Playing** — the player itself |
| 3 | Folder | folders |
| 4 | Songs | every song, with the filter pills |
| 5–8 | Albums, Artists, Genres, Playlists | those groupings |
| 9 | Search | search |
| 10 | More | the overflow menu |

The middle slot used to be labelled *Play* and open a song list. It now opens the
player, which is what the icon and the word promise; the full song list moved to
the **Songs** slot beside it, so nothing was lost. `Play` and `Songs` both hand off
to another screen, so neither keeps a selected state.

The **mini player** carries a lyrics button as well as play/pause and next, so the
sheet is one tap away without going through the player. The filter pills on the
Songs list also gained a *Lyrics* entry.

## Play statistics

`Prefs.notePlay()` counts a play once the position passes three seconds, and keeps the last sixty
URIs. That feeds **Most played** (real play counts, no longer "longest song") and **Recently played**,
and skips inflating the list when you flick past songs.

## Glass look and motion

The player is styled around frosted glass rather than flat cards:

- **Wash** — a three-stop vertical gradient built from the cover's dominant colour (`ColorPalette.middle`
  lifts the cover colour toward the background), cross-faded when the track changes.
- **Glass surfaces** — `bg_card`, `bg_sheet`, `bg_popup_card` and the new `bg_glass_pill` are translucent
  gradients with a 1 dp light stroke; artwork is clipped to rounded corners (`clipToOutline`).
- **Lyric pill** — a circular glass button floating on the right edge of the artwork, like the reference
  player; tap for the lyric sheet, long-press to fetch lyrics online. Long-press the cover does the same.
- **Motion** — `Theme.enter()` fades/rises each screen and each tab swap, `Theme.pressable()` gives icon
  buttons a springy press, the mini player slides up when a song starts, and artwork cross-fades with a
  slight zoom on every track change.

## Word-by-word lyrics

The lyric sheet and the floating card can fill each line word by word (`Lyrics → Word by word`, or the
`A` button on the lyric screen). LRC only stores one time per line, so the words of a line are spread
across the gap to the next line — exact boundaries, no accumulated drift (`lrc/WordTiming.kt`), and the
highlight snaps straight to the right word when you seek. Alongside it, the `A` sheet offers three
type sizes and five backgrounds (Artwork wash plus four gradients), stored in `Prefs`.

## Home screen widget

`LyricsWidgetProvider` shows the song, the artist and the line being sung, with previous / play / next.
Tapping the words opens the lyric sheet; tapping the title opens Now Playing. It refreshes every five
seconds from the player listener (a widget cannot animate), and can be pinned from *Edit song info →
Home screen widget…* on Android 8+.

## Themes

Three modes, chosen in **Settings → Interface → Theme**, which opens a picker of
live swatches rather than a list of words — each card paints its own background,
type and accent so you can see the choice before you make it.

| Mode | Background | Cards |
| --- | --- | --- |
| Dark | `#0B0F14` | `#141A22` |
| **Black (AMOLED)** | `#000000` | `#000000`, inputs `#0D0D10` |
| Light | `#F4F5F8` | `#FFFFFF` |

AMOLED mode is genuinely black, not near-black: the layout roots, the window
behind them, the bottom bar and the list all sit on `#000000`.

A theme change now reaches screens that are already open. `applyAndRecreate()`
writes a revision into preferences, every activity registered with
`Theme.watch(this)` repaints itself from the live palette, and then Settings
rebuilds. Previously only the activity you were standing in changed — press back
and the player reappeared in the old colours.

## Settings


A dedicated screen (`SettingsActivity`) instead of a bottom sheet: the sheet squeezed labels into a
narrow column on wide screens. The first page lists categories — **Interface**, **Audio**, **Song
library and tags**, **Lyrics and artwork**, **Playback**, **Advanced** — and each opens its own page of
full-width rows (the magnifier filters as you type).

Toggles write straight to `Prefs` and take effect immediately where possible: artwork source, online
lyrics, floating card, queue restore, skip and nudge steps, Now Playing wash and album line, manual
lyric scrolling. Theme and accent apply on recreate.

## First run

1. Grant **music access** to see your device library (you can decline and still use demo songs and
   imported files).
2. Tap a song to play, or **Shuffle all**. Playback continues in the notification.
3. Open **Lyrics** from Now Playing: a sibling `.lrc` is picked up automatically, otherwise paste the
   lyrics and tap **Stamp line** as each line starts.
4. Long-press any song for play-next, queue, playlists, bookmarks and file info.
5. Covers are found automatically; open *Album artwork…* to fix or clear one.
6. No `.lrc` for a song? Tap **Find lyrics** in the lyric sheet (or the magnifier in the floating card)
   to fetch timed lyrics; tap **Floating lyrics** to keep them on screen over other apps.

## Lyrics file format

```lrc
[ti:Song title]
[ar:Artist]
[00:02.000]First line
[00:07.500]Second line
[00:12.000][00:47.000]Repeated chorus line
```

`[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]` and `[mm:ss:xx]` are accepted; plain text lines are kept as
unstamped drafts so lyrics pasted from a lyrics site work directly. Writes `.lrc` next to the audio
file when the file is writable, plus an internal copy.

## Audits

`docs/interface-audit-2.4.0.md` — screen-by-screen review of 2.4.0: what works, what is shallow,
and the concrete list of broken behaviour found in code (notification permission, floating-card menus,
widget buttons, dead settings switches, hidden export).

## License

MIT — see [LICENSE](LICENSE).
