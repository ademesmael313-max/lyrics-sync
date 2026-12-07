# Lyrics Sync

A small Android app (Kotlin, framework-only) for **timing lyrics to a song**: load or write the
lyrics, tap **Stamp** on each line as it is sung, and the sheet plays back like karaoke.

Open the folder in **Android Studio** and press Run. No setup, no API keys, no third-party libraries.

![icon](app/src/main/res/drawable/ic_launcher_foreground.xml)

## What it does

- **Library** of songs, stored as plain files you can copy off the device
- **Tap-to-stamp sync**: paste plain lyrics (or an existing `.lrc`) and tap *Stamp line* on every
  line while the song plays; the first unstamped line is always the next one
- **Karaoke sheet**: a custom `SyncView` keeps the active line centred and large, fades the rest,
  and follows the playhead (it re-attaches itself if you drag the sheet by hand)
- **Transport**: play/pause, scrubbable timeline, ±0.1 s nudge, tap any line to jump to it
- **Per-line editor**: tap a line to fine-tune its start (±10 ms), restamp it, or overwrite time
- **Audio**: attach an MP3/M4A/WAV/OGG to a song for playback; without audio the app still runs a
  clock so you can stamp against a song playing in the room
- **LRC in / out**: import via the system file picker, export a `.lrc` for other players
- Ships with a demo song so the app is usable the moment it is installed

## Project layout

```
app/
  build.gradle.kts                     compileSdk 36, minSdk 26, no dependencies
  src/main/AndroidManifest.xml
  src/main/java/com/lyricssync/app/
    MainActivity.kt                    screens, stamping flow, import/export, audio picking
    SyncView.kt                        custom painted lyric sheet (no RecyclerView needed)
    PlaybackEngine.kt                  MediaPlayer + fallback clock + 20 fps ticker
    LyricsStore.kt                     song library on disk (one folder per song)
    lrc/Lrc.kt                         LRC parser / writer / index lookup (pure Kotlin)
  src/main/res/                        layouts, themes, colors, adaptive icon
  src/test/java/com/lyricssync/app/LrcTest.kt   JVM unit tests for the lyric engine
apk/lyrics-sync-1.0.0-debug.apk        prebuilt, signed debug APK (side-load to try it)
```

## Build it in Android Studio

1. **File → Open** and choose this repository folder (the one containing `settings.gradle.kts`).
2. Let Gradle sync. The wrapper is `Gradle 8.14.3`; AGP `8.7.3` and Kotlin `2.2.20` download from
   Google Maven / Maven Central.
   If your Android Studio is older and complains about the Gradle or AGP version, use the
   **AGP Upgrade Assistant** (`Tools → AGP Upgrade Assistant`) or install a current Android
   Studio — nothing in the source depends on a specific toolchain version.
3. **Run ▶** on an emulator or a phone (Android 8.0 / API 26 or newer).

Command line, same result:

```bash
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest    # run the LRC unit tests
./gradlew :app:assembleRelease      # unsigned; needs your own keystore to ship
```

### Install the APK in this repo

`apk/lyrics-sync-1.0.0-debug.apk` was built from the sources at the commit that added it
(Kotlin → D8 → aapt2 → apksigner, v1+v2 signed, debug certificate) and verified with
`apksigner verify` and `aapt2 dump badging`.

```bash
adb install -r apk/lyrics-sync-1.0.0-debug.apk
```

It is signed with a throwaway debug key, so it installs side-by-side with nothing — regenerate your
own signed build for the Play Store.

## How the stamping flow works

1. **New song** → title, artist, paste the lyrics (one line per lyric, timestamps optional).
2. Open the song, press **Play**, and hit **Stamp line** (or long-press a line in the sheet) as each
   line starts. Stamps always land on the *next unstamped* line, which is what makes blind stamping
   practical.
3. Tap any stamped line to nudge it by ±10 ms or restamp it from the current position.
4. **Export .lrc** writes a standard file: `[mm:ss.mmm]` timestamps plus `[ti:]`, `[ar:]`, `[by:]`.

## Lyrics file format

Standard LRC subset:

```lrc
[ti:Song title]
[ar:Artist]
[00:02.000]First line
[00:07.500]Second line
[00:12.000][00:47.000]Repeated chorus line
```

`[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]` and `[mm:ss:xx]` are all accepted; unknown `[tags]` are
preserved as comments and plain text lines are kept as *unstamped* drafts, so pasting from a lyrics
site works directly.

## License

Released under the MIT License — see [LICENSE](LICENSE).
