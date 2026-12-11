package com.lyricssync.app

import com.lyricssync.app.media.TagSplit
import com.lyricssync.app.media.TagSplit.Rules
import com.lyricssync.app.media.TagSplit.Separator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multi-artist / multi-genre splitting.
 *
 * Most of these tests are about what must **not** split: a wrong split quietly
 * invents artists that do not exist and files songs under them, which is far worse
 * than leaving a tag alone.
 */
class TagSplitTest {

    private fun split(raw: String, rules: Rules = Rules.DEFAULT) = TagSplit.split(raw, rules)

    // ------------------------------------------------------------ defaults

    @Test
    fun semicolonSplitsByDefault() {
        assertEquals(listOf("A", "B"), split("A; B"))
        assertEquals(listOf("A", "B", "C"), split("A;B;C"))
    }

    @Test
    fun featuringSplitsByDefault() {
        assertEquals(listOf("Drake", "Rihanna"), split("Drake feat. Rihanna"))
        assertEquals(listOf("Drake", "Rihanna"), split("Drake ft Rihanna"))
        assertEquals(listOf("Drake", "Rihanna"), split("Drake Feat. Rihanna"))
    }

    @Test
    fun ampersandDoesNotSplitByDefault() {
        // Simon & Garfunkel is one artist; splitting it invents two that never existed.
        assertEquals(listOf("Simon & Garfunkel"), split("Simon & Garfunkel"))
    }

    @Test
    fun commaDoesNotSplitByDefault() {
        assertEquals(listOf("Tyler, The Creator"), split("Tyler, The Creator"))
    }

    @Test
    fun slashDoesNotSplitByDefault() {
        assertEquals(listOf("AC/DC"), split("AC/DC"))
    }

    // ------------------------------------------------- rules the user turns on

    @Test
    fun ampersandSplitsWhenEnabled() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.AMPERSAND)
        assertEquals(listOf("A", "B"), split("A & B", rules))
    }

    @Test
    fun commaSplitsAList() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.COMMA)
        assertEquals(listOf("Rock", "Pop", "Jazz"), split("Rock, Pop, Jazz", rules))
    }

    @Test
    fun commaKeepsANameWithAnArticle() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.COMMA)
        assertEquals(listOf("Tyler, The Creator"), split("Tyler, The Creator", rules))
    }

    @Test
    fun commaKeepsABandOfSingleWords() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.COMMA)
        // Earth, Wind & Fire is one band, not three people.
        assertEquals(listOf("Earth, Wind & Fire"), split("Earth, Wind & Fire", rules))
    }

    @Test
    fun slashKeepsAnAbbreviation() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.SLASH)
        assertEquals(listOf("AC/DC"), split("AC/DC", rules))
        assertEquals(listOf("R&B"), split("R&B", Rules.ALL))
    }

    @Test
    fun slashSplitsGenres() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.SLASH)
        assertEquals(listOf("Pop", "Rock"), split("Pop/Rock", rules))
    }

    @Test
    fun withSplitsOnlyWhenEnabled() {
        assertEquals(listOf("A with B"), split("A with B"))
        val rules = Rules(Rules.DEFAULT.enabled + Separator.WITH)
        assertEquals(listOf("A", "B"), split("A with B", rules))
    }

    @Test
    fun vsSplitsOnlyWhenEnabled() {
        val rules = Rules(Rules.DEFAULT.enabled + Separator.VS)
        assertEquals(listOf("A", "B"), split("A vs. B", rules))
    }

    @Test
    fun everySeparatorOffLeavesTheFieldAlone() {
        assertEquals(listOf("A feat. B; C & D"), split("A feat. B; C & D", Rules.NONE))
    }

    // ------------------------------------------------------------- tidying

    @Test
    fun duplicatesCollapseKeepingTheFirstSpelling() {
        assertEquals(listOf("Drake", "Rihanna"), split("Drake; drake; Rihanna"))
    }

    @Test
    fun accentsDoNotCreateDuplicates() {
        assertEquals(listOf("Beyoncé"), split("Beyoncé; Beyonce"))
    }

    @Test
    fun emptyPiecesAreDropped() {
        assertEquals(listOf("A", "B"), split("A;;B"))
        assertEquals(listOf("A"), split(";A;"))
        assertEquals(listOf("A"), split("A;"))
    }

    @Test
    fun extraSpacesAreCollapsed() {
        assertEquals(listOf("A", "B"), split("  A   ;    B  "))
    }

    @Test
    fun aBlankFieldSplitsToNothing() {
        assertTrue(split("").isEmpty())
        assertTrue(split("   ;  ").isEmpty())
    }

    @Test
    fun primaryTakesTheFirstPiece() {
        assertEquals("Drake", TagSplit.primary("Drake feat. Rihanna"))
        assertNull(TagSplit.primary(""))
    }

    @Test
    fun rulesCutEachOthersResult() {
        // Semicolon first, then featuring: three artists out of one field.
        assertEquals(listOf("A", "B", "C"), split("A feat. B; C"))
    }

    // -------------------------------------------------------------- genres

    @Test
    fun genreFieldSplitsIntoMultipleGenres() {
        assertEquals(listOf("Rock", "Alternative"), TagSplit.splitGenres("Rock; Alternative"))
    }

    @Test
    fun genreJoinMakesOneLine() {
        assertEquals("Rock · Pop", TagSplit.join(listOf("Rock", "Pop")))
    }

    @Test
    fun comparisonKeyIgnoresCasePunctuationAndAccents() {
        assertEquals("the beatles", TagSplit.comparisonKey("The Beatles"))
        assertEquals(TagSplit.comparisonKey("Beyoncé"), TagSplit.comparisonKey("beyonce"))
        assertEquals(TagSplit.comparisonKey("A.B"), TagSplit.comparisonKey("a b"))
    }
}
