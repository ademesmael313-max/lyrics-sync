package com.lyricssync.app.demo

import com.lyricssync.app.media.Track

/**
 * Writer's lyrics for the bundled demo tracks, so a fresh install has something
 * that moves with the music before any library permission is granted.
 *
 * They are written as plain lines: the sheet estimates the timings from each
 * demo's length ([com.lyricssync.app.lrc.LyricsSync]), the same way it syncs any
 * pasted lyrics.
 */
object DemoLyrics {

    private val byTitle = mapOf(
        "Golden Hour" to """
            the kitchen window turns to honey
            the kettle hums a note or two
            we let the morning take its time
            there is nowhere we have to be

            golden hour, golden hour
            spilling over the edge of the day
            golden hour, golden hour
            tell the sun it can stay

            your shadow leans across the table
            drawing circles on the floor
            every clock forgets its numbers
            when you're standing at the door

            golden hour, golden hour
            spilling over the edge of the day
            golden hour, golden hour
            tell the sun it can stay

            hold the light a little longer
            hold the light a little longer
        """.trimIndent(),

        "Midnight Drive" to """
            headlights cutting through the rain
            the radio is half asleep
            we are two dots on a black map
            with a promise we can keep

            midnight drive, no destination
            just the road and the engine's hum
            midnight drive, the city shrinking
            in the mirror where we come from

            every streetlight is a chorus
            every bridge a quiet beat
            i don't need to know the ending
            with you in the passenger seat

            midnight drive, no destination
            just the road and the engine's hum
            midnight drive, the city shrinking
            in the mirror where we come from

            drive until the sky turns silver
            drive until the sky turns silver
        """.trimIndent(),

        "Paper Lanterns" to """
            we wrote our wishes on the paper
            struck a match and let them rise
            little fires above the garden
            floating up into the night

            paper lanterns, paper lanterns
            carry everything we said
            paper lanterns, paper lanterns
            burn a while and then forget

            the neighbours watched us from their windows
            counting stars we could not name
            you said nothing lasts forever
            so we said it all the same

            paper lanterns, paper lanterns
            carry everything we said
            paper lanterns, paper lanterns
            burn a while and then forget

            if the wind takes them too early
            if the wind takes them too early
        """.trimIndent()
    )

    /** Demo lyric text for [track], or null when the track is not a demo. */
    fun forTrack(track: Track): String? {
        if (!DemoContent.isDemo(track)) return null
        return byTitle[track.title]
    }

    /**
     * Titles that already have written lyrics. The automatic fill uses this to skip
     * a demo song instead of spending a request on lyrics the app ships with.
     */
    val writtenTitles: Set<String> get() = byTitle.keys
}
