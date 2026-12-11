package com.lyricssync.app.stats

import java.util.Locale

/**
 * The CSV files the "export your listening" feature writes.
 *
 * Three tables, because they answer three different questions and a spreadsheet user
 * wants them apart rather than glued into one wide sheet:
 *
 *  - **songs.csv** — one row per song, one column per period. This is the "who did I
 *    play most this year" table.
 *  - **artists.csv** — the same, summed across each artist's songs.
 *  - **history.csv** — the raw log: day, song, plays. Importable into anything, and
 *    the only table that can be re-cut by a period this app does not offer.
 *
 * Two rules it takes seriously:
 *
 *  - **Escaping is real.** A title containing a comma, a quote or a newline is
 *    quoted and its quotes doubled, per RFC 4180. Song titles are full of commas.
 *  - **The header says what the columns mean**, including that the periods are
 *    rolling and that "This year" is a calendar year. A CSV that needs an explanation
 *    in the email it was attached to is a bad CSV.
 */
object ListeningCsv {

    /** One song's plays in each period, ready to print. */
    data class SongRow(
        val title: String,
        val artist: String,
        val album: String,
        val plays: Map<PlayLog.Period, Int>
    )

    /** RFC 4180 field: quoted only when it has to be, quotes doubled. */
    fun field(raw: String): String {
        val text = raw.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        val needsQuotes = text.any { it == ',' || it == '"' }
        return if (needsQuotes) "\"" + text.replace("\"", "\"\"") + "\"" else text
    }

    fun line(vararg values: String): String = values.joinToString(",") { field(it) }

    private fun periodName(period: PlayLog.Period): String = when (period) {
        PlayLog.Period.WEEK -> "past_week"
        PlayLog.Period.MONTHS_12 -> "past_12_months"
        PlayLog.Period.THIS_YEAR -> "this_year"
        PlayLog.Period.YEARS_5 -> "past_5_years"
    }

    /** songs.csv. Rows come in the caller's order; the caller sorts by plays. */
    fun songs(rows: List<SongRow>): String = buildString {
        appendLine(
            line(
                "title", "artist", "album",
                periodName(PlayLog.Period.WEEK),
                periodName(PlayLog.Period.MONTHS_12),
                periodName(PlayLog.Period.THIS_YEAR),
                periodName(PlayLog.Period.YEARS_5),
                "total"
            )
        )
        for (row in rows) {
            appendLine(
                line(
                    row.title,
                    row.artist,
                    row.album,
                    row.plays[PlayLog.Period.WEEK]?.toString() ?: "0",
                    row.plays[PlayLog.Period.MONTHS_12]?.toString() ?: "0",
                    row.plays[PlayLog.Period.THIS_YEAR]?.toString() ?: "0",
                    row.plays[PlayLog.Period.YEARS_5]?.toString() ?: "0",
                    row.plays.values.sum().toString()
                )
            )
        }
    }

    /** One artist row: the name plus their songs' totals. */
    data class ArtistRow(
        val artist: String,
        val songs: Int,
        val plays: Map<PlayLog.Period, Int>
    )

    fun artists(rows: List<ArtistRow>): String = buildString {
        appendLine(
            line(
                "artist", "songs",
                periodName(PlayLog.Period.WEEK),
                periodName(PlayLog.Period.MONTHS_12),
                periodName(PlayLog.Period.THIS_YEAR),
                periodName(PlayLog.Period.YEARS_5),
                "total"
            )
        )
        for (row in rows) {
            appendLine(
                line(
                    row.artist,
                    row.songs.toString(),
                    row.plays[PlayLog.Period.WEEK]?.toString() ?: "0",
                    row.plays[PlayLog.Period.MONTHS_12]?.toString() ?: "0",
                    row.plays[PlayLog.Period.THIS_YEAR]?.toString() ?: "0",
                    row.plays[PlayLog.Period.YEARS_5]?.toString() ?: "0",
                    row.plays.values.sum().toString()
                )
            )
        }
    }

    /** history.csv: the dated raw log, newest first. */
    fun history(entries: List<PlayLog.Entry>, titleOf: (String) -> String, artistOf: (String) -> String): String =
        buildString {
            appendLine(line("day", "year", "title", "artist", "plays"))
            for (entry in entries.sortedByDescending { it.epochDay }) {
                appendLine(
                    line(
                        dayLabel(entry.epochDay),
                        PlayLog.yearOfDay(entry.epochDay).toString(),
                        titleOf(entry.uri),
                        artistOf(entry.uri),
                        entry.count.toString()
                    )
                )
            }
        }

    /** `2026-12-11` from a 1970-based day number. */
    fun dayLabel(epochDay: Int): String {
        // Civil-from-days, the inverse of the year helper in PlayLog.
        var z = epochDay.toLong() + 719_468
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val day = doy - (153 * mp + 2) / 5 + 1
        val month = if (mp < 10) mp + 3 else mp - 9
        val year = y + if (month <= 2) 1 else 0
        return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }

    /**
     * A file name that sorts by date and survives every filesystem:
     * `lyrics-sync-listening-2026-12-11.csv`.
     */
    fun fileName(nowMs: Long, table: String): String =
        "lyrics-sync-$table-" + dayLabel(PlayLog.epochDay(nowMs)) + ".csv"
}
