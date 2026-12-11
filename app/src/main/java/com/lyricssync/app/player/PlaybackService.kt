package com.lyricssync.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import com.lyricssync.app.PlayerActivity
import com.lyricssync.app.R
import com.lyricssync.app.media.Track
import com.lyricssync.app.ui.Artwork

/**
 * Keeps audio alive when the UI is gone and publishes a MediaSession so the
 * lockscreen, notification shade, Bluetooth and Android Auto can drive playback.
 */
class PlaybackService : Service(), PlayerController.Listener {

    private lateinit var player: PlayerController
    private lateinit var prefs: com.lyricssync.app.storage.Prefs
    private lateinit var session: MediaSession
    private var artwork: Bitmap? = null

    /**
     * Headphones pulled out.
     *
     * The system sends this when the audio route drops (unplug, Bluetooth off).
     * What to do is a matter of taste, so Settings -> Audio decides: either stop
     * outright ("Pause when headphones are unplugged") or let the music jump to the
     * loudspeaker. That preference existed long before this receiver read it — the
     * toggle was stored and drawn but nothing ever consulted it.
     */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    if (prefs.pauseOnUnplug) player.pause()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = PlayerController.get(this)
        prefs = com.lyricssync.app.storage.Prefs(this)
        player.addListener(this)
        session = MediaSession(this, "LyricsSync").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = player.resume()
                override fun onPause() = player.pause()
                override fun onSkipToNext() = player.next()
                override fun onSkipToPrevious() = player.previous()
                override fun onStop() = player.pause()
                override fun onSeekTo(pos: Long) = player.seekTo(pos)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                    when (action) {
                        ACTION_TOGGLE_SHUFFLE -> player.toggleShuffle()
                        ACTION_CYCLE_REPEAT -> player.cycleRepeat()
                    }
                }
            })
            isActive = true
        }
        createChannel()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(noisyReceiver, IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(noisyReceiver, IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            }
        }
        publish()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // Restarted by the system after a kill: nothing to resume, go away quietly.
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP_SERVICE -> {
                player.pause()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> player.toggle()
            ACTION_NEXT -> player.next()
            ACTION_PREVIOUS -> player.previous()
        }
        startForegroundCompat()
        publish()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(noisyReceiver) }
        player.removeListener(this)
        // Without this, closing the app left the MediaPlayer running with no
        // notification and no way to stop the audio.
        if (player.isPlaying) player.pause()
        session.isActive = false
        session.release()
        haptics.release()
        dj.release()
        super.onDestroy()
    }

    // ------------------------------------------------------------- listener

    private var lastWidgetRefresh = 0L

    /** Kick-drum haptics, owned by the service so it follows playback. */
    private val haptics by lazy { com.lyricssync.app.haptics.HapticBassEngine(this) }

    /** Replay counters behind the heatmap seekbar. */
    private val replay by lazy {
        com.lyricssync.app.player.ReplayRecorder(com.lyricssync.app.player.ReplayHeatmap(this))
    }

    /** DJ filter sweep between tracks. */
    private val dj by lazy {
        com.lyricssync.app.player.DjCrossfade(onVolume = { multiplier ->
            // The sweep asks for a *multiplier*; the user's own level stays the base.
            player.setVolume(prefs.volume * multiplier)
        })
    }

    override fun onTrackChanged(track: Track?) {
        // Most-replayed heat: keyed by song URI, recorded wherever listening happens.
        replay.onTrack(track?.uri, player.durationMs)
        refreshWidget()
        artwork = null
        publish()
    }

    override fun onStateChanged(playing: Boolean) {
        refreshWidget()
        if (playing) {
            startForegroundCompat()
            if (prefs.hapticBass) {
                haptics.intensity = prefs.hapticIntensity
                haptics.start(player.audioSessionId)
            }
        } else {
            // Release the analyser the moment playback stops: no capture thread,
            // no battery drain while paused.
            haptics.stop()
            dj.cancel(resetFirst = true)
        }
        publish()
    }

    override fun onAudioSession(sessionId: Int) {
        // Effects belong to one session; a new track means a new one.
        dj.onSessionChanged(sessionId)
        if (prefs.hapticBass && player.isPlaying) {
            haptics.intensity = prefs.hapticIntensity
            haptics.start(sessionId)
        }
    }

    override fun onProgress(positionMs: Long, durationMs: Long) {
        publishState()
        if (player.isPlaying) replay.onPosition(positionMs, android.os.SystemClock.elapsedRealtime())
        // DJ filter sweep: only near the end of a track that will hand over.
        // One transition at a time. A crossfade is already handing the song over, so
        // sweeping the bass out of it as well is the "two effects fighting" sound the
        // DJ sweep was written to avoid. The user's own priority: DJ sweep wins if it
        // is the one switched on, and the crossfade steps aside in that case.
        dj.enabled = prefs.djCrossfade && prefs.crossfadeMode == "OFF"
        if (player.isPlaying) {
            dj.onProgress(
                positionMs = positionMs,
                durationMs = durationMs,
                sessionId = player.audioSessionId,
                autoplay = player.queue.size > 1 || player.queue.repeatMode != com.lyricssync.app.player.RepeatMode.ONE,
                listener = null
            )
        }
        // The widget only needs the current line, so five seconds is plenty.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastWidgetRefresh > 5_000L) {
            lastWidgetRefresh = now
            refreshWidget()
        }
    }

    override fun onQueueChanged() = publish()

    // ------------------------------------------------------------ notification

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Now playing controls"
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
    }

    private fun buildNotification(): Notification {
        val track = player.current()
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification_music)
            .setContentIntent(openAppIntent())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(player.isPlaying)
            .setShowWhen(false)
            .setStyle(android.app.Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))

        if (track != null) {
            val art = artwork ?: Artwork.forTrack(this, track, sizePx = 512)?.also { artwork = it }
            builder.setContentTitle(track.title)
                .setContentText("${track.subtitle} · ${track.album}")
                .setLargeIcon(art)
                .setSubText(track.album)
        } else {
            builder.setContentTitle("Nothing playing").setContentText("Pick a song from your library")
        }

        val playPause = if (player.isPlaying) {
            R.drawable.ic_pause
        } else {
            R.drawable.ic_play
        }
        builder
            .addAction(notifyAction(R.drawable.ic_previous, "Previous", ACTION_PREVIOUS))
            .addAction(notifyAction(playPause, if (player.isPlaying) "Pause" else "Play", ACTION_TOGGLE))
            .addAction(notifyAction(R.drawable.ic_next, "Next", ACTION_NEXT))
            .addAction(notifyAction(R.drawable.ic_close, "Close", ACTION_STOP_SERVICE))

        return builder.build()
    }

    private fun notifyAction(icon: Int, title: String, actionName: String): Notification.Action =
        Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon),
            title,
            serviceIntent(actionName)
        ).build()

    private fun serviceIntent(actionName: String): PendingIntent {
        return PendingIntent.getService(
            this, actionName.hashCode(),
            Intent(this, PlaybackService::class.java).setAction(actionName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, PlayerActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            this, 7, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun refreshWidget() = runCatching {
        com.lyricssync.app.widget.LyricsWidgetProvider.refresh(this)
    }

    private fun publish() {
        publishMetadata()
        publishState()
        // Nothing to show yet: do not post a permanent "Nothing playing" card
        // just because the service started.
        if (player.current() == null && !player.isPlaying) return
        val notification = buildNotification()
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun publishMetadata() {
        val track = player.current() ?: return
        val art = artwork ?: Artwork.forTrack(this, track, sizePx = 512)?.also { artwork = it }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.subtitle)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, player.durationMs)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .build()
        )
    }

    private fun publishState() {
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    if (player.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    player.positionMs,
                    1f
                )
                .setBufferedPosition(player.positionMs)
                .build()
        )
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    companion object {
        const val CHANNEL = "playback"
        const val NOTIFICATION_ID = 42
        const val ACTION_TOGGLE = "com.lyricssync.app.TOGGLE"
        const val ACTION_NEXT = "com.lyricssync.app.NEXT"
        const val ACTION_PREVIOUS = "com.lyricssync.app.PREVIOUS"
        const val ACTION_STOP_SERVICE = "com.lyricssync.app.STOP_SERVICE"
        const val ACTION_TOGGLE_SHUFFLE = "com.lyricssync.app.TOGGLE_SHUFFLE"
        const val ACTION_CYCLE_REPEAT = "com.lyricssync.app.CYCLE_REPEAT"

        fun start(context: Context) {
            val intent = Intent(context, PlaybackService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure {
                Toast.makeText(context, "Playback service unavailable", Toast.LENGTH_SHORT).show()
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
        }

        fun handle(context: Context, intent: Intent?) {
            val player = PlayerController.get(context)
            when (intent?.action) {
                ACTION_TOGGLE -> player.toggle()
                ACTION_NEXT -> player.next()
                ACTION_PREVIOUS -> player.previous()
            }
        }
    }
}
