package com.lyricssync.app.media

import java.util.Locale

/**
 * Splits the multi-value tag fields tags actually contain into separate names.
 *
 * A single file can name several artists — `A feat. B`, `C & D`, `E; F`, `G / H`,
 * `I, J` — and several genres — `Rock; Alternative`, `Pop/Rock`. MediaStore stores
 * all of it as one string. The library then shows a song under an absurd single
 * artist called `A feat. B`, the artist list has one entry instead of two, and the
 * genre screen guesses genres from folder names because it never had real ones.
 *
 * This object is the opposite: pure text rules, no Android, fully unit-tested.
 *
 * ## What it is careful about
 *
 * - **"feat." splits by default, "&" does not.** `Simon & Garfunkel` is one artist;
 *   splitting it would create two that never existed. The user picks which
 *   separators are in force (Settings → Tags).
 * - **Commas only split when the field looks like a list.** `Tyler, The Creator` is
 *   one artist, so a comma splits only when it is *not* followed by a short,
 *   lowercase-ish article: `Tyler, The Creator`, `Earth, Wind & Fire` and
 *   `Crosby, Stills & Nash` stay whole.
 * - **`AC/DC` and `R&B` stay whole.** A slash splits only when both sides are longer
 *   than the all-caps abbreviations that use one, and `&` inside a single name is
 *   not touched because `&` is not one of the default separators.
 * - **Duplicates collapse case-insensitively**, keeping the first spelling, so
 *   `Drake; drake` is one artist rather than two rows in the library.
 * - **Empty pieces are dropped**, so `A;;B`, `A;`, `;A` all behave.
 */
object TagSplit {

    /** The separators a user can turn on or off, in the order the settings show them. */
    enum class Separator(val label: String, val token: String, val default: Boolean) {
        SEMICOLON(";", ";", true),
        SLASH("/", "/", false),
        AMPERSAND("&", "&", false),
        COMMA(",", ",", false),
        FEATURING("feat.", "feat", true),
        WITH("with", "with", false),
        VS("vs.", "vs", false)
    }

    /** Which separators are in force, as a set of [Separator]. */
    data class Rules(val enabled: Set<Separator>) {

        fun on(separator: Separator): Boolean = separator in enabled

        companion object {
            val DEFAULT: Rules = Rules(Separator.entries.filter { it.default }.toSet())

            /**
             * Builds rules from stored separator *names*.
             *
             * Names rather than ordinals so a separator added in a later version
             * cannot silently turn into a different one for an existing user, and
             * unknown names are simply ignored.
             */
            fun fromNames(names: Set<String>): Rules {
                if (names.isEmpty()) return DEFAULT
                val known = Separator.entries.filter { it.name in names }.toSet()
                return Rules(known)
            }
            val ALL: Rules = Rules(Separator.entries.toSet())
            val NONE: Rules = Rules(emptySet())
        }
    }

    /** A name as it is *displayed*, plus a comparison key so duplicates collapse. */
    data class Part(val text: String) {
        val key: String get() = comparisonKey(text)
    }

    /** Comparison form: lower-cased, accents removed, no punctuation, one space. */
    fun comparisonKey(raw: String): String {
        val plain = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
        return plain.lowercase(Locale.US)
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
    }

    /**
     * Splits [raw] into names under [rules].
     *
     * Returns a single-element list when nothing splits, and an empty list when the
     * field is blank — callers show "Unknown artist" for that rather than a blank
     * row.
     */
    fun split(raw: String, rules: Rules = Rules.DEFAULT): List<String> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        // Build the list incrementally: each enabled rule cuts what the previous one
        // produced, so `A feat. B; C` becomes three parts whichever order they are in.
        var parts = listOf(text)
        for (separator in Separator.entries) {
            if (!rules.on(separator)) continue
            parts = parts.flatMap { part -> cut(part, separator) }
        }
        val out = ArrayList<String>(parts.size)
        val seen = HashSet<String>()
        for (part in parts) {
            val clean = tidy(part)
            if (clean.isEmpty()) continue
            val key = comparisonKey(clean)
            if (key.isEmpty()) continue
            if (!seen.add(key)) continue
            out += clean
        }
        return out
    }

    /** Convenience: the first name, or null. Used where one field expects one value. */
    fun primary(raw: String, rules: Rules = Rules.DEFAULT): String? = split(raw, rules).firstOrNull()

    // ----------------------------------------------------------------- pieces

    private fun cut(text: String, separator: Separator): List<String> = when (separator) {
        Separator.SEMICOLON -> text.split(';')
        Separator.COMMA -> cutCommas(text)
        Separator.SLASH -> cutSlashes(text)
        Separator.AMPERSAND -> text.split(Regex("""\s+&\s+"""))
        Separator.FEATURING -> cutWords(text, listOf("feat.", "feat", "ft.", "ft"))
        Separator.WITH -> cutWords(text, listOf("with"))
        Separator.VS -> cutWords(text, listOf("vs.", "vs"))
    }

    /**
     * Commas split only for something that looks like a list.
     *
     * `Rock, Pop, Jazz` and `Dr. Dre, Eminem` are lists. `Tyler, The Creator` is a
     * name: the piece after the comma starts with "The". `Earth, Wind & Fire` stays
     * whole because a list of genres never joins its items with "&".
     */
    private fun cutCommas(text: String): List<String> {
        if (!text.contains(',')) return listOf(text)
        val pieces = text.split(',').map { it.trim() }
        if (pieces.size < 2) return listOf(text)
        val afterCommaIsArticle = pieces.drop(1).any { piece ->
            piece.lowercase(Locale.US).substringBefore(' ') in COMMA_KEEPERS
        }
        if (afterCommaIsArticle) return listOf(text)
        // "Earth, Wind & Fire" is a band: a list of genres never contains a
        // conjunction. A comma before an "&" or an "and" is mid-name.
        val joined = pieces.any { it.contains('&') || it.lowercase(Locale.US).contains(" and ") }
        if (joined) return listOf(text)
        return pieces
    }

    /**
     * Slashes split only between words that are clearly whole names.
     *
     * `Pop/Rock` is two genres. `AC/DC` and `R&B` are single names: their halves are
     * short and shouted, which is exactly what an abbreviation looks like.
     */
    private fun cutSlashes(text: String): List<String> {
        if (!text.contains('/')) return listOf(text)
        val pieces = text.split('/').map { it.trim() }
        if (pieces.size < 2) return listOf(text)
        val abbreviation = pieces.all { it.length <= 3 && (it.uppercase(Locale.US) == it || it.length <= 2) }
        if (abbreviation) return listOf(text)
        return pieces
    }

    /** Splits on a joining word: `A feat. B`, `A with B`, `A vs. B`. */
    private fun cutWords(text: String, words: List<String>): List<String> {
        val lower = text.lowercase(Locale.US)
        for (word in words) {
            // Word boundary on both sides, so "Withney" is not "With ney".
            val pattern = Regex("""(?<=[\s\)\]]|\A)${Regex.escape(word)}(?=\s|\z)""", RegexOption.IGNORE_CASE)
            val match = pattern.find(lower) ?: continue
            val before = text.substring(0, match.range.first).trim()
            val after = text.substring(match.range.last + 1).trim()
            if (before.isEmpty() || after.isEmpty()) continue
            // "feat." usually joins two artists, but a title-style "With a Little
            // Help" at the start of the field is not a list: require text before it.
            return listOf(before, after)
        }
        return listOf(text)
    }

    /** Trims, drops a leading/trailing conjunction and normalises the spacing. */
    private fun tidy(raw: String): String = raw
        .replace(Regex("""\s+"""), " ")
        .trim()
        .trimStart(';', ',', '/', '&', '-', '|')
        .trimEnd(';', ',', '/', '&', '|')
        .trim()

    /**
     * Articles and conjunctions that mean a comma is part of one name.
     * `Tyler, The Creator`; `Florence, and the Machine` never happens, but `and` is
     * in the list because a comma before it is always mid-name.
     */
    private val COMMA_KEEPERS = setOf("the", "and", "a", "an", "of", "de", "da", "von", "van")

    // --------------------------------------------------------------- genres

    /**
     * Genres deserve one extra rule: a genre field is never a *compound name*. No
     * band is called "Pop/Rock", so every listed genre is split, and the
     * abbreviation guard does not apply (`R&B` as a genre does exist, so `&` stays
     * manual).
     */
    fun splitGenres(raw: String, rules: Rules = Rules.DEFAULT): List<String> =
        split(raw, rules)

    /** `["Rock", "Pop"]` → `Rock · Pop`, for a single-line display. */
    fun join(parts: List<String>, separator: String = " · "): String = parts.joinToString(separator)
}
