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
| **Equalizer** | Device equalizer exposed as vertical band sliders with presets |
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
  storage/Prefs.kt           theme, queue restore, playlists, bookmarks, sleep settings
  ui/Adapters.kt             track / entry / queue list adapters
  ui/Artwork.kt              album art decoding + palette extraction
  ui/LibraryScreens.kt       list scaffolding and grouping (albums/artists/folders)
  ui/Sheets.kt               queue, equalizer and sleep bottom sheets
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
adb install -r apk/lyrics-sync-3.4.0-debug.apk
```

Built from this source tree (aapt2 → D8 → apksigner, v1+v2 signed with a throwaway debug key) and
verified with `apksigner verify` and `aapt2 dump badging`. For distribution, build a release with
your own keystore.

## Now Playing

Built to the reference player:

- header collapse chevron · **queue capsule** (`Songs`) · overflow
- **spinning vinyl record** (`ui/VinylView`) — the cover sits on the label and the whole disc turns while
  playing; the tonearm drops onto the groove and lifts when paused
- centred title / artist / album
- one action row of dark rounded squares: favourite · info · ＋ · ⋮ —— then **repeat** (off/queue/song) and shuffle
- seek with `0:39 · 3:37` underneath, transport with a 76 dp cream circle play button, volume left, EQ right
- shortcut row: `Queue` · `Lyrics` · `EQ`
- a **pinned bottom bar** (small cover, title, seek, play) so transport stays reachable while the list scrolls

## Three-line popup lyric

`ui/PopupLyricsView` draws the Musixmatch window instead of a single line: **past line at 20 %**, the
current line crisp white and slightly larger, and the **next line at 40 %** as a teaser. On a line change
the stack **rolls upward** (critically damped spring, k=210/c=26) while the new line gets a small
emphasis spring, so the change reads as motion rather than a text swap. Type scales with the card
(18 → 27 sp as it is dragged taller) and the whole loop stops once the roll settles.

The card itself is now a real **glass** surface: `bg_popup_card` is a `layer-list` with a 24 dp frosted
gradient (`#E6404652 → #EE1B1F26`) and a 1 dp `#3DFFFFFF` border inside a soft outer glow ring.
**Drag the card down past 90 dp** and it shrinks into a **56 dp bubble** (`bg_popup_bubble`) that can be
dragged anywhere and tapped to spring the card back. Tapping the words still expands to the full sheet.

## Spotify-style lyrics

`ui/SpotifyLyricsView` replaces the karaoke canvas with a measured row list:

- **Typography** — 30 sp sans-serif; the active line is pure `#FFFFFF` **bold and scaled 1.055×**, inactive
  lines are `#60FFFFFF` normal weight and fade further with distance from the centre.
- **Spring, not tween** — every row has its own position/velocity integrated per frame
  (k = 190, c = 22), so a line grows into place with a slight settle. The colour cross-fade rides the same
  spring value, so weight and brightness change together.
- **Index** — binary search over `startMs` once per progress tick; the row springs are re-targeted only
  when the active index actually changes.
- **Auto-scroll** — a critically damped spring (k = 120, c = 24) glides the active row to the vertical
  centre and never overshoots a line.
- **Touch** — drag or flick takes over instantly (`requestDisallowInterceptTouchEvent`), row taps call
  `onSeekTo(startMs)`, long-press still opens the line editor, and **3.2 s after release** the sheet
  springs back to the active line.
- Rows are measured at the *active* size so the surrounding lines never shuffle when one grows, and long
  unbroken words are broken rather than clipped.

`ui/AmbientBackdrop` is the background: the cover is downscaled to 96 px, blurred through a **16 px
offscreen buffer** and stretched back with filtering (milliseconds, once per track), washed over a
three-stop gradient of the dominant colour plus two radial blooms, with a 0.55 s cross-fade between
tracks. A 28 % scrim keeps the type legible over bright artwork.

## Vinyl record

`ui/VinylView` is a single custom `View` that draws a record (grooves, specular sheen, edge ring, artwork
on the label, spindle) plus a tonearm, and owns its own physics:

| Behaviour | Implementation |
|---|---|
| Continuous rotation | 33⅓ rpm ≈ 3.49 rad/s, spun by elapsed time — never a fixed per-frame step, so 60 Hz and 120 Hz panels turn at the same speed |
| Inertia on pause | angular velocity decays with a first-order friction term (~1.5 s coast) and snaps to zero below 0.015 rad/s |
| Motor spool-up | accelerating from rest uses a faster constant (2.6/s) than coasting, so play feels like a motor catching |
| Tonearm | underdamped spring to engage (settles with a small overshoot), stiffer and critically damped to park, so it lifts smoothly |
| Frame rate | `postInvalidateOnAnimation` (vsync-aligned), drawn on the hardware layer, with **all** geometry, clip paths and shaders cached — shaders rebuild only when the arm actually moves |
| No leaks | the frame runnable is removed in `onDetachedFromWindow` and on hidden/backgrounded windows; the loop stops as soon as the platter is idle and the arm is at rest, so an idle screen costs nothing |

`setImmediate(playing)` restores the state on screen entry (a track change should not visibly rewind the
platter); `start()` / `pause()` run the real animation from `onStateChanged`.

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

The sheet used to end in **five stacked rows of full-width buttons** fighting the lyric for space. It is
now one frosted panel at the foot of the screen holding everything:

- seek + `0:15` / `4:16` (was `0:15.584` / `4:16.810` — a debug clock)
- transport: shuffle · previous · 60 dp cream play · next · repeat
- timing row: `-10s` · **Stamp line** (the one emphasised control) · `+10s`
- actions in a horizontal scroller so they never wrap: Edit lyrics · Find lyrics · Float · Import .lrc

The lyric itself is the hero: 24 sp on the active line falling smoothly to 18 / 15.5 / 14 sp, the fade
now distance-based rather than a hard step, and a **soft accent pill under the active line that pulses**
with the song. The stray progress rail drawn at the top of the canvas is gone (the seek bar already
shows position), the header's source label sits in a quiet pill, and the panel rises in after the lyric
so the screen settles instead of appearing all at once.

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

## Bottom row

Nine slots, matching the reference player:

| Slot | Tap | Long-press |
|---|---|---|
| Queue | Queue tab (jump, remove, clear, save as playlist) | open the queue sheet over the current screen |
| Play | All songs | open Now Playing |
| Folder · Albums · Artists | grouped library lists | — |
| Genres | genre groups derived from tags/folder names | — |
| Playlists | playlists, Favorites, new playlist | — |
| Search | full search screen | — |
| More | the app menu (import, artwork, sleep, EQ, settings, rescan, stop) | — |

Search and More are actions, so they never stay highlighted. The muted, single-row icons follow the
reference: 24 dp glyphs, 9.5 sp labels, accent tint only on the active slot.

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
