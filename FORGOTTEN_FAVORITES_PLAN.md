# Forgotten favorites — rediscovery plan

**Status: plan only.** This is a reconstructed plan based on the current checkout; the original untracked document was not available to recover. No Android source, resource, test, manifest, build, or phone change has been made for this feature. Any Kotlin or behavior below is a proposal to review and implement later, not a claim that it has been compiled or run.

## 1. Goal

Add a local **Forgotten favorites** shelf that helps the user rediscover songs they explicitly favorited and played in the past, but have not played for a while.

The shelf is a recommendation aid, not a second favorites database. It must not change bookmarks, play counts, play history, playlists, lyrics, artwork, or audio files. It must work entirely on the device and must not contact a recommendation service.

### Non-goals

- Do not remove the existing Favorites filter, heart buttons, bookmark menu items, or bookmarked artists.
- Do not treat every old play as a favorite. An explicit bookmark is the favorite signal for the first version.
- Do not invent skip counts, ratings, timestamps, or last-played values that the app does not store.
- Do not show a song as “forgotten” merely because it has never been played. Never-played bookmarks remain ordinary favorites.
- Do not add a network request, account, new permission, or new persistent store.

## 2. Data available in this checkout

| Data | Current representation | Use in this plan |
|---|---|---|
| Favorites | `lyrics_sync` SharedPreferences string set `bookmarks`; raw `Track.uri` values | Explicit favorite membership |
| Lifetime play counts | `lyrics_sync` keys `plays:<uri>` → integer | Ranking/affinity only; not sufficient to prove when a song was last played |
| Dated history | `lyrics_sync` key `play_log`; lines `epochDay:uri:count`, parsed by `stats/PlayLog` | Determine the last recorded play day and historical play count |
| Recently played | `lyrics_sync` key `recent_played`, newest first, capped at 60 | Secondary UI/ranking information only; it is not a complete history |
| Library | `media/MediaRepository` rows mapped to `media/Track` | Resolve stored URIs to songs that still exist on this device |
| Recommendations | `recs/Recommendations.kt` and `ui/RecommendationsSheet.kt` | Existing local ranking and shelf presentation patterns |

`PlayLog` retains five years of daily entries and caps the number of entries. A lifetime `plays:<uri>` value can therefore exist after the corresponding dated entry has been pruned. If there is no dated entry for a song, the app cannot prove its last-played day from the current data; the shelf must not guess.

## 3. Candidate rule

Use one pure, Android-independent rule set so the behavior can be tested with JUnit.

### Initial constants

- `QUIET_DAYS = 90`: a song is forgotten when its latest recorded play is at least 90 days before the current epoch day.
- `MAX_RESULTS = 8`: the shelf is compact and does not become another full library list.
- Favorite signal: the track URI is in `Prefs.bookmarks()`.
- Eligibility requires at least one valid `PlayLog.Entry` for the track. A lifetime count without a dated entry is not enough.

For each current library track:

1. Resolve its exact `Track.uri`; do not match by title, artist, album, numeric MediaStore ID, or folder.
2. Require that URI to be bookmarked. A song that was played often but never bookmarked is not included in v1.
3. Read all valid dated entries for that URI. If none exists, exclude it with an “unknown history” outcome internally; do not display a misleading date.
4. Let `lastPlayedDay` be the maximum `epochDay` among those entries. Ignore malformed entries through the existing `PlayLog.parse()` behavior.
5. Require `todayEpochDay - lastPlayedDay >= QUIET_DAYS`. A play today, a play within the last 89 days, and a future-dated/corrupt entry do not qualify.
6. Exclude tracks that are not in the current library. Keep their old bookmark and history untouched; a later library scan can make them eligible again.
7. Deduplicate by URI before applying the result limit.

A bookmarked song with no play log remains in the normal Favorites list but is not called forgotten. This distinction is important: “I liked it but never listened” and “I listened a long time ago” are different states.

### Ranking

Rank eligible songs by:

1. lifetime play count from `Prefs.playCounts()` descending, using zero when a count is absent;
2. `lastPlayedDay` ascending, so the longest-quiet song comes first;
3. normalized title, then artist, then URI for deterministic ties.

Do not use the recent-play count as a reason to exclude an otherwise eligible song: the dated log already supplies the recency decision. Do not use album affinity to pull in other songs from the same album; one favorite must not recommend its whole album.

The pure result should contain the `Track`, `lastPlayedDay`, and lifetime `plays` so the UI can explain why a row appears without re-reading storage.

## 4. User-facing behavior

### Compact Play screen

Add a **Forgotten favorites** horizontal shelf to the existing recommendations area in `PlayerActivity.recommendationsHeader()` when the pure rule returns at least one song.

- Use the existing artwork/row patterns and lazy artwork loading.
- Show title and artist; optionally show a small “last played …” caption derived from `lastPlayedDay`.
- Tapping a song uses the existing `playFrom(...)` path and origin `Forgotten favorites`.
- If there are no candidates, omit the shelf rather than displaying a large empty panel.
- Keep the existing Trending and Your artists shelves unchanged.

### Full recommendations sheet

Add a **Forgotten favorites** section to `ui/RecommendationsSheet.kt`, using the same pure result and the existing track-list rendering. Its caption should say that these are bookmarked songs with an older recorded play, not that the app knows why the user stopped listening.

The full sheet and compact shelf must use the same rule and limit. They may compute the result independently from the same preferences snapshot; they must not maintain separate ranking logic.

### Empty and stale states

- No bookmarks: no shelf.
- Bookmarks but no dated history: no shelf; never-played favorites are not mislabeled.
- All favorites played recently: no shelf.
- A bookmark points to a missing library track: ignore it for display and retain the stored URI.
- A library rescan changes the current tracks: recompute on the next render; do not cache a stale list indefinitely.

## 5. Exact proposed file changes

| File | Proposed change |
|---|---|
| `app/src/main/java/com/lyricssync/app/recs/ForgottenFavorites.kt` | **New.** Pure candidate selection, last-played calculation, deterministic ranking, and result model. No Android imports. |
| `app/src/main/java/com/lyricssync/app/PlayerActivity.kt` | Compute the pure result from the current library and preferences; add the compact shelf to `recommendationsHeader()` and route taps through the existing playback method. |
| `app/src/main/java/com/lyricssync/app/ui/RecommendationsSheet.kt` | Add the full Forgotten favorites section using the same pure result and existing row renderer. |
| `app/src/test/java/com/lyricssync/app/ForgottenFavoritesTest.kt` | **New.** JUnit 4 tests for the pure rule and boundaries. |
| `README.md` | Add the feature to the feature overview and document the 90-day/explicit-bookmark rule and the dated-history limitation. |

No new view ID, layout, drawable, manifest entry, service, permission, dependency, or build change is required. Reuse the existing programmatic shelf/row components. `Prefs.kt`, `PlayLog.kt`, `Track.kt`, and `Recommendations.kt` do not need to change for v1; if a shared helper is preferred, keep it pure and avoid changing existing recommendation behavior.

## 6. Tests to add

Use small fake `Track` rows and `PlayLog.Entry` values; no device or Android framework is needed for the pure tests.

- [ ] A bookmarked song last played exactly 90 days ago is included.
- [ ] A bookmarked song last played 89 days ago is excluded.
- [ ] A song played today is excluded even when its lifetime count is high.
- [ ] An unbookmarked song with old plays is excluded.
- [ ] A bookmarked song with no dated entries is excluded, even when `plays:<uri>` is nonzero.
- [ ] A bookmarked song with only malformed log lines is excluded safely.
- [ ] Multiple dated entries produce the maximum day as the last-played day.
- [ ] Missing library tracks and duplicate URIs do not create duplicate rows.
- [ ] Ranking uses lifetime plays, then oldest quiet period, then deterministic metadata tie-breakers.
- [ ] The result limit is eight and does not mutate the input library, bookmark set, or log.
- [ ] Existing `RecommendationsTest` behavior remains unchanged.

Also run the existing JVM suite and Android build when implementing:

```text
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

These commands are proposed verification steps, not commands already run for this document.

## 7. Backup and migration interaction

This feature adds no new stored values. It reads `bookmarks`, `plays:<uri>`, and `play_log`, all of which are already listed in `BACKUP_RESTORE_PLAN.md`.

When backup/restore is implemented, restored URIs must be rewritten before the shelf is evaluated. A restored bookmark whose song cannot be matched must remain pending rather than being assigned to a similarly named song. The shelf should naturally omit unresolved URIs until the pending match is retried; it must not silently delete the bookmark or history.

Do not add a separate forgotten-favorites preference or cache to the backup format. The shelf is derived state and can be recomputed from the source records.

## 8. Phone checklist for a later implementation

- [ ] Bookmark a song, play it more than 90 days ago using a controlled test clock or test fixture, and confirm it appears in both shelves.
- [ ] Play it once more and confirm it disappears from Forgotten favorites on the next render without losing its bookmark.
- [ ] Bookmark a song that has never been played and confirm it stays in Favorites but not in Forgotten favorites.
- [ ] Remove a song from the library and confirm its stored bookmark/history remains; rescan after restoring the file and confirm it can reappear.
- [ ] Verify tapping a shelf row plays the selected song and queues the intended shelf, just like the existing recommendation rows.
- [ ] Verify no network request or new permission prompt occurs.
- [ ] Check a large library and a library with no dated history; rendering stays bounded and does not decode artwork for rows that are not visible.

## 9. Validation status

This document is a reconstructed implementation plan only. No forgotten-favorites code has been applied, no new test has been run, and no phone/emulator validation has occurred.
