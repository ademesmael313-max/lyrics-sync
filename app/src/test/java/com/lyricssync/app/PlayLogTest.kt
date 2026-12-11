package com.lyricssync.app

import com.lyricssync.app.stats.PlayLog
import com.lyricssync.app.stats.PlayLog.Period
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dated play log: what gets recorded, what survives, and which plays a period
 * window includes.
 *
 * A statistic is only worth showing if it is right, so these tests are about the
 * boundaries — the last day of a week, the first day of a year, and the plays that
 * must NOT be counted into a period.
 */
class PlayLogTest {

    private val day = 86_400_000L

    @Test
    fun aPlayIsRecordedAgainstItsDay() {
        val now = 20_000L * day
        val text = PlayLog.note("", "content://song/a", now)
        val entries = PlayLog.parse(text)
        assertEquals(1, entries.size)
        assertEquals(20_000, entries[0].epochDay)
        assertEquals("content://song/a", entries[0].uri)
        assertEquals(1, entries[0].count)
    }

    @Test
    fun repeatPlaysOnTheSameDayGrowOneLine() {
        val now = 20_000L * day
        var text = PlayLog.note("", "content://song/a", now)
        text = PlayLog.note(text, "content://song/a", now + 3_600_000L)
        text = PlayLog.note(text, "content://song/a", now + 7_200_000L)
        val entries = PlayLog.parse(text)
        assertEquals(1, entries.size)
        assertEquals(3, entries[0].count)
    }

    @Test
    fun aNewDayIsANewLine() {
        var text = PlayLog.note("", "content://song/a", 20_000L * day)
        text = PlayLog.note(text, "content://song/a", 20_001L * day)
        assertEquals(2, PlayLog.parse(text).size)
    }

    @Test
    fun differentSongsOnOneDayAreDifferentLines() {
        var text = PlayLog.note("", "content://song/a", 20_000L * day)
        text = PlayLog.note(text, "content://song/b", 20_000L * day)
        assertEquals(2, PlayLog.parse(text).size)
    }

    @Test
    fun urisWithColonsSurviveTheRoundTrip() {
        // content:// has a ':' in it, which is exactly why the format is parsed from
        // both ends rather than by a naive split.
        val uri = "content://media/external/audio/media/1234"
        val text = PlayLog.note("", uri, 20_000L * day)
        assertEquals(uri, PlayLog.parse(text)[0].uri)
    }

    @Test
    fun malformedLinesAreSkipped() {
        val raw = "nonsense\n20000:a:2\n:bad:1\n20001::3\n20002:b:zero\n"
        val entries = PlayLog.parse(raw)
        assertEquals(1, entries.size)
        assertEquals("a", entries[0].uri)
    }

    @Test
    fun aBlankLogParsesToNothing() {
        assertTrue(PlayLog.parse("").isEmpty())
        assertTrue(PlayLog.parse("   ").isEmpty())
    }

    @Test
    fun playsOutsideRetentionArePruned() {
        val today = 20_000
        val old = PlayLog.Entry(today - PlayLog.RETENTION_DAYS - 5, "old", 3)
        val edge = PlayLog.Entry(today - PlayLog.RETENTION_DAYS, "edge", 1)
        val fresh = PlayLog.Entry(today, "fresh", 2)
        val kept = PlayLog.prune(listOf(old, edge, fresh), today)
        assertEquals(listOf("edge", "fresh"), kept.map { it.uri })
    }

    @Test
    fun futureDaysAreDropped() {
        // A device clock that jumped forward and came back must not leave a play
        // dated tomorrow sitting in the log forever.
        val today = 20_000
        val kept = PlayLog.prune(listOf(PlayLog.Entry(today + 1, "future", 1)), today)
        assertTrue(kept.isEmpty())
    }

    @Test
    fun theLogIsCappedAndKeepsTheNewest() {
        val today = 20_000
        // All inside the retention window, otherwise pruning removes them by age
        // first and the cap never comes into play.
        val many = (0 until PlayLog.MAX_ENTRIES + 50).map {
            PlayLog.Entry(today - (it % 100), "s$it", 1)
        }
        val kept = PlayLog.prune(many, today)
        assertEquals(PlayLog.MAX_ENTRIES, kept.size)
        // The newest day is still there; the oldest are the ones dropped.
        assertTrue(kept.any { it.epochDay == today })
    }

    @Test
    fun aWindowCountsOnlyTheDaysInsideIt() {
        val entries = listOf(
            PlayLog.Entry(100, "a", 2),
            PlayLog.Entry(105, "a", 3),
            PlayLog.Entry(110, "b", 1),
            PlayLog.Entry(200, "b", 4)
        )
        assertEquals(mapOf("a" to 5), PlayLog.counts(entries, fromDay = 100, toDay = 109))
        assertEquals(mapOf("a" to 3, "b" to 1), PlayLog.counts(entries, fromDay = 105, toDay = 110))
        assertEquals(0, PlayLog.total(entries, fromDay = 150, toDay = 199))
    }

    @Test
    fun theEdgeDaysAreIncluded() {
        val entries = listOf(PlayLog.Entry(100, "a", 1), PlayLog.Entry(106, "b", 1))
        // The start day of the window is inside it, not before it.
        assertEquals(2, PlayLog.total(entries, fromDay = 100))
    }

    @Test
    fun aWeekIsSevenDaysIncludingToday() {
        val now = 20_000L * day
        val start = PlayLog.startDay(Period.WEEK, now)
        assertEquals(20_000 - 6, start)
    }

    @Test
    fun twelveMonthsIsARollingYear() {
        val now = 20_000L * day
        assertEquals(20_000 - 364, PlayLog.startDay(Period.MONTHS_12, now))
    }

    @Test
    fun thisYearStartsOnTheFirstOfJanuary() {
        // 2026-12-11 is epoch day 20798.
        val now = 20_798L * day
        val start = PlayLog.startDay(Period.THIS_YEAR, now)
        assertEquals("2026-01-01", com.lyricssync.app.stats.ListeningCsv.dayLabel(start))
    }

    @Test
    fun thisYearInJanuaryStartsOnThatJanuary() {
        // A date inside 2025 must resolve to 2025-01-01, not back into 2024.
        val day = 20_798L - 344 // some day in 2025
        val start = PlayLog.startDay(Period.THIS_YEAR, day * 86_400_000L)
        val label = com.lyricssync.app.stats.ListeningCsv.dayLabel(start)
        assertTrue(label.endsWith("-01-01"))
        assertEquals(PlayLog.yearOfDay(day.toInt()), PlayLog.yearOfDay(start))
    }

    @Test
    fun fiveYearsLooksBackToRetention() {
        val now = 20_000L * day
        assertEquals(20_000 - PlayLog.RETENTION_DAYS, PlayLog.startDay(Period.YEARS_5, now))
    }

    @Test
    fun yearOfADayIsCorrect() {
        assertEquals(1970, PlayLog.yearOfDay(0))
        assertEquals(2026, PlayLog.yearOfDay(20_798))
        assertEquals(2024, PlayLog.yearOfDay(19_723)) // leap year
    }
}
