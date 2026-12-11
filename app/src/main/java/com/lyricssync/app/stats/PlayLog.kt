package com.lyricssync.app.stats

/**
 * A play log compact enough to keep on the device for years.
 *
 * The app already counted plays, but only as one lifetime total per song
 * (`plays:<uri>` → 12). A number like that cannot answer "what did I play last
 * week" or "this year", because it has no dates in it — the moment it is written
 * the *when* is gone.
 *
 * So each play is recorded against a **day**, not a timestamp:
 *
 * ```
 * 20372:content://media/audio/1234:2
 * 20372:content://media/audio/999:1
 * 20380:content://media/audio/1234:3
 * ```
 *
 * `epochDay:uri:count`. A day is the finest granularity any of the periods needs,
 * bytes are per-day rather than per-play, and a song played eleven times in an
 * evening costs one line that grows a digit — not eleven lines. A file path or a
 * content URI contains no newlines or colons-of-the-form-we-split-on beyond the
 * scheme, hence the split-from-the-right in [parse].
 *
 * Nothing here is Android-aware, so the whole rule set is tested on the JVM.
 */
object PlayLog {

    /** One day's plays of one song. */
    data class Entry(val epochDay: Int, val uri: String, val count: Int)

    /** The periods the Most played screen offers. */
    enum class Period(val label: String) {
        WEEK("Past week"),
        MONTHS_12("Past 12 months"),
        THIS_YEAR("This year"),
        YEARS_5("Past 5 years")
    }

    /** How many days of history to keep. Five years, with leap days to spare. */
    const val RETENTION_DAYS = 5 * 366

    /** Hard cap on lines, so a pathological library cannot grow a preference forever. */
    const val MAX_ENTRIES = 20_000

    private const val SEP = ':'

    fun epochDay(nowMs: Long): Int = Math.floorDiv(nowMs, 86_400_000L).toInt()

    /** Parses the stored text. Malformed lines are skipped, never fatal. */
    fun parse(raw: String): List<Entry> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<Entry>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            // epochDay : uri : count — split the day off the front and the count off
            // the back, because a URI legitimately contains ':' (content://media:…)
            // while a day and a count never do.
            val first = line.indexOf(SEP)
            if (first <= 0) continue
            val last = line.lastIndexOf(SEP)
            if (last <= first) continue
            val day = line.substring(0, first).toIntOrNull() ?: continue
            val uri = line.substring(first + 1, last)
            val count = line.substring(last + 1).toIntOrNull() ?: continue
            if (uri.isEmpty() || count <= 0) continue
            out += Entry(day, uri, count)
        }
        return out
    }

    fun serialise(entries: List<Entry>): String =
        entries.joinToString("\n") { "${it.epochDay}:${it.uri}:${it.count}" }

    /**
     * Records one play of [uri] at [nowMs] and returns the new log text.
     *
     * Prunes anything older than [RETENTION_DAYS] on the way, so the log stays a
     * rolling five years without a separate cleanup job.
     */
    fun note(raw: String, uri: String, nowMs: Long): String {
        if (uri.isBlank()) return raw
        val today = epochDay(nowMs)
        val entries = parse(raw).toMutableList()
        val existing = entries.indexOfFirst { it.epochDay == today && it.uri == uri }
        if (existing >= 0) {
            entries[existing] = entries[existing].copy(count = entries[existing].count + 1)
        } else {
            entries += Entry(today, uri, 1)
        }
        return serialise(prune(entries, today))
    }

    /** Drops entries outside the retention window and enforces [MAX_ENTRIES]. */
    fun prune(entries: List<Entry>, todayEpochDay: Int): List<Entry> {
        val oldest = todayEpochDay - RETENTION_DAYS
        var kept = entries.filter { it.epochDay >= oldest && it.epochDay <= todayEpochDay }
        if (kept.size > MAX_ENTRIES) {
            // Keep the newest: the oldest plays are the ones no period on screen asks
            // about any more.
            kept = kept.sortedByDescending { it.epochDay }.take(MAX_ENTRIES)
                .sortedBy { it.epochDay }
        }
        return kept
    }

    /**
     * Plays per song between two epoch days, inclusive.
     *
     * [from] may be [Int.MIN_VALUE] to mean "everything kept".
     */
    fun counts(entries: List<Entry>, fromDay: Int, toDay: Int = Int.MAX_VALUE): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (entry in entries) {
            if (entry.epochDay < fromDay || entry.epochDay > toDay) continue
            out[entry.uri] = (out[entry.uri] ?: 0) + entry.count
        }
        return out
    }

    /** Total plays across every song in a window. */
    fun total(entries: List<Entry>, fromDay: Int, toDay: Int = Int.MAX_VALUE): Int =
        counts(entries, fromDay, toDay).values.sum()

    /**
     * The day [Period] starts at, for a clock reading of [nowMs].
     *
     * Deliberately calendar-ish for the two that name a calendar: "this year" is the
     * first of January, not 365 days back, and "past 12 months" is a rolling 365.
     */
    fun startDay(period: Period, nowMs: Long): Int {
        val today = epochDay(nowMs)
        return when (period) {
            Period.WEEK -> today - 6
            Period.MONTHS_12 -> today - 364
            Period.THIS_YEAR -> epochDay(startOfYear(nowMs))
            Period.YEARS_5 -> today - RETENTION_DAYS
        }
    }

    /** Milliseconds since epoch of 1 January of the year [nowMs] falls in, UTC. */
    fun startOfYear(nowMs: Long): Long {
        // Walk back to the first day whose year starts: cheap and timezone-free,
        // which is what a stored epoch day already is.
        var day = epochDay(nowMs)
        val year = yearOfDay(day)
        while (yearOfDay(day - 1) == year) day--
        return day * 86_400_000L
    }

    /** Calendar year of a 1970-based day number (proleptic Gregorian, no timezone). */
    fun yearOfDay(epochDay: Int): Int {
        // Civil-from-days (Howard Hinnant's algorithm): exact, no libraries.
        val z = epochDay.toLong() + 719_468
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val month = if (mp < 10) mp + 3 else mp - 9
        return (y + if (month <= 2) 1 else 0).toInt()
    }
}
