# Lyrics Sync 2.4.0 — interface-by-interface audit

Scope: every screen and overlay in the app as it stands on `main` @ `e19d674`
(v2.4.0, `versionCode 6`). Code-level review of behaviour, not a device screenshot pass —
where I could not verify something here it says so.

Evidence used: source read of `PlayerActivity`, `NowPlayingActivity`, `LyricsActivity`,
`SearchActivity`, `SettingsActivity`, `LyricPopupService/View`, `widget/LyricsWidgetProvider`,
`ui/*`, plus a JVM run of the LRC / queue / lyric-lookup / word-timing suites
(**41 tests, 0 failures** this session; the artwork suite needs android stubs and was not re-run here).

Legend: **OK** works · **WEAK** works but shallow · **BROKEN** does not do what it claims · **GAP** missing.

---

## 1. Library — Songs tab

| Check | Verdict |
|---|---|
| Demo tracks render on first run with no permission | OK |
| Chips: Shuffle all · Recently added · A → Z · Most played | WEAK |
| Song row: art, title, artist · album, length, LRC badge, overflow | OK |
| Current song tinted with the accent | OK |
| Long-press / overflow → song menu | OK |
| Empty state when library is empty | OK |
| "Most played" chip | **BROKEN** |

Notes:
- **"Most played" sorts by duration** (`Sort.DURATION`), not by play count. Nothing in the app
  increments a play counter at all. The chip is mislabelled, and `Record`/`Recently played` /
  `Not played` from the Musicolet reference do not exist.
- **"Recently added" = `list.reversed()`** — it reverses MediaStore's id order rather than sorting
  by `DATE_ADDED`. Close in practice, but it is a proxy, not the actual date.
- Title tap → `playFrom` **immediately opens Now Playing**, so the user never sees the row highlight
  before leaving. Musicolet stays on the list. Minor UX divergence.
- `Spotify`-style later: the chip row cannot be dismissed and re-appears on every tab switch.

## 2. Library — Albums / Artists / Folders tabs

| Check | Verdict |
|---|---|
| Grouped list with cover thumbnail, name, "n songs · x min" | OK |
| Tap group → filtered song list (title becomes the group name) | OK |
| Overflow per group: Play all · Shuffle · Add to queue · Open songs | OK |
| Artist rows use the album cover as the artist picture | WEAK |
| Album rows sorted alphabetically only | GAP (no sort by artist/year) |

Notes:
- Artists share the album-art thumbnail; there is no artist image anywhere (no network fetch either).
- Folders group by `folder.substringBeforeLast('/')` so a nested tree is flattened to one level.
- Filtered view is only reachable *through* the group; the header title shows the group name but
  there is no back affordance on screen — only the system back gesture (`onBackPressed` clears it).

## 3. Library — Playlists tab

| Check | Verdict |
|---|---|
| New playlist (dialog, name required) | OK |
| Playlist rows with count | OK |
| Play / Shuffle / Delete per playlist | OK |
| "Bookmarks" chip | WEAK |
| External playlists (`.m3u` files) | GAP |
| Create playlist *from the queue* ("save as playlist") | **BROKEN** |

Notes:
- The queue sheet advertises "save as playlist" in earlier docs; the current `QueueSheet` has
  no such control (only shuffle and jump/remove), so the README feature list is stale.
- Bookmarks are a chip that jumps to the Songs tab, labelled "Bookmarks" instead of
  "Favorites" — inconsistent with the song menu, which now says "Add to favorites".
- Empty playlists can be created and then nothing can be added to them without going to a song.

## 4. Mini player (all tabs)

| Check | Verdict |
|---|---|
| Art, title, subtitle · album, play/pause, next, progress line | OK |
| Hidden when nothing is playing | OK |
| Tap art / info → Now Playing | OK |
| Shows edited (local) title/artist | **BROKEN** |
| Swipe to dismiss | GAP |

Note: `renderMiniPlayer()` uses `track.title` / `track.subtitle` directly, so an
*Edit song info* override is invisible in the mini player while the lists and Now Playing show it.

## 5. Now Playing

| Check | Verdict |
|---|---|
| Artwork, palette wash, centred title/artist/album | OK |
| Action row: favourite · info · add-to-queue · more | OK |
| Transport: volume · prev · play · next · EQ | OK |
| Tap artwork → cover actions (choose / clear / embedded) | OK |
| Seek bar with position/duration | OK |
| Queue · Lyrics · EQ shortcut buttons | OK |
| Sleep timer / repeat controls | WEAK |
| Widget of the current line | GAP (only via home-screen widget) |

Notes:
- **Repeat is only reachable by long-pressing the "next" icon** in the action row — undiscoverable,
  and there is no repeat indicator on screen any more (the 2.3 layout had one).
- Volume opens a custom AlertDialog slider and writes `prefs.volume`, but **`prefs.volume` is never
  read back into the player**, so the setting has no effect on the next track/launch.
- The artwork wash is recomputed on every `render(forceArt = true)`; a fast skip through a queue
  reads + decodes 1024 px covers repeatedly (~30–60 ms each). No cancellation token.
- `showSongInfo` reads `ArtStore.hasArt`, which hits the disk on the UI thread (small, but it is I/O).

## 6. Lyrics screen (`LyricsActivity`)

| Check | Verdict |
|---|---|
| Header: back, cover thumb, title/artist, A, float | OK |
| Lyrics follow the playhead; active line bright, others fade | OK |
| Word-by-word fill, 3 font sizes, 5 backgrounds | OK |
| Panel: Queue · Favourites · Edit · Find online · Sleep · EQ | OK |
| Seek → jump line, tap line → editor, long-press → stamp | OK |
| Transport: shuffle · prev · play · next · repeat | OK |
| Stamp · ±skip · Import | OK |
| Export `.lrc` | **BROKEN** (button `visibility="gone"`) |
| Fetch online (LRCLIB → ovh), saved locally | OK |
| Floating card toggle + overlay permission | OK |
| `followLyrics` / `estimateTiming` settings honoured | OK |
| Drag the sheet to scrub | GAP |

Notes:
- The export button still exists in the layout but is hidden, so `exportLrc()` is dead code and the
  README's "export" claim is wrong for this screen.
- `LyricOptionsSheet` "Artwork" swatch renders an empty 40 dp box — the cover preview image is
  added but never loaded (`ImageView` is created without a bitmap).
- Toolbar has two overlapping lyric actions (the `A` icon and the `float` icon) plus a "Float"
  button in the grid: three ways to reach the same two features.
- Nudge step and skip step come from Settings, but the editor title still hardcodes the old wording
  in one place ("tap ±{step} ms" is fine; the label above it is not).

## 7. Search

| Check | Verdict |
|---|---|
| Instant multi-word AND search over title/artist/album/folder | OK |
| Result row → play from results, finish | OK |
| Overflow on a result → add to queue | OK |
| Empty query hides the list | OK |
| Recent searches / suggestion chips | GAP |
| Search *from* the library scoped to the current tab | WEAK |

Notes:
- `loadLibrary()` runs **on the UI thread** in `onCreate` — a 5 000-song library freezes the
  screen for a noticeable moment before the keyboard appears.
- No debounce; every keystroke re-filters the whole list (fine at 5k, but O(n) per char).
- Demo tracks are used when the library is empty, so searching in demo mode "works" but only
  against three synthesised songs.

## 8. Settings (full screen)

| Check | Verdict |
|---|---|
| Category list → six pages, filter, back | OK |
| Theme / accent / artwork wash / album line | OK |
| Equalizer, volume hand-off, skip amount | WEAK |
| Library: rescan, auto art, cover manager, online covers | OK |
| Lyrics: online lyrics, floating card, nudge, estimate, follow | OK |
| Playback: sleep timer, remember queue, shuffle, repeat | WEAK |
| Advanced: counts, clear art cache, delete saved lyrics, version | OK |
| `pauseOnUnplug` · `duckAudio` | **BROKEN** |
| Back returns to the category page | OK |

Notes:
- **`pauseOnUnplug`** and **`duckAudio`** are written to `Prefs` and read nowhere: the service
  always pauses on `ACTION_AUDIO_BECOMING_NOISY`, and `PlayerController` always ducks on
  `LOSS_TRANSIENT_CAN_DUCK`. Two switches that silently do nothing.
- "Rescan device library" is implemented by launching `PlayerActivity` with
  `FLAG_ACTIVITY_CLEAR_TOP` and finishing — it does not actually force a rescan (`rescan`
  parameter of `refreshLibrary` is unused).
- `SettingsActivity` shows a hardcoded version string "2.3.0" in the About block and info row,
  while the build is 2.4.0. `BuildConfig.VERSION_NAME` was removed because the sandbox build
  has no generated `BuildConfig`; Gradle builds do.
- After changing theme/accent the activity `recreate()`s and lands back on the **category list**,
  losing the page the user was on.

## 9. Floating lyric card (`LyricPopupService`)

| Check | Verdict |
|---|---|
| Overlay card over other apps, permission flow | OK |
| Title/artist, wrapped lyric, next line, status chip | OK |
| Word-by-word + font size from the card | OK |
| Drag by handle, position remembered | OK |
| Close bubble, + to re-fetch, spinner while searching | OK |
| Overflow: open lyrics / text options / favourite / re-fetch | OK |
| Overflow → "Queue" and "Edit lyrics" | **BROKEN** |
| Survives app being swiped away | WEAK |
| Lock screen version | GAP |

Notes:
- **`AlertDialog` is built with a `Service` context** in `showMore()` / `showTextOptions()`.
  On Android 8+ this throws `WindowManager$BadTokenException` for a service context without
  `TYPE_APPLICATION_OVERLAY` permission for the window — practically the menus either fail
  (`runCatching` swallows it) or appear detached. This is the most likely "nothing happens"
  bug in the card.
- "Queue" just opens the lyrics screen and toasts a hint; "Edit lyrics" only opens the sheet.
- The card stops when the process dies; there is no restart-on-boot receiver, so `lyricPopup`
  can be left `true` in prefs with no card (it is reset in `onDestroy`, but not after a kill).

## 10. Notification / lock screen

| Check | Verdict |
|---|---|
| Foreground service, MediaSession, prev/play/next, seek | OK |
| `POST_NOTIFICATIONS` permission | **BROKEN** |
| Artwork on the notification | OK (cached) |
| Custom shuffle/repeat actions | OK (via custom action strings) |

Note: on Android 13+ the app never asks for `POST_NOTIFICATIONS`, so on a fresh install the media
notification — and therefore the only visible transport outside the app — is silently suppressed.
`targetSdk 36` makes this mandatory to handle.

## 11. Home screen widget

| Check | Verdict |
|---|---|
| Song, artist, current line, prev/play/next | OK |
| Tap words → lyrics, tap title → Now Playing | OK |
| Pin flow from the song menu | OK |
| Controls actually work | **BROKEN** |
| Updates while playing | OK (every 5 s) |

Note: `broadcast()` builds `PendingIntent.getBroadcast(...)` with an intent that targets
`PlaybackService` **with no action match in the receiver**: the manifest receiver for the widget
only listens for `APPWIDGET_UPDATE`, and no broadcast receiver handles `ACTION_TOGGLE`. So the
three transport buttons on the widget do nothing.

## 12. Dialogs & sheets

| Check | Verdict |
|---|---|
| Queue sheet (jump, remove, shuffle, progress line) | OK |
| Save queue as playlist | GAP |
| Equalizer (device bands, presets) | WEAK (no preamp, no custom curve save) |
| Sleep timer (minutes / songs, countdown) | OK |
| Song menu (14 entries) | WEAK (long list, no icons/sections) |
| Add-to-playlist dialog | OK |
| Line editor (nudge, re-stamp, text) | OK |
| Artwork manager (coverage, scan, per-album pick) | OK |
| Lyric options sheet | OK except the empty Artwork swatch |

The song menu has grown to 14 items in one flat list — Musicolet splits this into sections with
icons. This is now the densest, hardest-to-scan surface in the app.

## 13. Cross-cutting

| Check | Verdict |
|---|---|
| Theme applied consistently (dark / black / light) | OK since 2.3 (row colours fixed) |
| Edited title/artist everywhere | **BROKEN** (mini player; also not in Search results, which caches `Track.title`) |
| Offline by default, two opt-ins disclosed | OK |
| Unit tests | 56 total; LRC/queue/finder/word-timing all green; **no UI or Service tests** |
| Accessibility | WEAK — most `ImageButton`s have `contentDescription`, but the custom-painted `SyncView` and `LyricPopupView` expose no text to TalkBack |
| i18n | GAP — every user-facing string is hardcoded English Kotlin; `strings.xml` holds a handful only |
| Tablet layout | WEAK — the settings screen is fine now, but lists are single-column `ListView`s with no master/detail |
| Large libraries | WEAK — no paging; `ListView` re-binds without `ViewHolder`, and `TrackRow.bind` creates a `Prefs` object per row |

---

## Top 10 to fix, in order of user impact

1. **`POST_NOTIFICATIONS` never requested** — no media notification on Android 13+ (section 10).
2. **Floating card menus built on a Service context** — overflow/text options fail silently (9).
3. **Widget transport buttons are inert** — the PendingIntent targets a service, nobody receives (11).
4. **`pauseOnUnplug` / `duckAudio` do nothing** — two dead switches in Settings (8).
5. **Volume setting is never applied** — `prefs.volume` written, player never reads it (5).
6. **Rescan doesn't rescan** — `rescan` argument is unused (8).
7. **Mini player ignores edited titles** (4) and Search too (13).
8. **"Most played" sorts by duration** — no play counter exists (1).
9. **Export lyrics is hidden** — dead `exportLrc()` despite the README (6).
10. **Version string says 2.3.0 in a 2.4.0 build** (8).

Cheap wins after that: the empty Artwork swatch, the repeat control's long-press-only discoverability,
"Bookmarks" vs "Favorites" naming, and splitting the 14-item song menu into sections.
