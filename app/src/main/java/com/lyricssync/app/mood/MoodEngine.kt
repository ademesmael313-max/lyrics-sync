package com.lyricssync.app.mood

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.lyricssync.app.haptics.BassPeakDetector
import kotlin.math.abs

/**
 * The Mood Engine: listens to what is playing and decides how the interface should
 * *feel*.
 *
 * Detection runs on the player's own audio session, so it follows the actual
 * waveform rather than guessing from the title. Every frame it measures three
 * things — low/mid/high band energy from the FFT, and loudness from the waveform —
 * smooths them (a 0.18 s EMA, so a single snare cannot flip the mood) and then
 * classifies:
 *
 *  - **Energetic** — loud, bass-heavy, bright: crimson and amber, fast pulse, sparks.
 *  - **Calm** — mid energy, soft top end: teal, slow drift.
 *  - **Melancholy** — quiet and dark: indigo and royal violet, slow breathing, snow.
 *  - **Neutral** — everything between.
 *
 * A new mood has to hold for [SWITCH_HOLD_MS] before it is reported, so the UI
 * never strobes between two classes on a busy chorus.
 *
 * When the capture permission is missing the engine falls back to the album art:
 * a dark, desaturated cover reads as melancholy, a bright saturated one as energy.
 * That is a genuine signal (covers are designed to match the record) and it needs
 * no permission at all, so the feature still works on a fresh install.
 */
class MoodEngine(private val context: Context) {

    fun interface Listener {
        /** Called on the main thread whenever the mood changes or the energy moves. */
        fun onMood(mood: Mood, energy: Float, live: Boolean)
    }

    private var visualizer: Visualizer? = null
    private var sessionId = 0
    private var running = false
    private var listener: Listener? = null

    /** Cheap channel for the live energy, called on the engine's own thread. */
    var listenerEnergy: ((Float) -> Unit)? = null

    private var low = 0f
    private var mid = 0f
    private var high = 0f
    private var loudness = 0f
    private var previousSpectrum: ByteArray? = null

    private var reported = Mood.NEUTRAL
    private var candidate = Mood.NEUTRAL
    private var candidateSince = 0L
    private var lastReportAt = 0L

    /** True when the current mood came from the audio, not from the artwork. */
    var isLive: Boolean = false
        private set

    val mood: Mood get() = reported

    /** Smoothed 0..1 energy, for a meter or the pulse speed. */
    val energy: Float
        get() = (low * 0.55f + mid * 0.3f + high * 0.15f).coerceIn(0f, 1f)

    fun hasCapture(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Attaches to [sessionId]. Returns false when the device refuses a visualizer,
     * in which case the caller should fall back to [fromArtwork].
     */
    fun start(sessionId: Int, listener: Listener): Boolean {
        this.listener = listener
        if (sessionId <= 0 || !hasCapture()) return false
        if (running && this.sessionId == sessionId) return true
        stop()
        val created = runCatching {
            Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(
                            visualizer: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (waveform == null || !running) return
                            var sum = 0L
                            waveform.forEach { sample ->
                                val v = (sample.toInt() and 0xFF) - 128
                                sum += v * v
                            }
                            val rms = Math.sqrt(sum.toDouble() / waveform.size) / 128.0
                            loudness += ((rms.toFloat()).coerceIn(0f, 1f) - loudness) * SMOOTH
                        }

                        override fun onFftDataCapture(
                            visualizer: Visualizer?,
                            fft: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (fft == null || !running) return
                            // Visualizer reports milliHertz (44100000 = 44.1 kHz).
                            val hz = samplingRate / 1000
                            val size = fft.size
                            val bandLow = BassPeakDetector.bandEnergy(fft, hz, size, 20, 160)
                            val bandMid = BassPeakDetector.bandEnergy(fft, hz, size, 160, 2000)
                            val bandHigh = BassPeakDetector.bandEnergy(fft, hz, size, 2000, 12000)
                            low += (bandLow - low) * SMOOTH
                            mid += (bandMid - mid) * SMOOTH
                            high += (bandHigh - high) * SMOOTH
                            previousSpectrum = fft.copyOf()
                        }
                    },
                    Visualizer.getMaxCaptureRate(),
                    true,
                    true
                )
                enabled = true
            }
        }.getOrNull()
        if (created == null) {
            Log.i(TAG, "No visualizer for mood detection; using artwork heuristics")
            return false
        }
        visualizer = created
        this.sessionId = sessionId
        running = true
        isLive = true
        reported = Mood.NEUTRAL
        candidate = Mood.NEUTRAL
        candidateSince = SystemClock.uptimeMillis()
        return true
    }

    /**
     * Call on every UI tick: classifies the smoothed bands and reports a change
     * once it has held for [SWITCH_HOLD_MS]. Cheap (a handful of floats).
     */
    fun tick() {
        if (!running) return
        val now = SystemClock.uptimeMillis()
        val classified = classify(energy, brightness, loudness)
        if (classified != candidate) {
            candidate = classified
            candidateSince = now
        }
        val settled = now - candidateSince >= SWITCH_HOLD_MS
        if (settled && candidate != reported) {
            reported = candidate
            listener?.onMood(reported, energy, true)
            lastReportAt = now
        } else if (now - lastReportAt > REPORT_INTERVAL_MS) {
            lastReportAt = now
            // Energy keeps moving even when the class does not: let the glow breathe.
            listener?.onMood(reported, energy, true)
        }
        // Keep the badge's energy bright without repainting the whole sheet.
        listenerEnergy?.invoke(energy)
    }

    /** How much of the top end there is relative to the low end, 0..1. */
    private val brightness: Float
        get() = (high / (low + mid + high + 0.02f)).coerceIn(0f, 1f)

    fun stop() {
        running = false
        isLive = false
        val current = visualizer
        visualizer = null
        runCatching {
            current?.enabled = false
            current?.release()
        }
        low = 0f
        mid = 0f
        high = 0f
        loudness = 0f
        previousSpectrum = null
        sessionId = 0
    }

    fun release() {
        stop()
        listener = null
    }

    companion object {
        private const val TAG = "MoodEngine"

        /** EMA weight per frame: about a fifth of a second of memory at 20 fps. */
        private const val SMOOTH = 0.18f

        /** A new class must survive this long before the UI switches to it. */
        private const val SWITCH_HOLD_MS = 1_400L

        private const val REPORT_INTERVAL_MS = 450L

        /** Old classifier thresholds, kept public for the tests and the legend. */
        fun classify(energy: Float, brightness: Float, loudness: Float): Mood = when {
            energy > 0.56f || (loudness > 0.52f && energy > 0.42f) -> Mood.ENERGETIC
            energy < 0.20f && loudness < 0.30f -> Mood.MELANCHOLY
            energy < 0.36f -> if (brightness < 0.42f) Mood.MELANCHOLY else Mood.CALM
            energy < 0.52f -> Mood.CALM
            else -> Mood.NEUTRAL
        }

        /**
         * Permission-free fallback: reads the mood off the cover.
         *
         * A cover that is dark and desaturated belongs to a melancholy record; a
         * bright, high-contrast one to an energetic one. Averaged over a 12×12
         * sample so a single bright logo cannot decide it.
         */
        fun fromArtwork(artwork: Bitmap?): Mood {
            if (artwork == null) return Mood.NEUTRAL
            val small = Bitmap.createScaledBitmap(artwork, 12, 12, false)
            var luminance = 0.0
            var saturation = 0.0
            val pixels = IntArray(144)
            small.getPixels(pixels, 0, 12, 0, 0, 12, 12)
            pixels.forEach { pixel ->
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                luminance += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                saturation += if (max == 0) 0.0 else (max - min).toDouble() / max
            }
            small.recycle()
            val lum = luminance / 144.0
            val sat = saturation / 144.0
            return when {
                lum < 0.28 && sat < 0.45 -> Mood.MELANCHOLY
                lum > 0.55 && sat > 0.5 -> Mood.ENERGETIC
                sat < 0.3 -> Mood.CALM
                else -> Mood.NEUTRAL
            }
        }

        /** 0..1 how much the two moods differ, used to damp the cross-fade. */
        fun distance(a: Mood, b: Mood): Float =
            if (a == b) 0f else (abs(a.ordinal - b.ordinal) / 3f).coerceIn(0f, 1f)
    }
}

/**
 * A mood: the colours the screen wears, how fast it breathes, and what floats in it.
 *
 * Every value here is a design decision, not a measured one, so they live together
 * where they can be tuned against a screenshot.
 */
enum class Mood(
    val label: String,
    /** Background gradient, top → bottom. */
    val top: Int,
    val bottom: Int,
    /** The breathing bloom that sits behind the artwork. */
    val glow: Int,
    /** Secondary bloom, usually warmer, for the energetic side. */
    val glowAlt: Int,
    /** Tint applied to the active lyric line. */
    val lyric: Int,
    /** Seconds per breath: slow for melancholy, fast for energy. */
    val breathSeconds: Float,
    val particle: Particle
) {
    MELANCHOLY(
        "Melancholy",
        0xFF0A0E2A.toInt(), 0xFF05060F.toInt(),
        0xFF4B3FD1.toInt(), 0xFF2A2470.toInt(),
        0xFFC9D2FF.toInt(), 7.0f, Particle.SNOW
    ),
    CALM(
        "Calm",
        0xFF0A1A20.toInt(), 0xFF050B0E.toInt(),
        0xFF2E7F8A.toInt(), 0xFF1B4A52.toInt(),
        0xFFCFEAEF.toInt(), 5.0f, Particle.SNOW
    ),
    NEUTRAL(
        "Neutral",
        0xFF12141A.toInt(), 0xFF07080B.toInt(),
        0xFF5A6072.toInt(), 0xFF33374A.toInt(),
        0xFFEDEFF5.toInt(), 4.0f, Particle.DUST
    ),
    ENERGETIC(
        "Energetic",
        0xFF1B0605.toInt(), 0xFF0A0303.toInt(),
        0xFFFF3B2F.toInt(), 0xFFFFA33B.toInt(),
        0xFFFFE0CE.toInt(), 1.5f, Particle.SPARKS
    );

    /** Colour for the "Mood detected" badge, a little brighter than the glow. */
    val badge: Int
        get() = when (this) {
            MELANCHOLY -> 0xFFB9A8FF.toInt()
            CALM -> 0xFF9FE3EA.toInt()
            NEUTRAL -> 0xFFD6DBE6.toInt()
            ENERGETIC -> 0xFFFFB25A.toInt()
        }

    /** Moods are ordered calm → intense, which is what the legend draws. */
    companion object {
        val legible get() = listOf(MELANCHOLY, CALM, NEUTRAL, ENERGETIC)
    }
}

/** What drifts in a mood's backdrop. */
enum class Particle { SNOW, SPARKS, DUST }

/** Convenience for a muted version of a mood colour, used by the legend dots. */
fun muted(color: Int, factor: Float): Int {
    val a = (Color.alpha(color))
    val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
    val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
    val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
    return Color.argb(a, r, g, b)
}
