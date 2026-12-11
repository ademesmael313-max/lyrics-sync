package com.lyricssync.app.ui

import java.util.Locale

/**
 * The look of the floating lyric card, as a small vocabulary the settings screen and
 * the card can share.
 *
 * The card already had two independent knobs — *transparency* (how much panel) and
 * *text options* — but they are really one question: what kind of object is floating
 * over your other apps? "Glass" and "Ghost" are not two settings, they are two
 * answers. So this turns them into named **styles**, each of which decides the panel,
 * the border, the type and how many lines are shown, while the transparency setting
 * keeps working as a modifier on top for people who want it.
 *
 * Android-free on purpose: the styles are values plus a couple of lookups, so a test
 * can assert every style is complete and every style has a preview description, and
 * the views only read numbers out of it.
 */
object CardStyle {

    /**
     * One style. Everything the card needs to change its appearance is here, so adding
     * a style means adding one row and no branching in the views.
     */
    data class Style(
        /** Key stored in preferences. Never rename these: they are on disk. */
        val key: String,
        /** Name in Settings and in the card's own menu. */
        val label: String,
        /** One line for the settings row, in the app's voice. */
        val summary: String,
        /** Fill alpha 0..255 for the panel behind the words. */
        val fillAlpha: Int,
        /** Border: a moving gradient, a still hairline, or the accent at full strength. */
        val border: Border,
        /** Type family for the lyric lines. */
        val type: Type,
        /** How many lines the card draws: the current one only, or past + next too. */
        val lines: Lines,
        /** Whether the sung portion of the line fills in the accent colour. */
        val wordFill: Boolean,
        /** Extra darkening behind the text, for styles that sit straight on a page. */
        val scrimAlpha: Int
    )

    enum class Border {
        /** Slow travelling gradient around the panel. */
        AURORA,
        /** Still 1 px hairline, no animation. */
        HAIRLINE,
        /** Full-accent outline, no fill: reads as a frame. */
        FRAME,
        /** No border at all. */
        NONE
    }

    enum class Type { MEDIUM, SERIF, MONO, LIGHT }

    enum class Lines { SINGLE, CONTEXT }

    val STYLES: List<Style> = listOf(
        Style(
            key = "GLASS",
            label = "Glass",
            summary = "Frosted panel, aurora border, three lines",
            fillAlpha = 74,
            border = Border.AURORA,
            type = Type.MEDIUM,
            lines = Lines.CONTEXT,
            wordFill = true,
            scrimAlpha = 104
        ),
        Style(
            key = "GHOST",
            label = "Ghost",
            summary = "No panel at all — the words float on top of your app",
            fillAlpha = 0,
            border = Border.HAIRLINE,
            type = Type.MEDIUM,
            lines = Lines.CONTEXT,
            wordFill = true,
            scrimAlpha = 152
        ),
        Style(
            key = "LETTERBOX",
            label = "Letterbox",
            summary = "A dark bar, one line at a time, like a subtitle track",
            fillAlpha = 205,
            border = Border.NONE,
            type = Type.MEDIUM,
            lines = Lines.SINGLE,
            wordFill = false,
            scrimAlpha = 0
        ),
        Style(
            key = "CASSETTE",
            label = "Cassette",
            summary = "Warm serif, still frame, the words as a lyric sheet",
            fillAlpha = 190,
            border = Border.FRAME,
            type = Type.SERIF,
            lines = Lines.CONTEXT,
            wordFill = false,
            scrimAlpha = 0
        ),
        Style(
            key = "TERMINAL",
            label = "Terminal",
            summary = "Monospaced, accent hairline, no fill",
            fillAlpha = 8,
            border = Border.FRAME,
            type = Type.MONO,
            lines = Lines.CONTEXT,
            wordFill = false,
            scrimAlpha = 140
        ),
        Style(
            key = "STUDIO",
            label = "Studio",
            summary = "Bare white type, no panel, no fill — nothing but the words",
            fillAlpha = 0,
            border = Border.NONE,
            type = Type.LIGHT,
            lines = Lines.SINGLE,
            wordFill = false,
            scrimAlpha = 168
        )
    )

    /** Style for a stored key, falling back to the first style for junk on disk. */
    fun of(key: String?): Style =
        STYLES.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: STYLES.first()

    fun indexOf(key: String?): Int =
        STYLES.indexOfFirst { it.key.equals(key, ignoreCase = true) }.coerceAtLeast(0)

    fun labels(): List<String> = STYLES.map { it.label }

    /**
     * The style's keys, in the order the settings picker shows them. Kept next to
     * [STYLES] so a new style cannot be added without a key to store.
     */
    fun keys(): List<String> = STYLES.map { it.key }

    /** `Glass · three lines` for a description line under a preview. */
    fun describe(style: Style): String {
        val count = when (style.lines) {
            Lines.SINGLE -> "one line"
            Lines.CONTEXT -> "three lines"
        }
        return "${style.label} · $count"
    }

    /**
     * Typeface name for [Type], as `Typeface.create` takes it.
     *
     * The three existing families are all on every device the app targets; the mono
     * and serif names are the platform aliases rather than a bundled font, because the
     * app ships no font files and a bundled serif would be a 300 KB download for one
     * style.
     */
    fun typefaceName(type: Type): String = when (type) {
        Type.MEDIUM -> "sans-serif-medium"
        Type.SERIF -> "serif"
        Type.MONO -> "monospace"
        Type.LIGHT -> "sans-serif-light"
    }

    /** Width of the border stroke in dp, 0 for none. */
    fun strokeDp(border: Border): Float = when (border) {
        Border.NONE -> 0f
        Border.HAIRLINE -> 1f
        Border.AURORA -> 1f
        Border.FRAME -> 1.6f
    }

    /**
     * Style key for the transparency levels 3.23 and earlier stored, so an install
     * upgrading keeps the look it had.
     *
     * Mapped by *appearance*, not by index: the old `Clear` was a faint panel and the
     * old `Ghost` was no panel at all, and those are two of the styles now — the old
     * middle level is the closest thing to Ghost, and Solid was the frosted panel.
     */
    fun fromLegacyTransparency(level: Int): String = when (level) {
        CardTransparency.SOLID -> "GLASS"
        CardTransparency.GHOST -> "STUDIO"
        else -> "GHOST"
    }

    /** Lower-case key for logging and for the card's own menu label. */
    fun slug(style: Style): String = style.key.lowercase(Locale.US)
}
