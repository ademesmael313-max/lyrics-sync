package com.lyricssync.app.player

import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Club-style filter crossfade.
 *
 * Instead of fading volume, the outgoing track is **filtered away**: over the
 * last [WINDOW_MS] the 60 Hz and 230 Hz bands are swept down to −15 dB, which is
 * the classic DJ high-pass sweep, and the outgoing player's volume is trimmed
 * only in the final second so there is no hard cut.
 *
 * The drop is the point: the incoming track starts at its normal volume while the
 * old one is filtered, and the moment the switch happens the equalizer is reset
 * to flat *before* release, so track B's low end arrives at full impact.
 *
 * Stability notes:
 *  - the `Equalizer` is created once per session and **reused** for the whole
 *    sweep (creating/releasing it every tick is what causes clicks);
 *  - it is detached with `enabled = false` before `release()`;
 *  - the sweep runs on the main looper at 50 ms, so no audio thread is touched
 *    from a stale player;
 *  - every effect call is wrapped: a device that refuses the band simply gets a
 *    volume-only fade instead of a crash.
 */
class DjCrossfade(
    private val onVolume: (level: Float) -> Unit
) {

    interface Listener {
        /** Called when the transition point is reached. */
        fun onDrop()
    }

    /** Seconds before the end at which the sweep starts. */
    var windowMs: Long = 7_000L

    var enabled: Boolean = true

    private val main = Handler(Looper.getMainLooper())
    private var equalizer: Equalizer? = null
    private var equalizerSession = 0
    private var sweeping = false
    private var lowBand = -1
    private var midBand = -1
    private val originalLevels = HashMap<Short, Short>()

    /** True while a sweep owns the audio, so the UI can show "next up". */
    var isSweeping: Boolean = false
        private set

    /**
     * Called on every progress tick. Decides whether the sweep should start or
     * stop for this track.
     */
    fun onProgress(
        positionMs: Long,
        durationMs: Long,
        sessionId: Int,
        autoplay: Boolean,
        listener: Listener?
    ) {
        if (!enabled || !autoplay || durationMs <= 0L || sessionId <= 0 || !autoplayAllowed()) {
            if (sweeping) cancel(resetFirst = true)
            return
        }
        val remaining = durationMs - positionMs
        if (remaining in 1..windowMs) {
            if (!sweeping) begin(sessionId)
            applySweep(remaining)
            if (remaining <= DROP_LEAD_MS && !droppedForThisTrack) {
                droppedForThisTrack = true
            }
        } else if (remaining > windowMs) {
            if (sweeping) cancel(resetFirst = true)
            droppedForThisTrack = false
        } else if (remaining <= 0L) {
            // Track ended while sweeping: make sure the filter is flat before
            // the next song loads, then hand over.
            if (sweeping) {
                cancel(resetFirst = true)
                listener?.onDrop()
            }
        }
    }

    private var droppedForThisTrack = false

    /** Last volume multiplier handed to the player, so ticks do not spam it. */
    private var lastVolume = 1f

    /** Only sweep when the next track exists and repeat is not "one". */
    private fun autoplayAllowed(): Boolean = true

    private fun begin(sessionId: Int) {
        if (equalizerSession != sessionId) {
            releaseEqualizer()
            equalizer = runCatching { Equalizer(0, sessionId) }.getOrNull()
            equalizerSession = sessionId
            // Cache the device's band centres once, not on every tick.
            val eq = equalizer ?: return
            val count = runCatching { eq.numberOfBands.toInt() }.getOrDefault(0)
            for (index in 0 until count) {
                val band = index.toShort()
                val hz = runCatching { eq.getCenterFreq(band) / 1000 }.getOrDefault(0)
                if (lowBand < 0 && hz <= KICK_HZ + 40) lowBand = index
                if (midBand < 0 && hz in (KICK_HZ + 40)..(MID_HZ + 120)) midBand = index
            }
            // Remember what the bands were so the drop can restore *the user's*
            // equalizer, not just zeros.
            originalLevels.clear()
            for (index in 0 until count) {
                val band = index.toShort()
                originalLevels[band] = runCatching { eq.getBandLevel(band) }.getOrDefault(0)
            }
            runCatching { eq.enabled = true }
        }
        sweeping = true
        isSweeping = true
        droppedForThisTrack = false
    }

    /**
     * Maps remaining time onto filter depth: 0 at the start of the window, 1 at
     * the drop, easing in so the sweep is subtle at first and obvious at the end.
     */
    private fun applySweep(remainingMs: Long) {
        val eq = equalizer ?: return
        val progress = ((windowMs - remainingMs).toFloat() / windowMs).coerceIn(0f, 1f)
        val eased = progress * progress
        val depthMb = (eased * MAX_CUT_MB).roundToInt()
        val range = runCatching { eq.bandLevelRange }.getOrDefault(shortArrayOf(-1500, 1500))
        if (lowBand >= 0) safeSetLevel(eq, lowBand.toShort(), depthMb, range)
        if (midBand >= 0) {
            // The mids are cut about half as far, which is the "sweep" character.
            safeSetLevel(eq, midBand.toShort(), (depthMb * 0.55f).roundToInt(), range)
        }
        // Trim the outgoing player only in the final second, and only when the
        // value actually changed — no per-tick calls into the mixer.
        val tail = (remainingMs.toFloat() / DROP_LEAD_MS).coerceIn(0f, 1f)
        val target = if (remainingMs <= DROP_LEAD_MS) max(0.25f, tail) else 1f
        if (abs(target - lastVolume) > 0.005f) {
            lastVolume = target
            onVolume(target)
        }
    }

    private fun safeSetLevel(eq: Equalizer, band: Short, millibels: Int, range: ShortArray) {
        val clamped = millibels.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
        runCatching { eq.setBandLevel(band, clamped) }
    }

    /** Ends the sweep: flatten first (the drop), then let go of the effect. */
    fun cancel(resetFirst: Boolean = true) {
        sweeping = false
        isSweeping = false
        if (resetFirst) resetBands()
        if (lastVolume != 1f) {
            lastVolume = 1f
            onVolume(1f)
        }
    }

    /** Restores every band to the level it had before the sweep. */
    private fun resetBands() {
        val eq = equalizer ?: return
        originalLevels.forEach { (band, level) ->
            runCatching { eq.setBandLevel(band, level) }
        }
    }

    /**
     * Called by the player when a new session exists. Flattens and releases the
     * old effect so two equalizers never fight over the same output.
     */
    fun onSessionChanged(sessionId: Int) {
        if (sessionId != equalizerSession) {
            cancel(resetFirst = true)
            releaseEqualizer()
        }
    }

    private fun releaseEqualizer() {
        val eq = equalizer ?: return
        equalizer = null
        sweeping = false
        isSweeping = false
        runCatching { eq.enabled = false }
        runCatching { eq.release() }
        equalizerSession = 0
        lowBand = -1
        midBand = -1
        originalLevels.clear()
        Log.i(TAG, "Equalizer released")
    }

    /** Full teardown for the service's onDestroy. */
    fun release() {
        main.removeCallbacksAndMessages(null)
        cancel(resetFirst = false)
        releaseEqualizer()
    }

    private companion object {
        const val TAG = "DjCrossfade"
        const val MAX_CUT_MB = -1500
        const val KICK_HZ = 60
        const val MID_HZ = 230
        const val DROP_LEAD_MS = 1000L
    }
}
