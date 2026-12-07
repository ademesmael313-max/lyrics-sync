package com.lyricssync.app.player

import android.os.Handler
import android.os.Looper

/**
 * Pauses playback after a delay or after N songs, then reports its status so
 * the sleep sheet can show a countdown.
 */
class SleepTimer(private val onExpire: () -> Unit) {

    private val handler = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private var remainingSongs = 0
    private var ticker: ((Long) -> Unit)? = null

    val isArmed: Boolean get() = deadline > 0L || remainingSongs > 0

    val minutesLeft: Int
        get() = if (deadline == 0L) 0 else ((deadline - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0)

    private val tick = object : Runnable {
        override fun run() {
            if (deadline == 0L) return
            val left = deadline - System.currentTimeMillis()
            if (left <= 0L) {
                clear()
                onExpire()
                ticker?.invoke(0L)
            } else {
                ticker?.invoke(left)
                handler.postDelayed(this, 1000L)
            }
        }
    }

    fun startTimer(minutes: Int, onTick: (Long) -> Unit) {
        clear()
        deadline = System.currentTimeMillis() + minutes * 60_000L
        ticker = onTick
        handler.post(tick)
    }

    fun startSongCount(songs: Int) {
        clear()
        remainingSongs = songs.coerceAtLeast(1)
    }

    fun onSongFinished(): Boolean {
        if (remainingSongs <= 0) return false
        remainingSongs--
        if (remainingSongs == 0) {
            clear()
            onExpire()
            return true
        }
        return false
    }

    fun clear() {
        handler.removeCallbacks(tick)
        deadline = 0L
        remainingSongs = 0
        ticker = null
    }

    fun statusText(): String = when {
        deadline > 0L -> "Stops in ${minutesLeft.coerceAtLeast(1)} min"
        remainingSongs > 0 -> "Stops after $remainingSongs more song${if (remainingSongs == 1) "" else "s"}"
        else -> "Off"
    }
}
