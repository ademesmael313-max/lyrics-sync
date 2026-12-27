# Backup and restore — storage audit and exact implementation plan

**Status: plan only.** No Android source, resource, test, manifest, build, or phone change has been made for this feature. The Kotlin and JUnit blocks below are proposed code to review and apply later; they are not claimed to have been compiled or run.  
**Checkout:** `arena/14538245-lyrics-sync`, based on `8d56fc5336cd16a539f6b1dfbde948e4cf87856f`.  
**Inspection result:** all existing source files needed for this audit are present. No missing existing file has been requested. `MOMENTS_PLAN.md` is a proposal, not a Moments implementation; if Moments was implemented in another checkout, attach that implementation before extending the format.

## 1. Everything stored, where it lives, and how songs are identified

The paths below are relative to the app's private data directory (`Context.filesDir`, `Context.cacheDir`, or Android's `shared_prefs` directory). They are storage locations found in the checkout, not files attached to this conversation. No music file is included in the proposed ZIP.

| Data | Actual location and representation | Song/album identity | Backup treatment |
|---|---|---|---|
| Main settings and most user data | `shared_prefs/lyrics_sync.xml`, through `Prefs.kt` | Several keys contain the raw `Track.uri`; others contain an album key or a hashed URI | Export typed values in readable JSON; rewrite song references after matching |
| Appearance and lyric presentation | `lyrics_sync`: `theme`, `accent`, `dynamic`, `plain_lyrics`, `word_by_word`, `lyric_font`, `lyric_bg`, `card_y`, `card_height`, `card_transparency`, `card_style`, `card_autofade`, `card_faded_alpha`, `volume` | Device-wide | Include in settings |
| Playback, queue, sleep, and playback preferences | `lyrics_sync`: `queue`, `queue_index`, `queue_pos`, `queue_origin`, `shuffle`, `repeat`, `sleep_min`, `sleep_songs`, `sleep_fade_out`, `resume_playback`, `pause_unplug`, `haptic_bass`, `haptic_intensity`, `crossfade_mode`, `crossfade_seconds`, `dj_crossfade`, `card_gesture_hint`, `mood_engine`, `duck_audio`, `skip_seconds`, `nudge_ms`, `playback_speed`, `notif_asked`, `estimate_timing`, `keep_awake_lyrics`, `follow_lyrics`, `album_line`, `remember_queue`, `library_path`, `permission_asked`, `track_count` | Queue and recent state contain URIs; the remaining values are device-wide or scan bookkeeping | Include settings; transform URI lists. `queue_pos` and `resume_playback` still exist in this checkout even though a separate removal plan exists |
| Online/automatic behavior and tag options | `lyrics_sync`: `auto_art`, `online_art`, `online_lyrics`, `autofill_lyrics`, `autofill_done_at`, `autofill_saved`, `autofill_fails`, `tag_separators`, `split_tags`, `tag_pass_done_at`, `replaygain`, `replaygain_album`, `lyric_popup` | `autofill_fails` contains URI + unit-separator + timestamp entries | Include; transform URI entries. ReplayGain measurements themselves are only in memory in `ReplayGainIndex`, not a persistent per-song store |
| Edited song information | `lyrics_sync`: `title:<uri>` and `artist:<uri>` | Raw track URI | Include and rewrite the key when the song matches |
| Per-song lyric timing fixes | `lyrics_sync`: `lyric_offset:<uri>` (milliseconds, clamped by the app) | Raw track URI | Include and rewrite the key |
| Genres read from audio tags | `lyrics_sync`: `genre:<uri>` | Raw track URI | Include and rewrite the key; the audio itself is not read into the ZIP |
| Art assignments | `lyrics_sync`: `art:<albumKey>` → file name; images in `filesDir/albumart/<safe-albumKey>.jpg` | `Track.albumKey` is `id:<MediaStore albumId>` for an album or `folder:<parent path>` for loose files | Include the assignment and the image bytes; remap the album key through a representative matched song |
| Equalizer | `lyrics_sync`: `eq_curve`, `eq_enabled`, `eq_preamp`, `eq_bass`, `eq_surround`, `eq_mono`, `eq_balance`, `eq_headroom`, `eq_presets`, and `eq_preset:<lowercase name>` | Device-wide; preset names are not song IDs | Include the curve, switches, and all custom presets |
| Play history | `lyrics_sync`: `plays:<uri>` integer, `recent_played` newline-separated URIs (up to 60), and `play_log` lines formatted `epochDay:uri:count` | Raw track URI in each form | Include counts, recent order, and dated history; rewrite URIs without changing dates/counts |
| Bookmarks | `lyrics_sync`: `bookmarks` string set of raw track URIs | Raw track URI | Include and rewrite; preserve unmatched references in pending state |
| Playlists | `lyrics_sync`: `playlists` string set of names and `playlist:<lowercase name>` newline-separated URI strings | Playlist name plus raw track URIs | Include names and ordered tracks; transform every track reference |
| Recent searches and export bookkeeping | `lyrics_sync`: `recent_queries`, `listening_export_at`, `listening_auto_export` | Device-wide | Include as settings; generated CSVs themselves are derived data and are not needed in the ZIP |
| App-private lyrics | `filesDir/library/<song-id>/song.lrc` and `meta.txt`; optional `audio.<ext>` copies | Normal lyric IDs are `track-` + unsigned Java `String.hashCode()` of `Track.uri`; `LyricsStore.create()` can also make `song-<timestamp>` IDs | Export `meta.txt` and `song.lrc` as readable JSON strings. Explicitly exclude every `audio.*` file |
| Lyrics beside external audio | `<audio-parent>/<audio-base>.lrc`, found through `MediaRepository.siblingLrc(track.folder)` | Current `Track.folder`/file name; the sidecar has no independent database ID | Read and include the text when accessible. Restore to the app-private copy; never require write access to the music folder. If a target sidecar already exists, it still takes precedence and must be reported, not overwritten |
| Replay heatmap | `shared_prefs/replay_heatmap.xml`; keys `song:<unsigned-hash>` and values JSON arrays of 100 integers; cap 400 songs | Hash of the raw track URI, not a reversible ID | Include raw values and resolve hashes through the current library/identity sidecar. If the original URI cannot be recovered, keep the raw entry pending rather than inventing metadata |
| Lyric memories and memory photos | `lyrics_sync`: `line:<unsigned-hash>` → JSON object of line index/count; `photo:<unsigned-hash>` → persisted document URI | Hash of the raw track URI; photo URI belongs to another document provider | Include line counts. Copy readable photo bytes into an image asset and restore them to app-private storage; if bytes cannot be read, retain the URI/reference and report it pending |
| Per-song resume positions | `shared_prefs/resume_points.xml`, key `points`, lines `uri|positionMs`; cap 400 | Raw track URI | Include and rewrite. This is separate from the queue position in `lyrics_sync` |
| Imported audio | `filesDir/imports/<picked-file-name>`; imported tracks use `file://` URIs, artist `Imported file`, album `Imports`, and initially unknown duration | Private file path/URI, not a portable media ID | **Exclude the audio.** Its non-audio settings/lyrics/history can remain pending until the same file is supplied on the new phone |
| Generated demo audio | `filesDir/demo/golden_hour.wav`, `midnight_drive.wav`, `paper_lanterns.wav` | Generated negative IDs and `file://` URIs | **Exclude**; these are regenerated by `DemoContent`, not user work |
| Listening CSV exports | `filesDir/exports/` | Derived from preferences and the current library | Exclude generated CSVs; the source play history is included |
| Temporary share cards/CSVs | `cacheDir/quotes/` through `QuoteFileProvider` | Temporary file name | Exclude; cache is not user work |
| ReplayGain and theme runtime state | `ReplayGainIndex` maps and `Theme` revision/listeners | No additional persistent per-song ReplayGain store; `Theme` uses the same `lyrics_sync` file, not a separate theme file | Do not invent persistent values. Include only actual preferences; runtime caches are rebuilt |
| Saved Moments | **No implementation or `saved_moments` store exists in this checkout.** `MOMENTS_PLAN.md` proposes one | Proposal only | Nothing to export now. A later Moments implementation must add a versioned `moments` section and use the same song matcher |

### Song identity rules

`Track.id`, `albumId`, `Track.uri`, and `Track.folder` are device-specific. A MediaStore content URI can contain a different numeric ID on another phone, and an absolute path can change when music is moved. The backup therefore carries a portable song record with:

- `title`, `artist`, `album`, and `durationMs` from the `Track` row;
- `fileName` from the audio path/URI, plus the old path only as informational fallback data;
- old `uri`, old lyric ID, old album key, and old hash only for migration/pending recovery;
- no audio bytes and no assumption that `meta.txt` contains album or file-name fields (it currently does not guarantee them).

Matching is deliberately conservative:

1. Normalize Unicode to NFC, trim, lowercase with `Locale.ROOT`, and collapse whitespace. Do not remove punctuation or fuzzy-match titles.
2. Match title + artist + album + duration. Duration must agree exactly when both are known; allow a unique ±1,000 ms difference only to tolerate MediaStore rounding. If duration is unknown on either side, it is not used to reject a candidate, but the metadata match must be unique.
3. If that is ambiguous, do not guess. Try a unique case-insensitive audio **file name** next. Multiple same-named candidates remain pending.
4. Reuse one old-to-new mapping for every reference to that song. Never use the old numeric media ID or album ID as the destination identity.
5. If no unique match exists, keep the complete original record and its assets in a private pending bundle. Retry it after the next library scan. A raw legacy hash with no recoverable URI/metadata is also retained; its limitation is shown in the restore result rather than hidden.

To improve future backups, `BackupRestore.rememberIdentities()` will remember `identity:<unsigned-hash> -> original URI` in `lyrics_sync` whenever the library is scanned or a backup is made. Existing hash-only entries that predate that sidecar remain pending if they cannot be resolved; no original URI is fabricated.

## 2. Short plain-English plan

Add **Back up** and **Restore** rows under **Settings → Advanced → Data**. Both use the Android system document picker and a worker thread with a progress dialog. No storage permission, new library, service, account, or network request is needed.

**Back up** warns that the ZIP is not encrypted, collects the typed preferences, readable lyrics/metadata, custom cover images, and any readable memory-photo images, and writes one `lyrics-sync-backup-YYYYMMDD-HHMMSS.zip`. The ZIP contains `backup.json`, a short `README.txt`, approved image assets, and any validated pending bundles. It never contains imported, demo, library, or lyrics-store `audio.*` files.

**Restore** first copies the picked ZIP into a private staging directory and validates it without changing live data. It then shows the complete readable `backup.json`, the ZIP entry/asset inventory, and the unencrypted-backup warning. The user chooses **Merge** or **Replace**. Replace requires a second explicit confirmation. Only then does the worker match songs, stage a complete new state, and commit it with rollback. Unmatched records remain in a private pending bundle and are retried after `PlayerActivity.refreshLibrary()` obtains a new library snapshot (and after the separate `SearchActivity` load). A process-wide adapter lock serializes backup/recovery/retry/restore operations across activities; same-named pending bundles are deduplicated only when their bytes are identical, otherwise the second bundle is renamed rather than overwritten.

**Merge** preserves existing device-wide values on conflict, adds backup-only values, and keeps existing song-specific values on conflict while adding missing ones. List-valued records are combined without duplicate URIs. **Replace** replaces the managed preferences, app-private lyrics, assigned covers, and memory photos with the backup state; target-only managed entries are removed only after the second confirmation, so choose Merge to keep them. Replace never deletes music, imports, demos, exports, or quote cache. A failed validation, match/staging error, or commit error restores the original state; pending data is not deleted.

## 3. Versioned backup format — version 1

### ZIP layout

```text
lyrics-sync-backup-YYYYMMDD-HHMMSS.zip
├── backup.json                 UTF-8, readable/pretty JSON; required
├── README.txt                  plain-text warning; required
├── assets/covers/<name>.jpg    optional custom cover bytes
├── assets/memory-photos/<name>.jpg  optional memory-photo bytes
└── pending/<id>.zip            optional private pending bundle from an earlier restore
```

Only JPEG/PNG/WebP assets are allowed. Pending bundles are themselves validated version-1 ZIPs with the same no-music and size rules; they are not opaque unvalidated payloads. The outer JSON lists them; the `pending` array length is the pending-bundle count. A backup made while pending items exist includes those bundles, so a second backup does not lose unresolved work.

### `backup.json` shape

The following is a schematic example, not data from a real phone. Numbers in the actual `preferences` array carry an explicit type so an integer is not confused with a float or long.

```json
{
  "format": "lyrics-sync-backup",
  "version": 1,
  "createdAt": "2026-12-07T12:00:00Z",
  "appVersion": "3.33.0",
  "musicFilesIncluded": false,
  "preferences": [
    { "store": "lyrics_sync", "key": "theme", "type": "int", "value": 1 },
    { "store": "lyrics_sync", "key": "eq_presets", "type": "stringSet", "value": ["Rock"] },
    { "store": "lyrics_sync", "key": "plays:content://media/external/audio/media/41", "type": "int", "value": 7 },
    { "store": "replay_heatmap", "key": "song:1a2b3c4d", "type": "string", "value": "[0,2,0]" }
  ],
  "songs": [
    {
      "id": "track-1a2b3c4d",
      "uri": "content://media/external/audio/media/41",
      "title": "Example",
      "artist": "Artist",
      "album": "Album",
      "durationMs": 213000,
      "fileName": "artist - example.mp3",
      "path": "/old/phone/Music/artist - example.mp3",
      "albumKey": "id:9"
    }
  ],
  "files": [
    {
      "kind": "lyrics",
      "id": "track-1a2b3c4d",
      "meta": "title=Example\nartist=Artist\naudio=\nsource=manual\nduration=213000\nupdated=1\n",
      "lrc": "[ti:Example]\n[ar:Artist]\n[00:01.00]First line\n"
    },
    {
      "kind": "sibling",
      "uri": "content://media/external/audio/media/41",
      "fileName": "artist - example.lrc",
      "text": "[00:02.00]Sidecar line\n"
    },
    {
      "kind": "cover",
      "albumKeys": ["id:9"],
      "path": "assets/covers/cover-0.jpg",
      "size": 12345,
      "sha256": "64-hex-characters"
    },
    {
      "kind": "memoryPhoto",
      "uri": "content://example/photo/7",
      "songUri": "content://media/external/audio/media/41",
      "path": "assets/memory-photos/photo-0.jpg",
      "size": 2345,
      "sha256": "64-hex-characters"
    }
  ],
  "assets": [
    { "path": "assets/covers/cover-0.jpg", "size": 12345, "sha256": "64-hex-characters" }
  ],
  "pending": []
}
```

`preferences` contains every actual preference with a supported SharedPreferences value type, including unknown current keys, with `store`, `key`, `type` (`boolean`, `int`, `long`, `float`, `string`, or `stringSet`), and `value`. `songs` is the portable catalog; a legacy song may have an empty old ID/URI, which remains migration/pending data rather than being invented. `files` contains app lyrics, readable sidecar lyrics, custom covers, and memory photos. `coverUnreadable` and `memoryPhotoUnreadable` records retain the original assignment/reference and error text when bytes cannot be read as images. Raw old IDs/URIs are migration data, not destinations. The `pending` array lists nested pending bundles, sizes, and hashes; it does not replace the need to retain their contents. Device-local bookkeeping (`library_path`, scan/permission timestamps, `track_count`, and `theme_revision`) is included for a complete readable snapshot but is deliberately not applied on another phone; the target phone keeps its own values. JSON integer fields (including `version`, durations, and descriptor sizes) must be integers, not decimals that are truncated.

### Validation and resource limits

The reader rejects the file before preview or restore when any of these is true:

- not a ZIP, truncated/CRC-damaged, encrypted, duplicate entry, missing `backup.json`, missing/altered `README.txt` warning, malformed JSON, wrong `format`, missing/non-integer `version`, or `version != 1` (including a newer version);
- more than 8,192 entries, more than 128 MiB total uncompressed bytes, more than 16 MiB in one entry, more than 8 MiB for `backup.json`, more than 5,000 catalog songs, or more than 4,096 assets;
- an absolute path, backslash, empty/`.`/`..` segment, NUL, unknown entry, nested path outside the approved layout, or a canonical path that escapes the private staging root;
- an audio extension, non-image bytes in an image asset (including audio renamed with an image extension), or an asset outside `assets/covers/` and `assets/memory-photos/`; a missing, extra, duplicate, wrong-size, or wrong-SHA-256 asset;
- fractional JSON integers, invalid preference types/stores, invalid song references, invalid pending bundle, or a reference to an asset not present in the ZIP.

The input picker stream is first copied to a private cache file with a hard **64 MiB compressed-size cap**. ZIP reading is bounded while decompressing, so a small zip bomb cannot exhaust memory or disk. No entry is extracted directly over an app data file.

## 4. Exact file-by-file changes

### New files and view IDs

New source files:

1. `app/src/main/java/com/lyricssync/app/backup/BackupFormat.kt` — dependency-free JSON, ZIP validation, song matching, and pure reference-rewrite rules.
2. `app/src/main/java/com/lyricssync/app/backup/BackupRestore.kt` — Android file/preference adapter, backup collection, staging/rollback, pending bundles, and scan retry.
3. `app/src/test/java/com/lyricssync/app/BackupRestoreTest.kt` — JUnit 4 tests for JSON/ZIP saving and reading, matching, reference rewriting, and failure cases.

New view IDs: **none**. The two Settings rows reuse `SettingRow.Entry`; preview, Merge/Replace, Replace confirmation, and progress UI are built programmatically with local view references in `SettingsActivity`. No new layout, drawable, string resource, manifest activity, service, receiver, or permission is required. `app/build.gradle.kts` remains unchanged (JUnit 4.13.2 is already present).

The full proposed code for the new files follows. Modified existing files are listed after it with exact insertion/replacement points.

### 4.1 New `app/src/main/java/com/lyricssync/app/backup/BackupFormat.kt`

```kotlin
package com.lyricssync.app.backup

import com.lyricssync.app.media.Track
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Portable identity captured from one old-phone Track. Old IDs are migration data only. */
data class BackupSongRef(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val fileName: String,
    val path: String,
    val albumKey: String
) {
    companion object {
        fun fromTrack(track: Track): BackupSongRef {
            val fileName = track.folder.substringAfterLast('/')
                .ifBlank { track.uri.substringAfterLast('/') }
            return BackupSongRef(
                id = "track-" + track.uri.hashCode().toUInt().toString(16),
                uri = track.uri,
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationMs = track.durationMs,
                fileName = fileName,
                path = track.folder,
                albumKey = track.albumKey
            )
        }
    }
}

sealed class BackupMatch {
    data class Matched(val ref: BackupSongRef, val track: Track, val method: String) : BackupMatch()
    data class Unmatched(val reason: String) : BackupMatch()
}

/** Unique metadata first, unique file name second; ambiguity is never guessed. */
object BackupSongMatcher {
    fun match(ref: BackupSongRef, library: List<Track>): BackupMatch {
        val metadata = library.filter { track ->
            normalize(ref.title) == normalize(track.title) &&
                normalize(ref.artist) == normalize(track.artist) &&
                normalize(ref.album) == normalize(track.album) &&
                durationCompatible(ref.durationMs, track.durationMs)
        }
        if (metadata.size == 1) {
            return BackupMatch.Matched(ref, metadata.single(), "title/artist/album/duration")
        }
        // Ambiguous metadata is not a match by itself. A unique file name may
        // disambiguate it; otherwise the result remains pending below.
        val byName = if (ref.fileName.isBlank()) emptyList<Track>() else library.filter {
            normalize(ref.fileName) == normalize(it.folder.substringAfterLast('/')) ||
                normalize(ref.fileName) == normalize(it.uri.substringAfterLast('/'))
        }
        if (byName.size == 1) {
            return BackupMatch.Matched(ref, byName.single(), "file name")
        }
        return BackupMatch.Unmatched(
            if (byName.size > 1) "ambiguous file name" else "song not found"
        )
    }

    fun normalize(raw: String): String {
        val nfc = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        return nfc.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    }

    fun durationCompatible(oldDuration: Long, newDuration: Long): Boolean {
        if (oldDuration <= 0L || newDuration <= 0L) return true
        return kotlin.math.abs(oldDuration - newDuration) <= 1_000L
    }
}

/**
 * Small strict JSON codec. It deliberately has no Android or third-party dependency,
 * so the format and its tests run on the desktop JVM as well as on the phone.
 * Supported values are null, Boolean, Number, String, List, and Map<String, *>.
 */
object BackupJson {
    fun parse(text: String): Any? = Parser(text).parseDocument()

    fun stringify(value: Any?): String = buildString { write(value, 0) }

    private fun StringBuilder.write(value: Any?, depth: Int) {
        when (value) {
            null -> append("null")
            is String -> string(value)
            is Boolean -> append(value.toString())
            is Double -> {
                require(value.isFinite()) { "Non-finite JSON number" }
                append(value.toString())
            }
            is Float -> {
                require(value.isFinite()) { "Non-finite JSON number" }
                append(value.toString())
            }
            is Number -> append(value.toString())
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    append("{}")
                    return
                }
                append("{\n")
                val entries = value.entries.toList()
                entries.forEachIndexed { index, entry ->
                    val key = entry.key as? String
                        ?: throw IllegalArgumentException("JSON object keys must be strings")
                    indent(depth + 1)
                    string(key)
                    append(": ")
                    write(entry.value, depth + 1)
                    if (index < entries.lastIndex) append(',')
                    append('\n')
                }
                indent(depth)
                append('}')
            }
            is Iterable<*> -> {
                val values = value.toList()
                if (values.isEmpty()) {
                    append("[]")
                    return
                }
                append("[\n")
                values.forEachIndexed { index, item ->
                    indent(depth + 1)
                    write(item, depth + 1)
                    if (index < values.lastIndex) append(',')
                    append('\n')
                }
                indent(depth)
                append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON value: ${value::class.java.name}")
        }
    }

    private fun StringBuilder.indent(depth: Int) {
        repeat(depth * 2) { append(' ') }
    }

    private fun StringBuilder.string(value: String) {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else append(ch)
            }
        }
        append('"')
    }

    private class Parser(private val text: String) {
        private var at = 0

        fun parseDocument(): Any? {
            whitespace()
            val result = value(0)
            whitespace()
            if (at != text.length) fail()
            return result
        }

        private fun value(depth: Int): Any? {
            if (depth > 64) fail()
            whitespace()
            if (at >= text.length) fail()
            return when (text[at]) {
                '{' -> objectValue(depth + 1)
                '[' -> arrayValue(depth + 1)
                '"' -> stringValue()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> numberValue()
            }
        }

        private fun objectValue(depth: Int): Map<String, Any?> {
            expect('{')
            whitespace()
            val out = LinkedHashMap<String, Any?>()
            if (take('}')) return out
            while (true) {
                whitespace()
                if (at >= text.length || text[at] != '"') fail()
                val key = stringValue()
                whitespace()
                expect(':')
                out[key] = value(depth)
                whitespace()
                if (take('}')) return out
                expect(',')
            }
        }

        private fun arrayValue(depth: Int): List<Any?> {
            expect('[')
            whitespace()
            val out = ArrayList<Any?>()
            if (take(']')) return out
            while (true) {
                out += value(depth)
                whitespace()
                if (take(']')) return out
                expect(',')
            }
        }

        private fun stringValue(): String {
            expect('"')
            val out = StringBuilder()
            while (at < text.length) {
                when (val ch = text[at++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (at >= text.length) fail()
                        when (val escaped = text[at++]) {
                            '"', '\\', '/' -> out.append(escaped)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (at + 4 > text.length) fail()
                                val hex = text.substring(at, at + 4)
                                val code = hex.toIntOrNull(16) ?: fail()
                                out.append(code.toChar())
                                at += 4
                            }
                            else -> fail()
                        }
                    }
                    else -> {
                        if (ch < ' ') fail()
                        out.append(ch)
                    }
                }
            }
            fail()
        }

        private fun numberValue(): Number {
            val start = at
            if (take('-') && at >= text.length) fail()
            if (take('0')) {
                if (at < text.length && text[at].isDigit()) fail()
            } else {
                digits()
            }
            var floating = false
            if (take('.')) {
                floating = true
                digits()
            }
            if (at < text.length && (text[at] == 'e' || text[at] == 'E')) {
                floating = true
                at++
                if (at < text.length && (text[at] == '+' || text[at] == '-')) at++
                digits()
            }
            val raw = text.substring(start, at)
            if (floating) {
                return raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail()
            }
            return raw.toLongOrNull() ?: fail()
        }

        private fun digits() {
            val start = at
            while (at < text.length && text[at].isDigit()) at++
            if (start == at) fail()
        }

        private fun <T> literal(raw: String, result: T): T {
            if (!text.startsWith(raw, at)) fail()
            at += raw.length
            return result
        }

        private fun whitespace() {
            while (at < text.length && text[at].isWhitespace()) at++
        }

        private fun expect(ch: Char) {
            if (!take(ch)) fail()
        }

        private fun take(ch: Char): Boolean {
            if (at < text.length && text[at] == ch) {
                at++
                return true
            }
            return false
        }

        private fun fail(): Nothing = throw IllegalArgumentException("Invalid JSON at character $at")
    }
}

/** One typed SharedPreferences value in the readable document. */
data class BackupPref(
    val store: String,
    val key: String,
    val type: String,
    val value: Any?
)

data class BackupMappings(
    val uris: Map<String, String> = emptyMap(),
    val ids: Map<String, String> = emptyMap(),
    val hashes: Map<String, String> = emptyMap(),
    val albums: Map<String, String> = emptyMap()
)

sealed class BackupTransformResult {
    data class Applied(val key: String, val value: Any?) : BackupTransformResult()
    data class Pending(val reason: String) : BackupTransformResult()
}

/**
 * Pure reference rewriting. List-valued records are all-or-nothing: if one song is
 * unresolved, the complete original list stays pending instead of being partially
 * rewritten and losing its order or an unresolved entry.
 */
object BackupTransform {
    private val uriPrefixes = listOf("title:", "artist:", "lyric_offset:", "genre:", "plays:")
    private val hashPrefixes = listOf("song:", "line:", "photo:", "identity:")
    private val listKeys = setOf("queue", "recent_played", "play_log", "bookmarks", "autofill_fails", "points")

    fun apply(pref: BackupPref, mappings: BackupMappings): BackupTransformResult {
        val key = pref.key
        uriPrefixes.firstOrNull { key.startsWith(it) }?.let { prefix ->
            val oldUri = key.removePrefix(prefix)
            val newUri = mappings.uris[oldUri] ?: return BackupTransformResult.Pending("unmatched $oldUri")
            return BackupTransformResult.Applied(prefix + newUri, pref.value)
        }
        hashPrefixes.firstOrNull { key.startsWith(it) }?.let { prefix ->
            val oldHash = key.removePrefix(prefix)
            val newHash = mappings.hashes[oldHash] ?: return BackupTransformResult.Pending("unmatched legacy hash $oldHash")
            val value = if (prefix == "identity:") {
                val oldUri = pref.value as? String
                    ?: return BackupTransformResult.Pending("invalid identity value")
                mappings.uris[oldUri] ?: return BackupTransformResult.Pending("unmatched identity $oldUri")
            } else pref.value
            return BackupTransformResult.Applied(prefix + newHash, value)
        }
        if (key.startsWith("art:")) {
            val oldAlbum = key.removePrefix("art:")
            val newAlbum = mappings.albums[oldAlbum]
                ?: return BackupTransformResult.Pending("unmatched album $oldAlbum")
            return BackupTransformResult.Applied("art:$newAlbum", pref.value)
        }
        if (key.startsWith("playlist:")) {
            return listValue(pref, mappings, { it }, { value -> value.joinToString("\n") })
        }
        if (key in listKeys) {
            return when (pref.store) {
                "resume_points" -> listValue(pref, mappings, { line ->
                    line.substringBeforeLast('|')
                }, { values -> values.joinToString("\n") { it } })
                else -> listValue(pref, mappings, { raw ->
                    when {
                        raw.startsWith("plays:") -> raw.removePrefix("plays:")
                        raw.contains('\u001F') -> raw.substringBefore('\u001F')
                        raw.count { it == ':' } >= 2 && raw.substringBefore(':').toIntOrNull() != null ->
                            raw.substring(raw.indexOf(':') + 1, raw.lastIndexOf(':'))
                        else -> raw
                    }
                }, { values -> values.joinToString("\n") { it } })
            }
        }
        // Device-wide values, including EQ presets and playlist names, need no rewrite.
        return BackupTransformResult.Applied(key, pref.value)
    }

    private fun listValue(
        pref: BackupPref,
        mappings: BackupMappings,
        uriOf: (String) -> String,
        join: (List<String>) -> String
    ): BackupTransformResult {
        val rawValues: List<String> = when (val value = pref.value) {
            is String -> if (value.isEmpty()) emptyList() else value.split('\n')
            is Iterable<*> -> value.map { it as? String ?: return BackupTransformResult.Pending("invalid string set") }
            else -> return BackupTransformResult.Pending("invalid list value")
        }
        val entries = rawValues.filter { it.isNotBlank() }
        val malformed = when {
            pref.key == "play_log" -> entries.any { !validPlayLog(it) }
            pref.store == "resume_points" -> entries.any { !validResumePoint(it) }
            pref.key == "autofill_fails" -> entries.any { !validAutofillFailure(it) }
            else -> false
        }
        if (malformed) return BackupTransformResult.Pending("malformed legacy list entry")
        val uris = entries.map(uriOf)
        if (uris.any { it !in mappings.uris }) {
            return BackupTransformResult.Pending("one or more songs are unmatched")
        }
        val transformed = rawValues.map { raw ->
            if (raw.isBlank()) return@map raw
            val oldUri = uriOf(raw)
            val newUri = mappings.uris.getValue(oldUri)
            when {
                pref.key == "play_log" -> {
                    val first = raw.indexOf(':')
                    val last = raw.lastIndexOf(':')
                    raw.substring(0, first + 1) + newUri + raw.substring(last)
                }
                pref.key == "autofill_fails" && raw.contains('\u001F') ->
                    newUri + raw.substring(raw.indexOf('\u001F'))
                pref.store == "resume_points" && raw.contains('|') ->
                    newUri + raw.substring(raw.lastIndexOf('|'))
                else -> newUri
            }
        }
        val value: Any? = when (pref.value) {
            is Set<*> -> transformed.toSet()
            is List<*> -> transformed
            else -> join(transformed)
        }
        return BackupTransformResult.Applied(pref.key, value)
    }

    private fun validPlayLog(raw: String): Boolean {
        val first = raw.indexOf(':')
        val last = raw.lastIndexOf(':')
        if (first <= 0 || last <= first) return false
        val uri = raw.substring(first + 1, last)
        return raw.substring(0, first).toIntOrNull() != null &&
            uri.isNotEmpty() && raw.substring(last + 1).toIntOrNull()?.let { it > 0 } == true
    }

    private fun validResumePoint(raw: String): Boolean {
        val at = raw.lastIndexOf('|')
        return at > 0 && raw.substring(0, at).isNotEmpty() &&
            raw.substring(at + 1).toLongOrNull() != null
    }

    private fun validAutofillFailure(raw: String): Boolean {
        val at = raw.lastIndexOf('\u001F')
        return at > 0 && raw.substring(0, at).isNotEmpty() &&
            raw.substring(at + 1).toLongOrNull() != null
    }
}

/** A validated ZIP and its approved binary assets. */
data class BackupArchive(
    val document: Map<String, Any?>,
    val assets: Map<String, ByteArray>,
    val pending: Map<String, ByteArray>
) {
    val version: Int get() = (document["version"] as? Number)?.toInt() ?: -1
}

/** ZIP reader/writer with path, size, version, asset, and zip-bomb checks. */
object BackupArchive {
    const val FORMAT = "lyrics-sync-backup"
    const val VERSION = 1
    const val MAX_JSON_BYTES = 8 * 1024 * 1024
    const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 128 * 1024 * 1024
    const val MAX_ENTRIES = 8_192
    const val MAX_ASSETS = 4_096
    const val README = "Lyrics Sync backup. This ZIP is NOT encrypted. Anyone with it can read lyrics, settings, play history, and covers. Music files are not included.\n"

    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp")

    fun write(
        document: Map<String, Any?>,
        assets: Map<String, ByteArray>,
        output: OutputStream,
        pending: Map<String, ByteArray> = emptyMap(),
        progress: (String) -> Unit = {}
    ) {
        require(document["format"] == FORMAT) { "Wrong backup format" }
        require(document["version"] is Long && document["version"] == VERSION.toLong()) {
            "Unsupported backup version"
        }
        require(assets.size <= MAX_ASSETS) { "Too many assets" }
        require(assets.size + pending.size + 2 <= MAX_ENTRIES) { "Too many ZIP entries" }
        val complete = LinkedHashMap(document)
        complete["assets"] = assets.keys.sorted().map { path ->
            val bytes = assets.getValue(path)
            require(isAssetPath(path)) { "Unapproved asset path: $path" }
            require(isImageBytes(bytes)) { "Asset is not a JPEG, PNG, or WebP image: $path" }
            linkedMapOf(
                "path" to path,
                "size" to bytes.size.toLong(),
                "sha256" to sha256(bytes)
            )
        }
        complete["pending"] = pending.keys.sorted().map { path ->
            val bytes = pending.getValue(path)
            require(isPendingPath(path)) { "Unapproved pending path: $path" }
            linkedMapOf(
                "path" to path,
                "size" to bytes.size.toLong(),
                "sha256" to sha256(bytes)
            )
        }
        val json = BackupJson.stringify(complete).toByteArray(Charsets.UTF_8)
        require(json.size <= MAX_JSON_BYTES) { "backup.json is too large" }
        val readmeBytes = README.toByteArray(Charsets.UTF_8)
        val allBytes = assets.values + pending.values
        require(allBytes.all { it.size <= MAX_ENTRY_BYTES }) { "A ZIP entry is too large" }
        require(json.size + readmeBytes.size + allBytes.sumOf { it.size.toLong() } <= MAX_TOTAL_BYTES) {
            "Backup expands beyond the total size limit"
        }
        // A pending bundle is not an opaque payload: validate its own format,
        // assets, paths, and no-music rules before writing it into the outer ZIP.
        pending.values.forEach { bytes -> read(ByteArrayInputStream(bytes), 1) }
        ZipOutputStream(output.buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                require(isAllowedEntry(name)) { "Unapproved ZIP path: $name" }
                val entry = ZipEntry(name)
                entry.time = 0L
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
                progress(name)
            }
            put("backup.json", json)
            put("README.txt", readmeBytes)
            assets.keys.sorted().forEach { put(it, assets.getValue(it)) }
            pending.keys.sorted().forEach { put(it, pending.getValue(it)) }
        }
    }

    fun read(input: InputStream): BackupArchive = read(input, 0)

    private fun read(input: InputStream, depth: Int): BackupArchive {
        require(depth <= 1) { "Pending backup nesting is too deep" }
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0
        var entryCount = 0
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || !isAllowedEntry(entry.name)) {
                    throw IllegalArgumentException("Unsafe or unknown ZIP entry: ${entry.name}")
                }
                if (entries.containsKey(entry.name)) throw IllegalArgumentException("Duplicate ZIP entry")
                if (++entryCount > MAX_ENTRIES) throw IllegalArgumentException("Too many ZIP entries")
                val limit = when {
                    entry.name == "backup.json" -> MAX_JSON_BYTES
                    entry.name == "README.txt" -> 16 * 1024
                    else -> MAX_ENTRY_BYTES
                }
                if (entry.size > limit) throw IllegalArgumentException("ZIP entry is too large")
                val bytes = readBounded(zip, limit)
                total += bytes.size
                if (total > MAX_TOTAL_BYTES) throw IllegalArgumentException("ZIP expands beyond the size limit")
                entries[entry.name] = bytes
                zip.closeEntry()
            }
        }
        val json = entries.remove("backup.json")
            ?: throw IllegalArgumentException("Missing backup.json")
        val readme = entries.remove("README.txt")
            ?: throw IllegalArgumentException("Missing README.txt")
        require(readme.contentEquals(README.toByteArray(Charsets.UTF_8))) { "Missing or altered backup warning" }
        val parsed = BackupJson.parse(String(json, Charsets.UTF_8)) as? Map<*, *>
            ?: throw IllegalArgumentException("backup.json must contain an object")
        @Suppress("UNCHECKED_CAST")
        val document = parsed as Map<String, Any?>
        require(document["format"] == FORMAT) { "Wrong backup format" }
        require(document["version"] is Long && document["version"] == VERSION.toLong()) {
            "Unsupported or unknown backup version"
        }
        val assetBytes = LinkedHashMap<String, ByteArray>()
        val pendingBytes = LinkedHashMap<String, ByteArray>()
        entries.forEach { (name, bytes) ->
            if (name.startsWith("assets/")) assetBytes[name] = bytes
            else if (name.startsWith("pending/")) pendingBytes[name] = bytes
            else throw IllegalArgumentException("Unknown ZIP entry")
        }
        require(assetBytes.size <= MAX_ASSETS) { "Too many assets" }
        validateAssets(document, assetBytes)
        validatePending(document, pendingBytes)
        if (depth == 1) require(pendingBytes.isEmpty()) { "Nested pending bundles are not allowed" }
        pendingBytes.forEach { entry -> read(ByteArrayInputStream(entry.value), depth + 1) }
        return BackupArchive(document, assetBytes, pendingBytes)
    }

    private fun validateAssets(document: Map<String, Any?>, actual: Map<String, ByteArray>) {
        val descriptors = document["assets"] as? List<*>
            ?: throw IllegalArgumentException("Missing assets array")
        val seen = HashSet<String>()
        descriptors.forEach { raw ->
            val item = raw as? Map<*, *> ?: throw IllegalArgumentException("Invalid asset descriptor")
            val path = item["path"] as? String ?: throw IllegalArgumentException("Invalid asset path")
            require(isAssetPath(path) && seen.add(path)) { "Invalid or duplicate asset" }
            val bytes = actual[path] ?: throw IllegalArgumentException("Missing asset: $path")
            require(isImageBytes(bytes)) { "Asset is not a JPEG, PNG, or WebP image: $path" }
            val size = item["size"] as? Long
                ?: throw IllegalArgumentException("Asset size must be a JSON integer")
            require(size == bytes.size.toLong()) { "Asset size mismatch" }
            val hash = item["sha256"] as? String ?: throw IllegalArgumentException("Missing asset hash")
            require(hash.equals(sha256(bytes), ignoreCase = true)) { "Asset hash mismatch" }
        }
        require(seen == actual.keys) { "Unreferenced asset in ZIP" }
    }

    private fun validatePending(document: Map<String, Any?>, actual: Map<String, ByteArray>) {
        val descriptors = document["pending"] as? List<*>
            ?: throw IllegalArgumentException("Missing pending array")
        val seen = HashSet<String>()
        descriptors.forEach { raw ->
            val item = raw as? Map<*, *> ?: throw IllegalArgumentException("Invalid pending descriptor")
            val path = item["path"] as? String ?: throw IllegalArgumentException("Invalid pending path")
            require(isPendingPath(path) && seen.add(path)) { "Invalid or duplicate pending bundle" }
            val bytes = actual[path] ?: throw IllegalArgumentException("Missing pending bundle: $path")
            require((item["size"] as? Long) == bytes.size.toLong()) { "Pending size mismatch" }
            val hash = item["sha256"] as? String ?: throw IllegalArgumentException("Missing pending hash")
            require(hash.equals(sha256(bytes), ignoreCase = true)) { "Pending hash mismatch" }
        }
        require(seen == actual.keys) { "Unreferenced pending bundle in ZIP" }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            if (out.size() + count > limit) throw IllegalArgumentException("ZIP entry is too large")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    fun isAllowedEntry(name: String): Boolean =
        name == "backup.json" || name == "README.txt" || isAssetPath(name) || isPendingPath(name)

    private fun isAssetPath(name: String): Boolean {
        val parts = safeParts(name) ?: return false
        if (parts.size != 3 || parts[0] != "assets") return false
        if (parts[1] != "covers" && parts[1] != "memory-photos") return false
        return parts[2].substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions
    }

    private fun isPendingPath(name: String): Boolean {
        val parts = safeParts(name) ?: return false
        return parts.size == 2 && parts[0] == "pending" &&
            parts[1].substringAfterLast('.', "").equals("zip", ignoreCase = true)
    }

    private fun safeParts(name: String): List<String>? {
        if (name.isBlank() || name.startsWith('/') || name.contains('\\') || name.contains('\u0000')) return null
        val parts = name.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.contains(':') }) return null
        return parts
    }

    internal fun isImageBytes(bytes: ByteArray): Boolean {
        fun starts(vararg values: Int): Boolean = values.indices.all { index ->
            index < bytes.size && (bytes[index].toInt() and 0xff) == values[index]
        }
        val jpeg = starts(0xff, 0xd8, 0xff)
        val png = starts(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val webp = bytes.size >= 12 &&
            starts(0x52, 0x49, 0x46, 0x46) &&
            bytes.copyOfRange(8, 12).decodeToString() == "WEBP"
        return jpeg || png || webp
    }

    fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
```

### 4.2 New `app/src/main/java/com/lyricssync/app/backup/BackupRestore.kt`

```kotlin
package com.lyricssync.app.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.lyricssync.app.LyricsStore
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

enum class RestoreMode { MERGE, REPLACE }

data class BackupInspection(
    val archive: BackupArchive,
    val readableJson: String,
    val pendingBundles: Int
)

data class RestoreResult(
    val matchedSongs: Int,
    /** Number of retained pending bundles, not a count of individual records. */
    val pendingItems: Int,
    val warnings: List<String>
)

/** Android adapter. All public work is called on a worker, never on the UI thread. */
class BackupRestore(context: Context) {
    companion object {
        // All activity instances share this monitor; per-activity executors do
        // not provide cross-activity transaction isolation.
        private val operationLock = Any()
    }

    private val app = context.applicationContext
    private val main: SharedPreferences get() = Prefs(app).raw
    private val heatmap: SharedPreferences get() =
        app.getSharedPreferences("replay_heatmap", Context.MODE_PRIVATE)
    private val resume: SharedPreferences get() =
        app.getSharedPreferences("resume_points", Context.MODE_PRIVATE)

    private val deviceOnly = setOf(
        "library_path", "track_count", "permission_asked", "notif_asked",
        "tag_pass_done_at", "autofill_done_at", "listening_export_at", "theme_revision"
    )

    /** Remember the original URI for hash-only stores before taking a snapshot. */
    fun rememberIdentities(library: List<Track>) = synchronized(operationLock) {
        val editor = main.edit()
        library.forEach { track ->
            val key = "identity:" + hash(track.uri)
            if (main.getString(key, null) == null) editor.putString(key, track.uri)
        }
        editor.apply()
    }

    fun createBackup(
        library: List<Track>,
        output: OutputStream,
        progress: (String) -> Unit = {}
    ) = synchronized(operationLock) {
        rememberIdentities(library)
        val assets = LinkedHashMap<String, ByteArray>()
        val files = collectFiles(library, assets)
        val (pendingBytes, pendingInfo) = collectPendingBundles()
        val document = linkedMapOf<String, Any?>(
            "format" to BackupArchive.FORMAT,
            "version" to BackupArchive.VERSION.toLong(),
            "createdAt" to java.time.Instant.now().toString(),
            "appVersion" to app.packageManager.getPackageInfo(app.packageName, 0).versionName,
            "musicFilesIncluded" to false,
            "preferences" to collectPreferences().map { prefJson(it) },
            "songs" to library.map { BackupSongRef.fromTrack(it).json() },
            "files" to files,
            "pending" to pendingInfo
        )
        @Suppress("UNCHECKED_CAST")
        val wireDocument = BackupJson.parse(BackupJson.stringify(document)) as Map<String, Any?>
        validateDocument(wireDocument)
        validateFileAssets(BackupArchive(wireDocument, assets, pendingBytes))
        BackupArchive.write(document, assets, output, pendingBytes, progress)
    }

    /** Validation/preview only: this method never writes a live preference or data file. */
    fun inspect(input: InputStream): BackupInspection {
        val archive = BackupArchive.read(input)
        validateDocument(archive.document)
        validateFileAssets(archive)
        return BackupInspection(
            archive = archive,
            readableJson = BackupJson.stringify(archive.document),
            pendingBundles = archive.pending.size
        )
    }

    fun restore(
        archive: BackupArchive,
        mode: RestoreMode,
        library: List<Track>,
        progress: (String) -> Unit = {}
    ): RestoreResult = synchronized(operationLock) {
        restoreInternal(archive, mode, library, false, null, progress)
    }

    /** Called by PlayerActivity after a fresh library snapshot is available. */
    fun retryPending(library: List<Track>) = synchronized(operationLock) {
        storedPendingFiles().forEach { file ->
            try {
                val archive = refreshUnreadablePhotos(BackupArchive.read(file.inputStream()))
                validateDocument(archive.document)
                validateFileAssets(archive)
                restoreInternal(archive, RestoreMode.MERGE, library, true, file) { }
            } catch (_: Throwable) {
                // Keep the original bundle. A later scan can retry it; other bundles
                // are still given a chance to resolve.
            }
        }
    }

    /** Recover an interrupted commit before allowing another restore. */
    fun recover() = synchronized(operationLock) {
        val root = File(app.filesDir, ".backup-transactions")
        root.listFiles().orEmpty().filter { File(it, "journal").exists() }.forEach { transaction ->
            rollbackFromDisk(transaction)
        }
    }

    // ------------------------------------------------------------- collection

    private fun collectPreferences(): List<BackupPref> {
        val result = ArrayList<BackupPref>()
        listOf("lyrics_sync" to main, "replay_heatmap" to heatmap, "resume_points" to resume)
            .forEach { (store, prefs) ->
                prefs.all.forEach { (key, value) ->
                    val type = when (value) {
                        is Boolean -> "boolean"
                        is Int -> "int"
                        is Long -> "long"
                        is Float -> "float"
                        is String -> "string"
                        is Set<*> -> "stringSet"
                        else -> throw IllegalArgumentException("Unsupported preference $store/$key")
                    }
                    result += BackupPref(store, key, type, value)
                }
            }
        return result
    }

    private fun collectFiles(library: List<Track>, assets: MutableMap<String, ByteArray>): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        val store = LyricsStore.library(app.filesDir)
        store.songs().forEach { song ->
            val dir = store.folder(song.id)
            out += linkedMapOf<String, Any?>(
                "kind" to "lyrics",
                "id" to song.id,
                "meta" to File(dir, "meta.txt").takeIf { it.exists() }?.readText().orEmpty(),
                "lrc" to song.lrc,
                "title" to song.title,
                "artist" to song.artist,
                "album" to "",
                "durationMs" to song.durationMs,
                "fileName" to song.audioName.orEmpty(),
                "source" to song.source,
                "updatedAt" to song.updatedAt
            )
        }
        library.forEach { track ->
            val sibling = runCatching { MediaRepository.siblingLrc(track.folder) }.getOrNull()
            if (sibling != null && sibling.isFile) {
                out += linkedMapOf<String, Any?>(
                    "kind" to "sibling",
                    "uri" to track.uri,
                    "fileName" to sibling.name,
                    "text" to sibling.readText()
                )
            }
        }

        val assignments = main.all.filterKeys { it.startsWith("art:") }
            .mapNotNull { (key, value) -> (value as? String)?.let { key.removePrefix("art:") to it } }
            .groupBy { it.second }
        val artDir = File(app.filesDir, "albumart")
        val seenCoverNames = HashSet<String>()
        artDir.listFiles().orEmpty().filter { it.isFile }
            .sortedBy { it.name }
            .forEachIndexed { index, file ->
                seenCoverNames += file.name
                val albumKeys = assignments[file.name].orEmpty().map { it.first }
                val bytes = runCatching { file.readBytes() }.getOrNull()
                if (bytes == null || !BackupArchive.isImageBytes(bytes)) {
                    out += linkedMapOf<String, Any?>(
                        "kind" to "coverUnreadable",
                        "albumKeys" to albumKeys,
                        "fileName" to file.name,
                        "error" to "The cover could not be read as an image; its assignment is retained"
                    )
                } else {
                    val path = "assets/covers/cover-$index.${imageExtension(bytes)}"
                    assets[path] = bytes
                    out += linkedMapOf<String, Any?>(
                        "kind" to "cover",
                        "albumKeys" to albumKeys,
                        "fileName" to file.name,
                        "path" to path,
                        "size" to bytes.size.toLong(),
                        "sha256" to BackupArchive.sha256(bytes)
                    )
                }
            }

        // An assignment can point at a missing file or a path outside the
        // direct albumart listing. Keep that reference explicitly pending.
        assignments.forEach { (fileName, pairs) ->
            if (fileName !in seenCoverNames) {
                out += linkedMapOf<String, Any?>(
                    "kind" to "coverUnreadable",
                    "albumKeys" to pairs.map { it.first },
                    "fileName" to fileName,
                    "error" to "The assigned cover file is missing or unreadable; its reference is retained"
                )
            }
        }

        main.all.filterKeys { it.startsWith("photo:") }.forEach { (key, value) ->
            val uri = value as? String
            val bytes = uri?.let { readPhoto(it) }
            if (bytes == null) {
                out += linkedMapOf<String, Any?>(
                    "kind" to "memoryPhotoUnreadable",
                    "songHash" to key.removePrefix("photo:"),
                    "uri" to uri,
                    "error" to "The original photo could not be read; its reference is retained"
                )
            } else {
                val path = "assets/memory-photos/photo-${assets.keys.count { it.startsWith("assets/memory-photos/") }}.${imageExtension(bytes)}"
                assets[path] = bytes
                out += linkedMapOf<String, Any?>(
                    "kind" to "memoryPhoto",
                    "songHash" to key.removePrefix("photo:"),
                    "uri" to uri,
                    "path" to path,
                    "size" to bytes.size.toLong(),
                    "sha256" to BackupArchive.sha256(bytes)
                )
            }
        }
        return out
    }

    private fun readPhoto(uri: String): ByteArray? = runCatching {
        val parsed = Uri.parse(uri)
        val type = app.contentResolver.getType(parsed)
        if (type != null && !type.startsWith("image/")) return@runCatching null
        app.contentResolver.openInputStream(parsed)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                if (out.size() + count > BackupArchive.MAX_ENTRY_BYTES) return@runCatching null
                out.write(buffer, 0, count)
            }
            out.toByteArray().takeIf { BackupArchive.isImageBytes(it) }
        }
    }.getOrNull()

    /** Retry-only: never changes live data; rereads an expired photo URI if possible. */
    private fun refreshUnreadablePhotos(archive: BackupArchive): BackupArchive {
        val assets = LinkedHashMap(archive.assets)
        var changed = false
        val files = readFiles(archive.document).map { file ->
            if (file["kind"] != "memoryPhotoUnreadable") return@map file
            val uri = file["uri"] as? String ?: return@map file
            val bytes = readPhoto(uri) ?: return@map file
            val path = "assets/memory-photos/retry-${UUID.randomUUID()}.${imageExtension(bytes)}"
            assets[path] = bytes
            changed = true
            LinkedHashMap(file).apply {
                this["kind"] = "memoryPhoto"
                this["path"] = path
                this["size"] = bytes.size.toLong()
                this["sha256"] = BackupArchive.sha256(bytes)
                remove("error")
            }
        }
        if (!changed) return archive
        val document = LinkedHashMap(archive.document)
        document["files"] = files
        document["assets"] = assets.map { (path, bytes) ->
            linkedMapOf(
                "path" to path,
                "size" to bytes.size.toLong(),
                "sha256" to BackupArchive.sha256(bytes)
            )
        }
        return BackupArchive(document, assets, archive.pending)
    }

    private fun collectPendingBundles(): Pair<Map<String, ByteArray>, List<Map<String, Any?>>> {
        val bytes = LinkedHashMap<String, ByteArray>()
        val info = ArrayList<Map<String, Any?>>()
        File(app.filesDir, "backup-pending").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".zip") }
            .sortedBy { it.name }
            .forEach { file ->
                val data = file.readBytes()
                // Never carry a damaged or inconsistent pending bundle into a
                // new backup; apply the same document/asset checks as restore.
                val archive = BackupArchive.read(ByteArrayInputStream(data))
                validateDocument(archive.document)
                validateFileAssets(archive)
                val path = "pending/${file.name}"
                bytes[path] = data
                info += linkedMapOf<String, Any?>(
                    "path" to path,
                    "size" to data.size.toLong(),
                    "sha256" to BackupArchive.sha256(data)
                )
            }
        return bytes to info
    }

    private fun storedPendingFiles(): List<File> =
        File(app.filesDir, "backup-pending").listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".zip") }
            .sortedBy { it.name }

    private fun putPending(destination: File, name: String, bytes: ByteArray) {
        val requested = name.substringAfterLast('/')
        require(requested !in setOf(".", "..") && Regex("[A-Za-z0-9._-]+").matches(requested)) {
            "Unsafe pending file name"
        }
        val target = File(destination, requested)
        if (!target.exists()) {
            target.writeBytes(bytes)
        } else if (!target.readBytes().contentEquals(bytes)) {
            // Never overwrite a different pending bundle merely because two
            // sources chose the same file name.
            File(destination, UUID.randomUUID().toString() + ".zip").writeBytes(bytes)
        }
    }

    // --------------------------------------------------------------- restore

    private fun restoreInternal(
        archive: BackupArchive,
        mode: RestoreMode,
        library: List<Track>,
        pendingOnly: Boolean,
        sourceBundle: File?,
        progress: (String) -> Unit
    ): RestoreResult {
        validateDocument(archive.document)
        validateFileAssets(archive)
        val refs = readRefs(archive.document)
        val plan = makeMappings(refs, library)
        val mappings = plan.mappings
        val warnings = ArrayList<String>()

        // A file reference and its preference must have the same outcome. If a
        // cover/photo cannot be restored, do not apply an art:/photo: key that
        // would point at a missing asset or an expired document URI.
        val blockedPreferences = HashSet<Pair<String, String>>()
        readFiles(archive.document).forEach { file ->
            when (file["kind"]) {
                "coverUnreadable" -> stringList(file["albumKeys"]).forEach { oldKey ->
                    blockedPreferences.add("lyrics_sync" to "art:$oldKey")
                }
                "memoryPhotoUnreadable" -> {
                    val oldHash = file["songHash"] as? String
                    if (oldHash != null) blockedPreferences.add("lyrics_sync" to "photo:$oldHash")
                }
                "cover" -> {
                    val oldKeys = stringList(file["albumKeys"])
                    val newKeys = oldKeys.map { mappings.albums[it] }
                    val path = file["path"] as? String
                    val bytes = path?.let { archive.assets[it] }
                    if (oldKeys.isEmpty() || newKeys.any { it == null } || bytes == null || path == null) {
                        oldKeys.forEach { oldKey ->
                            blockedPreferences.add("lyrics_sync" to "art:$oldKey")
                        }
                    }
                }
                "memoryPhoto" -> {
                    val oldHash = file["songHash"] as? String
                    val path = file["path"] as? String
                    val bytes = path?.let { archive.assets[it] }
                    if (oldHash == null || mappings.hashes[oldHash] == null || bytes == null || path == null) {
                        if (oldHash != null) blockedPreferences.add("lyrics_sync" to "photo:$oldHash")
                    }
                }
            }
        }

        // Keep staging on the same filesystem as filesDir so renameTo is atomic.
        val stage = File(app.filesDir, ".backup-staging-${UUID.randomUUID()}")
        try {
            val stagedLibrary = File(stage, "library")
            val stagedArt = File(stage, "albumart")
            val stagedPhotos = File(stage, "memory-photos")
            val stagedPending = File(stage, "backup-pending")
            prepareDirectories(stagedLibrary, stagedArt, stagedPhotos, stagedPending, mode, sourceBundle)

            val newMain = preferencesFor(mode, main)
            val newHeatmap = preferencesFor(mode, heatmap)
            val newResume = preferencesFor(mode, resume)
            if (mode == RestoreMode.REPLACE && !pendingOnly) {
                main.all.filter { it.key in deviceOnly }.forEach { newMain[it.key] = it.value }
            }
            val existingPreferenceKeys = newMain.keys.toSet()
            val fileAssignments = HashSet<String>()

            val pendingPrefs = ArrayList<Map<String, Any?>>()
            readPrefs(archive.document).forEach { record ->
                val pref = record.first
                if ((pref.store to pref.key) in blockedPreferences) {
                    pendingPrefs += record.second
                    return@forEach
                }
                if (pref.store == "lyrics_sync" && pref.key in deviceOnly) return@forEach
                when (val transformed = BackupTransform.apply(pref, mappings)) {
                    is BackupTransformResult.Applied -> {
                        val target = targetPreferences(pref.store, newMain, newHeatmap, newResume)
                        val old = target[transformed.key]
                        target[transformed.key] = when {
                            mode == RestoreMode.REPLACE -> transformed.value
                            old == null -> transformed.value
                            else -> mergeValues(old, transformed.value, transformed.key)
                        }
                    }
                    is BackupTransformResult.Pending -> pendingPrefs += record.second
                }
                progress(" preferences")
            }

            val pendingFiles = ArrayList<Map<String, Any?>>()
            val pendingAssets = LinkedHashMap<String, ByteArray>()
            readFiles(archive.document).forEach { file ->
                val kind = file["kind"] as? String
                when (kind) {
                    "lyrics" -> {
                        val oldId = file["id"] as? String ?: throw IllegalArgumentException("Lyrics ID missing")
                        val newId = mappings.ids[oldId] ?: matchOrphanLyric(file, library)
                        if (newId == null) {
                            pendingFiles += file
                        } else if (mode == RestoreMode.MERGE &&
                            (File(File(stagedLibrary, newId), "meta.txt").exists() ||
                                File(File(stagedLibrary, newId), "song.lrc").exists())
                        ) {
                            warnings += "Kept existing app lyrics for $newId; backup copy was not applied"
                        } else {
                            writeLyric(stagedLibrary, newId, file, mode)
                        }
                    }
                    "sibling" -> {
                        val oldUri = file["uri"] as? String ?: throw IllegalArgumentException("Sidecar URI missing")
                        val newUri = mappings.uris[oldUri]
                        if (newUri == null) {
                            pendingFiles += file
                        } else {
                            val track = library.first { it.uri == newUri }
                            val id = "track-" + hash(newUri)
                            val target = File(File(stagedLibrary, id), "song.lrc")
                            val targetSibling = MediaRepository.siblingLrc(track.folder)
                            if (targetSibling != null) {
                                warnings += "Target sibling .lrc for ${track.title} takes precedence; it was not overwritten"
                            }
                            if (target.exists() || File(File(stagedLibrary, id), "meta.txt").exists()) {
                                warnings += "Kept existing app lyrics for ${track.title}; backup sidecar was not applied"
                            } else {
                                writeLyric(
                                    stagedLibrary,
                                    id,
                                    linkedMapOf<String, Any?>(
                                        "meta" to metaFor(track),
                                        "lrc" to (file["text"] as? String).orEmpty()
                                    ),
                                    mode
                                )
                            }
                        }
                    }
                    "cover" -> {
                        val oldKeys = stringList(file["albumKeys"])
                        val newKeys = oldKeys.map { mappings.albums[it] }
                        val path = file["path"] as? String
                        val bytes = path?.let { archive.assets[it] }
                        if (oldKeys.isEmpty() || newKeys.any { it == null } || bytes == null || path == null) {
                            pendingFiles += file
                        } else {
                            newKeys.filterNotNull().forEach { newKey ->
                                val target = File(stagedArt, safeArtName(newKey) + extension(path))
                                val prefKey = "art:$newKey"
                                val hadAssignment = prefKey in fileAssignments ||
                                    (mode == RestoreMode.MERGE && prefKey in existingPreferenceKeys)
                                val differentFile = target.exists() && !target.readBytes().contentEquals(bytes)
                                if (hadAssignment || (mode == RestoreMode.MERGE && differentFile)) {
                                    warnings += "Kept existing cover for $newKey; backup cover was not applied"
                                }
                                if (!hadAssignment) {
                                    if (mode == RestoreMode.REPLACE || !target.exists()) {
                                        target.writeBytes(bytes)
                                    }
                                    newMain[prefKey] = target.name
                                    fileAssignments += prefKey
                                }
                            }
                        }
                    }
                    "memoryPhoto" -> {
                        val oldHash = file["songHash"] as? String ?: throw IllegalArgumentException("Photo hash missing")
                        val newHash = mappings.hashes[oldHash]
                        val path = file["path"] as? String
                        val bytes = path?.let { archive.assets[it] }
                        if (newHash == null || bytes == null || path == null) {
                            pendingFiles += file
                        } else {
                            val target = File(stagedPhotos, newHash + extension(path))
                            val prefKey = "photo:$newHash"
                            val hadAssignment = prefKey in fileAssignments ||
                                (mode == RestoreMode.MERGE && prefKey in existingPreferenceKeys)
                            val differentFile = target.exists() && !target.readBytes().contentEquals(bytes)
                            if (hadAssignment || (mode == RestoreMode.MERGE && differentFile)) {
                                warnings += "Kept existing memory photo for $newHash; backup photo was not applied"
                            }
                            if (!hadAssignment) {
                                if (mode == RestoreMode.REPLACE || !target.exists()) target.writeBytes(bytes)
                                newMain[prefKey] = Uri.fromFile(target).toString()
                                fileAssignments += prefKey
                            }
                        }
                    }
                    "memoryPhotoUnreadable", "coverUnreadable" -> pendingFiles += file
                    else -> throw IllegalArgumentException("Unknown file kind: $kind")
                }
                progress(" files")
            }

            // Preserve earlier pending bundles, except the exact bundle being
            // retried. Same-named but different bundles are both retained.
            val sourceBytes = sourceBundle?.let { runCatching { it.readBytes() }.getOrNull() }
            archive.pending.forEach { (name, bytes) ->
                val isSource = sourceBundle?.name == name.substringAfterLast('/') &&
                    sourceBytes?.contentEquals(bytes) == true
                if (!isSource) putPending(stagedPending, name, bytes)
            }
            storedPendingFiles().forEach { file ->
                if (sourceBundle?.absoluteFile != file.absoluteFile) {
                    putPending(stagedPending, file.name, file.readBytes())
                }
            }

            pendingFiles.forEach { file ->
                (file["path"] as? String)?.let { path ->
                    archive.assets[path]?.let { pendingAssets[path] = it }
                }
            }
            val unresolvedSongCount = (refs.size - plan.matched).coerceAtLeast(0)
            if (pendingPrefs.isNotEmpty() || pendingFiles.isNotEmpty() || unresolvedSongCount > 0) {
                val pendingDocument = LinkedHashMap(archive.document)
                pendingDocument["preferences"] = pendingPrefs
                pendingDocument["files"] = pendingFiles
                pendingDocument["pending"] = emptyList<Any?>()
                val pendingFile = File(stagedPending, UUID.randomUUID().toString() + ".zip")
                val bytes = ByteArrayOutputStream()
                BackupArchive.write(pendingDocument, pendingAssets, bytes)
                pendingFile.writeBytes(bytes.toByteArray())
            }

            val pendingCount = stagedPending.listFiles().orEmpty().count { it.isFile && it.name.endsWith(".zip") }
            commit(
                stage,
                newMain,
                newHeatmap,
                newResume
            )
            if (sourceBundle != null && pendingCount == 0) sourceBundle.delete()
            val shownWarnings = warnings.take(20).toMutableList()
            if (warnings.size > 20) shownWarnings += "… ${warnings.size - 20} additional warnings"
            return RestoreResult(plan.matched, pendingCount, shownWarnings)
        } catch (failure: Throwable) {
            stage.deleteRecursively()
            throw failure
        }
    }

    private fun prepareDirectories(
        library: File,
        art: File,
        photos: File,
        pending: File,
        mode: RestoreMode,
        sourceBundle: File?
    ) {
        copyDirectory(File(app.filesDir, "library"), library)
        if (mode == RestoreMode.REPLACE) {
            // Replace managed text, never optional copied audio or unknown files.
            library.walkTopDown().filter { it.isFile && (it.name == "meta.txt" || it.name == "song.lrc") }
                .forEach { it.delete() }
        }
        if (mode == RestoreMode.MERGE) {
            copyDirectory(File(app.filesDir, "albumart"), art)
            copyDirectory(File(app.filesDir, "memory-photos"), photos)
        } else {
            art.mkdirs()
            photos.mkdirs()
        }
        copyDirectory(File(app.filesDir, "backup-pending"), pending)
        sourceBundle?.let { File(pending, it.name).delete() }
    }

    private fun writeLyric(root: File, id: String, file: Map<String, Any?>, mode: RestoreMode) {
        require(Regex("[A-Za-z0-9_-]+").matches(id)) { "Unsafe lyric ID" }
        val dir = File(root, id)
        val meta = File(dir, "meta.txt")
        val lrc = File(dir, "song.lrc")
        if (mode == RestoreMode.MERGE && (meta.exists() || lrc.exists())) return
        dir.mkdirs()
        meta.writeText(file["meta"] as? String ?: "title=\nartist=\naudio=\nsource=\nduration=0\nupdated=0\n")
        lrc.writeText(file["lrc"] as? String ?: file["text"] as? String ?: "")
    }

    private fun matchOrphanLyric(file: Map<String, Any?>, library: List<Track>): String? {
        val fileName = file["fileName"] as? String ?: ""
        val ref = BackupSongRef(
            id = file["id"] as? String ?: return null,
            uri = "",
            title = file["title"] as? String ?: return null,
            artist = file["artist"] as? String ?: return null,
            album = file["album"] as? String ?: "",
            durationMs = file["durationMs"] as? Long ?: 0L,
            fileName = fileName,
            path = "",
            albumKey = ""
        )
        val match = BackupSongMatcher.match(ref, library)
        return if (match is BackupMatch.Matched) "track-" + hash(match.track.uri) else null
    }

    private fun makeMappings(refs: List<BackupSongRef>, library: List<Track>): MappingPlan {
        val matches = refs.map { BackupSongMatcher.match(it, library) }
        val matched = matches.filterIsInstance<BackupMatch.Matched>()
        val duplicateDestinations = matched.groupBy { it.track.uri }.filterValues { it.size > 1 }.keys
        val valid = matched.filter { it.track.uri !in duplicateDestinations }
        val uris = HashMap<String, String>()
        val ids = HashMap<String, String>()
        val hashes = HashMap<String, String>()

        // A repeated old URI or destination is ambiguous. Do not let map
        // overwrite order decide which song owns the record.
        valid.groupBy { it.ref.uri }.forEach { (oldUri, items) ->
            val destinations = items.map { it.track.uri }.distinct()
            if (oldUri.isNotBlank() && items.size == 1 && destinations.size == 1) {
                uris[oldUri] = destinations.single()
            }
        }
        valid.groupBy { it.ref.id }.forEach { (oldId, items) ->
            val destinations = items.map { "track-" + hash(it.track.uri) }.distinct()
            if (oldId.isNotBlank() && items.size == 1 && destinations.size == 1) {
                ids[oldId] = destinations.single()
            }
        }
        // String.hashCode() can collide. Hash-only replay/memory/lyric records
        // stay pending when the old hash does not identify exactly one song.
        refs.filter { it.uri.isNotBlank() }.groupBy { hash(it.uri) }.forEach { (oldHash, items) ->
            // Include unmatched catalog rows in the collision check. If any
            // other old URI has the same hash, a hash-only record stays pending.
            if (items.size == 1) {
                val newUri = uris[items.single().uri]
                if (newUri != null) hashes[oldHash] = hash(newUri)
            }
        }

        val albums = HashMap<String, String>()
        valid.groupBy { it.ref.albumKey }.forEach { (oldAlbum, items) ->
            val newAlbums = items.map { it.track.albumKey }.distinct()
            if (oldAlbum.isNotBlank() && newAlbums.size == 1) albums[oldAlbum] = newAlbums.single()
        }
        return MappingPlan(BackupMappings(uris, ids, hashes, albums), valid.size)
    }

    private data class MappingPlan(val mappings: BackupMappings, val matched: Int)

    // ------------------------------------------------------------ JSON/helpers

    private fun validateDocument(document: Map<String, Any?>) {
        require(document["format"] == BackupArchive.FORMAT)
        require(document["version"] is Long && document["version"] == BackupArchive.VERSION.toLong())
        require(document["musicFilesIncluded"] == false)
        val prefs = document["preferences"] as? List<*> ?: throw IllegalArgumentException("Missing preferences")
        val songs = document["songs"] as? List<*> ?: throw IllegalArgumentException("Missing songs")
        val files = document["files"] as? List<*> ?: throw IllegalArgumentException("Missing files")
        require(prefs.size <= 20_000 && songs.size <= 5_000 && files.size <= 10_000)
        prefs.forEach { prefFromJson(it) }
        readRefs(document)
        readFiles(document).forEach { file ->
            when (file["kind"]) {
                "lyrics" -> {
                    require(file["id"] is String && file["meta"] is String && file["lrc"] is String)
                    require(file["durationMs"] == null || file["durationMs"] is Long)
                    require(file["updatedAt"] == null || file["updatedAt"] is Long)
                }
                "sibling" -> require(file["uri"] is String && file["text"] is String)
                "cover" -> {
                    require(file["albumKeys"] is List<*> && file["path"] is String)
                    stringList(file["albumKeys"])
                }
                "memoryPhoto" -> require(file["songHash"] is String && file["path"] is String)
                "memoryPhotoUnreadable" -> require(file["songHash"] is String)
                "coverUnreadable" -> {
                    require(file["albumKeys"] is List<*> && file["fileName"] is String)
                    stringList(file["albumKeys"])
                }
                else -> throw IllegalArgumentException("Unknown file kind")
            }
        }
        document["pending"] as? List<*> ?: throw IllegalArgumentException("Missing pending array")
    }

    private fun validateFileAssets(archive: BackupArchive) {
        readFiles(archive.document).forEach { file ->
            when (file["kind"]) {
                "cover", "memoryPhoto" -> {
                    val path = file["path"] as? String ?: throw IllegalArgumentException("Asset path missing")
                    val bytes = archive.assets[path]
                        ?: throw IllegalArgumentException("File references a missing asset: $path")
                    val expectedFolder = if (file["kind"] == "cover") "assets/covers/" else "assets/memory-photos/"
                    require(path.startsWith(expectedFolder)) { "Asset is in the wrong folder: $path" }
                    require((file["size"] as? Long) == bytes.size.toLong()) { "Asset reference size mismatch" }
                    val expectedHash = file["sha256"] as? String
                        ?: throw IllegalArgumentException("Asset reference hash missing")
                    require(expectedHash.equals(BackupArchive.sha256(bytes), ignoreCase = true)) {
                        "Asset reference hash mismatch"
                    }
                }
            }
        }
    }

    private fun readPrefs(document: Map<String, Any?>): List<Pair<BackupPref, Map<String, Any?>>> =
        (document["preferences"] as List<*>).map { raw ->
            @Suppress("UNCHECKED_CAST")
            val map = raw as Map<String, Any?>
            prefFromJson(map) to map
        }

    private fun prefFromJson(raw: Any?): BackupPref {
        val map = raw as? Map<*, *> ?: throw IllegalArgumentException("Invalid preference")
        val store = map["store"] as? String ?: throw IllegalArgumentException("Preference store missing")
        require(store in setOf("lyrics_sync", "replay_heatmap", "resume_points")) {
            "Unknown preference store"
        }
        val key = map["key"] as? String ?: throw IllegalArgumentException("Preference key missing")
        val type = map["type"] as? String ?: throw IllegalArgumentException("Preference type missing")
        require(type in setOf("boolean", "int", "long", "float", "string", "stringSet"))
        val rawValue = map["value"]
        val value: Any? = when (type) {
            "boolean" -> rawValue as? Boolean ?: throw IllegalArgumentException("Invalid boolean")
            "int" -> {
                val long = rawValue as? Long ?: throw IllegalArgumentException("Int preference must be a JSON integer")
                require(long >= Int.MIN_VALUE.toLong() && long <= Int.MAX_VALUE.toLong()) {
                    "Int preference out of range"
                }
                long.toInt()
            }
            "long" -> rawValue as? Long ?: throw IllegalArgumentException("Long preference must be a JSON integer")
            "float" -> {
                val value = (rawValue as? Number)?.toFloat()
                    ?: throw IllegalArgumentException("Invalid float")
                require(value.isFinite()) { "Non-finite float preference" }
                value
            }
            "string" -> rawValue as? String ?: throw IllegalArgumentException("Invalid string")
            "stringSet" -> (rawValue as? List<*>)?.map {
                it as? String ?: throw IllegalArgumentException("Invalid string set")
            } ?: throw IllegalArgumentException("Invalid string set")
            else -> throw IllegalArgumentException("Unknown preference type")
        }
        return BackupPref(store, key, type, value)
    }

    private fun prefJson(pref: BackupPref): Map<String, Any?> = linkedMapOf(
        "store" to pref.store,
        "key" to pref.key,
        "type" to pref.type,
        "value" to when (val value = pref.value) {
            is Set<*> -> value.map { it as String }.sorted()
            else -> value
        }
    )

    private fun readRefs(document: Map<String, Any?>): List<BackupSongRef> =
        (document["songs"] as List<*>).map { raw ->
            val map = raw as? Map<*, *> ?: throw IllegalArgumentException("Invalid song")
            BackupSongRef(
                id = when (val oldId = map["id"]) {
                    null -> ""
                    is String -> oldId
                    else -> throw IllegalArgumentException("Song ID must be a string")
                },
                uri = when (val oldUri = map["uri"]) {
                    null -> ""
                    is String -> oldUri
                    else -> throw IllegalArgumentException("Song URI must be a string")
                },
                title = map["title"] as? String ?: throw IllegalArgumentException("Song title missing"),
                artist = map["artist"] as? String ?: throw IllegalArgumentException("Song artist missing"),
                album = map["album"] as? String ?: throw IllegalArgumentException("Song album missing"),
                durationMs = map["durationMs"] as? Long
                    ?: throw IllegalArgumentException("Song duration must be a JSON integer"),
                fileName = map["fileName"] as? String ?: throw IllegalArgumentException("Song file name missing"),
                path = map["path"] as? String ?: "",
                albumKey = map["albumKey"] as? String ?: ""
            )
        }

    private fun BackupSongRef.json(): Map<String, Any?> = linkedMapOf(
        "id" to id, "uri" to uri, "title" to title, "artist" to artist,
        "album" to album, "durationMs" to durationMs, "fileName" to fileName,
        "path" to path, "albumKey" to albumKey
    )

    @Suppress("UNCHECKED_CAST")
    private fun readFiles(document: Map<String, Any?>): List<Map<String, Any?>> =
        (document["files"] as List<*>).map { it as Map<String, Any?> }

    private fun stringList(value: Any?): List<String> =
        (value as? List<*>)?.map { it as? String ?: throw IllegalArgumentException("Invalid string list") }
            ?: throw IllegalArgumentException("Missing string list")

    private fun targetPreferences(
        store: String,
        main: MutableMap<String, Any?>,
        heatmap: MutableMap<String, Any?>,
        resume: MutableMap<String, Any?>
    ): MutableMap<String, Any?> = when (store) {
        "lyrics_sync" -> main
        "replay_heatmap" -> heatmap
        "resume_points" -> resume
        else -> throw IllegalArgumentException("Unknown preference store: $store")
    }

    private fun preferencesFor(mode: RestoreMode, prefs: SharedPreferences): MutableMap<String, Any?> =
        if (mode == RestoreMode.MERGE) prefs.all.toMutableMap() else mutableMapOf()

    private fun mergeValues(old: Any?, new: Any?, key: String): Any? {
        if (key !in setOf(
                "queue", "recent_played", "play_log", "bookmarks", "autofill_fails", "points",
                "playlists", "eq_presets", "recent_queries"
            ) && !key.startsWith("playlist:")
        ) return old
        val oldValues = values(old)
        val newValues = values(new)
        val combined = (oldValues + newValues).distinct()
        return if (old is List<*> || new is List<*>) combined else combined.joinToString("\n")
    }

    private fun values(value: Any?): List<String> = when (value) {
        is List<*> -> value.map { it as String }
        is Set<*> -> value.map { it as String }
        is String -> if (value.isEmpty()) emptyList() else value.split('\n')
        else -> emptyList()
    }

    private fun metaFor(track: Track): String = buildString {
        append("title=").append(track.title).append('\n')
        append("artist=").append(track.artist).append('\n')
        append("audio=").append(track.folder.substringAfterLast('/')).append('\n')
        append("source=local .lrc\n")
        append("duration=").append(track.durationMs).append('\n')
        append("updated=").append(System.currentTimeMillis()).append('\n')
    }

    private fun hash(uri: String): String = uri.hashCode().toUInt().toString(16)

    private fun safeArtName(key: String): String = key.replace(Regex("[^A-Za-z0-9]"), "_").take(60)

    private fun extension(path: String): String = "." + path.substringAfterLast('.', "img")

    private fun imageExtension(bytes: ByteArray): String = when {
        bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        ) -> "png"
        bytes.size >= 12 && bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(0x52, 0x49, 0x46, 0x46)) &&
            bytes.copyOfRange(8, 12).decodeToString() == "WEBP" -> "webp"
        else -> "jpg"
    }

    private fun copyDirectory(source: File, destination: File) {
        if (!source.exists()) {
            destination.mkdirs()
            return
        }
        source.copyRecursively(destination, overwrite = true)
    }

    // ------------------------------------------------------------- transaction

    private fun commit(
        stage: File,
        newMain: Map<String, Any?>,
        newHeatmap: Map<String, Any?>,
        newResume: Map<String, Any?>
    ) {
        val transaction = File(app.filesDir, ".backup-transactions/${UUID.randomUUID()}")
        val before = File(transaction, "before")
        before.mkdirs()
        val snapshot = linkedMapOf<String, Any?>(
            "lyrics_sync" to main.all.map { (key, value) -> prefJson(BackupPref("lyrics_sync", key, typeOf(value), value)) },
            "replay_heatmap" to heatmap.all.map { (key, value) -> prefJson(BackupPref("replay_heatmap", key, typeOf(value), value)) },
            "resume_points" to resume.all.map { (key, value) -> prefJson(BackupPref("resume_points", key, typeOf(value), value)) },
            "originalDirectories" to listOf("library", "albumart", "memory-photos", "backup-pending")
                .filter { File(app.filesDir, it).exists() }
        )
        File(transaction, "snapshot.json").writeText(BackupJson.stringify(snapshot))
        File(transaction, "journal").writeText("commit started\n")
        try {
            writePreferences(main, newMain)
            writePreferences(heatmap, newHeatmap)
            writePreferences(resume, newResume)
            swapDirectory(File(stage, "library"), File(app.filesDir, "library"), File(before, "library"))
            swapDirectory(File(stage, "albumart"), File(app.filesDir, "albumart"), File(before, "albumart"))
            swapDirectory(File(stage, "memory-photos"), File(app.filesDir, "memory-photos"), File(before, "memory-photos"))
            swapDirectory(File(stage, "backup-pending"), File(app.filesDir, "backup-pending"), File(before, "backup-pending"))
            File(transaction, "journal").delete()
            runCatching { transaction.deleteRecursively() }
        } catch (failure: Throwable) {
            rollbackFromDisk(transaction)
            throw failure
        }
    }

    private fun rollbackFromDisk(transaction: File) {
        val snapshotFile = File(transaction, "snapshot.json")
        if (!snapshotFile.exists()) return
        val snapshot = BackupJson.parse(snapshotFile.readText()) as Map<*, *>
        listOf("lyrics_sync" to main, "replay_heatmap" to heatmap, "resume_points" to resume).forEach { (name, prefs) ->
            val records = snapshot[name] as? List<*> ?: emptyList<Any?>()
            val values = HashMap<String, Any?>()
            records.forEach { raw ->
                val pref = prefFromJson(raw)
                values[pref.key] = pref.value
            }
            writePreferences(prefs, values)
        }
        val original = (snapshot["originalDirectories"] as? List<*>)?.map { it as String }?.toSet().orEmpty()
        listOf("library", "albumart", "memory-photos", "backup-pending").forEach { name ->
            val live = File(app.filesDir, name)
            val saved = File(transaction, "before/$name")
            when {
                saved.exists() -> {
                    if (live.exists()) live.deleteRecursively()
                    check(saved.renameTo(live)) { "Could not recover $name" }
                }
                name !in original && live.exists() -> live.deleteRecursively()
                // If the original still exists and no rename occurred, leave it alone.
            }
        }
        // Delete the journal only after every rollback step succeeded. If anything
        // above throws, the journal remains for the next recover() call.
        File(transaction, "journal").delete()
        runCatching { transaction.deleteRecursively() }
    }

    private fun swapDirectory(staged: File, live: File, saved: File) {
        saved.parentFile.mkdirs()
        if (live.exists()) {
            // The destination must not already exist: on some filesystems a
            // directory rename onto an empty directory fails or replaces it.
            check(!saved.exists()) { "Recovery destination already exists: ${saved.name}" }
            check(live.renameTo(saved)) { "Could not save ${live.name}" }
        }
        check(staged.renameTo(live)) { "Could not install ${live.name}" }
    }

    private fun writePreferences(prefs: SharedPreferences, values: Map<String, Any?>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is List<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
                is Set<*> -> editor.putStringSet(key, value.map { it as String }.toSet())
                else -> throw IllegalArgumentException("Unsupported preference value for $key")
            }
        }
        if (!editor.commit()) throw IOException("Could not commit preferences")
    }

    private fun typeOf(value: Any?): String = when (value) {
        is Boolean -> "boolean"
        is Int -> "int"
        is Long -> "long"
        is Float -> "float"
        is String -> "string"
        is Set<*> -> "stringSet"
        else -> throw IllegalArgumentException("Unsupported preference")
    }
}
```

### 4.3 Modified `app/src/main/java/com/lyricssync/app/SettingsActivity.kt`

Add imports:

```kotlin
import android.app.ProgressDialog
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.lyricssync.app.backup.BackupInspection
import com.lyricssync.app.backup.BackupRestore
import com.lyricssync.app.backup.RestoreMode
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
```

Add fields after `adapter`:

```kotlin
private val backupWorker = Executors.newSingleThreadExecutor()
private val backupMain = Handler(Looper.getMainLooper())
private var backupBusy = false
private var backupDialog: ProgressDialog? = null
```

After `prefs = Prefs(this)` in `onCreate`, add recovery:

```kotlin
backupWorker.execute {
    runCatching { BackupRestore(this).recover() }.onFailure {
        postBackup { toast("A previous restore needs attention; its recovery files were kept") }
    }
}
```

In `advancedRows()` (currently around line 815), replace the existing `SettingRow.Section("Data"),` line with this block; keep the existing Clear cached artwork and Delete saved lyrics rows immediately after it:

```kotlin
SettingRow.Section("Data"),
SettingRow.Entry("Back up", "Create one ZIP with settings, lyrics, history, and custom covers; music is excluded", R.drawable.ic_settings) {
    chooseBackupDestination()
},
SettingRow.Entry("Restore", "Preview the file, then choose Merge or Replace", R.drawable.ic_settings) {
    chooseRestoreFile()
},
SettingRow.Note("Backup ZIPs are not encrypted. Anyone who has the file can read your lyrics, history, settings, and covers."),
```

Add request codes beside `REQ_MEDIA_SETTINGS`:

```kotlin
private const val REQ_BACKUP_OUT = 2004
private const val REQ_RESTORE_IN = 2005
```

Add these methods before `onRequestPermissionsResult`:

```kotlin
private fun chooseBackupDestination() {
    if (backupBusy) return
    AlertDialog.Builder(this)
        .setTitle("Back up your data?")
        .setMessage("The ZIP is not encrypted. It contains readable lyrics, settings, play history, and covers, but no music files.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Choose file") { _, _ ->
            val name = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, "lyrics-sync-backup-$name.zip")
                },
                REQ_BACKUP_OUT
            )
        }
        .show()
}

private fun chooseRestoreFile() {
    if (backupBusy) return
    startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream"))
        },
        REQ_RESTORE_IN
    )
}

override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (resultCode != RESULT_OK) return
    val uri = data?.data ?: return
    when (requestCode) {
        REQ_BACKUP_OUT -> startBackup(uri)
        REQ_RESTORE_IN -> inspectRestore(uri)
    }
}

private fun startBackup(destination: Uri) {
    if (backupBusy) return
    setBackupBusy(true)
    val dialog = backupProgress("Backing up…")
    backupWorker.execute {
        val temporary = File(cacheDir, "backup-${UUID.randomUUID()}.zip")
        try {
            BackupRestore(this).recover()
            FileOutputStream(temporary).use { output ->
                BackupRestore(this).createBackup(MediaRepository(this).loadLibrary(), output) { step ->
                    postBackup { dialog.setMessage(step) }
                }
            }
            contentResolver.openOutputStream(destination)?.use { output ->
                temporary.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("The selected file could not be opened")
            postBackup {
                finishBackupDialog(dialog)
                setBackupBusy(false)
                toast("Backup saved")
            }
        } catch (failure: Throwable) {
            postBackup {
                finishBackupDialog(dialog)
                setBackupBusy(false)
                toast("Backup failed: ${failure.message ?: "unknown error"}")
            }
        } finally {
            temporary.delete()
        }
    }
}

private fun inspectRestore(uri: Uri) {
    if (backupBusy) return
    setBackupBusy(true)
    val temporary = File(cacheDir, "restore-${UUID.randomUUID()}.zip")
    backupWorker.execute {
        try {
            // The content-provider stream and bounded copy are also off the UI thread.
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temporary).use { output -> copyLimited(input, output) }
            } ?: throw IOException("The selected file could not be opened")
            val inspection = BackupRestore(this).inspect(temporary.inputStream())
            postBackup { showRestorePreview(inspection, temporary) }
        } catch (failure: Throwable) {
            temporary.delete()
            postBackup {
                setBackupBusy(false)
                toast("Restore rejected: ${failure.message ?: "damaged or unsupported file"}")
            }
        }
    }
}

/** Complete read-only JSON and asset inventory; no live data changes here. */
private fun showRestorePreview(inspection: BackupInspection, temporary: File) {
    val inventory = (inspection.archive.assets.keys + inspection.archive.pending.keys)
        .sorted().joinToString("\n") { "  $it" }
    val scroll = android.widget.ScrollView(this)
    scroll.addView(android.widget.TextView(this).apply {
        text = "Nothing has been changed yet.\n\nBackup is not encrypted.\n\n" +
            "ZIP assets and pending bundles:\n$inventory\n\n" + inspection.readableJson
        setTextIsSelectable(true)
        setPadding(24, 16, 24, 16)
        textSize = 12f
    })
    AlertDialog.Builder(this)
        .setTitle("Restore preview")
        .setView(scroll)
        .setCancelable(false)
        .setNegativeButton("Cancel") { _, _ -> cancelRestore(temporary) }
        .setNeutralButton("Replace") { _, _ -> confirmReplace(inspection, temporary) }
        .setPositiveButton("Merge") { _, _ -> startRestore(temporary, RestoreMode.MERGE) }
        .show()
}

private fun confirmReplace(inspection: BackupInspection, temporary: File) {
    AlertDialog.Builder(this)
        .setTitle("Replace existing app data?")
        .setMessage("Replace managed settings, lyrics, covers, memories, and history? Target-only managed entries are removed after this confirmation; choose Merge to keep them. Music, imports, demos, exports, and quote cache are not deleted. This needs a second confirmation.")
        .setNegativeButton("Back") { _, _ -> showRestorePreview(inspection, temporary) }
        .setPositiveButton("Replace everything") { _, _ ->
            startRestore(temporary, RestoreMode.REPLACE)
        }
        .show()
}

private fun startRestore(temporary: File, mode: RestoreMode) {
    val dialog = backupProgress(if (mode == RestoreMode.REPLACE) "Replacing…" else "Merging…")
    backupWorker.execute {
        try {
            // Revalidate the private staged file after confirmation.
            val fresh = BackupRestore(this).inspect(temporary.inputStream())
            val result = BackupRestore(this).restore(
                fresh.archive, mode, MediaRepository(this).loadLibrary()
            ) { step -> postBackup { dialog.setMessage(step) } }
            postBackup {
                finishBackupDialog(dialog)
                temporary.delete()
                setBackupBusy(false)
                Theme.repaint(this@SettingsActivity)
                render()
                val warning = if (result.warnings.isEmpty()) "" else "\n${result.warnings.joinToString("\n")}"
                toast("Restore finished: ${result.matchedSongs} matched, ${result.pendingItems} pending bundles$warning")
            }
        } catch (failure: Throwable) {
            postBackup {
                finishBackupDialog(dialog)
                temporary.delete()
                setBackupBusy(false)
                toast("Restore failed; existing data was rolled back: ${failure.message ?: "unknown error"}")
            }
        }
    }
}

private fun cancelRestore(temporary: File) {
    temporary.delete()
    setBackupBusy(false)
}

private fun backupProgress(title: String): ProgressDialog {
    val dialog = ProgressDialog(this).apply {
        setTitle(title)
        setMessage("Preparing…")
        setProgressStyle(ProgressDialog.STYLE_SPINNER)
        setCancelable(false)
        show()
    }
    backupDialog = dialog
    return dialog
}

private fun finishBackupDialog(dialog: ProgressDialog) {
    dialog.dismiss()
    if (backupDialog === dialog) backupDialog = null
}

private fun postBackup(action: () -> Unit) {
    backupMain.post {
        if (!isFinishing && !isDestroyed) action()
    }
}

private fun setBackupBusy(value: Boolean) {
    backupBusy = value
    list.isEnabled = !value
}

private fun copyLimited(input: InputStream, output: OutputStream) {
    val maximum = 64L * 1024L * 1024L
    val buffer = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        if (total > maximum) throw IOException("The selected ZIP is too large")
        output.write(buffer, 0, count)
    }
}

override fun onDestroy() {
    backupDialog?.dismiss()
    backupDialog = null
    backupMain.removeCallbacksAndMessages(null)
    backupWorker.shutdownNow()
    super.onDestroy()
}
```

The preview object supplies the displayed text and the user's choice; `startRestore` re-reads and validates the staged file before changing anything.

### 4.4 Modified `app/src/main/java/com/lyricssync/app/PlayerActivity.kt`

After `super.onCreate(savedInstanceState)` in `onCreate`, add:

```kotlin
worker.execute {
    runCatching { com.lyricssync.app.backup.BackupRestore(this).recover() }
}
```

In `refreshLibrary()`, after `merged` is computed on the existing worker and before `runOnUiThread`, add:

```kotlin
val scanTracks = loaded + importedTracks()
if (scanTracks.isNotEmpty()) {
    val backup = com.lyricssync.app.backup.BackupRestore(this)
    runCatching {
        backup.rememberIdentities(scanTracks)
        backup.retryPending(scanTracks)
    }
}
```

Do not pass generated demo tracks to the retry matcher; a demo row must not become a match for a real song because its title is similar. Retry runs off the UI thread and leaves unresolved bundles in place.

### 4.5 Modified `app/src/main/java/com/lyricssync/app/SearchActivity.kt`

Search has its own library load rather than calling `PlayerActivity.refreshLibrary()`. Add imports:

```kotlin
import com.lyricssync.app.backup.BackupRestore
import java.util.concurrent.Executors
```

Add a field next to `main`:

```kotlin
private val backupWorker = Executors.newSingleThreadExecutor()
```

Immediately after `super.onCreate(savedInstanceState)`, schedule recovery on that worker:

```kotlin
backupWorker.execute {
    runCatching { BackupRestore(this).recover() }
}
```

Replace the existing `library = runCatching ...` assignment with this exact block. Keep the demo fallback, but do not pass generated demo tracks to matching:

```kotlin
val scanned = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
library = scanned.ifEmpty { DemoContent.ensureRendered(File(filesDir, "demo")) }
if (scanned.isNotEmpty()) {
    backupWorker.execute {
        val backup = BackupRestore(this)
        runCatching {
            backup.rememberIdentities(scanned)
            backup.retryPending(scanned)
        }
    }
}
```

In the existing `onDestroy()`, call `backupWorker.shutdownNow()` before `super.onDestroy()`.

### 4.6 Files deliberately unchanged

- `app/src/main/AndroidManifest.xml`: no new component or permission is needed.
- `app/build.gradle.kts` and root Gradle files: no dependency is added; JUnit 4.13.2 already exists.
- `app/src/main/res/layout/activity_settings.xml` and `app/src/main/res/values/ids.xml`: no new view IDs or layout is needed.
- `app/src/main/res/xml/backup_rules.xml` and `data_extraction_rules.xml`: no change is made by this manual-ZIP feature. **Existing Android automatic backup is separate and currently includes all of `library/`, including possible optional `audio.*` copies. Do not represent that system backup as satisfying the no-music ZIP requirement. Changing Android Auto Backup policy is a separate decision, not silently included here.**
- `LyricsStore.kt`, `Prefs.kt`, `ReplayHeatmap.kt`, and `LyricMemory.kt`: their existing storage formats remain readable. The adapter reads raw values and adds identity sidecar keys through `rememberIdentities`; it does not rewrite their runtime key formula.

### 4.7 New `app/src/test/java/com/lyricssync/app/BackupRestoreTest.kt`

```kotlin
package com.lyricssync.app

import com.lyricssync.app.backup.BackupArchive
import com.lyricssync.app.backup.BackupJson
import com.lyricssync.app.backup.BackupMatch
import com.lyricssync.app.backup.BackupMappings
import com.lyricssync.app.backup.BackupPref
import com.lyricssync.app.backup.BackupSongMatcher
import com.lyricssync.app.backup.BackupSongRef
import com.lyricssync.app.backup.BackupTransform
import com.lyricssync.app.backup.BackupTransformResult
import com.lyricssync.app.media.Track
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupRestoreTest {
    private val image = byteArrayOf(
        0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
        1, 2, 3, 4
    )

    @Test
    fun jsonRoundTripKeepsReadableEscapedText() {
        val original = linkedMapOf<String, Any?>(
            "text" to "first line\n\"quoted\" \\ snowman ☃",
            "values" to listOf(1L, true, null)
        )
        val parsed = BackupJson.parse(BackupJson.stringify(original)) as Map<*, *>
        assertEquals(original["text"], parsed["text"])
        assertEquals(original["values"], parsed["values"])
    }

    @Test
    fun savingAndRestoringZipKeepsJsonAndImageBytes() {
        val output = ByteArrayOutputStream()
        BackupArchive.write(document(), mapOf("assets/covers/cover.png" to image), output)
        val restored = BackupArchive.read(ByteArrayInputStream(output.toByteArray()))
        assertEquals(1, restored.version)
        assertEquals(BackupArchive.FORMAT, restored.document["format"])
        assertArrayEquals(image, restored.assets.getValue("assets/covers/cover.png"))
        assertTrue(BackupJson.stringify(restored.document).contains("\"version\": 1"))
    }

    @Test
    fun pendingBundleRoundTripKeepsUnresolvedWork() {
        val nestedOutput = ByteArrayOutputStream()
        BackupArchive.write(document(), emptyMap(), nestedOutput)
        val outerOutput = ByteArrayOutputStream()
        BackupArchive.write(
            document(),
            emptyMap(),
            outerOutput,
            pending = mapOf("pending/old.zip" to nestedOutput.toByteArray())
        )
        val restored = BackupArchive.read(ByteArrayInputStream(outerOutput.toByteArray()))
        assertEquals(1, restored.pending.size)
        assertArrayEquals(
            nestedOutput.toByteArray(),
            restored.pending.getValue("pending/old.zip")
        )
    }

    @Test
    fun newerVersionIsRejected() {
        val newer = document().apply { this["version"] = 2L }
        assertRejected {
            rawZip(
                "backup.json" to BackupJson.stringify(newer).toByteArray(),
                "README.txt" to BackupArchive.README.toByteArray()
            ).let { BackupArchive.read(ByteArrayInputStream(it)) }
        }
    }

    @Test
    fun decimalVersionIsRejectedInsteadOfTruncated() {
        val decimal = document().apply { this["version"] = 1.0 }
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZipWithDocument(decimal)))
        }
    }

    @Test
    fun traversalAndUnknownEntriesAreRejected() {
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZip("../escape.txt" to byteArrayOf(1))))
        }
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZip("unknown.txt" to byteArrayOf(1))))
        }
    }

    @Test
    fun audioSmugglingAndWrongAssetHashAreRejected() {
        val audio = byteArrayOf(0x49, 0x44, 0x33, 4, 0, 0)
        val doc = document().apply {
            this["assets"] = listOf(
                mapOf(
                    "path" to "assets/covers/fake.jpg",
                    "size" to audio.size.toLong(),
                    "sha256" to BackupArchive.sha256(audio)
                )
            )
        }
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZipWithDocument(doc, "assets/covers/fake.jpg" to audio)))
        }

        val wrongHash = document().apply {
            this["assets"] = listOf(
                mapOf(
                    "path" to "assets/covers/cover.png",
                    "size" to image.size.toLong(),
                    "sha256" to "00"
                )
            )
        }
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZipWithDocument(wrongHash, "assets/covers/cover.png" to image)))
        }
    }

    @Test
    fun oversizedJsonEntryIsRejectedBeforeParsing() {
        val oversized = ByteArray(BackupArchive.MAX_JSON_BYTES + 1)
        assertRejected {
            BackupArchive.read(ByteArrayInputStream(rawZip("backup.json" to oversized)))
        }
    }

    @Test
    fun songMatchingUsesMetadataWhenUriAndPathChange() {
        val old = track("content://media/external/audio/media/41", folder = "/old/Music/song.mp3")
        val new = track("content://media/external/audio/media/999", folder = "/new/Phone/song.mp3")
        val result = BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(new))
        val matched = result as BackupMatch.Matched
        assertEquals("title/artist/album/duration", matched.method)
        assertEquals(new.uri, matched.track.uri)
    }

    @Test
    fun songMatchingFallsBackToUniqueFileName() {
        val old = track("content://media/1", durationMs = 180_000, folder = "/old/song.mp3")
        val new = track(
            "content://media/2",
            title = "Different title",
            artist = "Different artist",
            album = "Different album",
            durationMs = 185_000,
            folder = "/new/song.mp3"
        )
        val result = BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(new))
        val matched = result as BackupMatch.Matched
        assertEquals("file name", matched.method)
    }

    @Test
    fun ambiguousMetadataAndFileNamesAreNotGuessed() {
        val old = track("content://media/1")
        val first = track("content://media/2", id = 2)
        val second = track("content://media/3", id = 3)
        assertTrue(BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(first, second))
            is BackupMatch.Unmatched)

        val otherMetadata = track(
            "content://media/4",
            title = "Other",
            artist = "Other",
            album = "Other",
            folder = "/other/song.mp3",
            id = 4
        )
        val sameName = track("content://media/5", folder = "/other/song.mp3", id = 5)
        assertTrue(BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(otherMetadata, sameName))
            is BackupMatch.Unmatched)
    }

    @Test
    fun durationToleranceDoesNotTurnIntoFuzzyMatching() {
        val old = track("content://media/1", durationMs = 180_000)
        val close = track("content://media/2", durationMs = 180_500, folder = "/new/close.mp3")
        val far = track("content://media/3", durationMs = 183_000, folder = "/new/far.mp3")
        assertTrue(BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(close))
            is BackupMatch.Matched)
        assertTrue(BackupSongMatcher.match(BackupSongRef.fromTrack(old), listOf(far))
            is BackupMatch.Unmatched)
    }

    @Test
    fun referenceRewriteChangesSongKeysAndOrderedLists() {
        val oldUri = "content://media/1"
        val newUri = "content://media/99"
        val secondOld = "content://media/2"
        val secondNew = "content://media/100"
        val mappings = BackupMappings(
            uris = mapOf(oldUri to newUri, secondOld to secondNew),
            hashes = mapOf("oldhash" to "newhash"),
            albums = mapOf("id:1" to "id:99")
        )
        val play = BackupTransform.apply(
            BackupPref("lyrics_sync", "plays:$oldUri", "int", 7), mappings
        ) as BackupTransformResult.Applied
        assertEquals("plays:$newUri", play.key)
        assertEquals(7, play.value)

        val playlist = BackupTransform.apply(
            BackupPref("lyrics_sync", "playlist:rock", "string", "$oldUri\n$secondOld"), mappings
        ) as BackupTransformResult.Applied
        assertEquals("$newUri\n$secondNew", playlist.value)

        val heat = BackupTransform.apply(
            BackupPref("replay_heatmap", "song:oldhash", "string", "[1,2]"), mappings
        ) as BackupTransformResult.Applied
        assertEquals("song:newhash", heat.key)
        val art = BackupTransform.apply(
            BackupPref("lyrics_sync", "art:id:1", "string", "cover.jpg"), mappings
        ) as BackupTransformResult.Applied
        assertEquals("art:id:99", art.key)
    }

    @Test
    fun unresolvedListStaysPendingAndGlobalSettingsStayIntact() {
        val mappings = BackupMappings(uris = mapOf("content://media/1" to "content://media/99"))
        val pending = BackupTransform.apply(
            BackupPref(
                "lyrics_sync",
                "playlist:rock",
                "string",
                "content://media/1\ncontent://media/missing"
            ),
            mappings
        )
        assertTrue(pending is BackupTransformResult.Pending)

        val theme = BackupTransform.apply(
            BackupPref("lyrics_sync", "theme", "int", 1), mappings
        ) as BackupTransformResult.Applied
        assertEquals("theme", theme.key)
        assertEquals(1, theme.value)
    }

    @Test
    fun stringSetReferencesRemainASetAfterRewrite() {
        val result = BackupTransform.apply(
            BackupPref(
                "lyrics_sync",
                "bookmarks",
                "stringSet",
                setOf("content://media/1")
            ),
            BackupMappings(uris = mapOf("content://media/1" to "content://media/99"))
        ) as BackupTransformResult.Applied
        assertEquals(setOf("content://media/99"), result.value)
    }

    @Test
    fun hashOnlyAndDocumentUriReferencesStayPendingWithoutIdentity() {
        val heat = BackupTransform.apply(
            BackupPref("replay_heatmap", "song:abc123", "string", "[1,2]"),
            BackupMappings()
        )
        assertTrue(heat is BackupTransformResult.Pending)

        val photo = BackupTransform.apply(
            BackupPref("lyrics_sync", "photo:abc123", "string", "content://photos/expired/7"),
            BackupMappings()
        )
        assertTrue(photo is BackupTransformResult.Pending)
    }

    private fun document(): LinkedHashMap<String, Any?> = linkedMapOf(
        "format" to BackupArchive.FORMAT,
        "version" to BackupArchive.VERSION.toLong(),
        "createdAt" to "2026-12-07T00:00:00Z",
        "appVersion" to "test",
        "musicFilesIncluded" to false,
        "preferences" to emptyList<Any?>(),
        "songs" to emptyList<Any?>(),
        "files" to emptyList<Any?>(),
        "pending" to emptyList<Any?>()
    )

    private fun track(
        uri: String,
        title: String = "Song",
        artist: String = "Artist",
        album: String = "Album",
        durationMs: Long = 180_000,
        folder: String = "/old/song.mp3",
        id: Long = 1
    ): Track = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumId = id,
        durationMs = durationMs,
        folder = folder,
        uri = uri
    )

    private fun rawZipWithDocument(
        document: Map<String, Any?>,
        vararg assets: Pair<String, ByteArray>
    ): ByteArray {
        val entries = ArrayList<Pair<String, ByteArray>>()
        entries += "backup.json" to BackupJson.stringify(document).toByteArray()
        entries += "README.txt" to BackupArchive.README.toByteArray()
        entries += assets
        return rawZip(*entries.toTypedArray())
    }

    private fun rawZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun assertRejected(block: () -> Unit) {
        try {
            block()
            fail("Expected the input to be rejected")
        } catch (expected: Exception) {
            // Expected validation failure.
        }
    }
}
```

These JVM tests cover the pure format/matching/rewrite rules. Android preference commits, content-provider photo reads, Activity pickers, and rollback behavior still require the phone checklist and an instrumented failure-injection test; they are not claimed as JVM-tested here.

## 5. Phone testing checklist

- [ ] On the old phone, create playlists with several songs, bookmarks, edited title/artist, a nonzero lyric offset, play counts/recent/dated history, EQ presets, a custom album cover, saved app lyrics, and a sibling `.lrc` where permissions allow.
- [ ] Confirm the backup warning says **not encrypted** before the picker opens. Confirm no storage permission dialog is requested by Back up or Restore.
- [ ] Back up to a user-chosen ZIP. While it runs, progress advances and the UI cannot start a second backup/restore. Open the ZIP independently and verify `backup.json` is readable and contains version `1`.
- [ ] Verify the ZIP has no `.mp3`, `.wav`, `.flac`, `.m4a`, `.ogg`, `.aac`, `.opus`, `audio.*`, `imports/`, or `demo/` content. Custom covers and readable memory photos are the only binary assets.
- [ ] On a new phone, install the same app and copy the music files separately. Grant the app's existing music-library permission only through the normal library flow, then scan.
- [ ] Choose Restore and select the ZIP. Confirm validation happens in the background and no existing data changes while the preview is open.
- [ ] Inspect the complete JSON preview and asset list. Choose Merge and confirm playlists, bookmarks, settings, lyrics, timing offsets, history, EQ presets, and covers are present without duplicating existing entries.
- [ ] Repeat with Replace, cancel the first choice, then choose Replace and inspect the second confirmation. Cancel there too; verify a checksum of all existing preferences/files is unchanged.
- [ ] Confirm Replace requires the second confirmation, removes target-only managed entries only after that confirmation, and never deletes music/imports/demo/export/quote files. Verify Merge preserves those target-only entries.
- [ ] Move/rename the music between phones. Verify matches use title/artist/album/duration and then unique file name, not old content URIs, media IDs, album IDs, or absolute paths.
- [ ] Test two same-named songs and two songs with identical metadata. Both must remain pending/ambiguous rather than being assigned arbitrarily.
- [ ] Remove one song from the new phone's library. Its playlist/bookmark/history/lyrics/cover/memory data must remain in pending state and be retried after the next scan; it must not be silently deleted.
- [ ] Restore with music permission unavailable. Global settings may be staged only after confirmation, but song-linked records must remain pending; after granting permission and scanning, they must link correctly.
- [ ] Test a sibling `.lrc` conflict on the target phone. The existing sidecar is not overwritten; the app reports that it takes precedence and the app-private backup copy is retained.
- [ ] Test unreadable/expired memory-photo document URIs. The restore reports the pending reference instead of claiming the photo was recovered. Make the original URI readable and rescan; the retry must then validate and restore the image, while a still-unreadable URI remains pending.
- [ ] Test damaged/truncated ZIP, bad JSON, wrong version `2`, duplicate entries, excessive entry size/count, zip bomb, absolute/`../` paths, unknown asset, wrong hash, and audio-smuggling asset. Every case is rejected with existing data unchanged.
- [ ] Force a staging/commit failure (for example, private storage full or a mocked writer failure). Verify rollback restores every original preference and file and the pending bundle remains available.
- [ ] Rotate/background the phone during backup and restore. No duplicate worker or partial live restore occurs; a pending transaction is recovered or safely discarded before commit.
- [ ] Run `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`, then repeat the checklist on at least one Android 26+ device and one current Android device.

## 6. Validation status

No backup/restore implementation has been applied, no new test has been run, and no phone/emulator validation has occurred. The existing `RESUME_REMOVAL_PLAN.md`, `MOMENTS_PLAN.md`, and `FORGOTTEN_FAVORITES_PLAN.md` remain separate plan documents and were not changed.
