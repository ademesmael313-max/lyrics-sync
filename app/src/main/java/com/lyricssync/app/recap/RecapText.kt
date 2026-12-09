package com.lyricssync.app.recap

import kotlin.math.roundToInt

/**
 * Turns a [Recap] into something you can paste into a chat.
 *
 * Plain text on purpose: it survives every messaging app, it is searchable, and it
 * costs nothing to keep in step with the screen (a shared image would need its own
 * layout mirroring [RecapActivity]).
 */
object RecapText {

    fun format(recap: Recap): String = buildString {
        appendLine("My listening")
        appendLine("")
        appendLine("${recap.totalPlays} plays across ${recap.songsPlayed} songs")
        recap.topArtist?.let { artist ->
            appendLine("Most played artist: $artist (${recap.topArtistPlays} plays)")
        }
        if (recap.topSongs.isNotEmpty()) {
            appendLine("")
            appendLine("Most played")
            recap.topSongs.forEachIndexed { index, song ->
                appendLine("${index + 1}. ${song.track.title} — ${song.track.subtitle} (${song.plays})")
            }
        }
        recap.favouriteLine?.let { line ->
            appendLine("")
            appendLine("The line I keep replaying:")
            appendLine("\u201C${line.text}\u201D")
            appendLine("— ${line.song.track.title}")
        }
        appendLine("")
        appendLine("${(recap.libraryCoverage * 100).roundToInt()}% of my library played")
    }
}
