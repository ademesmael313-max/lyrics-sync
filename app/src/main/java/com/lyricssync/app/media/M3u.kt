package com.lyricssync.app.media

import java.io.File
import java.util.Locale

/**
 * Reads and writes M3U / M3U8 playlists.
 *
 * The app has a **"Import playlist"** button that used to do nothing but show a toast
 * saying to copy an `.m3u` into `Music/Playlists` — and nothing ever read that folder.
 * The button described a feature that did not exist. This is that feature.
 *
 * Playlists in the wild are messy, so the parser is forgiving in the ways that matter
 * and strict about the one thing that matters — losing entries silently:
 *
 *  - **`#EXTM3U`**, `#EXTINF` and any other `#` directive are skipped, never treated
 *    as a file name.
 *  - **`#EXTINF:-1,Artist - Title`** is kept as a hint. When a path in the file no
 *    longer exists (a playlist copied from another machine), the hint is what lets the
 *    entry still be matched against this device's library.
 *  - **Relative paths** resolve against the playlist's own folder, which is how a
 *    playlist moved around with its music keeps working.
 *  - **Windows separators** (`\`) are normalised, because half the `.m3u` files in the
 *    world were written on a PC.
 *  - **BOM and CRLF** are handled: a UTF-8 BOM before `#EXTM3U` otherwise makes the
 *    first line look like a file name that does not exist.
 *
 * Everything here is plain Kotlin over strings and a resolver function, so it can be
 * unit-tested without Android or a filesystem.
 */
object M3u {

    /** One entry: the path as written, plus whatever the `#EXTINF` line claimed. */
    data class Entry(
        val path: String,
        val artist: String = "",
        val title: String = "",
        /** Raw `#EXTINF` duration, -1 when absent — kept so a round trip is lossless. */
        val durationMs: Long = -1L
    )

    /** What a parsed playlist turned out to contain. */
    data class Parsed(
        val entries: List<Entry>,
        /** Lines that looked like nothing: counted so the UI can say so. */
        val skipped: Int
    ) {
        val isEmpty: Boolean get() = entries.isEmpty()
    }

    /**
     * Parses [text].
     *
     * [baseDir] resolves relative paths and may be null, in which case relative
     * entries are returned as written and the caller can decide.
     */
    fun parse(text: String, baseDir: File? = null): Parsed {
        val lines = stripBom(text).split('\n').map { it.trimEnd('\r') }
        val entries = ArrayList<Entry>()
        var skipped = 0
        var artist = ""
        var title = ""
        var durationMs = -1L

        for (raw in lines) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTINF") -> {
                    val info = parseExtInf(line)
                    artist = info.second.first
                    title = info.second.second
                    durationMs = info.first
                }
                // Any other directive is a comment. "#EXT-X-..." from HLS streams ends
                // up in .m3u files too, and must not become a filename.
                line.startsWith("#") -> Unit
                else -> {
                    val resolved = resolve(line, baseDir)
                    if (resolved == null) {
                        skipped++
                    } else {
                        entries.add(Entry(resolved, artist, title, durationMs))
                    }
                    // The hint applies to exactly one file line.
                    artist = ""
                    title = ""
                    durationMs = -1L
                }
            }
        }
        return Parsed(entries, skipped)
    }

    /**
     * Normalises one path line.
     *
     * Returns null for a line that cannot be a path at all (empty after normalising),
     * which the caller counts as skipped rather than inventing an entry for.
     */
    fun resolve(path: String, baseDir: File?): String? {
        val cleaned = path.replace('\\', '/').trim()
        if (cleaned.isEmpty()) return null
        // An absolute path needs no base. A relative one is resolved against the
        // playlist, which is how a folder of music plus its .m3u stays portable.
        val file = File(cleaned)
        if (file.isAbsolute || cleaned.startsWith("file:") || cleaned.startsWith("content:")) {
            return cleaned
        }
        if (baseDir == null) return cleaned
        return File(baseDir, cleaned).path
    }

    /**
     * `#EXTINF:123,Artist - Title` → duration and the split hint.
     *
     * Both halves are optional in practice: `#EXTINF:-1,Song`, `#EXTINF:210` and
     * `#EXTINF:210,Artist - Title` all occur in real files.
     */
    fun parseExtInf(line: String): Pair<Long, Pair<String, String>> {
        val body = line.substringAfter(':', "").trim()
        if (body.isEmpty()) return -1L to ("" to "")
        val seconds = body.substringBefore(',').trim().toLongOrNull() ?: -1L
        val rest = if (body.contains(',')) body.substringAfter(',').trim() else ""
        if (rest.isEmpty()) return seconds to ("" to "")
        // "Artist - Title" is the convention; a dash inside the title must not split
        // it twice, so the split is on the *first* " - ".
        val dash = rest.indexOf(" - ")
        return if (dash > 0) {
            seconds to (rest.substring(0, dash).trim() to rest.substring(dash + 3).trim())
        } else {
            // No artist: the whole hint is the title.
            seconds to ("" to rest)
        }
    }

    /** Drops a UTF-8 BOM, which otherwise corrupts the first line. */
    private fun stripBom(text: String): String =
        if (text.startsWith('\uFEFF')) text.substring(1) else text

    /**
     * Writes an extended M3U.
     *
     * Absolute paths, because an exported playlist is for this device or for moving
     * into another player, not for carrying the files along with it. The `#EXTINF`
     * line carries artist and title so the file is still readable as text.
     */
    fun write(entries: List<Entry>): String = buildString {
        append("#EXTM3U\n")
        entries.forEach { entry ->
            val seconds = if (entry.durationMs > 0) entry.durationMs / 1000 else -1L
            val label = when {
                entry.artist.isNotBlank() && entry.title.isNotBlank() -> "${entry.artist} - ${entry.title}"
                entry.title.isNotBlank() -> entry.title
                else -> File(entry.path).nameWithoutExtension
            }
            append("#EXTINF:$seconds,$label\n")
            append(entry.path.replace('\\', '/')).append('\n')
        }
    }

    /**
     * Pairs parsed entries with the device library.
     *
     * Two passes, because a playlist copied from another device has paths that do not
     * exist here but hints that do:
     *
     *  1. **by path** — exact, and the only fully reliable match;
     *  2. **by `#EXTINF` hint** — normalised artist+title, used only when no library
     *     track has the same file name. This is what rescues a playlist whose paths
     *     point at a `/Users/someone/Music/...` folder.
     *
     * Returns the matched tracks in playlist order plus how many entries could not be
     * matched at all, which the UI reports rather than silently dropping.
     */
    fun match(entries: List<Entry>, library: List<Track>): Pair<List<Track>, Int> {
        val byPath = library.associateBy { it.folder.replace('\\', '/') }
        val byUri = library.associateBy { it.uri }
        val byHint = library.groupBy { hintKey(it.artist, it.title) }

        val matched = ArrayList<Track>(entries.size)
        var missing = 0
        entries.forEach { entry ->
            val normalised = entry.path.replace('\\', '/')
            val hit = byPath[normalised]
                ?: byUri[normalised]
                ?: byPath.entries.firstOrNull { (path, _) ->
                    // A playlist written on another machine still has the same file
                    // *name*; matching on it is a last resort but a useful one.
                    path.substringAfterLast('/') == normalised.substringAfterLast('/')
                }?.value
                ?: hintKey(entry.artist, entry.title)
                    .takeIf { it.isNotBlank() }
                    ?.let { byHint[it]?.firstOrNull() }
            if (hit == null) missing++ else matched.add(hit)
        }
        return matched to missing
    }

    /** Normalised "artist|title" for hint matching. */
    private fun hintKey(artist: String, title: String): String {
        if (artist.isBlank() && title.isBlank()) return ""
        return normalise(artist) + "|" + normalise(title)
    }

    private fun normalise(raw: String): String {
        val out = StringBuilder(raw.length)
        raw.lowercase(Locale.US).forEach { ch ->
            when {
                ch.isLetterOrDigit() -> out.append(ch)
                ch == '\'' || ch == '\u2019' -> Unit
                else -> out.append(' ')
            }
        }
        return out.toString().trim().replace(Regex("\\s+"), " ")
    }
}
