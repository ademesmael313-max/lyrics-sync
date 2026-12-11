package com.lyricssync.app

import com.lyricssync.app.ui.CardStyle
import com.lyricssync.app.ui.CardTransparency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The floating card's styles.
 *
 * Almost nothing here can be checked by looking at the app on a device in this
 * environment, so the invariants that would otherwise be found by eye are asserted
 * instead: every style is complete, no style is a duplicate of another, the stored keys
 * are unique and stable, and junk on disk falls back instead of crashing.
 */
class CardStyleTest {

    @Test
    fun everyStyleIsDistinct() {
        val keys = CardStyle.STYLES.map { it.key }
        assertEquals("style keys must be unique — they are stored on disk", keys.size, keys.distinct().size)
        val labels = CardStyle.STYLES.map { it.label }
        assertEquals(labels.size, labels.distinct().size)
    }

    /** A style that differs from another in nothing would be a dead row in the picker. */
    @Test
    fun noTwoStylesLookTheSame() {
        val looks = CardStyle.STYLES.map {
            "${it.fillAlpha}|${it.border}|${it.type}|${it.lines}|${it.scrimAlpha}"
        }
        assertEquals(looks.size, looks.distinct().size)
    }

    @Test
    fun alphasAreInRange() {
        CardStyle.STYLES.forEach { style ->
            assertTrue("${style.key} fill", style.fillAlpha in 0..255)
            assertTrue("${style.key} scrim", style.scrimAlpha in 0..255)
        }
    }

    /**
     * A style with no panel needs a scrim, or its words sit straight on top of whatever
     * the user is reading — which is the one way this feature can make the app worse.
     */
    @Test
    fun aStyleWithoutAFillKeepsItsWordsReadable() {
        CardStyle.STYLES.filter { it.fillAlpha == 0 }.forEach { style ->
            assertTrue("${style.key} has no fill and no scrim", style.scrimAlpha >= 100)
        }
    }

    @Test
    fun unknownAndLegacyValuesFallBack() {
        assertEquals(CardStyle.STYLES.first().key, CardStyle.of(null).key)
        assertEquals(CardStyle.STYLES.first().key, CardStyle.of("nonsense").key)
        // Case-insensitive: the stored key is upper-case, a hand-edited one may not be.
        assertEquals("TERMINAL", CardStyle.of("terminal").key)
        assertEquals(0, CardStyle.indexOf("nonsense"))
    }

    /**
     * An install upgrading must keep the look it had: Solid was the frosted panel,
     * Ghost was text only. A wrong mapping here changes people's screens on update.
     */
    @Test
    fun theOldTransparencyLevelsMapToTheirOldLooks() {
        assertEquals("GLASS", CardStyle.fromLegacyTransparency(CardTransparency.SOLID))
        assertEquals("STUDIO", CardStyle.fromLegacyTransparency(CardTransparency.GHOST))
        // The old middle level is the faint-panel look, which Ghost is now closest to.
        assertEquals("GHOST", CardStyle.fromLegacyTransparency(CardTransparency.CLEAR))
        // Every derived key must be a real style, or the card would show the fallback.
        (0..2).forEach { level ->
            assertTrue(
                "level $level maps to a missing style",
                CardStyle.STYLES.any { it.key == CardStyle.fromLegacyTransparency(level) }
            )
        }
    }

    @Test
    fun everyStyleNamesARealTypeface() {
        val names = CardStyle.Type.entries.map { CardStyle.typefaceName(it) }
        assertEquals(names.size, names.distinct().size)
        names.forEach { assertTrue(it.isNotBlank()) }
    }

    @Test
    fun strokeWidthsMatchTheBorders() {
        assertEquals(0f, CardStyle.strokeDp(CardStyle.Border.NONE), 0.001f)
        assertTrue(CardStyle.strokeDp(CardStyle.Border.AURORA) > 0f)
        assertTrue(CardStyle.strokeDp(CardStyle.Border.FRAME) > CardStyle.strokeDp(CardStyle.Border.HAIRLINE))
    }

    /** The picker lists the styles from this list; labels and keys must line up. */
    @Test
    fun labelsAndKeysStayInStep() {
        assertEquals(CardStyle.STYLES.size, CardStyle.labels().size)
        assertEquals(CardStyle.STYLES.size, CardStyle.keys().size)
        CardStyle.STYLES.forEachIndexed { index, style ->
            assertEquals(style.label, CardStyle.labels()[index])
            assertEquals(style.key, CardStyle.keys()[index])
        }
    }

    @Test
    fun descriptionsNameTheStyleAndLineCount() {
        val single = CardStyle.STYLES.first { it.lines == CardStyle.Lines.SINGLE }
        val context = CardStyle.STYLES.first { it.lines == CardStyle.Lines.CONTEXT }
        assertTrue(CardStyle.describe(single).contains("one line"))
        assertTrue(CardStyle.describe(context).contains("three lines"))
        assertTrue(CardStyle.describe(context).startsWith(context.label))
    }

    @Test
    fun onlyTheFilledStylesAskForAWordFill() {
        // A letterbox or a cassette is a reading style: colouring words inside it fights
        // the type. The styles that fill are the ones that behave like karaoke.
        CardStyle.STYLES.filter { it.wordFill }.forEach { style ->
            assertTrue("${style.key} fills but has no panel", style.fillAlpha > 0 || style.scrimAlpha >= 100)
        }
        assertFalse(CardStyle.STYLES.none { it.wordFill })
    }
}
