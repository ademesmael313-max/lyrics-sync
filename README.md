# Lyrics Sync — offline music player with synced lyrics

An Android music player in the spirit of **Musicolet**: local files only, no ads, no accounts, and
no network use unless you switch it on yourself. It browses your device library, plays through a
foreground service with lockscreen/notification controls, finds cover art automatically, and keeps the
original **tap-to-stamp lyrics** feature attached to the real player.

Open the folder in **Android Studio** and press Run — the project has zero third-party dependencies.

## Player features

| Area | What it does |
|---|---|
| **Library tabs** | Songs · Albums · Artists · Folders · Playlists across one bottom row, exactly one tap away |
| **Mini player** | Always-on bar above the tabs with art, title, play/pause, next and a progress line |
| **Now Playing** | Big artwork, background gradient extracted from the album art, seek, shuffle, repeat (off/all/one), bookmark, queue/EQ/lyrics shortcuts |
| **Queue** | Live queue with jump-to-track, remove, shuffle, save-as-playlist |
| **Search** | Instant filtering across title, artist, album and folder |
| **Playlists & bookmarks** | Created from the queue or any song's menu; stored locally |
| **Audio import** | System file picker copies audio into the app so it survives the original file moving |
| **Sleep timer** | Stop after N minutes (with countdown) or after N songs |
| **Equalizer** | Device equalizer exposed as vertical band sliders with presets |
| **Themes** | Dark, pure black (AMOLED) and light, plus four accent colours |
| **Background playback** | Foreground service + `MediaSession`: notification, lockscreen, Bluetooth and Android Auto controls, audio-focus ducking, pause on headphone unplug |
| **Lyrics** | A `.lrc` next to the audio file is detected automatically; the lyric sheet follows the playing song and can stamp/nudge/import/export |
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
app/src/test/java/com/lyricssync/app/   LRC + queue/media unit tests (JVM, no device)
apk/                                   prebuilt signed debug APK
```

## Build

```bash
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # 40 JVM tests: LRC engine, queue rules, media mapping, artwork rules
./gradlew :app:assembleRelease      # unsigned; sign with your own keystore to ship
```

Toolchain: Gradle 8.14.3 wrapper · AGP 8.7.3 · Kotlin 2.2.20 · `compileSdk 36` · `minSdk 26`.
If Studio complains about the AGP version, use **Tools → AGP Upgrade Assistant**; no source change is
needed.

### Install the bundled APK

```bash
adb install -r apk/lyrics-sync-2.1.0-debug.apk
```

Built from this source tree (aapt2 → D8 → apksigner, v1+v2 signed with a throwaway debug key) and
verified with `apksigner verify` and `aapt2 dump badging`. For distribution, build a release with
your own keystore.

## First run

1. Grant **music access** to see your device library (you can decline and still use demo songs and
   imported files).
2. Tap a song to play, or **Shuffle all**. Playback continues in the notification.
3. Open **Lyrics** from Now Playing: a sibling `.lrc` is picked up automatically, otherwise paste the
   lyrics and tap **Stamp line** as each line starts.
4. Long-press any song for play-next, queue, playlists, bookmarks and file info.
5. Covers are found automatically; open *Album artwork…* to fix or clear one.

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

## License

MIT — see [LICENSE](LICENSE).
