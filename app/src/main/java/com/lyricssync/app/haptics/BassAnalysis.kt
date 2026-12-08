package com.lyricssync.app.haptics

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure peak detector for the bass band, kept free of Android APIs so the
 * threshold maths can be unit-tested on the JVM.
 *
 * The detector works on the **energy** of the 20–120 Hz bins (not on the raw
 * magnitude), because a kick reads as a sudden rise in energy, while a sustained
 * sub-bass note reads as *steady* energy that should not buzz.
 *
 * Two gates must open for a hit:
 *  1. energy above a **dynamic threshold** — a slow-moving average of recent
 *     energy times [sensitivity], so quiet passages still trigger and loud
 *     passages do not trigger on every frame;
 *  2. a **rise**, energy must exceed the recent floor by [riseRatio], which is
 *     what rejects continuous bass.
 *
 * Between hits a refractory window is enforced ([minIntervalMs]) so a single kick
 * can never fire twice.
 */
class BassPeakDetector(
    var sensitivity: Float = 1.35f,
    var riseRatio: Float = 1.18f,
    var minIntervalMs: Long = 110L,
    /** Energy below this never triggers, regardless of the average. */
    var floor: Float = 0.06f
) {

    /** Running average of the bass energy, the adaptive part of the threshold. */
    var average: Float = 0f
        private set

    /** Recent minimum, used to judge "this is a rise". */
    var floorEnergy: Float = 0f
        private set

    private var lastHitMs = Long.MIN_VALUE

    data class Hit(val strength: Float, val energy: Float)

    fun reset() {
        average = 0f
        floorEnergy = 0f
        lastHitMs = Long.MIN_VALUE
    }

    /**
     * Feeds one analysis frame.
     *
     * @param bassEnergy normalised 0..1 energy of the 20–120 Hz band
     * @param nowMs frame timestamp
     * @return a [Hit] when a beat is detected, otherwise null
     */
    fun accept(bassEnergy: Float, nowMs: Long): Hit? {
        val energy = bassEnergy.coerceIn(0f, 1f)

        // Adaptive threshold: slow rise, faster fall, so a loud chorus does not
        // permanently desensitise the detector.
        average = if (average == 0f) energy else average + (energy - average) * 0.12f
        floorEnergy = if (floorEnergy == 0f) energy else min(floorEnergy + 0.004f, energy)

        val threshold = max(floor, average * sensitivity)
        val isRise = energy > floorEnergy * riseRatio
        val loudEnough = energy > threshold
        val allowed = nowMs - lastHitMs >= minIntervalMs

        if (!(isRise && loudEnough && allowed)) return null

        lastHitMs = nowMs
        floorEnergy = energy
        // Strength: how far above the threshold, mapped to 0..1 for the motor.
        val excess = (energy - threshold) / (1f - threshold).coerceAtLeast(0.01f)
        val strength = (0.35f + 0.65f * excess.coerceIn(0f, 1f))
            .coerceIn(0f, 1f)
        return Hit(strength, energy)
    }

    companion object {
        /**
         * Energy of the low band from a full FFT byte spectrum.
         *
         * `Visualizer` hands back magnitudes mapped to 0..255 (already in dB-ish
         * form on most devices), so the band energy is their mean, normalised.
         *
         * @param fft magnitudes, low frequency first
         * @param sampleRate playback sample rate in Hz
         * @param fftSize size of the FFT window (== fft.size)
         * @param lowHz band start
         * @param highHz band end
         */
        fun bandEnergy(
            fft: ByteArray,
            sampleRate: Int,
            fftSize: Int,
            lowHz: Int = 20,
            highHz: Int = 120
        ): Float {
            if (fft.isEmpty() || sampleRate <= 0 || fftSize <= 0) return 0f
            // Each bin covers sampleRate / 2 / (fftSize / 2) Hz... which is
            // sampleRate / fftSize. Keep the maths explicit.
            val hzPerBin = sampleRate.toDouble() / fftSize
            if (hzPerBin <= 0.0) return 0f
            val firstBin = (lowHz / hzPerBin).toInt().coerceAtLeast(1)
            val lastBin = (highHz / hzPerBin).toInt().coerceIn(firstBin, fft.size - 1)
            var sum = 0L
            var count = 0
            for (bin in firstBin..lastBin) {
                sum += (fft[bin].toInt() and 0xFF)
                count++
            }
            if (count == 0) return 0f
            val mean = sum.toDouble() / count
            // 255 is the top of the scale; the square root makes soft kicks count.
            return (Math.sqrt(mean / 255.0)).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Share of the newly added spectral energy that landed in the bass band,
         * 0..1. A kick puts most of its *new* energy low; a hat, a snare or
         * speech adds brightness, so their share stays small. This is the gate
         * that keeps the motor from buzzing on everything.
         */
        fun bassShare(
            current: ByteArray,
            previous: ByteArray?,
            sampleRate: Int,
            fftSize: Int,
            lowHz: Int = 20,
            highHz: Int = 120
        ): Float {
            if (previous == null || previous.size != current.size || sampleRate <= 0 || fftSize <= 0) return 0f
            val hzPerBin = sampleRate.toDouble() / fftSize
            if (hzPerBin <= 0.0) return 0f
            val firstBin = (lowHz / hzPerBin).toInt().coerceAtLeast(1)
            val lastBin = (highHz / hzPerBin).toInt().coerceIn(firstBin, current.size - 1)
            var lowRise = 0L
            var allRise = 0L
            for (i in current.indices) {
                val delta = (current[i].toInt() and 0xFF) - (previous[i].toInt() and 0xFF)
                if (delta <= 0) continue
                allRise += delta
                if (i in firstBin..lastBin) lowRise += delta
            }
            if (allRise <= 0L) return 0f
            return (lowRise.toFloat() / allRise).coerceIn(0f, 1f)
        }

        /**
         * Overall spectral flux, used to reject frames where the "rise" came from
         * broadband noise (a cymbal, speech) rather than a kick.
         */
        fun spectralFlux(current: ByteArray, previous: ByteArray?): Float {
            if (previous == null || previous.size != current.size) return 0f
            var positive = 0L
            var total = 0L
            for (i in current.indices) {
                val delta = (current[i].toInt() and 0xFF) - (previous[i].toInt() and 0xFF)
                if (delta > 0) positive += delta
                total += abs(delta)
            }
            if (total == 0L) return 0f
            return (positive.toFloat() / total).coerceIn(0f, 1f)
        }
    }
}
