package com.lyricssync.app.driving

import com.lyricssync.app.lrc.Lrc
import com.lyricssync.app.lrc.LyricLine
import kotlin.math.abs

/** Small, Android-free rules used by the Driving mode screen. */
object DrivingModeLogic {

    private const val MIN_SWIPE_VELOCITY = 1_000f

    enum class Swipe { NONE, NEXT, PREVIOUS }

    /**
     * Returns only the lyric row at the playhead. Before the first stamped row,
     * on an instrumental/blank row, or for wholly untimed lyrics, returns null.
     * The activity decides whether to show an empty row or a no-lyrics message.
     */
    fun currentLine(lines: List<LyricLine>, positionMs: Long): LyricLine? {
        // Lrc.indexAt expects timed rows in timeline order. Driving mode can also
        // receive a partially stamped sheet, so ignore drafts and sort by stamp
        // rather than letting an untimed row confuse the binary search.
        val timed = lines.filter { it.isTimed }.sortedBy { it.startMs }
        if (timed.isEmpty()) return null
        val index = Lrc.indexAt(timed, positionMs)
        return timed.getOrNull(index)?.takeIf { it.text.isNotBlank() }
    }

    /** Left is next; right is previous. Vertical or slow gestures do nothing. */
    fun swipeDirection(velocityX: Float, velocityY: Float): Swipe {
        if (abs(velocityX) < MIN_SWIPE_VELOCITY) return Swipe.NONE
        if (abs(velocityX) <= abs(velocityY)) return Swipe.NONE
        return if (velocityX < 0f) Swipe.NEXT else Swipe.PREVIOUS
    }

    /** The flag belongs to this activity only, and only while playback is live. */
    fun shouldKeepScreenOn(modeOpen: Boolean, resumed: Boolean, playing: Boolean): Boolean =
        modeOpen && resumed && playing
}
