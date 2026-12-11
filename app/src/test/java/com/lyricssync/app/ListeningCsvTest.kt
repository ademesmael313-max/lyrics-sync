package com.lyricssync.app

import com.lyricssync.app.stats.ListeningCsv
import com.lyricssync.app.stats.PlayLog
import com.lyricssync.app.stats.PlayLog.Period
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The CSV export. The tests are mostly about escaping, because a song library is
 * full of titles with commas and quotes in them and a broken CSV is silent: the
 * file opens, the columns are just wrong.
 */
class ListeningCsvTest {

    @Test
    fun aPlainFieldIsNotQuoted() {
        assertEquals("Golden Hour", ListeningCsv.field("Golden Hour"))
    }

    @Test
    fun aCommaQuotesTheField() {
        assertEquals("\"Hello, Goodbye\"", ListeningCsv.field("Hello, Goodbye"))
    }

    @Test
    fun aQuoteIsDoubledInsideQuotes() {
        assertEquals("\"She said \"\"no\"\"\"", ListeningCsv.field("She said \"no\""))
    }

    @Test
    fun aNewlineIsFlattenedRatherThanBreakingTheRow() {
        // A newline inside a field would split one row into two; flattened instead.
        assertEquals("line one line two", ListeningCsv.field("line one\nline two"))
        assertEquals("crlf crlf", ListeningCsv.field("crlf\r\ncrlf"))
    }

    @Test
    fun songsHeaderNamesEveryPeriod() {
        val csv = ListeningCsv.songs(emptyList())
        val header = csv.lines().first()
        assertEquals(
            "title,artist,album,past_week,past_12_months,this_year,past_5_years,total",
            header
        )
    }

    @Test
    fun aSongRowCarriesEveryPeriodAndATotal() {
        val csv = ListeningCsv.songs(
            listOf(
                ListeningCsv.SongRow(
                    title = "Golden Hour",
                    artist = "Nova",
                    album = "Sunlight",
                    plays = mapOf(
                        Period.WEEK to 2,
                        Period.MONTHS_12 to 9,
                        Period.THIS_YEAR to 9,
                        Period.YEARS_5 to 12
                    )
                )
            )
        )
        val row = csv.lines()[1]
        assertEquals("Golden Hour,Nova,Sunlight,2,9,9,12,32", row)
    }

    @Test
    fun aMissingPeriodIsZeroNotEmpty() {
        val csv = ListeningCsv.songs(
            listOf(ListeningCsv.SongRow("T", "A", "B", mapOf(Period.WEEK to 1)))
        )
        assertTrue(csv.lines()[1].endsWith(",1,0,0,0,1"))
    }

    @Test
    fun artistsTableHasItsOwnHeader() {
        val csv = ListeningCsv.artists(emptyList())
        assertEquals(
            "artist,songs,past_week,past_12_months,this_year,past_5_years,total",
            csv.lines().first()
        )
    }

    @Test
    fun anArtistRowSumsItsPeriods() {
        val csv = ListeningCsv.artists(
            listOf(
                ListeningCsv.ArtistRow(
                    artist = "Nova",
                    songs = 3,
                    plays = mapOf(Period.WEEK to 4, Period.YEARS_5 to 20)
                )
            )
        )
        assertEquals("Nova,3,4,0,0,20,24", csv.lines()[1])
    }

    @Test
    fun historyIsNewestFirstAndCarriesDates() {
        val entries = listOf(
            PlayLog.Entry(20_791, "content://a", 2),
            PlayLog.Entry(20_798, "content://b", 1)
        )
        val csv = ListeningCsv.history(entries, { "Title of $it" }, { "Artist of $it" })
        val rows = csv.lines()
        assertEquals("day,year,title,artist,plays", rows[0])
        assertEquals("2026-12-11,2026,Title of content://b,Artist of content://b,1", rows[1])
        assertTrue(rows[2].startsWith("2026-12-04,2026,"))
    }

    @Test
    fun dayLabelsAreIsoDates() {
        assertEquals("1970-01-01", ListeningCsv.dayLabel(0))
        assertEquals("2026-12-11", ListeningCsv.dayLabel(20_798))
        assertEquals("2024-02-29", ListeningCsv.dayLabel(19_782))
    }

    @Test
    fun theFileNameSortsAndNamesItsTable() {
        val name = ListeningCsv.fileName(20_798L * 86_400_000L, "songs")
        assertEquals("lyrics-sync-songs-2026-12-11.csv", name)
    }
}
