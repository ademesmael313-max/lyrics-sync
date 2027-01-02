package com.lyricssync.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.ui.DragLayout
import com.lyricssync.app.art.ArtScanner
import com.lyricssync.app.art.ArtStore
import com.lyricssync.app.demo.DemoContent
import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.media.MediaRepository
import com.lyricssync.app.media.Track
import com.lyricssync.app.player.PlaybackService
import com.lyricssync.app.player.PlayerController
import com.lyricssync.app.player.RepeatMode
import com.lyricssync.app.player.SleepTimer
import com.lyricssync.app.storage.Prefs
import com.lyricssync.app.ui.AlbumCoverTransition
import com.lyricssync.app.ui.AlbumHeader
import com.lyricssync.app.ui.PermissionSheet
import com.lyricssync.app.ui.RecommendationsSheet
import com.lyricssync.app.ui.Artwork
import com.lyricssync.app.ui.ArtworkSheet
import com.lyricssync.app.ui.EntryAdapter
import com.lyricssync.app.ui.Grouping
import com.lyricssync.app.ui.Headers
import com.lyricssync.app.ui.ListScreen
import com.lyricssync.app.ui.Motion
import com.lyricssync.app.ui.Equalizer
import com.lyricssync.app.ui.QueueAdapter
import com.lyricssync.app.ui.QueueDeleteController
import com.lyricssync.app.ui.QueueDragController
import com.lyricssync.app.ui.QueueUndoBar
import com.lyricssync.app.ui.SleepSheet
import com.lyricssync.app.ui.Theme
import com.lyricssync.app.ui.TrackListAdapter
import com.lyricssync.app.ui.TrackRow
import com.lyricssync.app.ui.TrackSheet
import java.io.File
import kotlin.math.abs
import java.util.Locale

/**
 * The music player: library tabs, mini player and the entry points to the Now
 * Playing screen, queue, lyrics sync, equalizer, sleep timer and settings.
 */
class PlayerActivity : Activity(), PlayerController.Listener {

    /**
     * Bottom navigation destinations. [SONGS] opens the All songs library hub;
     * [SEARCH] and [MORE] remain actions rather than content tabs.
     */
    enum class Tab(val label: String, val navId: Int, val iconId: Int, val labelId: Int) {
        QUEUE("Queue", R.id.tabQueue, R.id.tabQueueIcon, R.id.tabQueueLabel),

        /**
         * The middle slot is **Now Playing**, not a song list: the reference puts
         * the player itself there, and a tab labelled "Play" that opened a list was
         * the single most misleading control in the app.
         */
        NOW("Play", R.id.tabNow, R.id.tabNowIcon, R.id.tabNowLabel),
        SONGS("All songs", R.id.tabSongs, R.id.tabSongsIcon, R.id.tabSongsLabel),
        FOLDERS("Folders", R.id.tabFolders, R.id.tabFoldersIcon, R.id.tabFoldersLabel),
        ALBUMS("Albums", R.id.tabAlbums, R.id.tabAlbumsIcon, R.id.tabAlbumsLabel),
        ARTISTS("Artists", R.id.tabArtists, R.id.tabArtistsIcon, R.id.tabArtistsLabel),
        GENRES("Genres", R.id.tabGenres, R.id.tabGenresIcon, R.id.tabGenresLabel),
        PLAYLISTS("Playlists", R.id.tabPlaylists, R.id.tabPlaylistsIcon, R.id.tabPlaylistsLabel),
        SEARCH("Search", R.id.tabSearch, R.id.tabSearchIcon, R.id.tabSearchLabel),
        MORE("More", R.id.tabMore, R.id.tabMoreIcon, R.id.tabMoreLabel);

        /** Search and More never stay selected; Now Playing hands off to its screen. */
        val isTab: Boolean get() = this != SEARCH && this != MORE && this != NOW
    }

    private lateinit var prefs: Prefs
    private lateinit var media: MediaRepository
    private lateinit var player: PlayerController
    private lateinit var sleep: SleepTimer
    private lateinit var colors: Theme.Colors

    /** What the header's filter glyph does on the list currently shown. */
    private var filterButtonAction: (() -> Unit)? = null

    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var host: FrameLayout
    private lateinit var liquidNavIndicator: com.lyricssync.app.ui.LiquidNavIndicator
    private lateinit var miniPlayer: View
    private lateinit var miniTitle: TextView
    private lateinit var miniSubtitle: TextView
    private lateinit var miniPlay: ImageButton
    private lateinit var miniProgress: android.widget.ProgressBar

    /** Set by a swipe-down; cleared on the next track so the bar is recoverable. */
    private var miniDismissed = false
    private var nowPlayingLaunchPending = false
    private var startupPlayerOpened = false
    private lateinit var miniArt: ImageView

    private var tracks: List<Track> = emptyList()
    private var tab = Tab.SONGS
    private var currentScreen: ListScreen? = null
    private var filter: Pair<String, List<Track>>? = null
    private var lastRows = ArrayList<Array<Pair<String, () -> Unit>>>()

    /**
     * The songs picked for a bulk action, and the instance that draws them.
     *
     * Held on the activity, not the adapter, so the header, the back button and the
     * action sheet all read the same set.
     */
    private val selection = com.lyricssync.app.ui.Selection()
    private var songAdapter: com.lyricssync.app.ui.TrackListAdapter? = null

    /** What is on screen now, for "Select all" — the filtered list, not the library. */
    private var shownSongs: List<Track> = emptyList()

    /** Album detail remains the Songs list; these values only describe that detour. */
    private var albumDetail: Grouping.Group? = null
    private var albumHeaderCover: ImageView? = null
    private var albumOriginPosition = -1
    private var albumOriginScroll = 0
    private var albumOriginOffset = 0
    private var albumOriginName: String? = null
    private var albumOriginTrackId: Long? = null
    private var albumReturnPending = false
    private var pendingAlbumCover: AlbumCoverTransition.Snapshot? = null
    private var pendingAlbumCoverTab: Tab? = null
    private val albumCoverTransition by lazy { AlbumCoverTransition(host) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        // Apply the full activity bounds after content inflation (not before it),
        // then re-assert after the decor is attached. This prevents a stale
        // content-sized window configuration from constraining the root measurement.
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        window.decorView.post {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            findViewById<View>(R.id.playerRoot)?.requestLayout()
            android.util.Log.i(TAG, "startup version=${BuildConfig.VERSION_NAME} window=${window.decorView.width}x${window.decorView.height} content=${findViewById<View>(R.id.playerRoot)?.width}x${findViewById<View>(R.id.playerRoot)?.height}")
        }
        prefs = Prefs(this)
        media = MediaRepository(this)
        player = PlayerController.get(this)
        // The player owns the timer, so one armed from Settings is the same one
        // that counts songs down here.
        sleep = player.sleepTimer
        // Speed is a property of the player, not of a screen: restore it once here so
        // a song queued from the widget or a notification also plays at the right rate.
        player.setSpeed(prefs.playbackSpeed)
        player.addListener(this)

        colors = Theme.colors(this)
        bindViews()
        installPlayerContentSizing()
        wireTabs()
        Theme.apply(this)
        Theme.watch(this)
        restoreQueue()
        refreshLibrary(rescan = tracks.isEmpty(), firstRun = true) {
            openStartupPlayerIfReady()
        }
        selectTab(Tab.SONGS)
        renderMiniPlayer()
        askNotificationPermission()
        askForLibrary(fromUser = false)
    }

    // ------------------------------------------------------------------ views

    private fun bindViews() {
        titleView = findViewById(R.id.screenTitle)
        subtitleView = findViewById(R.id.screenSubtitle)
        // In demo mode the header says so; making it tappable is the shortest route
        // back to the permission panel without hunting through the menu.
        subtitleView.setOnClickListener {
            if (!media.hasPermission()) askForLibrary(fromUser = true)
        }
        host = findViewById(R.id.screenHost)
        liquidNavIndicator = findViewById(R.id.navLiquidIndicator)
        miniPlayer = findViewById(R.id.miniPlayer)
        miniTitle = findViewById(R.id.miniTitle)
        miniSubtitle = findViewById(R.id.miniSubtitle)
        miniPlay = findViewById(R.id.miniPlay)
        miniProgress = findViewById(R.id.miniProgress)
        miniArt = findViewById(R.id.miniArt)
        miniArt.setTag(R.id.album_art_corner_radius, 6f * resources.displayMetrics.density)
        miniArt.clipToOutline = true
        miniArt.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height,
                    (view.getTag(R.id.album_art_corner_radius) as Float))
            }
        }

        findViewById<ImageButton>(R.id.btnSearch).setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnOverflow).setOnClickListener {
            showMainMenu(findViewById(R.id.btnOverflow))
        }
        findViewById<ImageButton>(R.id.btnFilter).setOnClickListener {
            filterButtonAction?.invoke()
        }
        findViewById<ImageButton>(R.id.btnSelectExit).setOnClickListener { exitSelection() }
        findViewById<View>(R.id.miniInfo).setOnClickListener { openNowPlaying() }
        // Lyrics were reachable only through Now Playing; the bar has them now.
        findViewById<View>(R.id.miniLyrics).setOnClickListener {
            if (player.current() == null) toast("Play a song to see its lyrics")
            else startActivity(Intent(this, LyricsActivity::class.java))
        }
        findViewById<View>(R.id.miniArt).setOnClickListener { openNowPlaying() }
        // The whole card presses in slightly, so the mini player feels attached
        // to the list it sits on rather than painted over it.
        (miniPlayer as ViewGroup).getChildAt(0)?.let { Theme.pressable(it, 0.985f) }
        attachMiniPlayerGestures()
        miniPlay.setOnClickListener {
            ensureService()
            player.toggle()
        }
        findViewById<ImageButton>(R.id.miniNext).setOnClickListener { ensureService(); player.next() }
    }

    /**
     * Pin the list host to the measured space left between the fixed chrome rows.
     * The XML weight remains the first-pass fallback; this exact-height pass also
     * handles devices/windows that measure the activity content with unusual specs.
     */
    private fun installPlayerContentSizing() {
        val root = findViewById<ViewGroup>(R.id.playerRoot)
        val header = root.getChildAt(0)
        val bottomBar = findViewById<View>(R.id.bottomBar)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            if (root.height <= 0 || header.height <= 0 || bottomBar.height <= 0) return@addOnGlobalLayoutListener
            val miniHeight = if (miniPlayer.visibility == View.VISIBLE) miniPlayer.height else 0
            val available = (root.height - root.paddingTop - root.paddingBottom - header.height - miniHeight - bottomBar.height)
                .coerceAtLeast(0)
            val params = host.layoutParams as? android.widget.LinearLayout.LayoutParams ?: return@addOnGlobalLayoutListener
            if (params.height != available || params.weight != 0f) {
                params.height = available
                params.weight = 0f
                host.layoutParams = params
                android.util.Log.d(TAG, "content sizing root=${root.height} header=${header.height} mini=$miniHeight nav=${bottomBar.height} host=$available")
            }
        }
    }

    private fun wireTabs() {
        // Tab.NOW was missing from this list, so the centre "Play" slot of the
        // bottom bar had no click listener at all: tapping it did nothing. Every
        // slot in the enum is wired here; onNav() decides what each one means.
        listOf(Tab.QUEUE, Tab.NOW, Tab.SONGS, Tab.FOLDERS, Tab.ALBUMS, Tab.ARTISTS,
            Tab.GENRES, Tab.PLAYLISTS, Tab.SEARCH, Tab.MORE).forEach { value ->
            findViewById<View>(value.navId).setOnClickListener {
                try {
                    android.util.Log.d(TAG, "nav tap=${value.name}")
                    onNav(value)
                } catch (failure: RuntimeException) {
                    android.util.Log.e(TAG, "Tab click failed before destination mount: ${value.name}", failure)
                    toast("Couldn't open ${value.label}. See logcat: $TAG")
                }
            }
            Theme.pressable(findViewById(value.navId), 0.9f)
            findViewById<View>(value.navId).setOnLongClickListener {
                when (value) {
                    Tab.SONGS -> { openNowPlaying(); true }
                    Tab.QUEUE -> { openQueue(); true }
                    else -> false
                }
            }
        }
    }

    /**
     * Paints one slot of the bottom row: tint, a soft accent pill behind the
     * active tab and a short bounce on the icon that was just chosen.
     */
    private fun paintNav(entry: Tab, selected: Boolean) {
        val icon = findViewById<ImageView>(entry.iconId)
        val label = findViewById<TextView>(entry.labelId)
        // Visible destinations share this compact bar, so the liquid capsule hugs
        // the selected icon; labels stay below for legibility at narrow widths.
        val activeGreen = 0xFF00E676.toInt()
        icon.setColorFilter(if (selected) android.graphics.Color.WHITE else colors.textSecondary)
        label.setTextColor(if (selected) activeGreen else colors.textSecondary)
        label.alpha = if (selected) 1f else 0.78f
        if (selected) liquidNavIndicator.moveTo(icon)
        icon.animate().cancel()
        if (selected) {
            icon.scaleX = 1f
            icon.scaleY = 1f
            icon.animate()
                .scaleX(1.16f)
                .scaleY(1.16f)
                .setDuration(150L)
                .setInterpolator(android.view.animation.OvershootInterpolator(2.6f))
                .withEndAction {
                    icon.animate().scaleX(1.05f).scaleY(1.05f).setDuration(220L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
                }
                .start()
        } else {
            icon.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        }
    }

    /** Search and More are actions; everything else swaps the list underneath. */
    private fun onNav(value: Tab) {
        discardAlbumTransition()
        when (value) {
            // The reference's centre slot opens the player itself.
            Tab.NOW -> openNowPlaying()
            Tab.SEARCH -> askForLibraryOr { startActivity(Intent(this, SearchActivity::class.java)) }
            Tab.MORE -> showMainMenu(findViewById(R.id.btnOverflow))
            else -> {
                albumDetail = null
                filter = null
                // Every one of these tabs is built from the library, so tapping one
                // without access now asks for it instead of opening an empty list:
                // an empty "Albums" screen is indistinguishable from "you have no
                // albums", which is how a missing permission used to read.
                if (media.hasPermission()) {
                    selectTab(value)
                } else {
                    askForLibrary(fromUser = true)
                }
            }
        }
    }

    private fun openQueue() {
        if (player.queue.isEmpty) {
            toast("Nothing in the queue yet")
            return
        }
        com.lyricssync.app.ui.QueueSheet.show(this, player)
    }

    private fun selectTab(value: Tab) {
        if (pendingAlbumCoverTab != null && pendingAlbumCoverTab != value) {
            clearPendingAlbumCover()
            albumCoverTransition.cancel()
        }
        if (value != Tab.SONGS) {
            albumDetail = null
            albumCoverTransition.cancel()
        }
        val previousTab = tab
        try {
            tab = value
            Tab.entries.forEach { entry -> paintNav(entry, entry == value) }
            Motion.swapText(titleView, filter?.first ?: value.label)
            when (value) {
                Tab.NOW -> openNowPlaying()
                Tab.SONGS -> showSongs()
                Tab.QUEUE -> showQueueTab()
                Tab.ALBUMS -> showGroups(Tab.ALBUMS)
                Tab.ARTISTS -> showGroups(Tab.ARTISTS)
                Tab.FOLDERS -> showGroups(Tab.FOLDERS)
                Tab.GENRES -> showGroups(Tab.GENRES)
                Tab.PLAYLISTS -> showPlaylists()
                Tab.SEARCH, Tab.MORE -> Unit
            }
            renderMiniPlayer()
        } catch (failure: RuntimeException) {
            clearPendingAlbumCover()
            albumReturnPending = false
            albumCoverTransition.cancel()
            resetListAnimations(currentScreen)
            android.util.Log.e(TAG, "Failed building destination ${value.name}", failure)
            tab = previousTab
            runCatching {
                Tab.entries.forEach { entry -> paintNav(entry, entry == previousTab) }
            }.onFailure { restoreFailure ->
                android.util.Log.e(TAG, "Failed restoring navigation after ${value.name}", restoreFailure)
            }
            titleView.text = filter?.first ?: previousTab.label
            toast("Couldn't open ${value.label}. See logcat: $TAG")
        }
    }

    /** Rebuilds the visible tab after a completed library read. */
    private fun rebuildCurrentTab() {
        when (tab) {
            Tab.NOW, Tab.SONGS, Tab.SEARCH, Tab.MORE -> showSongs()
            Tab.QUEUE -> showQueueTab()
            Tab.ALBUMS, Tab.ARTISTS, Tab.FOLDERS, Tab.GENRES -> showGroups(tab)
            Tab.PLAYLISTS -> showPlaylists()
        }
    }

    // ------------------------------------------------------------- data load

    /**
     * Loads MediaStore and (first run) renders the demo tracks on a worker
     * thread: a large library plus WAV synthesis would otherwise block the UI.
     */
    private fun refreshLibrary(
        rescan: Boolean,
        firstRun: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        if (loadingLibrary || isFinishing) {
            onComplete?.invoke()
            return
        }
        loadingLibrary = true
        if (tracks.isEmpty()) subtitleView.text = "Loading library…"
        worker.execute {
            val loadResult = runCatching {
                if (media.hasPermission()) {
                    media.loadLibraryWithStatus()
                } else {
                    MediaRepository.LibraryLoadResult(emptyList(), false)
                }
            }.getOrElse { MediaRepository.LibraryLoadResult(emptyList(), true) }
            val loaded = loadResult.tracks
            val demoResult = runCatching { DemoContent.ensureRendered(File(filesDir, "demo")) }
            val demos = demoResult.getOrDefault(emptyList())
            val scanFailed = loadResult.failed || (loaded.isEmpty() && demoResult.isFailure)
            val merged = loaded.ifEmpty { importedTracks() } + if (loaded.isEmpty()) demos else emptyList()
            runOnUiThread {
                loadingLibrary = false
                tracks = merged.ifEmpty { importedTracks() + demos }
                // Keep a filtered song list attached to refreshed Track instances,
                // not stale MediaStore rows from before the scan.
                val openAlbum = albumDetail
                val refreshedByUri = tracks.associateBy { it.uri }
                filter = filter?.let { (name, oldRows) ->
                    name to oldRows.mapNotNull { refreshedByUri[it.uri] }
                }
                var albumRemoved = false
                if (openAlbum != null) {
                    val oldAlbumId = openAlbum.tracks.firstOrNull()?.albumId ?: 0L
                    val freshAlbum = Grouping.albums(tracks).firstOrNull { candidate ->
                        candidate.name == openAlbum.name &&
                            candidate.tracks.firstOrNull()?.albumId == oldAlbumId
                    }
                    if (freshAlbum != null) {
                        albumDetail = freshAlbum
                        filter = freshAlbum.name to freshAlbum.tracks
                    } else {
                        albumDetail = null
                        filter = null
                        albumRemoved = true
                        clearPendingAlbumCover()
                        albumCoverTransition.cancel()
                    }
                }
                subtitleView.text = if (scanFailed && onComplete != null) {
                    "Couldn't refresh library"
                } else {
                    when {
                        !media.hasPermission() -> "Demo mode · allow music access to see your library"
                        else -> "${tracks.size} songs · ${Grouping.totalDuration(tracks)}"
                    }
                }
                if (scanFailed && onComplete != null) toast("Couldn't refresh library")
                val shouldRebuild = filter == null || firstRun || openAlbum != null
                val refreshTab = tab
                val refreshFilterName = filter?.first
                val refreshScreen = currentScreen
                // Keep the current screen attached through the indicator's actual
                // settle time. Replacing it immediately would detach the paw before
                // its minimum display, grip and yank have finished. An album that
                // no longer exists must leave its detail screen immediately instead.
                if (albumRemoved) {
                    selectTab(Tab.ALBUMS)
                } else if (shouldRebuild && onComplete == null) {
                    rebuildCurrentTab()
                }
                if (player.queue.isEmpty) restoreQueue()
                renderMiniPlayer()
                if (prefs.autoArt) runArtPass()
                // Read the genre out of every file once, so the Genres tab stops
                // guessing from folder names. Cheap after the first pass: it only
                // visits songs with no genre recorded yet.
                com.lyricssync.app.media.TagIndex.onFinished = { found ->
                    com.lyricssync.app.media.TagIndex.onFinished = null
                    if (!isFinishing && found > 0) {
                        // The open screen was built from the old (empty) genre map.
                        if (tab == Tab.GENRES) showGroups(Tab.GENRES)
                    }
                }
                com.lyricssync.app.media.TagIndex.start(this, tracks)
                // Same one-off read for ReplayGain tags, only when levelling is on.
                com.lyricssync.app.media.ReplayGainIndex.start(this, tracks)
                // Weekly CSV copy of the listening data, when the user turned it on.
                maybeAutoExport()
                // Quietly fill in whatever the library is missing, and tell the
                // user only if a pass actually added something.
                startAutoFill()
                if (onComplete != null) {
                    onComplete.invoke()
                    if (shouldRebuild && !albumRemoved) {
                        val settleDelay = refreshScreen?.refreshSettleDelayMs() ?: 440L
                        host.postDelayed({
                            val sameScreen = refreshScreen == null || currentScreen === refreshScreen
                            val noNewPull = refreshScreen?.isRefreshAnimationActive() != true
                            if (!isFinishing && tab == refreshTab &&
                                filter?.first == refreshFilterName && sameScreen && noNewPull
                            ) {
                                rebuildCurrentTab()
                            }
                        }, settleDelay)
                    }
                }
            }
        }
    }

    /**
     * Fills missing lyrics in the background after a library load.
     *
     * The pass has its own guard against running twice; the callback exists only so
     * a finished pass can say one line, and only when it changed something. Someone
     * with a fully covered library never sees or hears this.
     */
    private fun startAutoFill() {
        if (!prefs.autoFillLyrics || !prefs.onlineLyrics) return
        com.lyricssync.app.lrc.LyricAutoFill.onFinished = { result ->
            com.lyricssync.app.lrc.LyricAutoFill.onFinished = null
            if (!isFinishing) {
                prefs.lyricFillLastSaved = result.saved
                if (result.isWorthReporting) toast(result.summary())
            }
        }
        com.lyricssync.app.lrc.LyricAutoFill.start(this)
    }

    /**
     * Writes the listening CSVs at most once a week, if the user asked for it.
     *
     * Deliberately not scheduled with WorkManager (no dependencies): the app writes
     * on launch once the interval has passed, which is when the data is freshest
     * anyway and needs no background wake-up.
     */
    private fun maybeAutoExport() {
        if (!prefs.autoExportListening) return
        val last = prefs.listeningExportFinishedAt
        if (last > 0L && System.currentTimeMillis() - last < AUTOMATIC_EXPORT_INTERVAL_MS) return
        if (!prefs.hasPlayHistory) return
        worker.execute {
            val library = tracks
            val result = com.lyricssync.app.stats.ListeningExport.write(this, prefs, library)
            if (result.files.isNotEmpty()) {
                runOnUiThread { toast("Listening data saved · ${result.songs} songs") }
            }
        }
    }

    /** The user's separator rules, or "do not split" when they turned splitting off. */
    private fun tagRules(): com.lyricssync.app.media.TagSplit.Rules =
        if (!prefs.splitTags) com.lyricssync.app.media.TagSplit.Rules.NONE
        else com.lyricssync.app.media.TagSplit.Rules.fromNames(prefs.tagSeparators)

    /**
     * Automatic artwork pass. Runs quietly after the library loads: shares a
     * cover between folders that belong to the same album, fills in whatever is
     * missing on disk, and (only when enabled) asks the internet.
     */
    private fun runArtPass() {
        if (artPassRunning || tracks.isEmpty()) return
        artPassRunning = true
        worker.execute {
            var changed = false
            val grouped = tracks.groupBy { it.albumKey }
            for ((key, songs) in grouped) {
                if (ArtStore.assignedFile(this, key) != null) continue
                // Another folder of the same album may already have a cover.
                val borrowed = songs.firstNotNullOfOrNull { song ->
                    tracks.firstOrNull {
                        it.albumKey == key && ArtStore.bestLocalFile(this, it) != null
                    }?.let { ArtStore.bestLocalFile(this, it) }
                }
                val cover = ArtScanner.findLocalCover(this, songs) ?: borrowed ?: continue
                if (ArtStore.assign(this, key, cover) != null) changed = true
            }
            if (changed) Artwork.clearMemory()
            runOnUiThread {
                artPassRunning = false
                if (changed) {
                    renderMiniPlayer()
                    invalidateArt()
                }
            }
        }
    }

    /** Re-binds list rows so freshly assigned covers appear without a reload. */
    private fun invalidateArt() {
        Artwork.clearMemory()
        (host.getChildAt(0) as? android.widget.FrameLayout)?.let { screen ->
            screen.findViewById<android.widget.ListView>(android.R.id.list)?.invalidateViews()
        }
        currentScreen?.listView?.invalidateViews()
        renderMiniPlayer()
    }

    private fun importedTracks(): List<Track> {
        val folder = File(filesDir, "imports")
        if (!folder.exists()) return emptyList()
        return (folder.listFiles() ?: emptyArray())
            .filter { it.isFile && it.length() > 0 }
            .mapIndexed { index, file ->
                Track(
                    id = -(1000 + index).toLong(),
                    title = file.name.substringBeforeLast('.'),
                    artist = "Imported file",
                    album = "Imports",
                    albumId = 0L,
                    durationMs = 0L,
                    folder = file.absolutePath,
                    uri = "file://${file.absolutePath}"
                )
            }
    }

    /**
     * Asks for the music library.
     *
     * [fromUser] is true when something the user just tapped needs the library (a
     * scan, a tab, a search) — in that case the panel is shown even if it was
     * dismissed before, because the tap *is* the request. On launch it is shown once,
     * so the app does not open with a panel in your face every single time.
     *
     * The panel also knows the difference between "not asked yet" and "asked twice,
     * Android will not show its sheet again": the second case used to keep offering
     * an "Allow" button that did nothing at all, which is why this looked like a
     * permission that was never requested.
     */
    private fun askForLibrary(fromUser: Boolean) {
        if (media.hasPermission()) return
        val permanent = PermissionSheet.isPermanentDenial(this, media.requiredPermission())
        if (!fromUser && prefs.permissionAsked) return
        prefs.permissionAsked = true
        // Stop the song under the panel: the sheet behind it is following a clock,
        // and reading a lyrics screen while four lines scroll past is not a decision
        // anybody wants to make.
        player.holdWhile(true)
        PermissionSheet.show(
            this,
            permanent,
            onAllow = {
                player.holdWhile(false)
                requestMediaPermission()
            },
            // Whichever way the panel went, the song comes back.
            onDismissed = { player.holdWhile(false) }
        )
    }

    /** Entry points that genuinely need the library before they can do anything. */
    private fun askForLibraryOr(action: () -> Unit) {
        if (media.hasPermission()) action() else askForLibrary(fromUser = true)
    }

    /**
     * Android 13+ will not show the playback notification without a runtime grant,
     * and that notification *is* the lock-screen player. The manifest declares the
     * permission but declaring it is not asking for it, so the app used to sail
     * through setup with a silent notification that never appeared.
     *
     * Asked once, silently skipped below 33, and never nagged: a refusal just means
     * no notification, which is a valid choice.
     */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        if (prefs.notificationPermissionAsked) return
        prefs.notificationPermissionAsked = true
        requestPermissions(arrayOf(permission), REQ_NOTIFICATIONS)
    }

    private fun requestMediaPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(arrayOf(media.requiredPermission()), REQ_MEDIA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATIONS) {
            // No follow-up work: the service re-posts on the next state change.
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_DENIED) {
                toast("Playback controls will not appear in the notification shade")
            }
            return
        }
        if (requestCode == REQ_MEDIA) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                refreshLibrary(rescan = true) { openStartupPlayerIfReady() }
                restoreQueue()
            } else if (PermissionSheet.isPermanentDenial(this, media.requiredPermission())) {
                // Two refusals and Android stops asking. The old code showed the same
                // toast for both cases, so the app looked like it was refusing to ask
                // again for no reason; say what is actually true and offer the route.
                PermissionSheet.show(this, permanent = true)
            } else {
                toast("Showing demo songs and imports only")
            }
        }
    }

    // ----------------------------------------------------------- screens

    /** Landing page for the All songs destination, matching the requested library shortcuts. */
    private fun showAllSongsHub() {
        filterButtonVisible(false)
        filterButtonAction = null
        val screen = ListScreen(this)
        screen.setOnRefresh { done -> refreshLibrary(rescan = true, firstRun = true, onComplete = done) }
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(16))
        }
        fun addShortcut(label: String, iconRes: Int, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(68)
                setPadding(dp(4), dp(8), dp(8), dp(8))
                val value = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                if (value.resourceId != 0) setBackgroundResource(value.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(colors.textPrimary)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(22) })
            row.addView(TextView(this).apply {
                text = label
                textSize = 18f
                setTextColor(colors.textPrimary)
                maxLines = 1
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun openList(label: String, list: List<Track>) {
            filter = label to list
            showSongs()
        }
        addShortcut("All songs", R.drawable.ic_music_note) { openList("All songs", tracks) }
        addShortcut("Favorites", R.drawable.ic_heart) { showBookmarks() }
        addShortcut("Recently added", android.R.drawable.ic_menu_recent_history) {
            openList("Recently added", Sort.RECENT.apply(tracks))
        }
        addShortcut("Recently played", android.R.drawable.ic_menu_recent_history) { showRecentlyPlayed() }
        addShortcut("Most played", android.R.drawable.btn_star_big_on) { showMostPlayedByPeriod() }
        addShortcut("Not played", android.R.drawable.ic_menu_close_clear_cancel) {
            val counts = playCounts()
            openList("Not played", tracks.filter { (counts[it.uri] ?: 0) == 0 })
        }

        val sectionTitle = TextView(this).apply {
            text = "Your playlists"
            textSize = 14f
            setTextColor(colors.accent)
            setPadding(0, dp(18), 0, dp(8))
        }
        content.addView(sectionTitle)
        content.addView(hubActionButton("＋   New Playlist") { promptNewPlaylist() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        prefs.playlistNames().forEach { name ->
            addShortcut(name, R.drawable.ic_playlist) {
                val playlistTracks = prefs.playlistTracks(name).mapNotNull { uri -> tracks.firstOrNull { it.uri == uri } }
                openList(name, playlistTracks)
            }
        }
        val divider = View(this).apply {
            setBackgroundColor(colors.divider)
        }
        content.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(22)
            bottomMargin = dp(20)
        })
        content.addView(hubActionButton("External playlists") { launchPlaylistImport() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))

        screen.listView.addHeaderView(content, null, false)
        screen.listView.adapter = EntryAdapter({ _, _ -> })
        screen.hideEmpty()
        mount(screen)
        titleView.text = Tab.SONGS.label
    }

    private fun hubActionButton(label: String, action: () -> Unit): View {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        return TextView(this).apply {
            text = label
            textSize = 15f
            letterSpacing = 0.08f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setTextColor(colors.textPrimary)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.TRANSPARENT)
                setStroke(dp(1), this@PlayerActivity.colors.divider)
                cornerRadius = dp(7).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
    }

    private fun clearPendingAlbumCover() {
        pendingAlbumCover?.let { snapshot ->
            if (!snapshot.bitmap.isRecycled) snapshot.bitmap.recycle()
        }
        pendingAlbumCover = null
        pendingAlbumCoverTab = null
    }

    private fun discardAlbumTransition() {
        clearPendingAlbumCover()
        albumReturnPending = false
        albumCoverTransition.cancel()
    }

    private fun consumePendingAlbumCover(destination: Tab): AlbumCoverTransition.Snapshot? {
        if (pendingAlbumCoverTab != destination) return null
        val snapshot = pendingAlbumCover
        pendingAlbumCover = null
        pendingAlbumCoverTab = null
        return snapshot
    }

    /** Opens only album groups in detail mode; artists and folders keep the old path. */
    private fun openAlbum(group: Grouping.Group, screen: ListScreen, row: View?) {
        if (currentScreen !== screen || albumDetail != null ||
            pendingAlbumCover != null || albumCoverTransition.isRunning()
        ) return
        albumReturnPending = false
        albumOriginPosition = row?.let { screen.listView.getPositionForView(it) } ?: -1
        albumOriginScroll = screen.listView.firstVisiblePosition
        albumOriginOffset = screen.listView.getChildAt(0)?.top ?: 0
        albumOriginName = group.name
        albumOriginTrackId = row?.tag as? Long
        val snapshot = if (albumCoverTransition.animationsEnabled()) {
            albumCoverTransition.capture(row?.findViewById<ImageView>(R.id.trackArt))
        } else null
        albumDetail = group
        filter = group.name to group.tracks
        pendingAlbumCover = snapshot
        pendingAlbumCoverTab = if (snapshot != null) Tab.SONGS else null
        selectTab(Tab.SONGS)
        if (tab == Tab.SONGS && filter?.first == group.name) animateAlbumRowsIn()
    }

    private fun makeAlbumHeader(album: Grouping.Group): View {
        val view = AlbumHeader.create(
            this,
            album,
            onPlay = { playFrom(album.tracks, 0, album.name) },
            onShuffle = { shuffleAll(album.tracks, album.name) }
        )
        albumHeaderCover = view.findViewById(R.id.syncArt)
        return view
    }

    /** Only the first ten song rows participate; the scrolling header does not. */
    private fun animateAlbumRowsIn(attempt: Int = 0) {
        val screen = currentScreen ?: return
        if (!albumCoverTransition.animationsEnabled()) return
        screen.listView.post {
            if (currentScreen !== screen || albumDetail == null) return@post
            if (screen.listView.childCount == 0 && attempt < 3 &&
                (screen.listView.adapter?.count ?: 0) > screen.listView.headerViewsCount
            ) {
                screen.listView.requestLayout()
                animateAlbumRowsIn(attempt + 1)
                return@post
            }
            val rows = ArrayList<View>()
            for (index in 0 until screen.listView.childCount) {
                val child = screen.listView.getChildAt(index) ?: continue
                if (screen.listView.getPositionForView(child) < screen.listView.headerViewsCount) continue
                rows += child
                if (rows.size == 10) break
            }
            rows.forEachIndexed { index, row ->
                row.animate().cancel()
                row.alpha = 0f
                row.translationY = 18f * resources.displayMetrics.density
                row.animate().alpha(1f).translationY(0f)
                    .setStartDelay(index * 30L)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                    .setListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            row.alpha = 1f
                            row.translationY = 0f
                        }

                        override fun onAnimationCancel(animation: android.animation.Animator) {
                            row.alpha = 1f
                            row.translationY = 0f
                        }
                    }).start()
            }
        }
    }

    /** A cancelled row/list animation must never leave the active list transparent. */
    private fun resetListAnimations(screen: ListScreen?) {
        val list = screen?.listView ?: return
        list.animate().cancel()
        list.alpha = 1f
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index) ?: continue
            child.animate().cancel()
            child.alpha = 1f
            child.translationX = 0f
            child.translationY = 0f
        }
    }

    private fun fadeAlbumListIn(screen: ListScreen) {
        val list = screen.listView
        list.animate().cancel()
        if (!albumCoverTransition.animationsEnabled()) {
            list.alpha = 1f
            return
        }
        list.alpha = 0f
        list.animate().alpha(1f).setDuration(180L)
            .setListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    list.alpha = 1f
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    list.alpha = 1f
                }
            }).start()
    }

    private fun findAlbumOriginRow(listView: ListView): View? {
        val originIndex = albumOriginPosition - listView.firstVisiblePosition
        if (originIndex in 0 until listView.childCount) {
            val originRow = listView.getChildAt(originIndex)
            val originTitle = originRow?.findViewById<TextView>(R.id.trackTitle)?.text?.toString()
            if (originRow != null && originTitle == albumOriginName &&
                (albumOriginTrackId == null || originRow.tag == albumOriginTrackId)
            ) return originRow
        }

        val visibleRows = ArrayList<View>()
        for (index in 0 until listView.childCount) {
            listView.getChildAt(index)?.let { visibleRows += it }
        }
        albumOriginTrackId?.let { id ->
            visibleRows.firstOrNull { it.tag == id }?.let { return it }
        }
        val namedRows = visibleRows.filter { row ->
            row.findViewById<TextView>(R.id.trackTitle)?.text?.toString() == albumOriginName
        }
        return namedRows.singleOrNull()
    }

    /** Restores the old Albums scroll first, then flies to its row or fades. */
    private fun restoreAlbumReturn(screen: ListScreen, attempt: Int = 0) {
        screen.listView.post {
            if (currentScreen !== screen) return@post
            screen.listView.setSelectionFromTop(albumOriginScroll, albumOriginOffset)
            val row = findAlbumOriginRow(screen.listView)
            val art = row?.findViewById<ImageView>(R.id.trackArt)
            val needsLayout = screen.listView.childCount == 0 ||
                (row != null && (art == null || art.width <= 0 || art.height <= 0))
            if (needsLayout && attempt < 3) {
                restoreAlbumReturn(screen, attempt + 1)
                return@post
            }
            val snapshot = consumePendingAlbumCover(Tab.ALBUMS)
            if (snapshot != null) {
                if (row != null && art != null && art.isShown &&
                    art.getGlobalVisibleRect(android.graphics.Rect())
                ) {
                    albumCoverTransition.start(snapshot, art)
                } else {
                    albumCoverTransition.fade(snapshot)
                }
            } else {
                fadeAlbumListIn(screen)
            }
        }
    }

    private fun showSongs() {
        val openAlbum = albumDetail
        if (openAlbum != null && filter?.first != openAlbum.name) {
            albumDetail = null
            clearPendingAlbumCover()
            albumCoverTransition.cancel()
        }
        albumHeaderCover = null
        if (filter == null && tab == Tab.SONGS) {
            showAllSongsHub()
            return
        }
        titleView.text = filter?.first ?: Tab.SONGS.label
        val list = filter?.second ?: tracks
        // The Play tab opens with the recommendation shelves above the songs, because
        // "what should I play" is the question a Play tab exists to answer. It is a
        // ListView header, not a separate screen, so the full list is one scroll below
        // it and the shelf scrolls away.
        val shelves = if (filter == null && list.isNotEmpty() && tab == Tab.NOW) {
            recommendationsHeader(list)
        } else null
        val screen = ListScreen(this)
        screen.setOnRefresh { done -> refreshLibrary(rescan = true, firstRun = true, onComplete = done) }
        val albumHeader = albumDetail?.let { makeAlbumHeader(it) }
        if (albumHeader != null) screen.setHeader(albumHeader) else shelves?.let { screen.setHeader(it) }
        val adapter = TrackListAdapter(
            TrackRow.Subtitle.ARTIST_ALBUM,
            { track, position ->
                if (selection.active) {
                    selection.toggle(track.uri)
                    renderSelection()
                } else {
                    playFrom(list, position, filter?.first ?: "Songs")
                }
            },
            { track -> TrackSheet.show(this, track, player, sleep, onLibraryChanged = { renderMiniPlayer() }) },
            { track -> startSelection(track) }
        )
        adapter.updateNowPlaying(player.current()?.uri)
        screen.listView.adapter = adapter
        // No pill grid above the list: filters live behind the header button, so
        // the first song is the first thing under the title. The grid used to
        // take three rows of every screen open.
        filterButtonVisible(true)
        filterButtonAction = { showSongFilters() }
        if (list.isEmpty()) {
            screen.showEmpty("No songs yet.\nAllow music access, or import a file from the menu.")
        } else {
            screen.hideEmpty()
            adapter.submit(list)
        }
        songAdapter = adapter
        shownSongs = list
        // A filter change rebuilds this list, so anything picked that is no longer
        // visible must not survive into a bulk action.
        if (selection.active) {
            selection.prune(list.map { it.uri })
            if (selection.active) {
                adapter.bindSelection(selection)
                renderSelection()
            } else {
                exitSelection(redraw = false)
            }
        } else {
            adapter.bindSelection(null)
        }
        mount(screen)
        consumePendingAlbumCover(Tab.SONGS)?.let {
            albumCoverTransition.start(it, albumHeaderCover)
        }
        titleView.text = filter?.first ?: "Songs"
        // The library adapter is assembled before this ListView is attached to the
        // host. Re-notify once the first layout pass has begun: this avoids a blank
        // viewport on devices that miss the detached ListView's initial observer
        // notification while MediaStore has already populated the count/header.
        if (list.isNotEmpty()) screen.listView.post {
            if (currentScreen === screen && songAdapter === adapter) {
                screen.listView.visibility = View.VISIBLE
                adapter.notifyDataSetChanged()
                screen.listView.requestLayout()
                screen.listView.invalidate()
            }
        }
    }

    /**
     * The strip of recommendation shelves that sits above the songs on the Play tab.
     *
     * Deliberately compact: a horizontal shelf of up to eight picks for *trending*,
     * one row for the artists you like, and a single "See all" that opens the full
     * sheet. Three vertical sections here would push the library off the first screen,
     * which is the opposite of what a Play tab is for.
     */
    private fun recommendationsHeader(library: List<Track>): View {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val signals = com.lyricssync.app.recs.Recommendations.signals(
            log = prefs.playLog(),
            bookmarks = prefs.bookmarks(),
            recentlyPlayed = prefs.recentlyPlayedUri(),
            nowMs = System.currentTimeMillis()
        )
        val trending = com.lyricssync.app.recs.Recommendations.trending(library, signals, limit = 8)
        val artists = com.lyricssync.app.recs.Recommendations.likedArtists(library, signals, limit = 8)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(6))
        }

        fun heading(title: String, caption: String) {
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(10), dp(20), dp(4))
            }
            block.addView(TextView(this).apply {
                text = title
                textSize = 15f
                setTextColor(colors.textPrimary)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            })
            block.addView(TextView(this).apply {
                text = caption
                textSize = 11.5f
                setTextColor(colors.textSecondary)
                setPadding(0, dp(1), 0, 0)
            })
            column.addView(block)
        }

        // --- trending: a horizontal run of covers
        heading(
            "Trending on this device",
            if (trending.tracks.isEmpty()) "Play a few songs and this fills up" else "Your repeat plays, last two weeks"
        )
        if (trending.tracks.isEmpty()) {
            column.addView(TextView(this).apply {
                text = "Nothing yet — the shelf appears after a few plays."
                textSize = 12f
                setTextColor(colors.textSecondary)
                setPadding(dp(20), dp(2), dp(20), dp(8))
            })
        } else {
            val row = com.lyricssync.app.ui.Discover.artistRow(
                this,
                trending.tracks.map { it.artist to it },
                { name ->
                    // Tapping a cover plays that song and queues the shelf behind it.
                    val index = trending.tracks.indexOfFirst { it.artist == name }.coerceAtLeast(0)
                    playFrom(trending.tracks, index, "Trending")
                }
            )
            val horizontal = android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(20), 0, dp(20), 0)
                addView(row)
            }
            column.addView(horizontal, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        // --- liked artists
        if (artists.isNotEmpty()) {
            heading("Your artists", "Liked first, then the ones you play most")
            val row = com.lyricssync.app.ui.Discover.artistRow(
                this,
                artists.map { it.name to it.tracks.first() },
                { name -> artists.firstOrNull { it.name == name }?.let { playFrom(it.tracks, 0, it.name) } }
            )
            val horizontal = android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(20), 0, dp(20), 0)
                addView(row)
            }
            column.addView(horizontal, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        column.addView(TextView(this).apply {
            text = "See everything for you  ›"
            textSize = 13f
            setTextColor(colors.accent)
            setPadding(dp(20), dp(10), dp(20), dp(8))
            isClickable = true
            setOnClickListener {
                com.lyricssync.app.ui.RecommendationsSheet.show(this@PlayerActivity, tracks, prefs) { list, index ->
                    playFrom(list, index, "For you")
                }
            }
        })
        return column
    }

    // --------------------------------------------------------------- selection

    /** Long-press: enter selection mode with this song picked. */
    private fun startSelection(track: Track) {
        if (tab == Tab.NOW) {
            // Selection lives in the song list; the Play tab is the player.
            selectTab(Tab.SONGS)
            return
        }
        selection.start(track.uri)
        songAdapter?.bindSelection(selection)
        renderSelection()
        // One short beat, so the mode change is felt rather than only seen.
        findViewById<View>(R.id.screenTitle).animate().alpha(0.4f).setDuration(70L)
            .withEndAction { findViewById<View>(R.id.screenTitle).animate().alpha(1f).setDuration(110L).start() }
            .start()
    }

    /**
     * Paints the header for selection mode.
     *
     * Title becomes the count and the filter glyph is replaced by the exit, so the
     * header never gains a fourth control — and there is no way to open a filter card
     * that would rebuild the list underneath a live selection.
     */
    private fun renderSelection() {
        val picking = selection.active
        titleView.text = if (picking) "${selection.count} selected" else (filter?.first ?: "Songs")
        subtitleView.text = if (picking) "Tap songs to pick · long-press to start again" else librarySubtitle()
        filterButtonVisible(!picking)
        findViewById<View>(R.id.btnSelectExit).visibility = if (picking) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnSearch).visibility = if (picking) View.GONE else View.VISIBLE
        titleView.isClickable = picking
        titleView.setOnClickListener {
            if (picking) showSelectionActions()
        }
    }

    /** The subtitle the header already shows when nothing is picked. */
    private fun librarySubtitle(): String = when {
        !media.hasPermission() -> "Demo mode · allow music access to see your library"
        else -> "${tracks.size} songs · ${Grouping.totalDuration(tracks)}"
    }

    private fun exitSelection(redraw: Boolean = true) {
        selection.clear()
        if (redraw) {
            songAdapter?.bindSelection(null)
            renderSelection()
        }
        findViewById<View>(R.id.btnSelectExit).visibility = View.GONE
        findViewById<View>(R.id.btnSearch).visibility = View.VISIBLE
        filterButtonVisible(true)
    }

    /** The bulk action sheet. Every label names the count, per the destructive rule. */
    private fun showSelectionActions() {
        if (selection.isEmpty) return
        val chosen = shownSongs.filter { selection.contains(it.uri) }
        if (chosen.isEmpty()) return
        val n = chosen.size
        val shots = arrayListOf<String>()
        shots += "Play $n song" + if (n == 1) "" else "s"
        shots += "Play next"
        shots += "Add to queue"
        shots += "Add to playlist…"
        shots += "Share $n song" + if (n == 1) "" else "s"
        if (filter?.first == "Queue") shots += "Remove $n from queue"
        AlertDialog.Builder(this)
            .setTitle("$n selected")
            .setItems(shots.toTypedArray()) { _, index ->
                when (shots[index]) {
                    shots[0] -> { exitSelection(); playFrom(chosen, 0, "Selection") }
                    shots[1] -> { player.enqueueNext(chosen); exitSelection(); toast("$n song" + (if (n == 1) "" else "s") + " up next") }
                    shots[2] -> { player.append(chosen); exitSelection(); toast("Added $n to queue") }
                    shots[3] -> addSelectionToPlaylist(chosen)
                    shots[4] -> shareSongs(chosen)
                    else -> removeSelectionFromQueue(chosen)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addSelectionToPlaylist(chosen: List<Track>) {
        val names = prefs.playlistNames().toMutableList()
        names += "New playlist…"
        AlertDialog.Builder(this)
            .setTitle("Add ${chosen.size} to playlist")
            .setItems(names.toTypedArray()) { _, index ->
                if (index == names.lastIndex) {
                    promptPlaylistName { name ->
                        prefs.savePlaylist(name, chosen.map { it.uri })
                        exitSelection()
                        toast("Created \"$name\" with ${chosen.size}")
                    }
                } else {
                    val name = names[index]
                    prefs.savePlaylist(name, prefs.playlistTracks(name) + chosen.map { it.uri })
                    exitSelection()
                    toast("Added ${chosen.size} to $name")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Shares the picked songs as text — file sharing of many tracks is a different job. */
    private fun shareSongs(chosen: List<Track>) {
        val body = chosen.joinToString("\n") { song ->
            val title = prefs.displayTitle(song.uri, song.title)
            val artist = prefs.displayArtist(song.uri, song.artist)
            "$title — $artist"
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "${chosen.size} song" + if (chosen.size == 1) "" else "s")
            putExtra(Intent.EXTRA_TEXT, body)
        }
        runCatching { startActivity(Intent.createChooser(send, "Share songs")) }
        exitSelection()
    }

    private fun removeSelectionFromQueue(chosen: List<Track>) {
        // A destructive action names the count, and does not guess.
        AlertDialog.Builder(this)
            .setTitle("Remove ${chosen.size} from queue?")
            .setMessage("They stop playing after the current song. Nothing is deleted from your device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                val uris = chosen.map { it.uri }.toHashSet()
                val inQueue = player.queue.all()
                val occurrenceIds = player.queue.occurrenceIds()
                val selectedIds = occurrenceIds.filterIndexed { index, _ ->
                    inQueue.getOrNull(index)?.uri in uris
                }
                selectTab(Tab.QUEUE)
                val controller = queueDeleteController
                val batchId = if (controller != null && selectedIds.isNotEmpty() &&
                    queueTabAdapter?.occurrenceIds()?.containsAll(selectedIds) == true
                ) {
                    controller.beginRemovalBatch()
                } else {
                    null
                }
                // Reverse order matches the old bulk operation's playback/index
                // behavior. Each animated commit still resolves its occurrence ID.
                for (occurrenceId in selectedIds.asReversed()) {
                    val handled = if (batchId != null) {
                        controller?.requestRemoval(occurrenceId, batchId = batchId) == true
                    } else {
                        false
                    }
                    if (!handled) player.removeOccurrence(occurrenceId)
                }
                exitSelection()
            }
            .show()
    }

    /**
     * The filter card for the Songs list: the seven views that used to be a grid
     * of pills, one tap deep instead of three rows tall.
     */
    private fun showSongFilters() {
        val list = filter?.second ?: tracks
        val current = filter?.first
        com.lyricssync.app.ui.FiltersSheet.show(
            this,
            listOf(
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "Shuffle all", current == "Shuffle"
                ) { shuffleAll(list) },
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "Recently added", current == "Recently added"
                ) { showSorted(tracks, "Recently added", Sort.RECENT) },
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "A → Z", current == "A → Z"
                ) { showSorted(tracks, "A → Z", Sort.TITLE) },
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "Most played", current == "Most played"
                ) { showMostPlayedByPeriod() },
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "Recently played", current == "Recently played"
                ) { showRecentlyPlayed() },
                com.lyricssync.app.ui.FiltersSheet.Choice(
                    "Favorites", current == "Favorites"
                ) { showBookmarks() },
                com.lyricssync.app.ui.FiltersSheet.Choice("Lyrics for this song", false) {
                    if (player.current() == null) toast("Play a song to see its lyrics")
                    else startActivity(Intent(this, LyricsActivity::class.java))
                }
            ),
            onAll = {
                if (filter != null) {
                    filter = null
                    selectTab(Tab.SONGS)
                }
            }
        )
    }

    /** Shows the header filter glyph only on lists that actually have filters. */
    private fun filterButtonVisible(visible: Boolean) {
        val button = findViewById<android.view.View>(R.id.btnFilter) ?: return
        button.visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun showSorted(list: List<Track>, label: String, sort: Sort) {
        filter = label to sort.apply(list)
        selectTab(Tab.SONGS)
    }

    /**
     * Queue tab: the plays-in-waiting list.
     *
     * One screen and one adapter are kept for the lifetime of the tab. Rebuilding
     * both on every change (the first version did) reset the scroll position and
     * flashed the whole list each time the current track advanced.
     */
    private fun showQueueTab() {
        filterButtonVisible(false)
        filterButtonAction = null
        val screen = queueScreen ?: ListScreen(this).also { created ->
            created.listView.addHeaderView(queueHeader(), null, false)
            queueScreen = created
        }
        val undoBar = queueUndoBar ?: QueueUndoBar(this) {
            queueDeleteController?.undoLatest() == true
        }.also { created ->
            queueUndoBar = created
            screen.addView(created, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ))
        }
        val adapter = queueTabAdapter ?: QueueAdapter(
            onPlay = { index -> player.jumpTo(index) },
            onRemove = { removal ->
                val removed = player.removeOccurrence(removal.occurrenceId)
                if (removed) {
                    undoBar.show("Removed \"${removal.track.title}\"")
                    rememberQueue()
                }
                removed
            },
            onMoved = { from, to ->
                player.reorder(from, to)
                rememberQueue()
            }
        ).also { queueTabAdapter = it }
        if (screen.listView.adapter !== adapter) screen.listView.adapter = adapter
        mount(screen)
        ensureQueueDragController(screen, adapter)
        renderQueueTab()
    }

    /** Installs the queue tab's drag host once; the screen and adapter are reused. */
    private fun ensureQueueDragController(screen: ListScreen, adapter: QueueAdapter) {
        val controller = queueDragController ?: QueueDragController(
            this,
            screen.listView,
            adapter,
            window.decorView as ViewGroup
        ).also { queueDragController = it }
        if (queueDeleteController == null) {
            queueDeleteController = QueueDeleteController(this, screen.listView, adapter, screen).also {
                it.onRestore = { removal -> player.restoreOccurrence(removal) }
                it.onRestoreCurrent = { occurrenceId -> player.restoreCurrentOccurrence(occurrenceId) }
            }
        }
        screen.additionalTouchListener = { _, event -> controller.onListTouch(event) }
        screen.listView.setOnItemLongClickListener { _, view, position, _ ->
            val index = position - screen.listView.headerViewsCount
            controller.startLongPressDrag(index, view)
        }
    }

    /** Header row of pills for the queue tab. */
    private fun queueHeader(): View = com.lyricssync.app.ui.QuickChips.row(this, listOf(
        "Shuffle queue" to {
            val on = player.toggleShuffle()
            toast(if (on) "Shuffle on" else "Shuffle off")
            renderQueueTab()
        },
        "Play all" to { if (player.queue.size > 0) player.jumpTo(0) },
        "Clear queue" to { confirmClearQueue() },
        "Save as playlist" to { saveQueueAsPlaylist() }
    ))

    /** Refreshes header counts and rows without rebuilding the screen. */
    private fun renderQueueTab() {
        val screen = queueScreen ?: return
        val queue = player.queue
        val adapter = queueTabAdapter
        if (queue.isEmpty) {
            // Clear the adapter too; otherwise an old row can remain underneath the
            // empty state, and an active drag could commit into an empty queue.
            adapter?.submit(emptyList(), -1, queue.occurrenceIds())
            queueDragController?.cancel()
            screen.showEmpty("The queue is empty.\nTap Play, then long-press a song → Play next.")
            titleView.text = "Queue"
            subtitleView.text = "Nothing queued"
            return
        }
        screen.hideEmpty()
        // submit() only reports a structural change. A track/current-index update
        // during a lift rebinds the marker without cancelling the gesture.
        adapter?.submit(queue.all(), queue.currentIndex(), queue.occurrenceIds())
        titleView.text = "Queue"
        subtitleView.text = "${queue.size} queued · ${queue.origin.ifBlank { "Queue" }}"
    }

    private fun confirmClearQueue() {
        AlertDialog.Builder(this)
            .setMessage("Clear the queue? Playback of the current song stops.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Clear") { _, _ ->
                player.pause()
                player.queue.set(emptyList(), 0, "")
                rememberQueue()
                showQueueTab()
            }
            .show()
    }

    private fun saveQueueAsPlaylist() {
        val uris = player.queue.all().map { it.uri }
        if (uris.isEmpty()) return
        val input = EditText(this).apply { hint = "Playlist name" }
        val wrapper = FrameLayout(this).apply {
            setPadding(Headers.dp(this@PlayerActivity, 20), Headers.dp(this@PlayerActivity, 8),
                Headers.dp(this@PlayerActivity, 20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Save queue as playlist")
            .setView(wrapper)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Queue " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US).format(java.util.Date()) }
                prefs.savePlaylist(name, uris)
                toast("Saved \"$name\"")
            }
            .show()
    }

    private fun showGroups(which: Tab) {
        albumHeaderCover = null
        albumDetail = null
        if (which != Tab.ALBUMS) {
            albumReturnPending = false
            clearPendingAlbumCover()
            albumCoverTransition.cancel()
        }
        // Grouping screens have their own cards in the list body; the header
        // filter belongs to the song list only.
        filterButtonVisible(false)
        filterButtonAction = null
        // One read of the separator rules and the genre store per screen build,
        // rather than per row: both are SharedPreferences-backed.
        val rules = tagRules()
        val groups = when (which) {
            Tab.ALBUMS -> Grouping.albums(tracks)
            Tab.ARTISTS -> Grouping.artists(tracks, rules)
            Tab.GENRES -> Grouping.genres(this, tracks, prefs.genreEntries(), rules)
            else -> Grouping.folders(tracks)
        }
        val screen = ListScreen(this)
        screen.setOnRefresh { done -> refreshLibrary(rescan = true, firstRun = true, onComplete = done) }
        val adapter = EntryAdapter({ entry, row ->
            if (currentScreen !== screen) return@EntryAdapter
            val group = groups.firstOrNull { it.name == entry.title } ?: return@EntryAdapter
            if (which == Tab.ALBUMS) {
                openAlbum(group, screen, row)
            } else {
                filter = group.name to group.tracks
                selectTab(Tab.SONGS)
            }
        }, { entry ->
            val group = groups.firstOrNull { it.name == entry.title }
            if (group != null) {
                AlertDialog.Builder(this)
                    .setTitle(group.name)
                    .setItems(arrayOf("Play all", "Shuffle", "Add to queue", "Open songs")) { _, index ->
                        when (index) {
                            0 -> playFrom(group.tracks, 0, group.name)
                            1 -> shuffleAll(group.tracks, group.name)
                            2 -> { ensureService(); player.append(group.tracks); toast("Added ${group.tracks.size} songs") }
                            3 -> if (which == Tab.ALBUMS) {
                                openAlbum(group, screen, null)
                            } else {
                                filter = group.name to group.tracks
                                selectTab(Tab.SONGS)
                            }
                        }
                    }.show()
            }
        })
        if (groups.isEmpty()) {
            screen.showEmpty("Nothing here yet. Allow music access to fill your library.")
        } else {
            // The Genres tab is the one screen built partly from guesses; say so
            // instead of quietly presenting an inferred genre as a tag.
            if (which == Tab.GENRES) {
                val tagged = prefs.genreEntries().size
                subtitleView.text = if (tagged == 0) {
                    "No genre tags in your files yet — these names are inferred from folders"
                } else {
                    "$tagged songs with a genre tag in the file"
                }
            }
            screen.hideEmpty()
            adapter.submit(groups.map {
                EntryAdapter.Entry(
                    title = it.name,
                    subtitle = "${it.tracks.size} songs · ${Grouping.totalDuration(it.tracks)}",
                    artTrack = it.art,
                    iconRes = when (which) {
                        Tab.ALBUMS -> R.drawable.ic_album
                        Tab.ARTISTS -> R.drawable.ic_artist
                        Tab.GENRES -> R.drawable.ic_tag
                        else -> R.drawable.ic_folder
                    },
                    count = it.tracks.size
                )
            })
        }
        screen.listView.adapter = adapter
        mount(screen)
        titleView.text = which.label
        if (which == Tab.ALBUMS && albumReturnPending) {
            albumReturnPending = false
            restoreAlbumReturn(screen)
        }
    }

    private fun showPlaylists() {
        filterButtonVisible(false)
        filterButtonAction = null
        val screen = ListScreen(this)
        screen.setOnRefresh { done -> refreshLibrary(rescan = true, firstRun = true, onComplete = done) }
        val names = prefs.playlistNames()
        val adapter = EntryAdapter({ entry, _ ->
            val uris = prefs.playlistTracks(entry.title)
            val playlistTracks = uris.mapNotNull { uri -> tracks.firstOrNull { it.uri == uri } }
            if (playlistTracks.isEmpty()) {
                toast("This playlist is empty")
            } else {
                playFrom(playlistTracks, 0, entry.title)
            }
        }, { entry ->
            AlertDialog.Builder(this)
                .setTitle(entry.title)
                .setItems(arrayOf("Play", "Shuffle", "Edit playlist", "Delete playlist")) { _, index ->
                    val playlistTracks = prefs.playlistTracks(entry.title)
                        .mapNotNull { uri -> tracks.firstOrNull { it.uri == uri } }
                    when (index) {
                        0 -> if (playlistTracks.isNotEmpty()) playFrom(playlistTracks, 0, entry.title)
                        1 -> shuffleAll(playlistTracks, entry.title)
                        2 -> openPlaylistEditor(entry.title)
                        3 -> { prefs.deletePlaylist(entry.title); showPlaylists() }
                    }
                }.show()
        })
        adapter.submit(names.map {
            EntryAdapter.Entry(it, "${prefs.playlistTracks(it).size} songs", null, R.drawable.ic_playlist, prefs.playlistTracks(it).size)
        })
        // Long-press a playlist to edit it: play stays on tap, editing needs one more
        // gesture but is always one gesture away.
        // ListView requires every fixed header/footer to be registered before an
        // adapter is attached; doing this afterwards throws IllegalStateException.
        val header = com.lyricssync.app.ui.QuickChips.row(this, listOf(
            "New playlist" to { promptNewPlaylist() },
            "Favorites" to { showBookmarks() },
            "Import playlist" to { launchPlaylistImport() },
            "Sort A → Z" to { showPlaylists() },
            "Export all" to { exportPlaylists() }
        ))
        screen.listView.addHeaderView(header, null, false)
        screen.listView.adapter = adapter
        screen.listView.setOnItemLongClickListener { _, _, position, _ ->
            val name = names.getOrNull(position - screen.listView.headerViewsCount)
            if (name == null) false else {
                openPlaylistEditor(name)
                true
            }
        }
        if (names.isEmpty()) screen.showEmpty("No playlists yet.\nLong-press a song to add it to one.") else screen.hideEmpty()
        mount(screen)
        titleView.text = "Playlists"
    }

    /**
     * Opens the playlist editor for [name].
     *
     * The editor owns the list, not this screen: it repaints itself after every edit
     * rather than rebuilding the whole library view underneath, which would lose the
     * scroll position and the header chips.
     */
    private fun openPlaylistEditor(name: String) {
        com.lyricssync.app.ui.PlaylistEditor.onPlayAllRef = { list ->
            playFrom(list, 0, name)
        }
        com.lyricssync.app.ui.PlaylistEditor.open(this, name, prefs, tracks)
    }

    /**
     * Most played, per period.
     *
     * The chip used to sort by a lifetime counter: a song played twelve times in 2019
     * outranked whatever is on repeat this week, forever. The dated play log can
     * answer "this week" properly, so the chip opens a period switcher instead of a
     * pre-sorted song list.
     */
    private fun showMostPlayedByPeriod() {
        com.lyricssync.app.ui.MostPlayedSheet.open(this, tracks, prefs) { playable ->
            playFrom(playable, 0, "Most played")
        }
    }

    private fun showRecentlyPlayed() {
        val recent = prefs.recentlyPlayedUri().mapNotNull { uri -> tracks.firstOrNull { it.uri == uri } }
        if (recent.isEmpty()) {
            toast("Nothing played yet")
            return
        }
        filter = "Recently played" to recent
        selectTab(Tab.SONGS)
    }

    private fun playCounts(): Map<String, Int> =
        prefs.playCounts()

    private fun showBookmarks() {
        val uris = prefs.bookmarks()
        val marked = tracks.filter { uris.contains(it.uri) }
        filter = "Favorites" to marked
        selectTab(Tab.SONGS)
        if (marked.isEmpty()) toast("No bookmarks yet — tap the heart on Now Playing")
    }

    private fun mount(screen: ListScreen) {
        // A tab switch removes the list from the window; finish removals without
        // animation before cancelling drag visuals and detaching the old screen.
        if (currentScreen !== screen) {
            currentScreen?.cancelRefresh()
            queueDeleteController?.finishAllImmediate()
        }
        queueDragController?.cancel()
        if (pendingAlbumCoverTab != null && pendingAlbumCoverTab != tab) {
            clearPendingAlbumCover()
        }
        if (albumReturnPending && tab != Tab.ALBUMS) albumReturnPending = false
        // Keep exactly one active list in the host. The old two-layer outgoing
        // animation retained stale screens and delayed removals across fast tab
        // switches; those views could be removed after being reused as the target.
        host.animate().cancel()
        albumCoverTransition.cancel()
        resetListAnimations(currentScreen)
        resetListAnimations(screen)
        // The host is the parent of every tab. Never let a cancelled entrance
        // animation leave the entire library layer transparent.
        host.alpha = 1f
        host.visibility = View.VISIBLE
        host.translationY = 0f
        host.removeAllViews()
        (screen.parent as? ViewGroup)?.removeView(screen)
        screen.animate().cancel()
        screen.alpha = 1f
        screen.visibility = View.VISIBLE
        screen.translationX = 0f
        screen.translationY = 0f
        screen.rotationY = 0f
        screen.scaleX = 1f
        screen.scaleY = 1f
        screen.listView.alpha = 1f
        screen.listView.visibility = View.VISIBLE
        host.addView(screen, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        currentScreen = screen
        // Keep tab content immediately visible; entrance/reveal alpha animations could
        // leave a newly selected list looking empty during rapid tab changes.
        host.post {
            if (currentScreen === screen) {
                android.util.Log.d(
                    TAG,
                    "layout tab=$tab root=${findViewById<View>(R.id.playerRoot).height} " +
                        "host=${host.width}x${host.height} list=${screen.listView.width}x${screen.listView.height} " +
                        "rows=${screen.listView.adapter?.count ?: 0} children=${screen.listView.childCount} " +
                        "visible=${screen.listView.visibility} alpha=${host.alpha}/${screen.alpha}/${screen.listView.alpha}",
                )
            }
        }
    }

    // ------------------------------------------------------------- playback

    private fun playFrom(list: List<Track>, index: Int, origin: String) {
        ensureService()
        if (player.queue.shuffleEnabled != prefs.shuffle) player.toggleShuffle()
        // Tapping a row is "play this song", not "continue where I stopped".
        player.playFromStartNext()
        player.play(list, index, origin)
        rememberQueue()
        openNowPlaying()
    }

    private fun shuffleAll(list: List<Track>, origin: String = "Shuffle all") {
        ensureService()
        if (!player.queue.shuffleEnabled) player.toggleShuffle()
        player.play(list, 0, origin)
        rememberQueue()
        openNowPlaying()
    }

    /**
     * Swipe gestures on the mini player card.
     *
     *  - **Up** expands to Now Playing, with a rubber-band follow so the drag is
     *    visible before you commit (threshold [MINI_SWIPE_UP_DP]).
     *  - **Down** dismisses the bar for this session (playback keeps going).
     *
     * These used to be attached with `setOnTouchListener` on the card, which does
     * not work: an `OnTouchListener` on a `ViewGroup` is only consulted when no
     * child consumes the press, and every child of this card is a clickable button
     * or title block. Dragging anywhere real went to the child and died there, so
     * the bar could only be swiped from its own padding — it felt stuck. The card is
     * a [DragLayout] now, which claims the gesture in `onInterceptTouchEvent` where
     * a parent actually can.
     */
    private fun attachMiniPlayerGestures() {
        val density = resources.displayMetrics.density
        val upThreshold = MINI_SWIPE_UP_DP * density
        val downThreshold = MINI_SWIPE_DOWN_DP * density

        val card = findViewById<DragLayout>(R.id.miniCard)
        card.direction = DragLayout.EITHER

        card.onDragStart = {
            miniPlayer.animate().cancel()
            // A quiet tick marks the moment the drag is claimed, so the sheet feels
            // picked up rather than sticky.
            miniPlayer.performHapticFeedback(
                android.view.HapticFeedbackConstants.CLOCK_TICK
            )
        }

        card.onDrag = { dy ->
            // Rubber-band: the card follows at 70% of the finger, so it feels resisted.
            val resisted = dy * 0.7f
            if (dy < 0) {
                // Up: grow the card slightly as it rises, hinting at "expand".
                val progress = (-resisted / upThreshold).coerceIn(0f, 1f)
                miniPlayer.translationY = resisted
                miniPlayer.scaleX = 1f + 0.02f * progress
                miniPlayer.scaleY = 1f + 0.02f * progress
                miniPlayer.alpha = 1f - 0.25f * progress
            } else {
                miniPlayer.translationY = resisted.coerceAtMost(downThreshold * 1.4f)
                miniPlayer.alpha = (1f - (resisted / (downThreshold * 1.6f))).coerceIn(0.15f, 1f)
            }
        }

        card.onRelease = { dy ->
            when {
                dy < -upThreshold -> {
                    // Expand: launch first, then settle the card behind the new
                    // screen so it does not jump back into place.
                    miniPlayer.animate().cancel()
                    miniPlayer.translationY = 0f
                    miniPlayer.alpha = 1f
                    miniPlayer.scaleX = 1f
                    miniPlayer.scaleY = 1f
                    openNowPlaying(swiped = true)
                }
                dy > downThreshold -> dismissMiniPlayer()
                else -> {
                    miniPlayer.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(250L)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.4f))
                        .start()
                }
            }
        }
    }

    /** Slides the bar out and hides it until the next track change. */
    private fun dismissMiniPlayer() {
        miniPlayer.animate().cancel()
        miniPlayer.animate()
            .translationY(miniPlayer.height.toFloat() + 24f * resources.displayMetrics.density)
            .alpha(0f)
            .setDuration(200L)
            .withEndAction {
                miniPlayer.visibility = View.GONE
                miniPlayer.translationY = 0f
                miniPlayer.alpha = 1f
                miniPlayer.scaleX = 1f
                miniPlayer.scaleY = 1f
                miniDismissed = true
                toast("Player bar hidden \u00b7 it comes back on the next song")
            }
            .start()
    }

    private fun openStartupPlayerIfReady() {
        if (startupPlayerOpened || isFinishing || !media.hasPermission()) return
        if (loadingLibrary) {
            host.postDelayed({ openStartupPlayerIfReady() }, 100L)
            return
        }
        startupPlayerOpened = true
        // Open the Play screen on launch without unexpectedly starting audio.
        openNowPlaying(startPlaybackIfNeeded = false)
    }

    private fun openNowPlaying(
        swiped: Boolean = false,
        startPlaybackIfNeeded: Boolean = true
    ) {
        if (nowPlayingLaunchPending) return
        nowPlayingLaunchPending = true
        if (startPlaybackIfNeeded && player.current() == null && tracks.isNotEmpty()) {
            player.playFromStartNext()
            player.play(tracks, 0, "Songs")
        }
        val intent = Intent(this, NowPlayingActivity::class.java)
            .putExtra(NowPlayingActivity.EXTRA_SWIPED, swiped)
        if (android.provider.Settings.Global.getFloat(
                contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            ) == 0f || android.provider.Settings.Global.getFloat(
                contentResolver, android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f
            ) == 0f || miniArt.drawable == null || miniArt.alpha <= 0f) {
            startActivity(intent)
        } else {
            val options = android.app.ActivityOptions.makeSceneTransitionAnimation(
                this, miniArt, "player_album_art"
            )
            startActivity(intent, options.toBundle())
        }
    }

    private fun ensureService() {
        PlaybackService.start(this)
    }

    private fun rememberQueue() {
        if (!prefs.rememberQueue) return
        val queue = player.queue
        prefs.lastQueueIds = queue.all().joinToString("\n") { it.uri }
        prefs.lastQueueIndex = queue.currentIndex()
        prefs.lastQueueOrigin = queue.origin
        prefs.shuffle = queue.shuffleEnabled
        prefs.repeatMode = queue.repeatMode.ordinal
    }

    private fun restoreQueue() {
        if (!prefs.rememberQueue || player.queue.size > 0) return
        val uris = prefs.lastQueueIds.split('\n').filter { it.isNotBlank() }
        if (uris.isEmpty()) return
        val restored = uris.mapNotNull { uri -> tracks.firstOrNull { it.uri == uri } }
        if (restored.isEmpty()) return
        player.queue.set(restored, prefs.lastQueueIndex.coerceIn(0, restored.lastIndex), prefs.lastQueueOrigin)
        if (player.queue.shuffleEnabled != prefs.shuffle) player.toggleShuffle()
        while (player.queue.repeatMode.ordinal != prefs.repeatMode) player.cycleRepeat()
    }

    // ---------------------------------------------------------------- menus

    /**
     * The "More" menu, as the frosted card from the screenshots rather than a
     * platform popup: a glass panel of icon rows that scales out of the button.
     */
    private fun showMainMenu(anchor: View) {
        val entries = listOf(
            "Equalizer" to R.drawable.ic_equalizer,
            "Sleep timer" to R.drawable.ic_sleep,
            "Scan library" to R.drawable.ic_rescan,
            "For you" to R.drawable.ic_play,
            "Your listening" to R.drawable.ic_heat,
            "Album artwork" to R.drawable.ic_artwork,
            "Duplicate songs" to R.drawable.ic_queue,
            "Import audio" to R.drawable.ic_plus,
            "Add missing lyrics" to R.drawable.ic_lyrics,
            "Settings" to R.drawable.ic_settings,
            "Help and info" to R.drawable.ic_help,
            "Close app" to R.drawable.ic_power
        )
        com.lyricssync.app.ui.GlassMenu.show(this, anchor, "Menu", entries) { index ->
            when (index) {
                0 -> Equalizer.show(this)
                1 -> SleepSheet.show(this, sleep, prefs)
                2 -> {
                    // "Scan library" needs the library. It used to check nothing and
                    // simply re-render the demo rows, which reads as a scan that
                    // found nothing.
                    if (media.hasPermission()) {
                        refreshLibrary(rescan = true)
                        toast("Scanning your library…")
                    } else {
                        askForLibrary(fromUser = true)
                    }
                }
                // The recommendation shelves sit above the listening recap: "what
                // should I play" comes before "what did I play".
                3 -> com.lyricssync.app.ui.RecommendationsSheet.show(this, tracks, prefs) { list, index ->
                    playFrom(list, index, "For you")
                }
                4 -> startActivity(com.lyricssync.app.recap.RecapActivity.intent(this))
                5 -> ArtworkSheet.show(this, tracks) { invalidateArt() }
                6 -> com.lyricssync.app.ui.DuplicateSheet.open(this, tracks) {
                    refreshLibrary(rescan = true)
                }
                7 -> launchImport()
                8 -> com.lyricssync.app.ui.FillLyricsSheet.show(this)
                9 -> startActivity(Intent(this, SettingsActivity::class.java))
                10 -> startActivity(Intent(this, com.lyricssync.app.ui.HelpActivity::class.java))
                11 -> {
                    player.pause()
                    PlaybackService.stop(this)
                    finish()
                }
            }
        }
        Theme.pressable(anchor, 0.9f)
    }


    private var pendingImport: (() -> Unit)? = null
    private var loadingLibrary = false
    private var artPassRunning = false
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Picks an `.m3u` / `.m3u8` and turns it into a playlist.
     *
     * This button used to say "copy an .m3u file into Music/Playlists" and nothing read
     * that folder — it explained a feature that did not exist. Now it opens the file
     * picker and reads the file.
     */
    private fun launchPlaylistImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // Some file managers will not match a multi-type; the audio/* fallback in
            // openPlaylistFile() covers the ones that hide .m3u behind a generic type.
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/octet-stream", "text/plain")
            )
        }
        runCatching { startActivityForResult(intent, REQ_PLAYLIST_IN) }
            .onFailure { toast("No file manager available") }
    }

    /** Reads the chosen playlist and saves it as a named playlist. */
    private fun openPlaylistFile(data: Intent?) {
        val uri = data?.data ?: return
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            toast("Could not read that file")
            return
        }
        // Relative paths in the file resolve against its folder, which is how a
        // playlist that travels with its music keeps working.
        val base = runCatching { uri.path?.substringBeforeLast('/')?.let { File(it) } }.getOrNull()
        val parsed = com.lyricssync.app.media.M3u.parse(text, base)
        if (parsed.isEmpty) {
            toast("No tracks found in that playlist")
            return
        }
        val (matched, missing) = com.lyricssync.app.media.M3u.match(parsed.entries, tracks)
        if (matched.isEmpty()) {
            // Worth saying exactly why: paths from another machine look like this, and
            // an empty playlist with no explanation reads as a bug.
            toast("None of those ${parsed.entries.size} songs are in your library")
            return
        }
        val rawName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
        val name = rawName?.takeIf { it.isNotBlank() } ?: "Imported playlist"
        val unique = uniquePlaylistName(name)
        prefs.savePlaylist(unique, matched.map { it.uri })
        val suffix = if (missing > 0) " ($missing not found)" else ""
        toast("Imported \"$unique\" · ${matched.size} songs$suffix")
        filter = null
        selectTab(Tab.SONGS)
    }

    /** Avoids overwriting an existing playlist that happens to share a name. */
    private fun uniquePlaylistName(base: String): String {
        if (prefs.playlistNames().none { it.equals(base, ignoreCase = true) }) return base
        var n = 2
        while (prefs.playlistNames().any { it.equals("$base ($n)", ignoreCase = true) }) n++
        return "$base ($n)"
    }

    /**
     * Exports every playlist as `.m3u` through the system file picker.
     *
     * One file per playlist, because that is what the format is: asking the user to
     * choose a folder and then writing N unknown names into it would be worse than N
     * explicit saves.
     */
    private fun exportPlaylists() {
        val names = prefs.playlistNames()
        if (names.isEmpty()) {
            toast("No playlists to export")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Export playlist")
            .setItems(names.toTypedArray()) { _, index ->
                val name = names[index]
                val uris = prefs.playlistTracks(name)
                val entries = uris.map { uri ->
                    val track = tracks.firstOrNull { it.uri == uri }
                    com.lyricssync.app.media.M3u.Entry(
                        path = track?.folder?.takeIf { it.isNotBlank() } ?: uri,
                        artist = track?.artist.orEmpty(),
                        title = track?.title.orEmpty(),
                        durationMs = track?.durationMs ?: -1L
                    )
                }
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/x-mpegurl"
                    putExtra(Intent.EXTRA_TITLE, "$name.m3u")
                }
                pendingExport = com.lyricssync.app.media.M3u.write(entries)
                runCatching { startActivityForResult(intent, REQ_PLAYLIST_OUT) }
                    .onFailure { toast("No file manager available") }
            }
            .show()
    }

    private fun launchImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        runCatching { startActivityForResult(intent, REQ_IMPORT) }
            .onFailure { toast("No file manager available") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PLAYLIST_IN && resultCode == RESULT_OK) {
            openPlaylistFile(data)
            return
        }
        if (requestCode == REQ_PLAYLIST_OUT && resultCode == RESULT_OK) {
            val out = data?.data ?: return
            val text = pendingExport
            pendingExport = null
            val ok = text != null && runCatching {
                contentResolver.openOutputStream(out)?.bufferedWriter()?.use { it.write(text) }
            }.isSuccess
            toast(if (ok) "Playlist exported" else "Could not write that file")
            return
        }
        if (requestCode == ArtworkSheet.REQ_PICK) {
            if (resultCode == RESULT_OK) {
                ArtworkSheet.handlePicked(this, data)
                invalidateArt()
            }
            return
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val copied = runCatching {
            val target = File(File(filesDir, "imports").apply { mkdirs() },
                (uri.lastPathSegment ?: "track.mp3").substringAfterLast('/'))
            contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching null
            target
        }.getOrNull()
        if (copied == null) {
            toast("Could not import that file")
            return
        }
        pendingImport?.invoke()
        pendingImport = null
        refreshLibrary(rescan = true)
        val track = importedTracks().firstOrNull { it.folder.endsWith(copied.name) }
        if (track != null) {
            AlertDialog.Builder(this)
                .setTitle("Imported ${copied.name}")
                .setMessage("Play it now, or open the lyric editor to add timed lyrics?")
                .setNegativeButton("Later", null)
                .setPositiveButton("Play") { _, _ ->
                    val list = tracks.toMutableList()
                    val index = list.indexOfFirst { it.uri == track.uri }
                    playFrom(list, if (index >= 0) index else 0, "Imports")
                }
                .setNeutralButton("Lyrics") { _, _ -> startActivity(Intent(this, LyricsActivity::class.java)) }
                .show()
        } else {
            toast("Imported ${copied.name}")
        }
    }

    /** Name prompt used by the bulk "Add to playlist…" path, then hands the name back. */
    private fun promptPlaylistName(onName: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = "Playlist name"
            background = Theme.rounded(colors.surfaceAlt, Headers.dp(this@PlayerActivity, 14).toFloat(), colors.divider)
            setPadding(Headers.dp(this@PlayerActivity, 14), Headers.dp(this@PlayerActivity, 12),
                Headers.dp(this@PlayerActivity, 14), Headers.dp(this@PlayerActivity, 12))
        }
        val wrapper = FrameLayout(this).apply {
            setPadding(Headers.dp(this@PlayerActivity, 20), Headers.dp(this@PlayerActivity, 8),
                Headers.dp(this@PlayerActivity, 20), 0)
            addView(input, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("New playlist")
            .setView(wrapper)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name) else toast("Please enter a name")
            }
            .show()
    }

    private fun promptNewPlaylist() {
        val input = EditText(this).apply {
            hint = "Playlist name"
            background = Theme.rounded(colors.surfaceAlt, Headers.dp(this@PlayerActivity, 14).toFloat(), colors.divider)
            setPadding(Headers.dp(this@PlayerActivity, 14), Headers.dp(this@PlayerActivity, 12),
                Headers.dp(this@PlayerActivity, 14), Headers.dp(this@PlayerActivity, 12))
        }
        val wrapper = FrameLayout(this).apply {
            setPadding(Headers.dp(this@PlayerActivity, 20), Headers.dp(this@PlayerActivity, 8),
                Headers.dp(this@PlayerActivity, 20), 0)
            addView(input, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("New playlist")
            .setView(wrapper)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    toast("Please enter a name")
                } else {
                    prefs.savePlaylist(name, emptyList())
                    filter = null
                    selectTab(Tab.SONGS)
                }
            }
            .show()
    }

    // ------------------------------------------------------------ listeners

    override fun onTrackChanged(track: Track?) {
        if (track != null) currentPlayUri = null
        // A bar swiped away comes back on the next song, so it is never lost.
        miniDismissed = false
        renderMiniPlayer()
        if (tab == Tab.QUEUE && filter == null) renderQueueTab()
    }

    override fun onStateChanged(playing: Boolean) = renderMiniPlayer()

    override fun onProgress(positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) {
            miniProgress.progress = 0
            return
        }
        Motion.smoothProgress(miniProgress, ((positionMs * 1000) / durationMs).toInt().coerceIn(0, 1000))
        rememberPositionThrottled(positionMs)
        // Count a play once the track has actually advanced (3 s in), so skipped
        // songs do not inflate the "Most played" list.
        val playing = player.current()
        if (playing != null && positionMs > 3_000L && currentPlayUri != playing.uri) {
            currentPlayUri = playing.uri
            prefs.notePlay(playing.uri)
        }
    }

    override fun onQueueChanged() {
        renderMiniPlayer()
        if (tab == Tab.QUEUE && filter == null) renderQueueTab()
    }

    /** Text waiting for the export picker to return a destination. */
    private var pendingExport: String? = null

    private var lastRemember = 0L
    private var currentPlayUri: String? = null

    /** Kept alive so the Queue tab does not rebuild on every change. */
    private var queueScreen: ListScreen? = null
    private var queueTabAdapter: QueueAdapter? = null
    private var queueDragController: QueueDragController? = null
    private var queueDeleteController: QueueDeleteController? = null
    private var queueUndoBar: QueueUndoBar? = null

    private fun rememberPositionThrottled(position: Long) {
        val now = System.currentTimeMillis()
        if (now - lastRemember < 5000) return
        lastRemember = now
        prefs.lastQueuePosition = position
        prefs.lastQueueIndex = player.queue.currentIndex()
    }

    private fun renderMiniPlayer() {
        val track = player.current()
        if (track == null) {
            miniPlayer.animate().cancel()
            miniPlayer.alpha = 0f
            miniPlayer.visibility = View.GONE
            miniProgress.progress = 0
            return
        }
        if (miniDismissed) return
        if (miniPlayer.visibility != View.VISIBLE) {
            miniPlayer.alpha = 0f
            miniPlayer.translationY = 26f * resources.displayMetrics.density
            miniPlayer.animate().alpha(1f).translationY(0f).setDuration(280L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
        }
        miniPlayer.visibility = View.VISIBLE
        miniTitle.text = track.title
        miniSubtitle.text = "${track.subtitle} · ${track.album}"
        miniPlay.setImageResource(if (player.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        miniPlay.setColorFilter(colors.textPrimary)
        com.lyricssync.app.ui.Artwork.load(this, track, 160) { bitmap ->
            miniArt.setImageBitmap(bitmap)
            miniArt.alpha = if (bitmap == null) 0f else 1f
        }
        val current = player.current()?.uri
        val listAdapter = currentScreen?.listView?.adapter
        when {
            listAdapter is TrackListAdapter -> listAdapter.updateNowPlaying(current)
            listAdapter is android.widget.HeaderViewListAdapter && albumDetail != null ->
                songAdapter?.updateNowPlaying(current)
        }
    }

    // --------------------------------------------------------------- system

    override fun onResume() {
        super.onResume()
        nowPlayingLaunchPending = false
        colors = Theme.colors(this)
        Theme.apply(this)
        renderMiniPlayer()
        refreshLibrary(rescan = false)
    }

    override fun onDestroy() {
        currentScreen?.cancelRefresh()
        queueScreen?.cancelRefresh()
        queueScreen?.additionalTouchListener = null
        queueDeleteController?.dispose()
        queueDeleteController = null
        queueDragController?.dispose()
        queueDragController = null
        queueUndoBar?.dispose()
        queueUndoBar = null
        queueTabAdapter?.onHandleTouch = null
        queueTabAdapter?.onRowTouch = null
        queueTabAdapter?.onRowLongClick = null
        queueTabAdapter?.onStructureChanged = null
        super.onDestroy()
        discardAlbumTransition()
        resetListAnimations(currentScreen)
        albumDetail = null
        currentScreen = null
        player.removeListener(this)
        worker.shutdown()
    }

    @Deprecated("Framework back handling")
    override fun onBackPressed() {
        if (selection.active) {
            // Back leaves selection before it leaves the list: the mode is a detour,
            // not a place.
            exitSelection()
            return
        }
        if (albumDetail != null) {
            // Cancel an opening flight before capturing the real header image. The
            // pending opening snapshot belongs to the old screen and is discarded.
            albumCoverTransition.cancel()
            clearPendingAlbumCover()
            val snapshot = if (albumCoverTransition.animationsEnabled()) {
                albumCoverTransition.capture(albumHeaderCover)
            } else null
            albumDetail = null
            filter = null
            albumReturnPending = true
            pendingAlbumCover = snapshot
            pendingAlbumCoverTab = if (snapshot != null) Tab.ALBUMS else null
            selectTab(Tab.ALBUMS)
            return
        }
        if (filter != null) {
            filter = null
            selectTab(tab)
        } else if (tab != Tab.SONGS) {
            selectTab(Tab.SONGS)
        } else {
            super.onBackPressed()
        }
    }

    /** Library snapshot for other screens (settings, artwork manager). */
    fun libraryTracks(): List<Track> = tracks

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private enum class Sort(val label: String) {
        TITLE("A → Z"), RECENT("Recently added"), DURATION("Longest");

        fun apply(list: List<Track>): List<Track> = when (this) {
            TITLE -> list.sortedBy { it.title.lowercase(Locale.US) }
            RECENT -> list.reversed()
            DURATION -> list.sortedByDescending { it.durationMs }
        }
    }

    companion object {
        private const val TAG = "PlayerActivity"

        /** A week between automatic CSV writes. */
        private const val AUTOMATIC_EXPORT_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

        /** Drag distance, in dp, that expands the bar into Now Playing. */
        private const val MINI_SWIPE_UP_DP = 42f

        /** Drag distance, in dp, that dismisses the bar for this song. */
        private const val MINI_SWIPE_DOWN_DP = 34f

        private const val REQ_MEDIA = 2001
        private const val REQ_NOTIFICATIONS = 2003
        private const val REQ_IMPORT = 2002

        /** Playlist import and export, kept apart from the audio import above. */
        private const val REQ_PLAYLIST_IN = 2003
        private const val REQ_PLAYLIST_OUT = 2004

        fun intent(activity: Activity): Intent = Intent(activity, PlayerActivity::class.java)
    }
}
