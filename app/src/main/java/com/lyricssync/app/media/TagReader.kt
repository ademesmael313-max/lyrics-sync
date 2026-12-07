package com.lyricssync.app.media

import java.io.File
import java.util.Locale

/**
 * Reads the tags MediaStore does not expose: album artist, composer, genre,
 * lyricist, comment, disc number, embedded-picture presence and (for MP3) the
 * bitstream details shown on a "Song info" sheet.
 *
 * Pure `java.io`, no framework calls, so it can run on any thread and be
 * unit-tested on the JVM. Everything is best-effort: a malformed file yields
 * whatever was readable before the damage, never an exception.
 */
object TagReader {

    /** One row of the info sheet. `editable` marks tags the app can rewrite. */
    data class Field(val label: String, val value: String, val editable: Boolean = false)

    /** Everything known about a file, grouped for display. */
    data class Details(
        val file: List<Field>,
        val tags: List<Field>,
        val audio: List<Field>,
        val library: List<Field>,
        val pictureBytes: Int = 0,
        val format: String = ""
    ) {
        val isEmpty: Boolean get() = tags.isEmpty() && audio.isEmpty()
    }

    // ---------------------------------------------------------------- mp3

    private val ID3_TEXT = mapOf(
        "TPE1" to "Artist",
        "TPE2" to "Album-Artist",
        "TALB" to "Album",
        "TIT2" to "Title",
        "TCOM" to "Composer",
        "TCON" to "Genre",
        "TEXT" to "Lyricist",
        "TRCK" to "Track number",
        "TPOS" to "Disc number",
        "TDRC" to "Year",
        "TYER" to "Year",
        "TSSE" to "Encoding software",
        "TCOP" to "Copyright"
    )

    /** Parses an ID3v2 tag (2.2/2.3/2.4) from [file]. */
    fun readId3(file: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching {
            file.inputStream().buffered().use { input ->
                val header = ByteArray(10)
                if (input.read(header) != 10) return out
                if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) return out
                val version = header[3].toInt() and 0xFF
                val flags = header[5].toInt() and 0xFF
                val size = syncSafe(header, 6)
                val body = ByteArray(size.coerceAtMost(4 * 1024 * 1024))
                var read = 0
                while (read < body.size) {
                    val n = input.read(body, read, body.size - read)
                    if (n <= 0) break
                    read += n
                }
                // Extended header (v2.3/2.4) is skipped: it never holds the text we want.
                var offset = 0
                if (flags and 0x40 != 0 && read > 4) {
                    offset = 4 + beInt(body, 0).let { if (version >= 4) syncSafeAt(body, 0) else it }
                }
                while (offset + 10 <= read) {
                    val idLength = if (version == 2) 3 else 4
                    val frameId = String(body, offset, idLength, Charsets.ISO_8859_1)
                    if (frameId.isBlank() || frameId[0] == '\u0000') break
                    val frameSize = if (version == 2) {
                        ((body[offset + 3].toInt() and 0xFF) shl 16) or
                            ((body[offset + 4].toInt() and 0xFF) shl 8) or
                            (body[offset + 5].toInt() and 0xFF)
                    } else if (version >= 4) {
                        syncSafeAt(body, offset + 4)
                    } else {
                        beInt(body, offset + 4)
                    }
                    val headerSize = if (version == 2) 6 else 10
                    val start = offset + headerSize
                    val end = (start + frameSize).coerceAtMost(read)
                    if (frameSize <= 0 || end <= start) { offset = start; if (frameSize <= 0) break else continue }
                    val frame = body.copyOfRange(start, end)
                    val name = when (frameId) {
                        "APIC", "PIC" -> "Artwork"
                        "USLT" -> "Lyricist"
                        "COMM" -> "Comment"
                        else -> ID3_TEXT[frameId]
                    }
                    if (name != null) {
                        when (frameId) {
                            "APIC" -> out["Artwork"] = "embedded (${frame.size} bytes)"
                            "PIC" -> out["Artwork"] = "embedded (${frame.size} bytes)"
                            else -> {
                                val text = decodeText(frame)
                                if (text.isNotBlank()) out.putIfAbsent(name, text)
                            }
                        }
                    }
                    offset = end
                }
            }
        }
        return out
    }

    /** ID3 text frame: encoding byte, optional language for USLT/COMM, then text. */
    private fun decodeText(frame: ByteArray): String {
        if (frame.size < 2) return ""
        var start = 1
        val encoding = frame[0].toInt() and 0xFF
        // USLT / COMM carry a 3-byte language plus a description.
        return runCatching {
            val charset = when (encoding) {
                1 -> Charsets.UTF_16
                2 -> Charsets.UTF_16BE
                3 -> Charsets.UTF_8
                else -> Charsets.ISO_8859_1
            }
            var raw = String(frame, start, frame.size - start, charset)
            // Strip the description terminator for USLT/COMM frames.
            if (raw.length > 1 && raw[0] == '\u0000') raw = raw.substring(1)
            raw.replace("\u0000", " ").trim()
        }.getOrDefault("")
    }

    private fun syncSafe(header: ByteArray, at: Int): Int =
        ((header[at].toInt() and 0x7F) shl 21) or
            ((header[at + 1].toInt() and 0x7F) shl 14) or
            ((header[at + 2].toInt() and 0x7F) shl 7) or
            (header[at + 3].toInt() and 0x7F)

    private fun syncSafeAt(body: ByteArray, at: Int): Int =
        if (at + 4 > body.size) 0 else syncSafe(body, at)

    private fun beInt(body: ByteArray, at: Int): Int =
        if (at + 4 > body.size) 0
        else ((body[at].toInt() and 0xFF) shl 24) or
            ((body[at + 1].toInt() and 0xFF) shl 16) or
            ((body[at + 2].toInt() and 0xFF) shl 8) or
            (body[at + 3].toInt() and 0xFF)

    // ---------------------------------------------------------------- mp3 frame

    /** Bitrate / sample rate / channels / encoding from the first MPEG frame. */
    data class MpegFrame(
        val bitrateKbps: Int?,
        val sampleRateHz: Int?,
        val channels: String?,
        val encoding: String?,
        val bitDepth: Int?
    )

    private val BITRATES_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val BITRATES_V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
    private val SAMPLE_RATES = mapOf(
        3 to intArrayOf(44100, 48000, 32000),
        2 to intArrayOf(22050, 24000, 16000),
        0 to intArrayOf(11025, 12000, 8000)
    )

    /** Walks past the ID3 tag and finds the first valid MPEG audio frame header. */
    fun readMpegFrame(file: File): MpegFrame? = runCatching {
        file.inputStream().buffered().use { input ->
            val header = ByteArray(10)
            var skip = 0L
            if (input.read(header) == 10 && header[0] == 'I'.code.toByte() &&
                header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()
            ) {
                skip = 10L + syncSafe(header, 6)
            }
            if (skip > 0) input.skip(skip)
            val buffer = ByteArray(4096)
            val read = input.read(buffer)
            if (read < 4) return null
            for (i in 0 until read - 4) {
                if ((buffer[i].toInt() and 0xFF) != 0xFF) continue
                val b1 = buffer[i + 1].toInt() and 0xFF
                if (b1 and 0xE0 != 0xE0) continue
                val versionBits = (b1 shr 3) and 0x03
                val layerBits = (b1 shr 1) and 0x03
                if (layerBits != 0x01) continue // Layer III only for the table below
                val b2 = buffer[i + 2].toInt() and 0xFF
                val bitrateIndex = (b2 shr 4) and 0x0F
                val sampleIndex = (b2 shr 2) and 0x03
                if (bitrateIndex == 0 || bitrateIndex == 0x0F || sampleIndex == 3) continue
                val table = if (versionBits == 3) BITRATES_V1_L3 else BITRATES_V2_L3
                val b3 = buffer[i + 3].toInt() and 0xFF
                val channelMode = (b3 shr 6) and 0x03
                val encoding = when (versionBits) {
                    3 -> "MPEG-1 Layer 3"
                    2 -> "MPEG-2 Layer 3"
                    else -> "MPEG-2.5 Layer 3"
                }
                return MpegFrame(
                    bitrateKbps = table[bitrateIndex],
                    sampleRateHz = SAMPLE_RATES[versionBits]?.getOrNull(sampleIndex),
                    channels = if (channelMode == 3) "Mono" else "Stereo",
                    encoding = encoding,
                    bitDepth = 16
                )
            }
            null
        }
    }.getOrNull()

    /** Compact frequency label: 60 Hz, 3 kHz. */
    fun hertzLabel(hz: Int): String =
        if (hz >= 1000) String.format(Locale.US, "%.0f kHz", hz / 1000f).replace(".0", "")
        else "$hz Hz"

    fun bytesLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
