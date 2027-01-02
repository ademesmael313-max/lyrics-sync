package com.lyricssync.app.storage

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import com.lyricssync.app.lrc.LyricTiming
import com.lyricssync.app.media.Track
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Small settings store: appearance, last queue, sleep timer, bookmarks. */
class Prefs(private val context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("lyrics_sync", Context.MODE_PRIVATE)

    /** Escape hatch for the small feature stores (memories, later migrations). */
    internal val raw: SharedPreferences get() = prefs

    init {
        // Per-song resume used to default to on. Turn it off once when upgrading,
        // but leave the setting usable so the user can explicitly opt back in.
        if (!prefs.contains(KEY_RESUME_PLAYBACK_MIGRATED)) {
            prefs.edit()
                .putBoolean(KEY_RESUME_PLAYBACK, false)
                .putBoolean(KEY_RESUME_PLAYBACK_MIGRATED, true)
                .apply()
        }
    }

    // ---------------------------------------------------------------- look

    /** 0 = dark, 1 = pure black (amoled), 2 = light. */
    var themeMode: Int
        get() = prefs.getInt(KEY_THEME, 0).coerceIn(0, 2)
        set(value) {
            val mode = value.coerceIn(0, 2)
            prefs.edit().putInt(KEY_THEME, mode).apply()
            if (mode != 2) lastDarkThemeMode = mode
        }

    /** The last non-light mode, used when the header switch leaves Light. */
    var lastDarkThemeMode: Int
        get() {
            val saved = prefs.getInt(KEY_LAST_DARK_THEME, -1)
            return when (saved) {
                0, 1 -> saved
                else -> if (themeMode == 1) 1 else 0
            }
        }
        set(value) = prefs.edit().putInt(KEY_LAST_DARK_THEME, value.coerceIn(0, 1)).apply()

    /** 0 = rose, 1 = teal, 2 = amber, 3 = violet. */
    var accent: Int
        get() = prefs.getInt(KEY_ACCENT, 0)
        set(value) = prefs.edit().putInt(KEY_ACCENT, value).apply()

    var dynamicColors: Boolean
        get() = prefs.getBoolean(KEY_DYNAMIC, true)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC, value).apply()

    // ------------------------------------------------------------- playback

    var lastQueueIds: String
        get() = prefs.getString(KEY_QUEUE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_QUEUE, value).apply()

    var lastQueueIndex: Int
        get() = prefs.getInt(KEY_QUEUE_INDEX, 0)
        set(value) = prefs.edit().putInt(KEY_QUEUE_INDEX, value).apply()

    var lastQueuePosition: Long
        get() = prefs.getLong(KEY_QUEUE_POS, 0L)
        set(value) = prefs.edit().putLong(KEY_QUEUE_POS, value).apply()

    var lastQueueOrigin: String
        get() = prefs.getString(KEY_QUEUE_ORIGIN, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_QUEUE_ORIGIN, value).apply()

    var shuffle: Boolean
        get() = prefs.getBoolean(KEY_SHUFFLE, false)
        set(value) = prefs.edit().putBoolean(KEY_SHUFFLE, value).apply()

    var repeatMode: Int
        get() = prefs.getInt(KEY_REPEAT, 0)
        set(value) = prefs.edit().putInt(KEY_REPEAT, value).apply()

    // ---------------------------------------------------------- sleep timer

    var sleepMinutes: Int
        get() = prefs.getInt(KEY_SLEEP_MIN, 0)
        set(value) = prefs.edit().putInt(KEY_SLEEP_MIN, value).apply()

    var sleepSongs: Int
        get() = prefs.getInt(KEY_SLEEP_SONGS, 0)
        set(value) = prefs.edit().putInt(KEY_SLEEP_SONGS, value).apply()

    // ---------------------------------------------------------- album art

    /** Master switch for automatic artwork lookup. */
    var autoArt: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ART, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_ART, value).apply()

    /** Allow a look-up on the internet for albums with no local artwork. */
    var onlineArt: Boolean
        get() = prefs.getBoolean(KEY_ONLINE_ART, false)
        set(value) = prefs.edit().putBoolean(KEY_ONLINE_ART, value).apply()

    // ------------------------------------------------------------- lyrics UI

    /** Highlight the words of the current line as they are sung. */
    var lyricWordByWord: Boolean
        get() = prefs.getBoolean(KEY_WORD_BY_WORD, true)
        set(value) = prefs.edit().putBoolean(KEY_WORD_BY_WORD, value).apply()

    /** 0 = small, 1 = normal, 2 = large lyric type. */
    var lyricFontStep: Int
        get() = prefs.getInt(KEY_LYRIC_FONT, 1)
        set(value) = prefs.edit().putInt(KEY_LYRIC_FONT, value.coerceIn(0, 2)).apply()

    /** 0 = album artwork, 1 = charcoal, 2 = indigo, 3 = plum, 4 = ocean. */
    var lyricBackground: Int
        get() = prefs.getInt(KEY_LYRIC_BG, 0)
        set(value) = prefs.edit().putInt(KEY_LYRIC_BG, value).apply()

    /** Scale factor for the lyric sheet type, from [lyricFontStep]. */
    val lyricScale: Float
        get() = when (lyricFontStep) {
            0 -> 0.86f
            2 -> 1.18f
            else -> 1f
        }

    // ------------------------------------------------------ edited song info

    /** Local title/artist overrides: `<uri>` → new title, `<uri>#artist` → artist. */
    fun displayTitle(uri: String, fallback: String): String =
        prefs.getString("title:$uri", null)?.takeIf { it.isNotBlank() } ?: fallback

    fun displayArtist(uri: String, fallback: String): String =
        prefs.getString("artist:$uri", null)?.takeIf { it.isNotBlank() } ?: fallback

    fun editInfo(uri: String, title: String, artist: String) {
        val editor = prefs.edit()
        if (title.isBlank()) editor.remove("title:$uri") else editor.putString("title:$uri", title)
        if (artist.isBlank()) editor.remove("artist:$uri") else editor.putString("artist:$uri", artist)
        editor.apply()
    }

    fun clearInfo(uri: String) {
        prefs.edit().remove("title:$uri").remove("artist:$uri").apply()
    }

    // ------------------------------------------------------------- settings

    /** Horizontal offset of the floating lyric island; -1 means not positioned yet. */
    var cardX: Int
        get() = prefs.getInt(KEY_CARD_X, -1)
        set(value) = prefs.edit().putInt(KEY_CARD_X, value).apply()

    /** Vertical offset of the floating lyric card, so it reopens where it was left. */
    var cardY: Int
        get() = prefs.getInt(KEY_CARD_Y, 0)
        set(value) = prefs.edit().putInt(KEY_CARD_Y, value).apply()

    /** Remembered lyric-island size: PILL, LINE, or CARD. */
    var islandSize: String
        get() = prefs.getString(KEY_ISLAND_SIZE, "CARD") ?: "CARD"
        set(value) = prefs.edit().putString(KEY_ISLAND_SIZE, value).apply()

    /** Last magnetic side: LEFT, RIGHT, or NONE for an unpositioned card. */
    var cardEdgeSide: String
        get() = prefs.getString(KEY_CARD_EDGE_SIDE, "NONE") ?: "NONE"
        set(value) = prefs.edit().putString(
            KEY_CARD_EDGE_SIDE,
            if (value in setOf("LEFT", "RIGHT")) value else "NONE"
        ).apply()

    /** Relative vertical center in the usable area; -1 means not saved yet. */
    var cardRelativeY: Float
        get() = prefs.getFloat(KEY_CARD_RELATIVE_Y, -1f)
        set(value) = prefs.edit().putFloat(
            KEY_CARD_RELATIVE_Y,
            if (value < 0f) -1f else value.coerceIn(0f, 1f)
        ).apply()

    /** Whether the separate edge tab, rather than a lyric size, is visible. */
    var cardTucked: Boolean
        get() = prefs.getBoolean(KEY_CARD_TUCKED, false)
        set(value) = prefs.edit().putBoolean(KEY_CARD_TUCKED, value).apply()

    /** The PILL/LINE/CARD size to restore when the tab is tapped or pulled. */
    var cardTuckedSize: String
        get() = prefs.getString(KEY_CARD_TUCKED_SIZE, islandSize) ?: islandSize
        set(value) = prefs.edit().putString(KEY_CARD_TUCKED_SIZE, value).apply()

    /**
     * Fade the floating card's background away while the lyrics stay put.
     *
     * Three states: 0 = solid glass, 1 = fade to a see-through card while the
     * words are still readable, 2 = ghost (backdrop gone, text only).
     */
    var cardTransparency: Int
        get() = prefs.getInt(KEY_CARD_TRANSPARENCY, 1)
        set(value) {
            prefs.edit().putInt(KEY_CARD_TRANSPARENCY, value.coerceIn(0, 2)).apply()
            announceCardStyle()
        }

    /**
     * The floating card's style, as a [com.lyricssync.app.ui.CardStyle] key.
     *
     * Replaces the three transparency levels as the *primary* choice, because they
     * answered only half of the question: "how much panel" without saying what the
     * panel is. One key, one broadcast, and an upgrade keeps its old look through
     * [com.lyricssync.app.ui.CardStyle.fromLegacyTransparency].
     */
    var cardStyle: String
        get() {
            val stored = prefs.getString(KEY_CARD_STYLE, null)
            if (stored != null) return stored
            // First run after the upgrade: derive the style from the level this
            // install had chosen, then store it so the choice stops moving.
            val derived = com.lyricssync.app.ui.CardStyle.fromLegacyTransparency(cardTransparency)
            prefs.edit().putString(KEY_CARD_STYLE, derived).apply()
            return derived
        }
        set(value) {
            prefs.edit().putString(KEY_CARD_STYLE, value).apply()
            announceCardStyle()
        }

    /** Fade the card out while a song is playing, and back in when it pauses. */
    var cardAutoFade: Boolean
        get() = prefs.getBoolean(KEY_CARD_AUTOFADE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CARD_AUTOFADE, value).apply()
            announceCardStyle()
        }

    /** Card opacity while the auto-fade is active, 1..255. */
    var cardFadedAlpha: Int
        get() = prefs.getInt(KEY_CARD_FADED_ALPHA, 70)
        set(value) {
            prefs.edit().putInt(KEY_CARD_FADED_ALPHA, value.coerceIn(15, 255)).apply()
            announceCardStyle()
        }

    /**
     * Tells the floating card that its look changed, so an open card restyles
     * itself instead of waiting for a restart.
     */
    private fun announceCardStyle() {
        runCatching {
            context.sendBroadcast(Intent(ACTION_CARD_STYLE).setPackage(context.packageName))
        }
    }

    /** Height of the floating lyric card in pixels, restored on reopen. */
    var cardHeight: Int
        get() = prefs.getInt(KEY_CARD_HEIGHT, 0)
        set(value) = prefs.edit().putInt(KEY_CARD_HEIGHT, value).apply()

    /** Player volume, 0..1, restored between launches. */
    var volume: Float
        get() = prefs.getFloat(KEY_VOLUME, 1f)
        set(value) = prefs.edit().putFloat(KEY_VOLUME, value.coerceIn(0f, 1f)).apply()

    /** Resume each song where it was left. Off means every song starts at the top. */
    var resumePlayback: Boolean
        get() = prefs.getBoolean(KEY_RESUME_PLAYBACK, false)
        set(value) = prefs.edit().putBoolean(KEY_RESUME_PLAYBACK, value).apply()

    /** Fade the last few seconds out when the sleep timer expires, instead of cutting. */
    var sleepFadeOut: Boolean
        get() = prefs.getBoolean("sleep_fade_out", true)
        set(value) = prefs.edit().putBoolean("sleep_fade_out", value).apply()

    /** Pause instead of blasting the speaker when headphones are pulled out. */
    var pauseOnUnplug: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_UNPLUG, true)
        set(value) = prefs.edit().putBoolean(KEY_PAUSE_UNPLUG, value).apply()

    /** Pulse the motor with kick drums (Haptic bass engine). */
    var hapticBass: Boolean
        get() = prefs.getBoolean("haptic_bass", false)
        set(value) = prefs.edit().putBoolean("haptic_bass", value).apply()

    /** Motor strength for the haptic bass engine, 0..1. */
    var hapticIntensity: Float
        get() = prefs.getFloat("haptic_intensity", 0.7f)
        set(value) = prefs.edit().putFloat("haptic_intensity", value.coerceIn(0f, 1f)).apply()

    /**
     * How one song hands over to the next: Overlap (a real crossfade), Join (cut
     * early with a short fade) or Off. Stored by name, so an enum reordering cannot
     * silently change a user's setting.
     */
    var crossfadeMode: String
        get() = prefs.getString(KEY_CROSSFADE_MODE, "OFF").orEmpty()
        set(value) = prefs.edit().putString(KEY_CROSSFADE_MODE, value).apply()

    /** Hand-over length in seconds, 1–20. */
    var crossfadeSeconds: Int
        get() = prefs.getInt(KEY_CROSSFADE_SECONDS, 6)
        set(value) = prefs.edit().putInt(KEY_CROSSFADE_SECONDS, value.coerceIn(1, 20)).apply()

    /** DJ filter sweep over the last 7 seconds of a track. */
    var djCrossfade: Boolean
        get() = prefs.getBoolean("dj_crossfade", false)
        set(value) = prefs.edit().putBoolean("dj_crossfade", value).apply()

    /** True once the user has been told how to change the card's transparency. */
    var cardGestureHint: Boolean
        get() = prefs.getBoolean("card_gesture_hint", false)
        set(value) = prefs.edit().putBoolean("card_gesture_hint", value).apply()

    /** Living UI: backdrop, accent and lyric colour follow the song's mood. */
    var moodEngine: Boolean
        get() = prefs.getBoolean("mood_engine", true)
        set(value) = prefs.edit().putBoolean("mood_engine", value).apply()

    /** Lower the volume while another app is speaking. */
    var duckAudio: Boolean
        get() = prefs.getBoolean(KEY_DUCK, true)
        set(value) = prefs.edit().putBoolean(KEY_DUCK, value).apply()

    /** Seconds moved by the ± buttons in the lyric sheet. */
    var skipSeconds: Int
        get() = prefs.getInt(KEY_SKIP_SECONDS, 10)
        set(value) = prefs.edit().putInt(KEY_SKIP_SECONDS, value).apply()

    /**
     * Per-song lyric offset, in milliseconds. Positive means later; negative means
     * earlier. The value is keyed by URI and never rewritten into the LRC file.
     *
     * [previewLyricOffset] supplies a process-local draft for the Timing sheet. It
     * is visible to every player surface but is not persisted until Save.
     */
    fun savedLyricOffset(uri: String): Long =
        LyricTiming.clamp(prefs.getLong("lyric_offset:${'$'}uri", 0L))

    fun lyricOffset(uri: String): Long =
        LyricTiming.clamp(previewOffsets[uri] ?: prefs.getLong("lyric_offset:${'$'}uri", 0L))

    fun setLyricOffset(uri: String, offsetMs: Long) {
        val clamped = LyricTiming.clamp(offsetMs)
        if (clamped == 0L) prefs.edit().remove("lyric_offset:${'$'}uri").apply()
        else prefs.edit().putLong("lyric_offset:${'$'}uri", clamped).apply()
        previewOffsets.remove(uri)
        notifyLyricOffset(uri)
    }

    fun clearLyricOffset(uri: String) {
        prefs.edit().remove("lyric_offset:${'$'}uri").apply()
        previewOffsets.remove(uri)
        notifyLyricOffset(uri)
    }

    /** Preview a draft without writing SharedPreferences or the original lyrics. */
    fun previewLyricOffset(uri: String, offsetMs: Long) {
        if (uri.isBlank()) return
        previewOffsets[uri] = LyricTiming.clamp(offsetMs)
        notifyLyricOffset(uri)
    }

    /** Remove only the draft, revealing the last saved value again. */
    fun clearLyricOffsetPreview(uri: String) {
        if (previewOffsets.remove(uri) != null) notifyLyricOffset(uri)
    }

    /** Observe saved and preview changes from other process-local surfaces. */
    fun addLyricOffsetListener(listener: (String, Long) -> Unit): () -> Unit {
        offsetListeners += listener
        return { offsetListeners -= listener }
    }

    private fun notifyLyricOffset(uri: String) {
        val value = lyricOffset(uri)
        offsetListeners.forEach { it(uri, value) }
    }

    /** True when this song has a remembered correction, for the UI to badge. */
    fun hasLyricOffset(uri: String): Boolean = lyricOffset(uri) != 0L

    /** 0.5x – 2.0x. 1.0 is normal speed. */
    var playbackSpeed: Float
        get() = prefs.getFloat("playback_speed", 1f).coerceIn(0.5f, 2f)
        set(value) = prefs.edit().putFloat("playback_speed", value.coerceIn(0.5f, 2f)).apply()

    /**
     * True once the notification permission has been asked for. Asked once, so a
     * refusal is respected instead of being re-prompted on every launch.
     */
    var notificationPermissionAsked: Boolean
        get() = prefs.getBoolean("notif_asked", false)
        set(value) = prefs.edit().putBoolean("notif_asked", value).apply()

    /** Milliseconds per tap of the existing line-nudge buttons. */
    var nudgeMs: Int
        get() = prefs.getInt(KEY_NUDGE_MS, 10)
        set(value) = prefs.edit().putInt(KEY_NUDGE_MS, value).apply()

    /** Spread plain (untimed) lyrics across the song length. */
    var estimateTiming: Boolean
        get() = prefs.getBoolean(KEY_ESTIMATE_TIMING, true)
        set(value) = prefs.edit().putBoolean(KEY_ESTIMATE_TIMING, value).apply()

    /** Re-attach the lyric sheet after manual scrolling. */
    /**
     * Keep the display on while the lyrics sheet is open. Flat on a desk with the
     * screen timing out mid-verse is the one thing that makes a lyrics screen
     * useless; on by default, and switchable because it does cost battery.
     */
    var keepScreenOnLyrics: Boolean
        get() = prefs.getBoolean("keep_awake_lyrics", true)
        set(value) = prefs.edit().putBoolean("keep_awake_lyrics", value).apply()

    /** Hide the lyric row in Driving mode; title and artist remain visible. */
    var drivingHideLyrics: Boolean
        get() = prefs.getBoolean("driving_hide_lyrics", true)
        set(value) = prefs.edit().putBoolean("driving_hide_lyrics", value).apply()

    var followLyrics: Boolean
        get() = prefs.getBoolean(KEY_FOLLOW_LYRICS, true)
        set(value) = prefs.edit().putBoolean(KEY_FOLLOW_LYRICS, value).apply()

    /** Album line under the artist on Now Playing. */
    var showAlbumLine: Boolean
        get() = prefs.getBoolean(KEY_ALBUM_LINE, true)
        set(value) = prefs.edit().putBoolean(KEY_ALBUM_LINE, value).apply()

    /** Restore the queue and position at launch. */
    var rememberQueue: Boolean
        get() = prefs.getBoolean(KEY_REMEMBER_QUEUE, true)
        set(value) = prefs.edit().putBoolean(KEY_REMEMBER_QUEUE, value).apply()

    /** Last library folder used, shown in Settings as read-only info. */
    var lastLibraryPath: String
        get() = prefs.getString(KEY_LIBRARY_PATH, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LIBRARY_PATH, value).apply()

    /**
     * Whether the library-permission panel has ever been shown.
     *
     * Only used to keep it off the *launch* path after the first time. It never
     * suppresses a panel the user asked for by tapping something that needs the
     * library — that is a request, not a nag.
     */
    var permissionAsked: Boolean
        get() = prefs.getBoolean(KEY_PERMISSION_ASKED, false)
        set(value) = prefs.edit().putBoolean(KEY_PERMISSION_ASKED, value).apply()

    /** Number of songs the last scan found, for the Advanced page. */
    var lastTrackCount: Int
        get() = prefs.getInt(KEY_TRACK_COUNT, 0)
        set(value) = prefs.edit().putInt(KEY_TRACK_COUNT, value).apply()

    /** Fetch lyrics for the playing song from the internet (opt-in). */
    var onlineLyrics: Boolean
        get() = prefs.getBoolean(KEY_ONLINE_LYRICS, false)
        set(value) = prefs.edit().putBoolean(KEY_ONLINE_LYRICS, value).apply()

    // ---------------------------------------------------------- tag splitting

    /**
     * Which separators split a multi-value tag into several names.
     *
     * Stored as one CSV of separator names so a new [com.lyricssync.app.media.TagSplit.Separator]
     * added later cannot break an old value: unknown names are ignored, and a
     * missing preference means "the defaults".
     */
    var tagSeparators: Set<String>
        get() {
            val raw = prefs.getString(KEY_TAG_SEPARATORS, null) ?: return DEFAULT_SEPARATORS
            return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
        set(value) = prefs.edit()
            .putString(KEY_TAG_SEPARATORS, value.sorted().joinToString(","))
            .apply()

    /** Splitting turned off entirely: every field is shown exactly as it is tagged. */
    var splitTags: Boolean
        get() = prefs.getBoolean(KEY_SPLIT_TAGS, true)
        set(value) = prefs.edit().putBoolean(KEY_SPLIT_TAGS, value).apply()

    /**
     * Genres read from the file's own tags, keyed by track URI, filled by the
     * background tag pass.
     *
     * MediaStore has no genre column in the library projection (and on many devices
     * no usable one at all), so the app reads ID3/Vorbis frames itself. Kept beside
     * the other small stores rather than in a file per track: it is one short string
     * per song and it has to be read for the whole library at once.
     */
    fun genreFor(uri: String): String? = prefs.getString("genre:" + uri, null)

    fun setGenre(uri: String, genre: String) {
        val editor = prefs.edit()
        if (genre.isBlank()) editor.remove("genre:$uri") else editor.putString("genre:$uri", genre)
        editor.apply()
    }

    /** Every known genre string, for the one-off migration when the pass finishes. */
    fun genreEntries(): Map<String, String> =
        prefs.all.filterKeys { it.startsWith("genre:") }
            .mapNotNull { (key, value) -> (value as? String)?.let { key.removePrefix("genre:") to it } }
            .toMap()

    var tagPassFinishedAt: Long
        get() = prefs.getLong(KEY_TAG_PASS_DONE, 0L)
        set(value) = prefs.edit().putLong(KEY_TAG_PASS_DONE, value).apply()

    // ----------------------------------------------------------- replay gain

    /**
     * Level every song against the ReplayGain tags already in its file.
     *
     * Off by default: it changes what you hear, and a player that quietly alters the
     * output of the music you chose is the thing people complain about. On, it only
     * acts on files that carry the tags — an untagged file plays exactly as mastered.
     */
    var replayGain: Boolean
        get() = prefs.getBoolean(KEY_REPLAYGAIN, false)
        set(value) = prefs.edit().putBoolean(KEY_REPLAYGAIN, value).apply()

    /**
     * Album mode: one gain per album instead of one per song.
     *
     * The difference is not subtle. Track mode makes every song equally loud, which
     * flattens a quiet piano interlude into the loud chorus after it; album mode moves
     * the whole album together and keeps that contrast.
     */
    var replayGainAlbum: Boolean
        get() = prefs.getBoolean(KEY_REPLAYGAIN_ALBUM, false)
        set(value) = prefs.edit().putBoolean(KEY_REPLAYGAIN_ALBUM, value).apply()

    // ------------------------------------------------------------ lyric style

    /**
     * Flat lyric sheet: plain left-aligned rows, one accent-coloured active line,
     * no scaling, no distance fade, no animated start cue, no instrumental pulse.
     * On by default — it is the sheet's look now, not an alternative mode.
     */
    var plainLyrics: Boolean
        get() = prefs.getBoolean(KEY_PLAIN_LYRICS, true)
        set(value) = prefs.edit().putBoolean(KEY_PLAIN_LYRICS, value).apply()

    // ------------------------------------------------------ automatic lyrics

    /**
     * Fill in the lyrics of every song that has none, quietly, after the library
     * loads. Needs [onlineLyrics] as well: the fill *is* an online lookup, just for
     * more than one song, so it never fires behind a user who said no to the network.
     */
    var autoFillLyrics: Boolean
        get() = prefs.getBoolean(KEY_AUTOFILL, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOFILL, value).apply()

    /** When the last automatic fill finished, so Settings can say something true. */
    var lyricFillFinishedAt: Long
        get() = prefs.getLong(KEY_AUTOFILL_DONE, 0L)
        set(value) = prefs.edit().putLong(KEY_AUTOFILL_DONE, value).apply()

    /** How many songs the last fill added lyrics for. */
    var lyricFillLastSaved: Int
        get() = prefs.getInt(KEY_AUTOFILL_SAVED, 0)
        set(value) = prefs.edit().putInt(KEY_AUTOFILL_SAVED, value).apply()

    /**
     * `uri -> when the lookup failed`. A song nobody has lyrics for must not be
     * re-requested on every launch, so a miss is remembered for a few days.
     */
    fun lyricFillFailures(): Map<String, Long> =
        prefs.getStringSet(KEY_AUTOFILL_FAILS, emptySet()).orEmpty()
            .mapNotNull { entry ->
                val at = entry.lastIndexOf('\u001F')
                if (at <= 0) null
                else entry.substring(0, at) to (entry.substring(at + 1).toLongOrNull() ?: 0L)
            }
            .toMap()

    fun noteLyricFillFailure(uri: String) {
        val next = prefs.getStringSet(KEY_AUTOFILL_FAILS, emptySet()).orEmpty()
            .filterNot { it.substringBefore('\u001F') == uri }
            .toMutableSet()
        next.add(uri + '\u001F' + System.currentTimeMillis())
        // Bounded: a library of thousands should not grow a preference forever.
        val trimmed = next.sortedByDescending { it.substringAfter('\u001F').toLongOrNull() ?: 0L }
            .take(MAX_AUTOFILL_FAILS)
            .toSet()
        prefs.edit().putStringSet(KEY_AUTOFILL_FAILS, trimmed).apply()
    }

    fun clearLyricFillFailure(uri: String) {
        val current = prefs.getStringSet(KEY_AUTOFILL_FAILS, emptySet()).orEmpty()
        if (current.none { it.substringBefore('\u001F') == uri }) return
        val next = current.filterNot { it.substringBefore('\u001F') == uri }.toSet()
        prefs.edit().putStringSet(KEY_AUTOFILL_FAILS, next).apply()
    }

    /** Keep the Musixmatch-style floating lyrics card over other apps. */
    var lyricPopup: Boolean
        get() = prefs.getBoolean(KEY_LYRIC_POPUP, false)
        set(value) = prefs.edit().putBoolean(KEY_LYRIC_POPUP, value).apply()

    /** Album key -> art file name inside the album-art folder. */
    fun artFor(albumKey: String): String? = prefs.getString("art:$albumKey", null)

    fun setArt(albumKey: String, fileName: String?) {
        val editor = prefs.edit()
        if (fileName == null) editor.remove("art:$albumKey") else editor.putString("art:$albumKey", fileName)
        editor.apply()
    }

    fun artAssignments(): Map<String, String> =
        prefs.all.filterKeys { it.startsWith("art:") }
            .mapNotNull { (key, value) -> (value as? String)?.let { key.removePrefix("art:") to it } }
            .toMap()

    // ------------------------------------------------------------ equalizer

    /** Gain for each of the 10 ISO bands, in dB. Missing entries read as flat. */
    fun eqCurve(): FloatArray {
        val stored = prefs.getString(KEY_EQ_CURVE, null) ?: return FloatArray(EQ_BANDS)
        val values = stored.split(',').mapNotNull { it.trim().toFloatOrNull() }
        return FloatArray(EQ_BANDS) { values.getOrElse(it) { 0f } }
    }

    fun saveEqCurve(values: FloatArray) {
        prefs.edit().putString(KEY_EQ_CURVE, values.joinToString(",")).apply()
    }

    /** The equalizer chain is only attached while this is on. */
    var eqEnabled: Boolean
        get() = prefs.getBoolean(KEY_EQ_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()

    /** Overall gain in dB, applied on top of the band curve. */
    var eqPreamp: Float
        get() = prefs.getFloat(KEY_EQ_PREAMP, 0f)
        set(value) = prefs.edit().putFloat(KEY_EQ_PREAMP, value.coerceIn(-12f, 6f)).apply()

    /** Bass boost effect strength, 0..1000. */
    var eqBass: Int
        get() = prefs.getInt(KEY_EQ_BASS, 0)
        set(value) = prefs.edit().putInt(KEY_EQ_BASS, value.coerceIn(0, 1000)).apply()

    /** Surround (virtualizer) strength, 0..1000. */
    var eqSurround: Int
        get() = prefs.getInt(KEY_EQ_SURROUND, 0)
        set(value) = prefs.edit().putInt(KEY_EQ_SURROUND, value.coerceIn(0, 1000)).apply()

    var eqMono: Boolean
        get() = prefs.getBoolean(KEY_EQ_MONO, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_MONO, value).apply()

    /** Channel balance, -1 = all left, 0 = centre, +1 = all right. */
    var eqBalance: Float
        get() = prefs.getFloat(KEY_EQ_BALANCE, 0f)
        set(value) = prefs.edit().putFloat(KEY_EQ_BALANCE, value.coerceIn(-1f, 1f)).apply()

    /** Trim the preamp automatically so the loudest band never clips. */
    var eqAutoHeadroom: Boolean
        get() = prefs.getBoolean(KEY_EQ_HEADROOM, true)
        set(value) = prefs.edit().putBoolean(KEY_EQ_HEADROOM, value).apply()

    fun eqPresetNames(): List<String> =
        prefs.getStringSet(KEY_EQ_PRESETS, emptySet())?.sorted() ?: emptyList()

    fun eqPreset(name: String): FloatArray? {
        val stored = prefs.getString(eqPresetKey(name), null) ?: return null
        val values = stored.split(',').mapNotNull { it.trim().toFloatOrNull() }
        return FloatArray(EQ_BANDS) { values.getOrElse(it) { 0f } }
    }

    fun saveEqPreset(name: String, values: FloatArray) {
        val names = (prefs.getStringSet(KEY_EQ_PRESETS, emptySet()) ?: emptySet()).toMutableSet()
        names.add(name.trim())
        prefs.edit()
            .putStringSet(KEY_EQ_PRESETS, names)
            .putString(eqPresetKey(name), values.joinToString(","))
            .apply()
    }

    fun deleteEqPreset(name: String) {
        val names = (prefs.getStringSet(KEY_EQ_PRESETS, emptySet()) ?: emptySet()).toMutableSet()
        names.remove(name)
        prefs.edit().putStringSet(KEY_EQ_PRESETS, names).remove(eqPresetKey(name)).apply()
    }

    private fun eqPresetKey(name: String) = "eq_preset:" + name.lowercase()

    // ----------------------------------------------------------- play stats

    /** uri -> play count. Written when a track actually starts playing. */
    fun playCounts(): Map<String, Int> =
        prefs.all.filterKeys { it.startsWith("plays:") }
            .mapNotNull { (key, value) -> (value as? Int)?.let { key.removePrefix("plays:") to it } }
            .toMap()

    /**
     * Records one play: the lifetime counter, the recent list, and the dated log.
     *
     * The lifetime counter alone could not answer "what did I play last week" — it
     * has no dates in it. The log is written here, in the same edit, so the two can
     * never disagree about whether a play happened.
     */
    fun notePlay(uri: String) {
        val key = "plays:$uri"
        val next = (prefs.getInt(key, 0) + 1)
        val recent = recentlyPlayedUri().toMutableList().apply {
            remove(uri)
            add(0, uri)
            while (size > 60) removeAt(size - 1)
        }
        prefs.edit()
            .putInt(key, next)
            .putString(KEY_RECENT, recent.joinToString("\n"))
            .putString(KEY_PLAY_LOG, com.lyricssync.app.stats.PlayLog.note(rawPlayLog, uri, System.currentTimeMillis()))
            .apply()
    }

    // --------------------------------------------------------- dated play log

    /** The stored play log, exactly as [com.lyricssync.app.stats.PlayLog] writes it. */
    var rawPlayLog: String
        get() = prefs.getString(KEY_PLAY_LOG, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_PLAY_LOG, value).apply()

    /** Parsed entries, newest history first is *not* guaranteed — the readers sort. */
    fun playLog(): List<com.lyricssync.app.stats.PlayLog.Entry> =
        com.lyricssync.app.stats.PlayLog.parse(rawPlayLog)

    /** Plays per song inside one of the Most-played periods. */
    fun playsIn(period: com.lyricssync.app.stats.PlayLog.Period): Map<String, Int> {
        val entries = playLog()
        val start = com.lyricssync.app.stats.PlayLog.startDay(period, System.currentTimeMillis())
        return com.lyricssync.app.stats.PlayLog.counts(entries, start)
    }

    /** True once any play has been logged, so a screen can tell "nothing yet". */
    val hasPlayHistory: Boolean get() = rawPlayLog.isNotBlank()

    var listeningExportFinishedAt: Long
        get() = prefs.getLong(KEY_EXPORT_DONE, 0L)
        set(value) = prefs.edit().putLong(KEY_EXPORT_DONE, value).apply()

    /** Write the three CSVs automatically once a week. */
    var autoExportListening: Boolean
        get() = prefs.getBoolean(KEY_AUTO_EXPORT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_EXPORT, value).apply()

    /**
     * Search phrases worth remembering: recent ones, newest first, capped so the
     * idle search screen never becomes a wall of history.
     */
    fun recentQueries(): List<String> =
        prefs.getString(KEY_RECENT_QUERIES, "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    /** Moves [query] to the front of the recent-search list. */
    fun noteRecentQuery(query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        val next = recentQueries().toMutableList().apply {
            removeAll { it.equals(clean, ignoreCase = true) }
            add(0, clean)
            while (size > MAX_RECENT_QUERIES) removeAt(size - 1)
        }
        prefs.edit().putString(KEY_RECENT_QUERIES, next.joinToString("\n")).apply()
    }

    fun clearRecentQueries() {
        prefs.edit().remove(KEY_RECENT_QUERIES).apply()
    }

    fun recentlyPlayedUri(): List<String> =
        prefs.getString(KEY_RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }

    // ------------------------------------------------------------ bookmarks

    /** "uri\nuri" set of bookmarked tracks. */
    fun isBookmarked(track: Track): Boolean =
        prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.contains(track.uri) == true

    fun toggleBookmark(track: Track): Boolean = toggleBookmark(track, null)

    /**
     * Toggles the same URI set as before. [source] lets a screen ignore its own
     * echo while other open surfaces still receive the change immediately.
     */
    fun toggleBookmark(track: Track, source: Any?): Boolean {
        val current = prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val added = if (current.contains(track.uri)) {
            current.remove(track.uri)
            false
        } else {
            current.add(track.uri)
            true
        }
        prefs.edit().putStringSet(KEY_BOOKMARKS, current).apply()
        bookmarkListeners.forEach { it(track.uri, added, source) }
        return added
    }

    /** Observe bookmark changes from every process-local player surface. */
    fun addBookmarkListener(listener: (String, Boolean, Any?) -> Unit): () -> Unit {
        bookmarkListeners += listener
        return { bookmarkListeners -= listener }
    }

    fun bookmarks(): Set<String> = prefs.getStringSet(KEY_BOOKMARKS, emptySet())?.toSet() ?: emptySet()

    // -------------------------------------------------------------- playlists

    fun playlistNames(): List<String> = prefs.getStringSet(KEY_PLAYLISTS, emptySet())?.sorted() ?: emptyList()

    fun playlistTracks(name: String): List<String> =
        prefs.getString(playlistKey(name), "")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

    fun savePlaylist(name: String, uris: List<String>, preserveOccurrences: Boolean = false) {
        val names = (prefs.getStringSet(KEY_PLAYLISTS, emptySet()) ?: emptySet()).toMutableSet().apply { add(name) }
        val stored = if (preserveOccurrences) uris else uris.distinct()
        prefs.edit()
            .putStringSet(KEY_PLAYLISTS, names)
            .putString(playlistKey(name), stored.joinToString("\n"))
            .apply()
    }

    fun deletePlaylist(name: String) {
        val names = (prefs.getStringSet(KEY_PLAYLISTS, emptySet()) ?: emptySet()).toMutableSet().apply { remove(name) }
        prefs.edit().putStringSet(KEY_PLAYLISTS, names).remove(playlistKey(name)).apply()
    }

    private fun playlistKey(name: String) = "playlist:" + name.lowercase()

    /** Shared constants, public so the floating card can watch for style changes. */
    companion object {
        private val previewOffsets = ConcurrentHashMap<String, Long>()
        private val offsetListeners = CopyOnWriteArrayList<(String, Long) -> Unit>()
        private val bookmarkListeners = CopyOnWriteArrayList<(String, Boolean, Any?) -> Unit>()

        const val KEY_THEME = "theme"
        const val KEY_LAST_DARK_THEME = "last_dark_theme"
        const val KEY_ACCENT = "accent"
        const val KEY_DYNAMIC = "dynamic"
        const val KEY_QUEUE = "queue"
        const val KEY_QUEUE_INDEX = "queue_index"
        const val KEY_QUEUE_POS = "queue_pos"
        const val KEY_QUEUE_ORIGIN = "queue_origin"
        const val KEY_RESUME_PLAYBACK = "resume_playback"
        const val KEY_RESUME_PLAYBACK_MIGRATED = "resume_playback_migrated"
        const val KEY_SHUFFLE = "shuffle"
        const val KEY_REPEAT = "repeat"
        const val KEY_SLEEP_MIN = "sleep_min"
        const val KEY_SLEEP_SONGS = "sleep_songs"
        const val KEY_BOOKMARKS = "bookmarks"
        const val KEY_AUTO_ART = "auto_art"
        const val KEY_ONLINE_ART = "online_art"
        const val KEY_ONLINE_LYRICS = "online_lyrics"
        const val KEY_PLAIN_LYRICS = "plain_lyrics"
        const val KEY_CROSSFADE_MODE = "crossfade_mode"
        const val KEY_CROSSFADE_SECONDS = "crossfade_seconds"
        const val KEY_PLAY_LOG = "play_log"
        const val KEY_EXPORT_DONE = "listening_export_at"
        const val KEY_AUTO_EXPORT = "listening_auto_export"
        const val KEY_TAG_SEPARATORS = "tag_separators"
        const val KEY_SPLIT_TAGS = "split_tags"
        const val KEY_TAG_PASS_DONE = "tag_pass_done_at"

        /** Separators that are on before the user has chosen any. */
        val DEFAULT_SEPARATORS = setOf("SEMICOLON", "FEATURING")
        const val KEY_AUTOFILL = "autofill_lyrics"
        const val KEY_AUTOFILL_DONE = "autofill_done_at"
        const val KEY_AUTOFILL_SAVED = "autofill_saved"
        const val KEY_AUTOFILL_FAILS = "autofill_fails"

        /** How many remembered lookup failures [lyricFillFailures] keeps. */
        const val MAX_AUTOFILL_FAILS = 1500
        const val KEY_PAUSE_UNPLUG = "pause_unplug"
        const val KEY_DUCK = "duck_audio"
        const val KEY_SKIP_SECONDS = "skip_seconds"
        const val KEY_NUDGE_MS = "nudge_ms"
        const val KEY_ESTIMATE_TIMING = "estimate_timing"
        const val KEY_FOLLOW_LYRICS = "follow_lyrics"
        const val KEY_ALBUM_LINE = "album_line"
        const val KEY_REMEMBER_QUEUE = "remember_queue"
        const val KEY_LIBRARY_PATH = "library_path"
        const val KEY_TRACK_COUNT = "track_count"
        const val KEY_PERMISSION_ASKED = "permission_asked"
        const val KEY_REPLAYGAIN = "replaygain"
        const val KEY_REPLAYGAIN_ALBUM = "replaygain_album"
        const val KEY_VOLUME = "volume"
        const val KEY_CARD_X = "card_x"
        const val KEY_CARD_Y = "card_y"
        const val KEY_CARD_HEIGHT = "card_height"
        const val KEY_ISLAND_SIZE = "island_size"
        const val KEY_CARD_EDGE_SIDE = "card_edge_side"
        const val KEY_CARD_RELATIVE_Y = "card_relative_y"
        const val KEY_CARD_TUCKED = "card_tucked"
        const val KEY_CARD_TUCKED_SIZE = "card_tucked_size"
        const val KEY_RECENT = "recent_played"
        const val KEY_RECENT_QUERIES = "recent_queries"

        /** How many search phrases the idle screen offers back. */
        const val MAX_RECENT_QUERIES = 8
        const val KEY_WORD_BY_WORD = "word_by_word"
        const val KEY_LYRIC_FONT = "lyric_font"
        const val KEY_LYRIC_BG = "lyric_bg"
        const val KEY_LYRIC_POPUP = "lyric_popup"
        const val KEY_CARD_TRANSPARENCY = "card_transparency"
        const val KEY_CARD_STYLE = "card_style"

        /** Internal broadcast: the floating card's transparency changed. */
        const val ACTION_CARD_STYLE = "com.lyricssync.app.action.CARD_STYLE"

        const val KEY_CARD_AUTOFADE = "card_autofade"
        const val KEY_CARD_FADED_ALPHA = "card_faded_alpha"
        const val KEY_PLAYLISTS = "playlists"
        const val EQ_BANDS = 10
        const val KEY_EQ_CURVE = "eq_curve"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_EQ_PREAMP = "eq_preamp"
        const val KEY_EQ_BASS = "eq_bass"
        const val KEY_EQ_SURROUND = "eq_surround"
        const val KEY_EQ_MONO = "eq_mono"
        const val KEY_EQ_BALANCE = "eq_balance"
        const val KEY_EQ_HEADROOM = "eq_headroom"
        const val KEY_EQ_PRESETS = "eq_presets"
    }
}
