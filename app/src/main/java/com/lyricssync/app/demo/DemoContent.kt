package com.lyricssync.app.demo

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.lyricssync.app.media.Track
import java.io.File
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthesised demo tracks so a fresh install has something to play before the
 * user grants media access. Each track is a short loop of four-chord pads with
 * a soft arpeggio, written as a 16-bit PCM WAV file.
 *
 * Rendered on a worker thread; the UI gets the tracks when they are ready.
 */
object DemoContent {

    data class Demo(val title: String, val artist: String, val album: String, val fileName: String, val chords: IntArray, val bpm: Int, val seconds: Int)

    val demos = listOf(
        Demo("Golden Hour", "Lyrics Sync", "Starter Kit", "golden_hour.wav", intArrayOf(0, 5, 7, 5), 84, 96),
        Demo("Midnight Drive", "Lyrics Sync", "Starter Kit", "midnight_drive.wav", intArrayOf(0, 3, 7, 10), 100, 84),
        Demo("Paper Lanterns", "Lyrics Sync", "Starter Kit", "paper_lanterns.wav", intArrayOf(2, 5, 9, 7), 72, 90)
    )

    /** Builds (once) the WAV files inside [dir] and returns them as playable tracks. */
    fun ensureRendered(dir: File): List<Track> {
        if (!dir.exists()) dir.mkdirs()
        return demos.mapIndexed { index, demo ->
            val file = File(dir, demo.fileName)
            if (!file.exists() || file.length() < 1000L) {
                runCatching { render(file, demo) }
            }
            Track(
                id = -(index + 1).toLong(),
                title = demo.title,
                artist = demo.artist,
                album = demo.album,
                albumId = 0L,
                durationMs = demo.seconds * 1000L,
                folder = file.absolutePath,
                uri = "file://${file.absolutePath}",
                trackNumber = index + 1
            )
        }
    }

    fun isDemo(track: Track): Boolean = track.id < 0

    private fun render(file: File, demo: Demo) {
        val sampleRate = 22_050
        val totalSamples = demo.seconds * sampleRate
        val pcm = ShortArray(totalSamples)
        val random = Random(7)

        val chordSeconds = 60.0 / demo.bpm * 4
        var sampleIndex = 0
        var chord = 0
        while (sampleIndex < totalSamples) {
            val root = demo.chords[chord % demo.chords.size]
            val chordSamples = (chordSeconds * sampleRate).toInt()
            val end = minOf(totalSamples, sampleIndex + chordSamples)
            for (i in sampleIndex until end) {
                val t = (i - sampleIndex).toDouble() / sampleRate
                val fade = envelope(t, chordSeconds)
                var value = 0.0
                // Pad: root, fifth, octave, third, slightly detuned for warmth.
                val frequencies = doubleArrayOf(
                    freq(root), freq((root + 7)), freq((root + 12)), freq((root + 16)),
                    freq(root) * 1.003
                )
                for ((voiceIndex, f) in frequencies.withIndex()) {
                    val weight = if (voiceIndex == 4) 0.18 else 0.22
                    value += weight * sin(2 * PI * f * t)
                }
                // Plucked arpeggio on the beat.
                val beat = 60.0 / demo.bpm
                val beatPhase = t % beat
                val pluckEnv = exp(-beatPhase * 7.0)
                val note = freq(root + intArrayOf(12, 16, 19, 24)[((t / beat).toInt()) % 4])
                value += 0.16 * pluckEnv * sin(2 * PI * note * t)
                // Gentle noise shimmer for air.
                value += 0.004 * (random.nextDouble() - 0.5) * fade
                val sample = (value * fade * fade * 0.55 * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767)
                pcm[i] = sample.toShort()
            }
            sampleIndex = end
            chord++
        }
        writeWav(file, pcm, sampleRate)
    }

    /** Soft attack/release so chords do not click. */
    private fun envelope(t: Double, length: Double): Double {
        val attack = 0.06
        val release = 0.25
        val inGain = (t / attack).coerceAtMost(1.0)
        val outGain = ((length - t) / release).coerceIn(0.0, 1.0)
        return minOf(inGain, outGain).coerceIn(0.0, 1.0)
    }

    private fun freq(semitonesFromC: Int): Double = 130.81 * Math.pow(2.0, semitonesFromC / 12.0)

    private fun writeWav(file: File, pcm: ShortArray, sampleRate: Int) {
        val dataSize = pcm.size * 2
        file.outputStream().buffered().use { out ->
            fun writeInt(value: Int) {
                out.write(value and 0xFF)
                out.write((value shr 8) and 0xFF)
                out.write((value shr 16) and 0xFF)
                out.write((value shr 24) and 0xFF)
            }

            fun writeShort(value: Int) {
                out.write(value and 0xFF)
                out.write((value shr 8) and 0xFF)
            }

            out.write("RIFF".toByteArray())
            writeInt(36 + dataSize)
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            writeInt(16)
            writeShort(1) // PCM
            writeShort(1) // mono
            writeInt(sampleRate)
            writeInt(sampleRate * 2)
            writeShort(2)
            writeShort(16)
            out.write("data".toByteArray())
            writeInt(dataSize)
            for (sample in pcm) writeShort(sample.toInt())
        }
    }

    /** Plays a rendered demo file straight to the speaker (used by "preview" in settings). */
    @Suppress("unused")
    fun preview(file: File, seconds: Int = 4) {
        runCatching {
            val bytes = file.readBytes()
            val audio = AudioTrack(
                AudioManager.STREAM_MUSIC,
                22_050,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(bytes.size, 4096),
                AudioTrack.MODE_STATIC
            )
            audio.write(bytes, 0, bytes.size)
            audio.play()
            Thread {
                Thread.sleep(seconds * 1000L)
                runCatching { audio.stop(); audio.release() }
            }.start()
        }
    }
}
