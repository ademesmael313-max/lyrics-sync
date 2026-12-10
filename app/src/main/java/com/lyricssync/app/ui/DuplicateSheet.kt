package com.lyricssync.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.lyricssync.app.media.Duplicates
import com.lyricssync.app.media.Track
import com.lyricssync.app.media.sameFile
import java.io.File

/**
 * Reviews the duplicate songs in a library and offers to remove the extra copies.
 *
 * The whole point of this screen is **seeing before deleting**, so it does not have a
 * one-tap "delete everything" at the top. Each group lists its copies with the keeper
 * marked, says where each file lives, and the removal is by explicit confirmation
 * naming a count.
 *
 * Deletion goes through the same [com.lyricssync.app.media.MediaRepository.delete] the
 * rest of the app uses. Files it cannot remove (a read-only SD card, a scoped-storage
 * URI) are reported rather than silently skipped, because "I deleted it and it is still
 * there" is worse than a refusal.
 */
object DuplicateSheet {

    fun open(activity: Activity, library: List<Track>, onDeleted: () -> Unit) {
        val colors = Theme.colors(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val groups = Duplicates.groups(library)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background)
        }

        // ---- header
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(16), dp(6))
        }
        header.addView(android.widget.ImageButton(activity).apply {
            setImageResource(com.lyricssync.app.R.drawable.ic_back)
            setColorFilter(colors.textPrimary)
            background = null
            contentDescription = "Back"
            setOnClickListener { activity.finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(activity).apply {
            text = "Duplicate songs"
            setTextColor(colors.textPrimary)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val subtitle = TextView(activity).apply {
            setTextColor(colors.textSecondary)
            textSize = 12f
        }
        titles.addView(subtitle)
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        if (groups.isEmpty()) {
            root.addView(TextView(activity).apply {
                text = "No duplicates.\n\nEvery song in your library appears once. " +
                    "Copies are matched on title, artist and length, so a cover or a " +
                    "live version is left alone."
                setTextColor(colors.textSecondary)
                textSize = 13.5f
                setPadding(dp(22), dp(20), dp(22), dp(20))
            })
            activity.setContentView(root)
            return
        }

        val redundant = groups.map { Duplicates.redundant(it) }
        val totalWasted = groups.sumOf { it.wastedMs }
        subtitle.text = "${groups.size} song${if (groups.size == 1) "" else "s"} stored twice · " +
            "${minutes(totalWasted)} could be freed"

        // ---- the list
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        groups.forEachIndexed { index, group ->
            val keep = Duplicates.best(group.copies)
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = Theme.rounded(colors.surface, 16f * density, colors.divider)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            card.addView(TextView(activity).apply {
                text = keep?.title ?: group.key
                setTextColor(colors.textPrimary)
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            card.addView(TextView(activity).apply {
                text = "${group.size} copies · ${keep?.artist.orEmpty()}"
                setTextColor(colors.textSecondary)
                textSize = 11.5f
            })

            // Copies, keeper first, with the reason it is the keeper.
            group.copies.forEach { copy ->
                val isKeep = copy.sameFile(keep)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(9), 0, 0)
                }
                row.addView(ImageView(activity).apply {
                    setImageResource(
                        if (isKeep) com.lyricssync.app.R.drawable.ic_check
                        else com.lyricssync.app.R.drawable.ic_close
                    )
                    imageTintList = ColorStateList.valueOf(
                        if (isKeep) colors.accent else colors.textSecondary
                    )
                    alpha = if (isKeep) 1f else 0.6f
                }, LinearLayout.LayoutParams(dp(18), dp(18)))

                val details = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                }
                details.addView(TextView(activity).apply {
                    text = if (isKeep) "Keep this copy" else "Remove this copy"
                    setTextColor(if (isKeep) colors.accent else colors.textPrimary)
                    textSize = 13f
                })
                details.addView(TextView(activity).apply {
                    // Where it is, and how good it is. The folder is the useful part:
                    // it is how you recognise which copy you care about.
                    val where = File(copy.folder.ifBlank { copy.uri }).parent ?: copy.folder
                    val quality = buildList {
                        if (copy.bitrate > 0) add("${copy.bitrate / 1000} kbps")
                        if (copy.sizeBytes > 0) add(megabytes(copy.sizeBytes))
                        add(minutes(copy.durationMs))
                    }.joinToString(" · ")
                    text = "$where\n$quality"
                    setTextColor(colors.textSecondary)
                    textSize = 10.5f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                })
                row.addView(details, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row)
            }
            body.addView(card)
        }
        root.addView(ScrollView(activity).apply {
            addView(body)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ---- the single action, at the bottom, naming what it will do
        val remove = android.widget.Button(activity).apply {
            val count = redundant.sumOf { it.size }
            text = "Remove $count extra cop${if (count == 1) "y" else "ies"}"
            setOnClickListener {
                confirmRemoval(activity, redundant.flatten(), onDeleted)
            }
        }
        root.addView(remove, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(20), dp(6), dp(20), dp(20)) })

        activity.setContentView(root)
        Motion.riseIn(root, riseDp = 8f)
    }

    /**
     * Deletes the extras after an explicit confirmation.
     *
     * The dialog repeats the count because the button below the list may have been
     * scrolled past, and a destructive action should never be taken on trust.
     */
    private fun confirmRemoval(activity: Activity, extras: List<Track>, onDeleted: () -> Unit) {
        if (extras.isEmpty()) return
        android.app.AlertDialog.Builder(activity)
            .setTitle("Remove ${extras.size} file${if (extras.size == 1) "" else "s"}?")
            .setMessage(
                "These copies will be deleted from storage. The kept copy of each song " +
                    "is not touched.\n\nThis cannot be undone."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val repo = com.lyricssync.app.media.MediaRepository(activity)
                var deleted = 0
                var failed = 0
                extras.forEach { track ->
                    if (repo.delete(android.net.Uri.parse(track.uri))) deleted++ else failed++
                }
                val message = when {
                    failed == 0 -> "Removed $deleted file${if (deleted == 1) "" else "s"}"
                    deleted == 0 -> "Could not delete these files — the storage may be read-only"
                    else -> "Removed $deleted, could not remove $failed"
                }
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                onDeleted()
                activity.finish()
            }
            .show()
    }

    private fun minutes(ms: Long): String {
        val total = (ms / 1000L).toInt()
        return if (total >= 3600) "${total / 3600} h ${(total % 3600) / 60} min" else "${total / 60} min"
    }

    private fun megabytes(bytes: Long): String =
        if (bytes >= 1024L * 1024L) "%.1f MB".format(bytes / (1024.0 * 1024.0)) else "${bytes / 1024} kB"
}
