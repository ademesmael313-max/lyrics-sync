package com.lyricssync.app.stats

import android.content.Context
import android.content.Intent
import com.lyricssync.app.quote.QuoteFileProvider
import com.lyricssync.app.media.Track
import com.lyricssync.app.storage.Prefs
import java.io.File

/**
 * Writes the listening CSVs to disk and hands them to a share sheet.
 *
 * Where they go: the app's own `exports/` folder, not the shared Downloads
 * directory. Writing into another app's storage on Android 10+ needs
 * `MediaStore` downloads and a permission conversation, and the file would then be
 * hard to find for the person who asked for it. Sharing from the app's folder is
 * one tap, needs no permission, and the user chooses where the file lands — Drive,
 * Files, email, a spreadsheet app.
 *
 * Three files are written together so they describe the same moment; the share
 * intent carries all three.
 */
object ListeningExport {

    /** What an export produced, for the toast. */
    data class Result(val files: List<File>, val songs: Int, val artists: Int, val days: Int)

    private fun folder(context: Context): File =
        File(context.filesDir, "exports").apply { if (!exists()) mkdirs() }

    /** Writes everything and returns the files, in the order songs, artists, history. */
    fun write(context: Context, prefs: Prefs, library: List<Track>): Result {
        val now = System.currentTimeMillis()
        val entries = prefs.playLog()
        val byUri = library.associateBy { it.uri }
        val periods = PlayLog.Period.entries
        val perPeriod = periods.associateWith { period ->
            PlayLog.counts(entries, PlayLog.startDay(period, now))
        }

        val songRows = library.map { track ->
            ListeningCsv.SongRow(
                title = track.title,
                artist = track.subtitle,
                album = track.album,
                plays = periods.associateWith { perPeriod.getValue(it)[track.uri] ?: 0 }
            )
        }.filter { row -> row.plays.values.any { it > 0 } }
            .sortedByDescending { row -> row.plays[PlayLog.Period.YEARS_5] ?: 0 }

        val artistRows = songRows.groupBy { it.artist }.map { (artist, rows) ->
            ListeningCsv.ArtistRow(
                artist = artist,
                songs = rows.size,
                plays = periods.associateWith { period -> rows.sumOf { it.plays[period] ?: 0 } }
            )
        }.sortedByDescending { row -> row.plays[PlayLog.Period.YEARS_5] ?: 0 }

        val dir = folder(context)
        val songsFile = File(dir, ListeningCsv.fileName(now, "songs"))
        val artistsFile = File(dir, ListeningCsv.fileName(now, "artists"))
        val historyFile = File(dir, ListeningCsv.fileName(now, "history"))

        runCatching { songsFile.writeText(ListeningCsv.songs(songRows)) }
        runCatching { artistsFile.writeText(ListeningCsv.artists(artistRows)) }
        runCatching {
            historyFile.writeText(
                ListeningCsv.history(
                    entries,
                    titleOf = { uri -> byUri[uri]?.title ?: uri.substringAfterLast('/') },
                    artistOf = { uri -> byUri[uri]?.subtitle ?: "" }
                )
            )
        }

        prefs.listeningExportFinishedAt = now
        val written = listOf(songsFile, artistsFile, historyFile).filter { it.exists() && it.length() > 0 }
        return Result(written, songRows.size, artistRows.size, entries.map { it.epochDay }.distinct().size)
    }

    /**
     * Share sheet carrying every file an export produced.
     *
     * The files are copied into the app's own share directory first: `filesDir` is
     * not readable by other apps, and a `content://` URI pointing at the quote
     * provider only resolves inside its own folder. Copying keeps the provider's
     * "one directory, read-only" rule intact rather than widening it.
     */
    fun share(context: Context, files: List<File>) {
        if (files.isEmpty()) return
        val uris = ArrayList<android.net.Uri>()
        for (file in files) {
            val uri = runCatching {
                QuoteFileProvider.uriFor(context, file.name, file.readBytes())
            }.getOrNull()
            if (uri != null) uris += uri
        }
        if (uris.isEmpty()) return
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "Lyrics Sync listening data")
            putExtra(Intent.EXTRA_TEXT, "Most played by week, 12 months, this year and five years, plus the dated play log.")
            if (uris.size == 1) {
                putExtra(Intent.EXTRA_STREAM, uris.first())
            } else {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share listening data")) }
    }

    /** Writes to a user-chosen location, for the "Save as…" path. */
    fun writeTo(context: Context, uri: android.net.Uri, files: List<File>): Boolean =
        runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { writer ->
                files.forEachIndexed { index, file ->
                    if (index > 0) writer.write("\n\n")
                    writer.write(file.readText())
                }
            }
            true
        }.getOrDefault(false)
}
