package com.lyricssync.app.lrc

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** A timed lyric document found somewhere else, with a short provenance label. */
data class FoundLyrics(
    val text: String,
    val source: String,
    val fromNetwork: Boolean
)

/**
 * Fetches word-timed lyrics for a song.
 *
 * Two public sources are used, in order:
 *  1. **LRCLIB** (`lrclib.net`) — a free, key-less database of `.lrc` files that
 *     ships real per-line timestamps (`syncedLyrics`).
 *  2. **LRCLIB by title search** — same API, used when the exact artist/duration
 *     lookup misses, then the best candidate is picked by duration and names.
 *  3. **Lyrics.ovh** — a plain-text fallback for songs LRCLIB does not have.
 *     Those lines have no timestamps of their own, so they are spread evenly
 *     across the song length and marked "estimated timing" in the UI.
 *
 * Only plain text is requested: the song title, artist and length. Everything
 * here is framework-free so the matching rules can be unit-tested on the JVM.
 */
object LyricsFinder {

    const val USER_AGENT = "LyricsSync/2.2 (https://github.com/ademesmael313-max/lyrics-sync)"

    private const val LRCLIB_API = "https://lrclib.net/api"
    private const val LYRICS_OVH = "https://api.lyrics.ovh/v1"

    // ------------------------------------------------------------- text rules

    /**
     * Removes the decorations that break exact lookups:
     * `Song (Remastered 2011) [Official Video] - Live` → `Song`.
     */
    fun cleanTitle(raw: String): String {
        var title = raw.trim()
        // Drop trailing bracketed qualifiers, but only when they are noise:
        // "(Remastered 2011)" goes, "(Part 2)" is part of the name and stays.
        val qualifier = Regex("""\s*[\(\[\{]([^\)\]\}]*)[\)\]\}]\s*$""")
        while (true) {
            val match = qualifier.find(title) ?: break
            if (!isQualifier(match.groupValues[1])) break
            val trimmed = title.substring(0, match.range.first)
            if (trimmed.isBlank()) break
            title = trimmed
        }
        // Drop " - Live", " – Remastered" style suffixes but keep real subtitles
        // only when they are short (a remix tag, not the song name).
        val dash = title.lastIndexOf(" - ")
        if (dash > 0) {
            val tail = title.substring(dash + 3).lowercase(Locale.US)
            val noise = listOf("live", "remaster", "remastered", "version", "edit", "mono", "stereo", "demo", "acoustic")
            if (noise.any { tail.startsWith(it) }) title = title.substring(0, dash)
        }
        return title.trim().ifBlank { raw.trim() }
    }

    private val QUALIFIER_WORDS = listOf(
        "remaster", "remastered", "live", "version", "edit", "editon", "mono", "stereo",
        "demo", "acoustic", "official", "lyric", "video", "audio", "hd", "hq", "explicit",
        "clean", "deluxe", "bonus", "radio", "single", "album", "feat", "ft.", "with"
    )

    private fun isQualifier(inner: String): Boolean {
        val text = inner.lowercase(Locale.US)
        return QUALIFIER_WORDS.any { text.contains(it) }
    }

    /**
     * Letters/digits only, lower-cased and stripped of accents: the comparison
     * form of a name, so `Beyoncé` and `Beyonce` are the same artist.
     */
    fun normalize(raw: String): String {
        val plain = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
        return plain.lowercase(Locale.US).filter { it.isLetterOrDigit() }
    }

    /** `03:41` / `221.4` / `3:41.4` → milliseconds, or null. */
    fun parseDuration(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (':' in value) {
            val parts = value.split(':')
            val minutes = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
            val seconds = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
            return ((minutes * 60 + seconds) * 1000).toLong().takeIf { it > 0 }
        }
        val seconds = value.toDoubleOrNull() ?: return null
        return (seconds * 1000).toLong().takeIf { it > 0 }
    }

    // --------------------------------------------------------------- requests

    /** Exact lookup: title + artist + length. Used first because it is precise. */
    fun exactUrl(title: String, artist: String, durationMs: Long): String {
        val title64 = URLEncoder.encode(cleanTitle(title), "UTF-8")
        val artist64 = URLEncoder.encode(artist.trim(), "UTF-8")
        val seconds = if (durationMs > 0) (durationMs / 1000L).toString() else ""
        return "$LRCLIB_API/get?track_name=$title64&artist_name=$artist64&duration=$seconds"
    }

    /** Fuzzy lookup: one free-text query, several hits returned. */
    fun searchUrl(title: String, artist: String): String {
        val query = URLEncoder.encode("${cleanTitle(title)} ${artist.trim()}".trim(), "UTF-8")
        return "$LRCLIB_API/search?q=$query"
    }

    /** Plain-text fallback: `api.lyrics.ovh/v1/<artist>/<title>`. */
    fun plainUrl(title: String, artist: String): String? {
        if (artist.isBlank() || normalize(artist) == "unknownartist") return null
        fun esc(v: String) = URLEncoder.encode(v.trim(), "UTF-8").replace("+", "%20")
        return "$LYRICS_OVH/${esc(artist)}/${esc(cleanTitle(title))}"
    }

    // ---------------------------------------------------------------- payloads

    /**
     * True when the text would actually scroll in step with the music: at least
     * two lines carry a timestamp. A single-stamp file can't be "second by
     * second", so it is treated as a plain text result.
     */
    fun isTimed(text: String): Boolean =
        text.lineSequence().count { line ->
            Regex("""^\s*\[\d{1,4}:\d{1,2}([.:]\d{1,3})?]""").containsMatchIn(line)
        } >= 2

    /** Keeps only stamped lines; null when the document has no timing at all. */
    fun syncedOnly(text: String): String? {
        val doc = Lrc.parse(text)
        val timed = doc.lines.filter { it.isTimed }
        if (timed.size < 2) return null
        val out = LrcDocument()
        out.tags.putAll(doc.tags)
        out.lines.addAll(timed)
        return Lrc.format(out)
    }

    /**
     * Turns an untimed lyric text into a document with evenly spread
     * timestamps, so it still highlights line by line (roughly singing pace)
     * instead of sitting blank. Returns null when [durationMs] is unusable.
     */
    fun estimateTiming(plain: String, durationMs: Long): String? {
        if (durationMs < 5_000L) return null
        val lines = Lrc.drafts(plain).map { it.text }.filter { it.isNotBlank() }
        if (lines.size < 2) return null
        // Leave room for the intro and outro: spread over the middle 90%.
        val start = (durationMs * 0.06).toLong()
        val span = (durationMs * 0.9).toLong()
        val step = span / lines.size
        val out = LrcDocument()
        out.tags["ti"] = ""
        lines.forEachIndexed { index, line ->
            out.lines += LyricLine(start + step * index, line)
        }
        return Lrc.format(out)
    }

    // ------------------------------------------------------------------- json

    /**
     * Reads a JSON string value that follows [key] (including the colon).
     * Handles the escapes LRCLIB uses: `\n`, `\"`, `\\`, `\/`, `\uXXXX`.
     */
    fun jsonString(blob: String, key: String): String? {
        val at = blob.indexOf("\"$key\"")
        if (at < 0) return null
        var i = at + key.length + 2
        while (i < blob.length && blob[i] != ':') i++
        if (i >= blob.length) return null
        i++
        while (i < blob.length && blob[i].isWhitespace()) i++
        if (i >= blob.length) return null
        if (blob[i] == 'n') return null // null
        if (blob[i] != '"') return null
        i++
        val out = StringBuilder()
        while (i < blob.length) {
            val c = blob[i]
            when {
                c == '"' -> return out.toString()
                c == '\\' && i + 1 < blob.length -> {
                    when (val next = blob[i + 1]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            val hex = blob.substring(i + 2, (i + 6).coerceAtMost(blob.length))
                            runCatching { out.append(hex.toInt(16).toChar()) }
                            i += 4
                        }
                        else -> out.append(next)
                    }
                    i += 2
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    fun jsonNumber(blob: String, key: String): Double? {
        val at = blob.indexOf("\"$key\"")
        if (at < 0) return null
        var i = at + key.length + 2
        while (i < blob.length && blob[i] != ':') i++
        i++
        while (i < blob.length && blob[i].isWhitespace()) i++
        val start = i
        while (i < blob.length && (blob[i].isDigit() || blob[i] == '.' || blob[i] == '-')) i++
        return blob.substring(start, i).toDoubleOrNull()
    }

    fun jsonBoolean(blob: String, key: String): Boolean {
        val at = blob.indexOf("\"$key\"")
        if (at < 0) return false
        var i = at + key.length + 2
        while (i < blob.length && blob[i] != ':') i++
        return blob.startsWith("true", i + 1)
    }

    /** Splits a top-level JSON array into the raw text of each object. */
    fun objects(array: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in array.indices) {
            val c = array[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        out += array.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
        return out
    }

    /** One search hit, reduced to what matters for ranking. */
    data class Hit(
        val trackName: String,
        val artistName: String,
        val durationMs: Long,
        val instrumental: Boolean,
        val synced: String?,
        val plain: String?
    )

    fun parseHit(blob: String): Hit = Hit(
        trackName = jsonString(blob, "trackName").orEmpty(),
        artistName = jsonString(blob, "artistName").orEmpty(),
        durationMs = ((jsonNumber(blob, "duration") ?: 0.0) * 1000).toLong(),
        instrumental = jsonBoolean(blob, "instrumental"),
        synced = jsonString(blob, "syncedLyrics")?.takeIf { it.isNotBlank() },
        plain = jsonString(blob, "plainLyrics")?.takeIf { it.isNotBlank() }
    )

    /**
     * Scores how well a hit matches the song. Title match is required; artist
     * and duration refine it, and a timed document beats a plain one.
     */
    fun score(hit: Hit, title: String, artist: String, durationMs: Long): Int {
        val wantedTitle = normalize(cleanTitle(title))
        val hitTitle = normalize(hit.trackName)
        if (wantedTitle.isEmpty() || hitTitle.isEmpty()) return -1
        var score = when {
            hitTitle == wantedTitle -> 60
            hitTitle.contains(wantedTitle) || wantedTitle.contains(hitTitle) -> 40
            else -> return -1
        }
        val wantedArtist = normalize(artist)
        if (wantedArtist.isNotEmpty() && wantedArtist != "unknownartist") {
            val hitArtist = normalize(hit.artistName)
            if (hitArtist.isNotEmpty() && (hitArtist.contains(wantedArtist) || wantedArtist.contains(hitArtist))) {
                score += 22
            }
        }
        if (durationMs > 0 && hit.durationMs > 0) {
            val delta = kotlin.math.abs(hit.durationMs - durationMs)
            score += when {
                delta <= 2_000 -> 25
                delta <= 5_000 -> 15
                delta <= 12_000 -> 5
                else -> -10
            }
        }
        if (hit.synced != null) score += 8
        return score
    }

    /** Best-scoring hit from a LRCLIB `/search` array, or null. */
    fun bestHit(json: String, title: String, artist: String, durationMs: Long): Hit? =
        objects(json)
            .map { parseHit(it) }
            .filter { !it.instrumental && (it.synced != null || it.plain != null) }
            .map { it to score(it, title, artist, durationMs) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first

    // ------------------------------------------------------------------ http

    /** Small GET with redirects, a byte cap and a descriptive User-Agent. */
    fun httpGet(url: String, timeoutMs: Int = 8_000): String? = runCatching {
        var target = url
        repeat(4) { hop ->
            val connection = URL(target).openConnection() as HttpURLConnection
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json, text/plain;q=0.9, */*;q=0.5")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                target = when {
                    location == null -> return null
                    location.startsWith("http") -> location
                    else -> URL(URL(target), location).toString()
                }
                return@repeat
            }
            if (code !in 200..299) {
                connection.errorStream?.close()
                connection.disconnect()
                return null
            }
            val body = connection.inputStream.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8 * 1024)
                while (buffer.size() < MAX_BODY) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray().toString(Charsets.UTF_8)
            }
            connection.disconnect()
            return body
        }
        null
    }.getOrNull()

    private const val MAX_BODY = 512 * 1024

    // --------------------------------------------------------------- pipeline

    /**
     * Runs the whole lookup for one song. Network access is the caller's
     * decision; this method only reads.
     */
    fun lookup(
        title: String,
        artist: String,
        durationMs: Long,
        estimate: Boolean = true
    ): FoundLyrics? {
        fun timed(plain: String?, source: String): FoundLyrics? {
            if (!estimate) return null
            val text = plain?.let { estimateTiming(it, durationMs) } ?: return null
            return FoundLyrics(text, source, fromNetwork = true)
        }
        // 1. Exact LRCLIB record.
        val exact = httpGet(exactUrl(title, artist, durationMs))
        if (exact != null && !exact.trimStart().startsWith("[")) {
            val hit = parseHit(exact)
            if (score(hit, title, artist, durationMs) > 0) {
                val timed = hit.synced?.let { syncedOnly(it) }
                if (timed != null) return FoundLyrics(timed, "LRCLIB (synced)", fromNetwork = true)
                timed(hit.plain, "LRCLIB (estimated timing)")?.let { return it }
            }
        }
        // 2. Search, then take the closest hit.
        val search = httpGet(searchUrl(title, artist))
        if (search != null) {
            val hit = bestHit(search, title, artist, durationMs)
            if (hit != null) {
                val timed = hit.synced?.let { syncedOnly(it) }
                if (timed != null) return FoundLyrics(timed, "LRCLIB (synced)", fromNetwork = true)
                timed(hit.plain, "LRCLIB (estimated timing)")?.let { return it }
            }
        }
        // 3. Plain-text fallback, timing estimated from the song length.
        val plainUrl = plainUrl(title, artist)
        if (plainUrl != null) {
            val body = httpGet(plainUrl, timeoutMs = 6_000)
            if (body != null && !body.trimStart().startsWith("<")) {
                val plain = jsonString(body, "lyrics") ?: body.takeIf { !it.contains('{') }
                if (plain != null) {
                    syncedOnly(plain)?.let { return FoundLyrics(it, "Lyrics.ovh", fromNetwork = true) }
                    timed(plain, "Lyrics.ovh (estimated timing)")?.let { return it }
                }
            }
        }
        return null
    }
}

/**
 * Word-by-word highlighting (the "karaoke" fill used by the lyric sheet and the
 * floating card).
 *
 * LRC files only carry one timestamp per line, so the words of a line are spread
 * evenly between its start and the start of the following line. That is an
 * approximation, but it makes the highlight move continuously and, crucially,
 * jump to the right point when the user seeks.
 */
object WordTiming {

    /** One word plus the window in which it is being sung. */
    data class Word(val text: String, val startMs: Long, val endMs: Long) {
        val isTimed: Boolean get() = endMs > startMs
    }

    /** Splits [text] into words spread evenly across [startMs]..[endMs]. */
    fun words(text: String, startMs: Long, endMs: Long): List<Word> {
        // Tidy the spacing first so offsets line up with what the caller draws.
        val clean = text.trim().replace(Regex("""\s+"""), " ")
        val parts = clean.split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val span = (endMs - startMs).coerceAtLeast(0L)
        return parts.mapIndexed { index, word ->
            // Exact boundaries (no accumulated rounding): word k spans k/n..(k+1)/n.
            val from = startMs + span * index / parts.size
            val to = if (index == parts.size - 1) endMs else startMs + span * (index + 1) / parts.size
            Word(word, from, to)
        }
    }

    /**
     * Spreads words across [startMs]..[endMs] using their rendered widths.
     *
     * LRC files do not contain word timestamps. The floating card uses this when
     * it has measured each word with its actual paint; a wide word consequently
     * gets a wider time window than a short word. The width array must contain one
     * entry per whitespace-separated word. Invalid or mismatched widths fall back
     * to the original equal-word behavior rather than producing bad timestamps.
     */
    fun wordsByWidth(text: String, startMs: Long, endMs: Long, widths: FloatArray): List<Word> {
        val clean = text.trim().replace(Regex("""\s+"""), " ")
        val parts = clean.split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        if (widths.size != parts.size) return words(clean, startMs, endMs)

        val safeWidths = FloatArray(parts.size) { index ->
            val width = widths[index]
            if (width > 0f && !width.isNaN() && !width.isInfinite()) width else 1f
        }
        var total = 0.0
        for (width in safeWidths) total += width.toDouble()
        if (total <= 0.0) total = parts.size.toDouble()

        val span = (endMs - startMs).coerceAtLeast(0L)
        val finalEnd = if (endMs >= startMs) endMs else startMs
        var elapsed = 0.0
        return parts.mapIndexed { index, word ->
            val from = if (index == 0) {
                startMs
            } else {
                startMs + (span * elapsed / total).toLong()
            }
            elapsed += safeWidths[index].toDouble()
            val to = if (index == parts.lastIndex) {
                finalEnd
            } else {
                startMs + (span * elapsed / total).toLong()
            }
            Word(word, from, to)
        }
    }

    /**
     * Fraction (0..1) of the line that has been sung at [positionMs]. Used to
     * draw the sung part of the active line in the accent colour.
     */
    fun progress(startMs: Long, endMs: Long, positionMs: Long): Float {
        if (endMs <= startMs) return 0f
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return 1f
        return (positionMs - startMs).toFloat() / (endMs - startMs).toFloat()
    }

    /**
     * Character offset in [text] that is being sung now, for a text-paint
     * highlight. Always lands on a word boundary so the highlight never cuts a
     * word in half.
     */
    fun charOffset(text: String, startMs: Long, endMs: Long, positionMs: Long): Int {
        if (progress(startMs, endMs, positionMs) <= 0f) return 0
        val clean = text.trim().replace(Regex("""\s+"""), " ")
        val list = words(clean, startMs, endMs)
        if (list.isEmpty()) return 0
        // How many words have finished by now - the count implied by time.
        val span = (endMs - startMs).coerceAtLeast(1L)
        val elapsed = (positionMs - startMs).coerceIn(0L, span)
        val count = (elapsed * list.size / span).toInt().coerceIn(0, list.size)
        if (count == 0) return 0
        // Offset after the last sung word (words joined by single spaces).
        var offset = 0
        for (index in 0 until count) {
            offset += list[index].text.length
            if (index < count - 1) offset += 1
        }
        return offset.coerceAtMost(clean.length)
    }
}
