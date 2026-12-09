package com.lyricssync.app.lrc

import java.util.Locale

/**
 * Finds songs by a remembered line of their lyrics.
 *
 * Metadata search answers "I know the song"; this answers "I know the words". A
 * user who remembers *"and the walls kept tumbling down"* has no title to type, so
 * the query has to be matched against the lyric text itself.
 *
 * Everything here is plain Kotlin and pure: no Android, no file access, no
 * network. The caller reads the lyric files (the scanner owns that) and hands the
 * text in, which keeps the matching rules unit-testable on the JVM.
 *
 * Matching is deliberately generous about **what the user typed** and strict about
 * **what counts as a hit**:
 *
 *  - The query is normalised ([normalise]): case, punctuation, accents and
 *    apostrophes are all stripped, so "dont stop" finds "Don't stop" and
 *    "cafe" finds "café".
 *  - A query needs at least [MIN_QUERY_CHARS] normalised characters, since one or
 *    two letters appear in nearly every lyric and would match the whole library.
 *  - A lyric line counts as a hit when it *contains* the query, or when it
 *    contains every word of the query in order but with nothing important between
 *    them — which is what lets "walls tumbling" find "walls kept tumbling".
 */
object LyricSearch {

    /**
     * Shortest useful query. Three letters was too few: "the" and "you" appear in
     * almost every lyric and returned the entire library, which reads as a broken
     * search rather than a broad one.
     */
    const val MIN_QUERY_CHARS = 4

    /** How much of a line is kept for the result row. */
    private const val SNIPPET_CHARS = 78

    /** One song and the line its lyrics were found on. */
    data class Hit(
        val trackKey: String,
        val lineIndex: Int,
        val timeMs: Long,
        val line: String,
        val score: Int
    )

    /** A lyric document the scanner has already read from disk. */
    data class Source(
        val trackKey: String,
        val lrcText: String,
        val durationMs: Long = 0L
    )

    /**
     * Lowercases and strips everything that is not a letter or a digit.
     *
     * This is the only normalisation both sides go through, so matching cannot
     * drift between the query and the corpus.
     */
    fun normalise(raw: String): String {
        // Accents are folded first: without this "café" in a lyric and "cafe" in the
        // query are different strings, and the match silently fails.
        val out = StringBuilder(raw.length)
        fold(raw).lowercase(Locale.US).forEach { ch ->
            when {
                ch.isLetterOrDigit() -> out.append(ch)
                // An apostrophe joins two halves of one word: "don't" is "dont",
                // not "don t", which would otherwise match "don ... t".
                ch == '\'' || ch == '\u2019' || ch == '\u02BC' -> Unit
                else -> out.append(' ')
            }
        }
        return out.toString().trim().replace(WHITESPACE, " ")
    }

    /**
     * Strips combining marks, so letters with accents compare as their base letter.
     * `java.text.Normalizer` is plain JDK, so this stays unit-testable off-device.
     */
    private fun fold(raw: String): String {
        val decomposed = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        decomposed.forEach { ch ->
            when (java.lang.Character.getType(ch)) {
                java.lang.Character.NON_SPACING_MARK.toInt(),
                java.lang.Character.COMBINING_SPACING_MARK.toInt(),
                java.lang.Character.ENCLOSING_MARK.toInt() -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /** True when [query] is long enough to be worth running. */
    fun isSearchable(query: String): Boolean =
        normalise(query).replace(" ", "").length >= MIN_QUERY_CHARS

    /** The words of a normalised query, in order. */
    private fun words(query: String): List<String> =
        normalise(query).split(' ').filter { it.isNotEmpty() }

    /**
     * Scores one lyric line against the query, or returns 0 for no match.
     *
     * Higher is better: an exact substring match beats one that skips words, and
     * among substring matches a shorter line scores higher — a hit on a short
     * repeated chorus line is a more useful answer than one inside a long verse.
     */
    fun scoreLine(line: String, query: String): Int {
        val haystack = normalise(line)
        val needle = normalise(query)
        if (needle.isEmpty()) return 0
        val flat = needle.replace(" ", "")
        if (flat.isEmpty()) return 0

        // 1. Straight substring, ignoring where the word breaks fell.
        val hayFlat = haystack.replace(" ", "")
        if (hayFlat.contains(flat)) {
            return 1000 - haystack.length.coerceAtMost(500) + if (haystack.contains(needle)) 60 else 0
        }

        // 2. Every word in order, with only a short gap between them. This is what
        //    finds "walls tumbling" in "the walls kept tumbling".
        val tokens = words(query)
        if (tokens.size < 2) return 0
        var at = 0
        var skipped = 0
        for (token in tokens) {
            val found = haystack.indexOf(token, at)
            if (found < 0) return 0
            if (at > 0) skipped += (found - at).coerceAtLeast(0)
            at = found + token.length
        }
        // Up to about two ignored words between query words is still a match.
        if (skipped > MAX_SKIPPED_CHARS) return 0
        return 600 - skipped / 2
    }

    /**
     * The best line in one document, or null when nothing matches.
     *
     * [Lrc.parse] is used rather than a regex so tags (`[ti:…]`) and any timestamp
     * format the parser already understands are handled for free.
     */
    fun findIn(source: Source, query: String): Hit? {
        val document = runCatching { Lrc.parse(source.lrcText) }.getOrNull() ?: return null
        val lines = document.sorted().lines
        var best: Hit? = null
        lines.forEachIndexed { index, line ->
            val text = line.text
            if (text.isBlank()) return@forEachIndexed
            val score = scoreLine(text, query)
            if (score <= 0) return@forEachIndexed
            val previous = best
            if (previous == null || score > previous.score) {
                best = Hit(
                    trackKey = source.trackKey,
                    lineIndex = index,
                    timeMs = line.startMs,
                    line = text.trim(),
                    score = score
                )
            }
        }
        return best
    }

    /**
     * Best hit per song, strongest first. One song appears once even if the query
     * occurs in its chorus four times — the queue should list songs, not repeats.
     */
    fun search(sources: List<Source>, query: String, limit: Int = 40): List<Hit> {
        if (!isSearchable(query)) return emptyList()
        return sources
            .mapNotNull { findIn(it, query) }
            .sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.timeMs })
            .take(limit)
    }

    /**
     * A short slice of the line centred on the match, for the result row.
     *
     * The row shows the lyric as the user remembers it, so the matched words
     * should be visible rather than cut off at the end.
     */
    fun snippet(line: String, query: String): String {
        val clean = line.trim().replace(WHITESPACE, " ")
        if (clean.length <= SNIPPET_CHARS) return clean
        val needle = words(query).firstOrNull().orEmpty()
        val at = if (needle.isEmpty()) -1 else normalise(clean).indexOf(needle)
        if (at <= 0) return clean.take(SNIPPET_CHARS).trimEnd() + "…"
        val start = (at - SNIPPET_CHARS / 3).coerceIn(0, (clean.length - SNIPPET_CHARS).coerceAtLeast(0))
        val slice = clean.substring(start, (start + SNIPPET_CHARS).coerceAtMost(clean.length)).trim()
        return (if (start > 0) "…" else "") + slice + (if (start + SNIPPET_CHARS < clean.length) "…" else "")
    }

    /** Longest gap, in normalised characters, allowed between query words. */
    private const val MAX_SKIPPED_CHARS = 24

    private val WHITESPACE = Regex("\\s+")
}
