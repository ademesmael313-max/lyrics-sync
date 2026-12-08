package com.lyricssync.app.haptics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Turns kick drums into haptics.
 *
 * Pipeline: `Visualizer` on the player's audio session → 20–120 Hz band energy →
 * [BassPeakDetector] → vibration primitive.
 *
 * Everything that can leak is owned here and released explicitly: the visualizer
 * and its capture thread are torn down in [stop], and the engine refuses to start
 * twice. [RECORD_AUDIO] is needed because `Visualizer` is part of the capture
 * API even though it only reads the app's own output; [VIBRATE] for the motor.
 */
class HapticBassEngine(private val context: Context) {

    private var visualizer: Visualizer? = null
    private var vibrator: Vibrator? = null
    private val detector = BassPeakDetector()

    private var previousSpectrum: ByteArray? = null
    private var sessionId = 0
    private var running = false

    /** Motor strength multiplier, 0..1, from the settings slider. */
    var intensity: Float = 0.7f
        set(value) { field = value.coerceIn(0f, 1f) }

    /** Last detection, for a small UI meter (hits per minute). */
    var hits: Int = 0
        private set

    fun canRun(): Boolean = hasPermission(Manifest.permission.RECORD_AUDIO) &&
        (hasPermission(Manifest.permission.VIBRATE) || vibrator?.hasVibrator() == true)

    fun isRunning(): Boolean = running && visualizer != null

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun vibrator(): Vibrator? {
        if (vibrator != null) return vibrator
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            manager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        return vibrator
    }

    /**
     * Attaches to [audioSessionId] and starts listening. Safe to call repeatedly:
     * an existing visualizer on the same session is kept, on a different session
     * it is released first (that is what happens on every track change).
     */
    fun start(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (!canRun()) {
            Log.i(TAG, "Haptic engine not started: permission or motor missing")
            return
        }
        if (running && sessionId == audioSessionId && visualizer != null) return
        stop()
        sessionId = audioSessionId
        detector.reset()
        previousSpectrum = null
        hits = 0

        val created = runCatching {
            Visualizer(audioSessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(
                            visualizer: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) = Unit

                        override fun onFftDataCapture(
                            visualizer: Visualizer?,
                            fft: ByteArray?,
                            samplingRate: Int
                        ) {
                            if (fft == null || !running) return
                            analyse(fft, samplingRate)
                        }
                    },
                    // Max rate (~20 fps) is what beat detection needs; halving it
                    // would miss kicks.
                    Visualizer.getMaxCaptureRate(),
                    false,
                    true
                )
                enabled = true
            }
        }.getOrNull()

        if (created == null) {
            Log.w(TAG, "Visualizer unavailable for session $audioSessionId")
            return
        }
        visualizer = created
        running = true
    }

    /** Called on the visualizer's capture thread. */
    private fun analyse(fft: ByteArray, samplingRate: Int) {
        // Visualizer reports the capture rate in milliHertz (44100000 = 44.1 kHz).
        val rateHz = samplingRate / 1000
        val energy = BassPeakDetector.bandEnergy(
            fft = fft,
            sampleRate = rateHz,
            fftSize = fft.size
        )
        val share = BassPeakDetector.bassShare(fft, previousSpectrum, rateHz, fft.size)
        previousSpectrum = fft.copyOf()

        // A kick is a *low-band* rise. If most of the new energy is up top, the
        // transient was a hat, a snare or speech — no thump.
        val bassDominant = share >= BASS_SHARE_GATE
        val hit = detector.accept(energy, android.os.SystemClock.uptimeMillis())
        if (hit != null && bassDominant) {
            hits++
            fire(hit.strength * intensity)
        }
    }

    /** Fires the actual vibration, using primitives on API 31+. */
    private fun fire(strength: Float) {
        val amplitude = (strength.coerceIn(0.15f, 1f) * 255f).toInt().coerceIn(1, 255)
        val vibrator = vibrator() ?: return
        if (!vibrator.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vibrator.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_THUD,
                    VibrationEffect.Composition.PRIMITIVE_CLICK
                )
            ) {
                // A thud carries the body of the kick; a click adds the beater.
                val composition = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, strength.coerceIn(0.1f, 1f))
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f * strength, 12)
                    .compose()
                vibrator.vibrate(composition)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // One-shot with amplitude: short, so consecutive kicks stay distinct.
                vibrator.vibrate(
                    VibrationEffect.createOneShot(THUMP_MS, amplitude)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(THUMP_MS)
            }
        }
    }

    /** Releases the visualizer and its capture thread. Safe to call repeatedly. */
    fun stop() {
        running = false
        val current = visualizer
        visualizer = null
        runCatching {
            current?.enabled = false
            current?.release()
        }
        previousSpectrum = null
        detector.reset()
    }

    /** Convenience for lifecycle owners: stop everything and drop the vibrator. */
    fun release() {
        stop()
        vibrator = null
    }

    private companion object {
        const val TAG = "HapticBassEngine"
        const val THUMP_MS = 28L

        /** At least this much of the new spectral energy must sit in 20–120 Hz. */
        const val BASS_SHARE_GATE = 0.34f
    }
}
