package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.Toast
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.ArtworkSheet
import com.lyricssync.app.ui.Equalizer
import com.lyricssync.app.ui.InkThemeTransition
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.SettingRow
import com.lyricssync.app.ui.SettingsAdapter
import com.lyricssync.app.ui.Sheets
import com.lyricssync.app.ui.SleepSheet
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.ui.ThemeModeSwitch
import java.io.File

/**
 * Full-screen Settings, laid out the way Musicolet does it: a list of
 * categories (Interface, Audio, Song library and tags, Lyrics, ...) that open
 * their own page of rows. Tablet-friendly because every row is a full-width
 * list item rather than a chip squeezed into a bottom sheet.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var colors: Theme.Colors
    private lateinit var list: ListView
    private lateinit var filter: EditText
    private lateinit var title: android.widget.TextView
    private lateinit var sticky: com.lyricssync.app.ui.SectionStickyHeader
    private var adapter: com.lyricssync.app.ui.SettingsAdapter? = null
    private lateinit var themeSwitch: ThemeModeSwitch
    private var transitionInProgress = false
    private var applyingTheme = false
    private var themeTransition: InkThemeTransition? = null

    /** Section label positions of the last render, fed to the sticky header. */
    private var sectionIndex: List<Pair<String, Int>> = emptyList()

    /** null = the category list; otherwise the page being shown. */
    private var page: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)
        colors = Theme.colors(this)
        Theme.apply(this)
        Theme.watch(this) { !transitionInProgress && !applyingTheme }

        list = findViewById(R.id.setList)
        sticky = findViewById(R.id.setSticky)
        filter = findViewById(R.id.setFilter)
        title = findViewById(R.id.setTitle)
        themeSwitch = findViewById(R.id.setThemeSwitch)
        themeSwitch.setMode(prefs.themeMode, colors)
        themeSwitch.setOnClickListener { onThemeSwitchClicked() }

        findViewById<View>(R.id.setBack).setOnClickListener {
            if (page == null) finish() else open(null)
        }
        findViewById<View>(R.id.setClose).setOnClickListener { finish() }
        findViewById<View>(R.id.setSearch).setOnClickListener { toggleFilter() }
        filter.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = render()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        page = intent?.getStringExtra(EXTRA_PAGE)
        open(page)
    }

    override fun onDestroy() {
        themeTransition?.cancel()
        themeTransition = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- pages

    /**
     * Switches to a page. Going deeper slides the new rows in from the right and
     * lifts the title; coming back does the mirror, so the hierarchy is felt
     * rather than inferred from the title.
     */
    private fun open(target: String?) {
        val deeper = target != null && page == null
        val same = target == page
        page = target
        Motion.swapText(title, target?.let { label(it) } ?: "Settings", durationMs = 140L)
        filter.setText("")
        filter.visibility = View.GONE
        render()
        if (same) return
        val density = resources.displayMetrics.density
        val travel = 22f * density
        list.animate().cancel()
        list.alpha = 0f
        list.translationX = if (deeper) travel else -travel
        list.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(230L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.7f))
            .start()
    }

    private fun toggleFilter() {
        val show = filter.visibility != View.VISIBLE
        filter.visibility = if (show) View.VISIBLE else View.GONE
        if (show) filter.requestFocus() else filter.setText("")
    }

    private fun label(page: String): String = when (page) {
        PAGE_INTERFACE -> "Interface"
        PAGE_AUDIO -> "Audio"
        PAGE_LIBRARY -> "Song library and tags"
        PAGE_LYRICS -> "Lyrics and artwork"
        PAGE_PLAYBACK -> "Playback"
        PAGE_ADVANCED -> "Advanced"
        else -> "Settings"
    }

    private fun render(animateReveal: Boolean = true, preserveScroll: Boolean = false) {
        adapter?.cancelReveals()
        if (!animateReveal) {
            // A theme repaint must not inherit a row cascade from the old adapter.
            for (index in 0 until list.childCount) {
                val child = list.getChildAt(index) ?: continue
                child.animate().cancel()
                child.alpha = 1f
                child.translationY = 0f
            }
        }
        val firstVisible = list.firstVisiblePosition.coerceAtLeast(0)
        val firstOffset = if (preserveScroll) list.getChildAt(0)?.top ?: 0 else 0
        val query = filter.text.toString().trim().lowercase()
        val rows = if (page == null) {
            categories().filter { query.isEmpty() || it.matches(query) }
        } else {
            pageRows(page!!).filter { query.isEmpty() || it.matches(query) }
        }
        // Where each section heading sits, so the floating label can follow them.
        sectionIndex = rows.mapIndexedNotNull { index, row ->
            if (row is SettingRow.Section) row.title to index else null
        }
        val next = SettingsAdapter(rows, colors)
        adapter = next
        list.adapter = next
        sticky.visibility = View.VISIBLE
        sticky.bind(
            sectionIndex,
            colors.accentAlt,
            // A solid backdrop, not a scrim: rows scroll behind the label and a
            // translucent bar would let two lines of text overlap.
            colors.background
        )
        // Search re-renders on every keystroke; only a page change earns a cascade.
        if (animateReveal && query.isEmpty()) next.revealVisible(list)
        list.setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView?, state: Int) = Unit
            override fun onScroll(
                view: android.widget.AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                sticky.sync(list)
            }
        })
        if (preserveScroll && list.childCount > 0) {
            list.setSelectionFromTop(firstVisible, firstOffset)
        }
        list.post {
            if (preserveScroll) list.setSelectionFromTop(firstVisible, firstOffset)
            sticky.sync(list)
        }
        list.setOnItemClickListener { _, _, position, _ ->
            val row = rows.getOrNull(position) ?: return@setOnItemClickListener
            when (row) {
                is SettingRow.Entry -> row.onTap()
                is SettingRow.Value -> row.onTap()
                else -> Unit
            }
        }
    }

    private fun SettingRow.matches(query: String): Boolean = when (this) {
        is SettingRow.Section -> title.lowercase().contains(query)
        is SettingRow.Entry -> title.lowercase().contains(query) || subtitle.lowercase().contains(query)
        is SettingRow.Value -> title.lowercase().contains(query) || subtitle.lowercase().contains(query)
        is SettingRow.Toggle -> title.lowercase().contains(query) || subtitle.lowercase().contains(query)
        is SettingRow.Slider -> title.lowercase().contains(query)
        is SettingRow.Info -> title.lowercase().contains(query) || subtitle.lowercase().contains(query)
        is SettingRow.Note -> text.lowercase().contains(query)
    }

    private fun categories(): List<SettingRow> = listOf(
        SettingRow.Entry("Interface", "Theme, accent, now-playing colours", R.drawable.ic_palette) {
            open(PAGE_INTERFACE)
        },
        SettingRow.Entry("Audio", "Equalizer, speed, headphone and notification behaviour", R.drawable.ic_headphones) {
            open(PAGE_AUDIO)
        },
        SettingRow.Entry("Song library and tags", "Scan, folders, cover and lyric sources", R.drawable.ic_music_note) {
            open(PAGE_LIBRARY)
        },
        SettingRow.Entry("Lyrics and artwork", "Online lookup, floating card, cover manager", R.drawable.ic_artwork) {
            open(PAGE_LYRICS)
        },
        SettingRow.Entry("Playback", "Sleep timer, resume, shuffle", R.drawable.ic_timer) {
            open(PAGE_PLAYBACK)
        },
        SettingRow.Entry("Advanced", "Debug facts, backup, about", R.drawable.ic_settings) {
            open(PAGE_ADVANCED)
        },
        SettingRow.Note("Everything stays on this device. Online artwork and online lyrics are off until you turn them on.")
    )

    private fun pageRows(page: String): List<SettingRow> = when (page) {
        PAGE_INTERFACE -> interfaceRows()
        PAGE_AUDIO -> audioRows()
        PAGE_LIBRARY -> libraryRows()
        PAGE_LYRICS -> lyricRows()
        PAGE_PLAYBACK -> playbackRows()
        else -> advancedRows()
    }

    // ------------------------------------------------------------ interface

    private fun interfaceRows(): List<SettingRow> = listOf(
        SettingRow.Section("Appearance"),
        SettingRow.Value("Theme", themeName(prefs.themeMode), "Dark, pure black for AMOLED screens, or light") {
            showThemePicker()
        },
        SettingRow.Value("Accent colour", accentName(prefs.accent), "Used for highlights, buttons and the lyric playhead") {
            choose("Accent colour", listOf("Rose", "Teal", "Amber", "Violet"), prefs.accent) {
                prefs.accent = it
                applyThemeInPlace()
            }
        },
        SettingRow.Toggle(
            "Artwork colours on Now Playing",
            "Tint the Now Playing background from the current cover",
            prefs.dynamicColors
        ) { prefs.dynamicColors = it },
        SettingRow.Section("Now Playing"),
        SettingRow.Toggle(
            "Show album line",
            "Under the artist on the big player",
            prefs.showAlbumLine
        ) { prefs.showAlbumLine = it },
        SettingRow.Section("Gestures"),
        SettingRow.Info("Long-press a song", "Play next, queue, playlists, bookmarks, artwork and file info"),
        SettingRow.Info("Long-press the lyric button", "Find the lyrics online for the playing song")
    )

    // ---------------------------------------------------------------- audio

    private fun audioRows(): List<SettingRow> = listOf(
        SettingRow.Section("Equalizer"),
        SettingRow.Entry("Open equalizer", "Device equalizer as vertical band sliders", R.drawable.ic_equalizer) {
            Equalizer.show(this)
        },
        SettingRow.Section("Playback speed"),
        SettingRow.Value("Speed", speedName(prefs.playbackSpeed), "Slower helps when reading along; faster to skim") {
            choose(
                "Playback speed",
                listOf("0.75\u00d7", "1\u00d7", "1.25\u00d7", "1.5\u00d7", "2\u00d7"),
                SPEEDS.indexOfFirst { it == prefs.playbackSpeed }.coerceAtLeast(1)
            ) { index ->
                prefs.playbackSpeed = SPEEDS[index]
                com.lyricssync.app.player.PlayerController.get(this).setSpeed(prefs.playbackSpeed)
            }
        },
        SettingRow.Section("Volume levelling"),
        SettingRow.Toggle(
            "ReplayGain level matching",
            "Play every song at the level its file says it should be, using the " +
                "ReplayGain tags a tagger already wrote. Off by default; a song without " +
                "the tags plays exactly as mastered",
            prefs.replayGain
        ) { on ->
            prefs.replayGain = on
            val player = com.lyricssync.app.player.PlayerController.get(this)
            if (on) {
                // Read the library now rather than waiting for the next scan: the
                // answer to "did that do anything?" is the count in the row below.
                val tracks = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
                levellingScan(tracks)
            }
            player.refreshReplayGain()
            render()
            if (!on) toast("Level matching off")
        },
        SettingRow.Toggle(
            "One level per album",
            "Move a whole album together instead of matching every song to the same " +
                "level, so a quiet interlude stays quieter than the chorus after it." +
                "\n\n" + levellingStatus(),
            prefs.replayGainAlbum
        ) { on ->
            prefs.replayGainAlbum = on
            com.lyricssync.app.player.PlayerController.get(this).refreshReplayGain()
            render()
        },
        SettingRow.Section("Volume"),
        SettingRow.Toggle(
            "Pause when headphones are unplugged",
            "Stops playback instead of switching to the loudspeaker",
            prefs.pauseOnUnplug
        ) { prefs.pauseOnUnplug = it },
        SettingRow.Toggle(
            "Duck for notifications",
            "Lower the volume while another app is speaking",
            prefs.duckAudio
        ) { prefs.duckAudio = it },
        SettingRow.Section("Haptics"),
        SettingRow.Toggle(
            "Haptic bass engine",
            "Pulse the motor with kick drums. Needs the microphone permission " +
                "(Android's Visualizer counts as audio capture) and vibrate",
            prefs.hapticBass
        ) { on ->
            prefs.hapticBass = on
            if (on) {
                val needed = arrayOf(
                    android.Manifest.permission.RECORD_AUDIO,
                    android.Manifest.permission.VIBRATE
                ).filter {
                    checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), REQ_HAPTICS)
            }
            render()
        },
        SettingRow.Slider(
            title = "Haptic intensity",
            value = (prefs.hapticIntensity * 10).toInt(),
            max = 10,
            label = { value -> if (value == 0) "Off" else "${value * 10}%" },
            onChange = { value ->
                prefs.hapticIntensity = value / 10f
                render()
            }
        ),
        SettingRow.Section("Track transition"),
        SettingRow.Value(
            "Crossfade",
            crossfadeLabel(),
            "Overlap plays the next song on top of the last few seconds of this one, " +
                "both fading — a real mix. Join cuts this song early and starts the next " +
                "one immediately with a short fade. Off ends the song first."
        ) {
            choose(
                "Crossfade",
                listOf("Overlap", "Join", "Off"),
                crossfadeIndex()
            ) { index ->
                prefs.crossfadeMode = listOf("OVERLAP", "JOIN", "OFF")[index]
                // The two transitions cannot both run: an overlap is already a
                // hand-over, and sweeping the bass out of it too is the "two
                // transitions fighting" sound. The filter sweep is kept for people
                // who want it instead of a crossfade.
                if (prefs.crossfadeMode != "OFF" && prefs.djCrossfade) prefs.djCrossfade = false
                render()
            }
        },
        SettingRow.Value(
            "Crossfade length",
            "${prefs.crossfadeSeconds} s",
            "How long the hand-over lasts. One to twenty seconds; a song shorter than " +
                "this is left alone, because fading it from its first second sounds broken"
        ) {
            choose("Crossfade length", listOf("3 s", "6 s", "8 s", "12 s", "20 s"), crosfadeLengthIndex()) {
                prefs.crossfadeSeconds = listOf(3, 6, 8, 12, 20)[it]
                render()
            }
        },
        SettingRow.Section("DJ transition"),
        SettingRow.Toggle(
            "Filter crossfade",
            "In the last 7 seconds, cut the bass and sweep the highs down so the " +
                "next track drops in clean. Takes priority over the crossfade above, " +
                "which is switched off when this is on",
            prefs.djCrossfade
        ) {
            prefs.djCrossfade = it
            if (it && prefs.crossfadeMode != "OFF") prefs.crossfadeMode = "OFF"
            render()
        },
        SettingRow.Section("Resume"),
        SettingRow.Toggle(
            "Resume where you left off",
            "Songs start from the position you stopped at. Songs you have not " +
                "reached 10 seconds into, or are within 5 seconds of finishing, start " +
                "from the top",
            prefs.resumePlayback
        ) { prefs.resumePlayback = it },
        // No Action row in SettingsAdapter: a Value row with an empty value reads
        // as a button with a right-aligned caption, which is what this is.
        SettingRow.Value(
            "Forget resume points",
            "",
            "Clear every saved position; all songs start from the beginning"
        ) {
            com.lyricssync.app.player.PlayerController.get(this).resumePoints.clear()
            render()
            toast("Resume points cleared")
        },
        SettingRow.Section("Sleep timer"),
        SettingRow.Toggle(
            "Fade out before stopping",
            "Ramp the last 12 seconds down instead of cutting the song off mid-line. " +
                "When the lyrics are open the fade ends on a line, not in the middle of a word",
            prefs.sleepFadeOut
        ) { prefs.sleepFadeOut = it },
        SettingRow.Section("Transport"),
        SettingRow.Value("Skip amount", "${prefs.skipSeconds} s", "Used by the -/+ buttons in the lyric sheet") {
            choose("Skip amount", listOf("5 s", "10 s", "15 s", "30 s"), skipIndex()) {
                prefs.skipSeconds = listOf(5, 10, 15, 30)[it]
                render()
            }
        }
    )

    // -------------------------------------------------------------- library

    private fun libraryRows(): List<SettingRow> = listOf(
        SettingRow.Section("Scan"),
        SettingRow.Entry(
            "Music library access",
            libraryAccessState(),
            R.drawable.ic_search
        ) {
            val repo = MediaRepository(this)
            if (repo.hasPermission()) {
                toast("Music access is on")
                return@Entry
            }
            com.lyricssync.app.ui.PermissionSheet.show(
                this,
                com.lyricssync.app.ui.PermissionSheet.isPermanentDenial(this, repo.requiredPermission())
            ) {
                requestPermissions(arrayOf(repo.requiredPermission()), REQ_MEDIA_SETTINGS)
            }
        },
        SettingRow.Entry("Rescan device library", "Picks up files added since the last scan", R.drawable.ic_search) {
            // Sending the user to the player and hoping it scans was a guess. Say
            // whether there is anything to scan with, and ask if there is not.
            if (!MediaRepository(this).hasPermission()) {
                toast("Allow music access first, then rescan")
                return@Entry
            }
            startActivity(Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        },
        SettingRow.Section("Tags and covers"),
        SettingRow.Toggle(
            "Add album art automatically",
            "Uses cover.jpg / folder.jpg / embedded tag art from your folders",
            prefs.autoArt
        ) { prefs.autoArt = it },
        SettingRow.Entry("Manage album artwork", "Pick, clear or replace the cover of any album", R.drawable.ic_image) {
            val tracks = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
            if (tracks.isEmpty()) toast("No songs loaded yet") else ArtworkSheet.show(this, tracks) { }
        },
        SettingRow.Toggle(
            "Look for missing covers online",
            "MusicBrainz + Cover Art Archive. Only artist, album and title are sent.",
            prefs.onlineArt
        ) { on -> confirmOnlineArt(on) },
        SettingRow.Section("Information"),
        SettingRow.Info("Supported files", "mp3 · m4a · flac · ogg · wav · opus"),
        SettingRow.Info("Storage", prefs.lastLibraryPath.ifBlank { "Device music folders" })
    )

    private fun confirmOnlineArt(enabled: Boolean) {
        if (!enabled) {
            prefs.onlineArt = false
            render()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Look for covers online?")
            .setMessage(
                "Missing covers are searched on MusicBrainz and downloaded from the Cover Art Archive. " +
                    "Only the artist, album and track names leave this device, and covers are saved locally."
            )
            .setNegativeButton("Keep offline") { _, _ -> render() }
            .setPositiveButton("Turn on") { _, _ ->
                prefs.onlineArt = true
                render()
            }
            .show()
    }

    // --------------------------------------------------------------- lyrics

    private fun crossfadeLabel(): String = when (prefs.crossfadeMode) {
        "OVERLAP" -> "Overlap · ${prefs.crossfadeSeconds} s"
        "JOIN" -> "Join · ${prefs.crossfadeSeconds} s"
        else -> "Off"
    }

    private fun crossfadeIndex(): Int = when (prefs.crossfadeMode) {
        "OVERLAP" -> 0
        "JOIN" -> 1
        else -> 2
    }

    private fun crosfadeLengthIndex(): Int =
        listOf(3, 6, 8, 12, 20).indexOfFirst { it >= prefs.crossfadeSeconds }.let { if (it < 0) 4 else it }

    /**
     * Starts the ReplayGain pass and refreshes the status line when it ends.
     *
     * The library is loaded on the main thread here (this screen has no library of its
     * own) and handed to the worker, which does the file reads.
     */
    private fun levellingScan(tracks: List<com.lyricssync.app.media.Track>) {
        com.lyricssync.app.media.ReplayGainIndex.onFinished = { found ->
            com.lyricssync.app.media.ReplayGainIndex.onFinished = null
            if (!isFinishing) {
                render()
                toast(
                    if (found == 0) "No ReplayGain tags found in your files"
                    else "Levelling on — $found song${if (found == 1) "" else "s"} tagged"
                )
            }
        }
        com.lyricssync.app.media.ReplayGainIndex.start(this, tracks)
    }

    /** "12 of 840 songs carry a ReplayGain tag", read from the index after a pass. */
    private fun levellingStatus(): String {
        if (!prefs.replayGain) return "Turn level matching on to read the tags"
        if (com.lyricssync.app.media.ReplayGainIndex.isRunning) return "Reading your files…"
        val tagged = com.lyricssync.app.media.ReplayGainIndex.count()
        val total = prefs.lastTrackCount
        return when {
            tagged <= 0 && total <= 0 -> "No ReplayGain tags read yet"
            tagged <= 0 -> "None of your $total songs carry a ReplayGain tag"
            total <= 0 -> "$tagged songs levelled"
            else -> "$tagged of $total songs carry a ReplayGain tag"
        }
    }

    /** What the music-access row says: granted, or the two ways it can be refused. */
    private fun libraryAccessState(): String {
        val repo = MediaRepository(this)
        if (repo.hasPermission()) return "Allowed"
        return if (com.lyricssync.app.ui.PermissionSheet.isPermanentDenial(this, repo.requiredPermission())) {
            "Blocked · tap to open settings"
        } else {
            "Not allowed · tap to ask"
        }
    }

    /** "today" / "3 days ago" for the export row. */
    private fun exportAgo(): String {
        val at = prefs.listeningExportFinishedAt
        if (at <= 0L) return "never"
        val days = ((System.currentTimeMillis() - at) / 86_400_000L).toInt()
        return when {
            days <= 0 -> "today"
            days == 1 -> "yesterday"
            else -> "$days days ago"
        }
    }

    /**
     * Writes the CSVs and opens the share sheet.
     *
     * This screen has no library of its own, so it loads one the same way the player
     * does and passes it in: the export needs titles and artists to put in the table,
     * not just URIs.
     */
    private fun exportListeningNow() {
        val library = runCatching { MediaRepository(this).loadLibrary() }.getOrDefault(emptyList())
        val result = com.lyricssync.app.stats.ListeningExport.write(this, prefs, library)
        render()
        if (result.files.isEmpty()) {
            toast("Nothing to export yet — play a song first")
            return
        }
        com.lyricssync.app.stats.ListeningExport.share(this, result.files)
    }

    /** " ; feat." — the separators currently in force, for the row's value. */
    private fun splitSummary(): String {
        val on = prefs.tagSeparators
        if (on.isEmpty()) return "No separators"
        return com.lyricssync.app.media.TagSplit.Separator.entries
            .filter { it.name in on }
            .joinToString(", ") { it.label }
    }

    private fun openSplitSheet() {
        // The song on screen is the best example to try the rules against.
        val player = com.lyricssync.app.player.PlayerController.get(this)
        val sample = player.current()?.artist
        com.lyricssync.app.ui.TagSplitSheet.show(this, prefs, sample) {
            render()
        }
    }

    /** "12 songs · 3 days ago", or a plain "Not run yet". */
    private fun lastFillLabel(): String {
        val at = prefs.lyricFillFinishedAt
        if (at <= 0L) return "Not run yet"
        val days = ((System.currentTimeMillis() - at) / 86_400_000L).toInt()
        val when_ = when {
            days <= 0 -> "today"
            days == 1 -> "yesterday"
            else -> "$days days ago"
        }
        val saved = prefs.lyricFillLastSaved
        return "$saved song${if (saved == 1) "" else "s"} · $when_"
    }

    /** Starts a fill now and says so; the work itself happens in the background. */
    private fun startFillFromSettings() {
        if (!prefs.onlineLyrics) {
            AlertDialog.Builder(this)
                .setTitle("Lyrics lookup is off")
                .setMessage("Automatic lyrics uses the same online lookup as \"Find lyrics\". " +
                    "Turn on online lyrics first, or the fill has nowhere to look.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        com.lyricssync.app.lrc.LyricAutoFill.start(this, delayMs = 0L)
        Toast.makeText(
            this,
            "Looking for missing lyrics — the count updates here when it finishes",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun lyricRows(): List<SettingRow> = listOf(
        SettingRow.Section("Listening data"),
        SettingRow.Toggle(
            "Write the listening CSVs automatically",
            "Once a week, save songs, artists and the dated play log as CSV into the " +
                "app's exports folder. Nothing leaves the device until you share it.",
            prefs.autoExportListening
        ) { prefs.autoExportListening = it },
        SettingRow.Value(
            "Export now",
            if (prefs.listeningExportFinishedAt > 0L) "Last: ${exportAgo()}" else "Never",
            "Three CSV files, then a share sheet — Drive, Files, mail, a spreadsheet app"
        ) { exportListeningNow() },
        SettingRow.Section("Tags"),
        SettingRow.Value(
            "Split multiple artists and genres",
            if (prefs.splitTags) splitSummary() else "Off",
            "One tag can hold several names: \"Drake feat. Rihanna\" is two artists, " +
                "\"Rock; Alternative\" is two genres. Choose which separators count."
        ) { openSplitSheet() },
        SettingRow.Section("Sheet style"),
        SettingRow.Toggle(
            "Plain lyrics",
            "Quiet text on a flat background: no scaling, no glow, one accent line. " +
                "Turn this off for the animated, living lyric sheet.",
            prefs.plainLyrics
        ) { prefs.plainLyrics = it },
        SettingRow.Section("Automatic lyrics"),
        SettingRow.Toggle(
            "Add missing lyrics automatically",
            "After the library loads, look up every song that has no .lrc and no saved " +
                "lyrics, a few at a time. Songs it cannot find are left alone for a few " +
                "days instead of being retried on every launch.",
            prefs.autoFillLyrics
        ) { prefs.autoFillLyrics = it },
        SettingRow.Section("Online lyrics"),
        SettingRow.Toggle(
            "Fetch timed lyrics online",
            "LRCLIB then Lyrics.ovh when a song has no local .lrc. Sends title, artist and length.",
            prefs.onlineLyrics
        ) { on -> confirmOnlineLyrics(on) },
        SettingRow.Value(
            "Last fill",
            lastFillLabel(),
            "Fills run in the background; the count is how many songs gained lyrics"
        ) { startFillFromSettings() },
        SettingRow.Section("Floating lyric card"),
        SettingRow.Toggle(
            "Floating lyric card",
            "A draggable lyric strip on top of other apps, like a karaoke card",
            prefs.lyricPopup
        ) { on ->
            if (on) {
                LyricPopupService.start(this)
                if (!canDrawOverlays()) {
                    toast("Allow display over other apps to see the card")
                    askOverlayPermission()
                }
            } else {
                LyricPopupService.stop(this)
            }
            render()
        },
        SettingRow.Section("Living UI"),
        SettingRow.Toggle(
            "Mood engine",
            "The lyric sheet's glow, accent and lyric colour follow the song's mood. " +
                "Uses the same audio capture permission as the haptic engine, and falls " +
                "back to the cover colours without it.",
            prefs.moodEngine
        ) { prefs.moodEngine = it },
        SettingRow.Section("Card style"),
        SettingRow.Value(
            "Floating card style",
            com.lyricssync.app.ui.CardStyle.of(prefs.cardStyle).label,
            com.lyricssync.app.ui.CardStyle.of(prefs.cardStyle).summary +
                "\n\nSix styles, previewed live: glass, ghost, letterbox, cassette, " +
                "terminal and studio. Tap one to apply it to the running card."
        ) {
            com.lyricssync.app.ui.StyleSheetPicker.show(
                this,
                prefs.cardStyle
            ) { key ->
                prefs.cardStyle = key
                render()
                toast("Card style: ${com.lyricssync.app.ui.CardStyle.of(key).label}")
            }
        },
        SettingRow.Section("See-through card"),
        SettingRow.Value(
            "Transparency",
            com.lyricssync.app.ui.CardTransparency.label(prefs.cardTransparency),
            "Solid glass, clear (the panel fades, the lyrics stay), or ghost (text only)"
        ) {
            val levels = com.lyricssync.app.ui.CardTransparency.LABELS
            choose("Transparency", levels, prefs.cardTransparency) {
                prefs.cardTransparency = it
                render()
            }
        },
        SettingRow.Toggle(
            "Fade the card while playing",
            "The lyrics sink to a watermark during playback and come back on pause. " +
                "Tap the card once to bring it back sooner.",
            prefs.cardAutoFade
        ) { prefs.cardAutoFade = it },
        SettingRow.Value(
            "Faded opacity",
            "${(prefs.cardFadedAlpha * 100 / 255)} %",
            "How visible the lyrics stay while faded — the text never disappears"
        ) {
            choose("Faded opacity", listOf("20 %", "27 %", "35 %", "45 %"), fadedIndex()) {
                prefs.cardFadedAlpha = listOf(51, 70, 90, 115)[it]
                render()
            }
        },
        SettingRow.Section("Timing"),
        SettingRow.Value(
            "Nudge step",
            "${prefs.nudgeMs} ms",
            "How far each tap of ± moves a stamped line"
        ) {
            choose("Nudge step", listOf("10 ms", "50 ms", "100 ms", "250 ms"), nudgeIndex()) {
                prefs.nudgeMs = listOf(10, 50, 100, 250)[it]
                render()
            }
        },
        SettingRow.Toggle(
            "Estimate timing for plain lyrics",
            "Spread untimed lines across the song and mark them as estimated",
            prefs.estimateTiming
        ) { prefs.estimateTiming = it },
        SettingRow.Section("Sheet"),
        SettingRow.Toggle(
            "Keep the sheet following playback",
            "Re-attach after you scroll the lyrics by hand",
            prefs.followLyrics
        ) { prefs.followLyrics = it }
    )

    private fun confirmOnlineLyrics(enabled: Boolean) {
        if (!enabled) {
            prefs.onlineLyrics = false
            render()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Fetch lyrics online?")
            .setMessage(
                "When a song has no local .lrc, Lyrics Sync asks LRCLIB and Lyrics.ovh for timed lyrics. " +
                    "Only the title, artist and length are sent; the result is saved on this device."
            )
            .setNegativeButton("Keep offline") { _, _ -> render() }
            .setPositiveButton("Turn on") { _, _ ->
                prefs.onlineLyrics = true
                render()
            }
            .show()
    }

    // ------------------------------------------------------------- playback

    private fun playbackRows(): List<SettingRow> = listOf(
        SettingRow.Section("Timers"),
        SettingRow.Entry("Sleep timer", sleepLabel(), R.drawable.ic_timer) {
            SleepSheet.show(this, com.lyricssync.app.player.PlayerController.get(this).sleepTimer, prefs)
        },
        SettingRow.Section("Screen"),
        SettingRow.Toggle(
            "Keep the screen on in lyrics",
            "Stops the display sleeping while the lyrics sheet is open",
            prefs.keepScreenOnLyrics
        ) { prefs.keepScreenOnLyrics = it },
        SettingRow.Toggle(
            "Hide lyrics in Driving mode",
            "Show only the song title and artist while driving. On by default",
            prefs.drivingHideLyrics
        ) { prefs.drivingHideLyrics = it },
        SettingRow.Section("Resume"),
        SettingRow.Toggle(
            "Remember the queue",
            "Restore the last queue and position on the next launch",
            prefs.rememberQueue
        ) { prefs.rememberQueue = it },
        SettingRow.Toggle(
            "Shuffle by default",
            "Start new queues in shuffle mode",
            prefs.shuffle
        ) { prefs.shuffle = it },
        SettingRow.Value("Repeat", repeatName(prefs.repeatMode), "Off, whole queue, or one song") {
            choose("Repeat", listOf("Off", "Queue", "Song"), prefs.repeatMode) {
                prefs.repeatMode = it
                render()
            }
        }
    )

    // ------------------------------------------------------------- advanced

    private fun advancedRows(): List<SettingRow> = listOf(
        SettingRow.Section("Library"),
        SettingRow.Info("Songs indexed", "${prefs.lastTrackCount}"),
        SettingRow.Info("Playlists", "${prefs.playlistNames().size}"),
        SettingRow.Info("Bookmarks", "${prefs.bookmarks().size}"),
        SettingRow.Info("Assigned covers", "${prefs.artAssignments().size}"),
        SettingRow.Section("Data"),
        SettingRow.Entry("Clear cached artwork", "Frees the in-memory cover cache", R.drawable.ic_image) {
            com.lyricssync.app.ui.Artwork.clearMemory()
            toast("Artwork cache cleared")
        },
        SettingRow.Entry("Delete saved lyrics", "Removes the app's copies; files next to your music stay", R.drawable.ic_lyrics) {
            confirm("Delete saved lyrics?") {
                LyricsStore.library(filesDir).songs().forEach { LyricsStore.library(filesDir).delete(it.id) }
                toast("Saved lyrics deleted")
            }
        },
        SettingRow.Section("About"),
        SettingRow.Note(
            "Lyrics Sync Player $versionName\n" +
                "No ads · no accounts. Works fully offline; online artwork and online lyrics are opt-in.\n" +
                "Queue, playlists, lyrics and covers live on this device."
        ),
        SettingRow.Info("Version", versionName)
    )

    // ---------------------------------------------------------------- helpers

    private fun choose(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.toTypedArray(), selected) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirm(message: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> action() }
            .show()
    }

    /** Repaint without recreating the activity, preserving the current page and list. */
    private fun applyThemeInPlace() {
        if (transitionInProgress) return
        applyingTheme = true
        try {
            colors = Theme.colors(this)
            Theme.notifyChanged(this)
            Theme.repaint(this)
            render(animateReveal = false, preserveScroll = true)
            themeSwitch.setMode(prefs.themeMode, colors)
        } finally {
            applyingTheme = false
        }
    }

    private fun onThemeSwitchClicked() {
        if (transitionInProgress) return
        val current = prefs.themeMode
        val target = if (current == LIGHT_MODE) prefs.lastDarkThemeMode else LIGHT_MODE
        startThemeTransition(target)
    }

    private fun startThemeTransition(target: Int) {
        if (transitionInProgress) return
        val from = prefs.themeMode
        if (target == from) {
            Sheets.dismiss(this)
            return
        }
        val fromColors = Theme.colors(this, from)
        val toColors = Theme.colors(this, target)
        if (fromColors == toColors) {
            Sheets.dismiss(this)
            prefs.themeMode = target
            applyThemeInPlace()
            return
        }

        transitionInProgress = true
        // Persist and notify immediately. Settings' watcher is suppressed while
        // the old pixels are captured; every other live screen still repaints.
        prefs.themeMode = target
        Theme.notifyChanged(this)
        Sheets.dismiss(this)

        val controller = InkThemeTransition(
            activity = this,
            sourceSwitch = themeSwitch,
            fromMode = from,
            toMode = target,
            fromColors = fromColors,
            toColors = toColors,
            applyTheme = { applyThemeForTransition() },
            onFinished = { finishThemeTransition() }
        )
        themeTransition = controller
        controller.start()
    }

    /** Apply the new palette underneath the capture without changing system bars yet. */
    private fun applyThemeForTransition() {
        applyingTheme = true
        try {
            colors = Theme.colors(this)
            Theme.repaint(this, updateSystemBars = false)
            render(animateReveal = false, preserveScroll = true)
            title.text = page?.let { label(it) } ?: "Settings"
        } finally {
            applyingTheme = false
        }
    }

    private fun finishThemeTransition() {
        transitionInProgress = false
        applyingTheme = false
        themeTransition = null
        themeSwitch.setMode(prefs.themeMode, colors)
    }

    private fun themeName(index: Int) = listOf("Dark", "Black (AMOLED)", "Light").getOrElse(index) { "Dark" }

    /**
     * The three theme modes, drawn as swatches rather than a list of words.
     *
     * A theme picker that only says "Black (AMOLED)" gives no clue what will
     * change, and the old single-choice dialog gave none at all. Each card paints
     * its own background, a card and two lines of type in that mode's palette.
     */
    private fun showThemePicker() {
        if (transitionInProgress) return
        val names = listOf("Dark", "Black (AMOLED)", "Light")
        val modes = listOf(0, 1, 2)
        com.lyricssync.app.ui.Sheets.show(this, themeSwatches(names, modes), 0.72f)
    }

    private fun themeSwatches(names: List<String>, modes: List<Int>): View {
        val column = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        column.addView(android.widget.TextView(this).apply {
            text = "Theme"
            textSize = 18f
            setTextColor(colors.textPrimary)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        column.addView(android.widget.TextView(this).apply {
            text = "Pure black turns unlit pixels off — best on an AMOLED panel"
            textSize = 13f
            setTextColor(colors.textSecondary)
            setPadding(0, dp(4), 0, dp(16))
        })
        modes.forEachIndexed { index, mode ->
            val saved = prefs.themeMode
            val swatch = Theme.colors(this, mode)
            val selected = mode == saved
            val card = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                background = Theme.rounded(
                    swatch.background,
                    dp(16).toFloat(),
                    if (selected) swatch.accent else swatch.divider
                )
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                setOnClickListener {
                    if (transitionInProgress) return@setOnClickListener
                    startThemeTransition(mode)
                }
            }
            card.addView(android.widget.TextView(this).apply {
                text = names[index]
                textSize = 15f
                setTextColor(swatch.textPrimary)
            })
            card.addView(android.widget.TextView(this).apply {
                text = if (selected) "Applied" else "Tap to apply"
                textSize = 12f
                setTextColor(if (selected) swatch.accent else swatch.textSecondary)
                setPadding(0, dp(3), 0, 0)
            })
            if (index > 0) (card.layoutParams as? android.widget.LinearLayout.LayoutParams)?.topMargin = dp(10)
            column.addView(card, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { if (index > 0) topMargin = dp(10) })
        }
        return column
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun speedName(speed: Float): String = when (speed) {
        0.75f -> "0.75\u00d7"
        1.25f -> "1.25\u00d7"
        1.5f -> "1.5\u00d7"
        2f -> "2\u00d7"
        else -> "1\u00d7"
    }

    private fun accentName(index: Int) = listOf("Rose", "Teal", "Amber", "Violet").getOrElse(index) { "Rose" }

    private fun repeatName(index: Int) = listOf("Off", "Queue", "Song").getOrElse(index) { "Off" }

    private fun fadedIndex(): Int =
        listOf(51, 70, 90, 115).indexOfFirst { it >= prefs.cardFadedAlpha }.coerceAtLeast(0)

    private fun skipIndex(): Int = listOf(5, 10, 15, 30).indexOf(prefs.skipSeconds).coerceAtLeast(0)

    private fun nudgeIndex(): Int = listOf(10, 50, 100, 250).indexOf(prefs.nudgeMs).coerceAtLeast(0)

    /** Live state of the shared timer, not the last value that was saved. */
    private fun sleepLabel(): String =
        com.lyricssync.app.player.PlayerController.get(this).sleepTimer.statusText()

    private fun canDrawOverlays(): Boolean =
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M ||
            android.provider.Settings.canDrawOverlays(this)

    private fun askOverlayPermission() {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        }
    }

    /** Read from the manifest so the About page cannot drift from the build. */
    private val versionName: String
        get() = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "3.6.0"

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The library row reports the new state either way.
        if (requestCode == REQ_MEDIA_SETTINGS) {
            render()
            if (grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
                toast("Music access allowed · rescan to pick up new files")
            }
            return
        }
        if (requestCode != REQ_HAPTICS) return
        val granted = grantResults.isNotEmpty() &&
            grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (!granted) {
            // The engine needs both; leaving the switch on would look broken.
            prefs.hapticBass = false
            toast("Haptic bass needs the microphone and vibrate permissions")
            render()
        }
    }

    companion object {
        /** Offered speeds; index 1 is normal playback. */
        private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

        const val EXTRA_PAGE = "page"
        private const val LIGHT_MODE = 2
        const val PAGE_INTERFACE = "interface"
        const val PAGE_AUDIO = "audio"
        const val PAGE_LIBRARY = "library"
        const val PAGE_LYRICS = "lyrics"
        const val PAGE_PLAYBACK = "playback"
        const val PAGE_ADVANCED = "advanced"

        /** Request code for RECORD_AUDIO + VIBRATE (the haptic bass engine). */
        private const val REQ_HAPTICS = 2002

        /** Asking for the music library from Settings, not from the player. */
        private const val REQ_MEDIA_SETTINGS = 2003
    }
}
