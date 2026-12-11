package com.lyricssync.app.ui

/**
 * Which song a vertical swipe on the cover is asking for.
 *
 * The gesture is deliberately not "one swipe, one song". That rule is impossible to
 * get right without trying it on a device: a fast flick that travels 60 px and a
 * slow drag that travels 300 px both feel like one gesture to the person making
 * them, and a threshold tuned for the first turns every small movement into a
 * skipped track.
 *
 * So the swipe is proportional instead: how far the cover has been dragged is
 * divided by the cover's own height, and every whole cover-height crossed is one
 * song. A flick therefore has to actually go somewhere to change anything, and a
 * long deliberate drag can skip several. Nothing here touches Android types, so the
 * rule is testable on the JVM.
 */
object SwipePicker {

    /**
     * The song [dragPx] of travel is pointing at, given what the queue offers.
     *
     * [next] and [previous] are how many songs exist in each direction (0 when the
     * queue ends, or repeats are off and there is a first/last song). The answer is
     * clamped to what actually exists, so dragging further than the queue simply
     * lands on its last reachable song instead of failing.
     *
     * Negative `dragPx` is an upward drag (forward); positive is downward (back).
     */
    fun songsAway(dragPx: Float, coverPx: Float): Int {
        if (coverPx <= 0f) return 0
        // +0.5 rounds to nearest: a swipe that is most of the way to the next cover
        // commits, one that is only nudged does not.
        val covers = dragPx / coverPx
        val rounded = if (covers >= 0f) (covers + 0.5f).toInt() else (covers - 0.5f).toInt()
        // Forward is up, so a positive upward drag of a whole cover is +1 song.
        return -rounded
    }

    /** Clamps a requested jump to what the queue can actually supply. */
    fun clamp(wanted: Int, next: Int, previous: Int): Int = when {
        wanted > 0 -> wanted.coerceAtMost(next.coerceAtLeast(0))
        wanted < 0 -> wanted.coerceAtLeast(-previous.coerceAtLeast(0))
        else -> 0
    }

    /**
     * How far the cover should be lifted for a drag, as a fraction of its height,
     * with the travel damped once it passes one cover so the second and third songs
     * cost progressively more finger (and the artwork never flies off the screen).
     */
    fun offsetFraction(dragPx: Float, coverPx: Float): Float {
        if (coverPx <= 0f) return 0f
        // The first cover of travel moves the artwork one cover: the gesture and
        // the picture agree. Past that it damps, because the artwork is now off
        // screen anyway and a third song should cost more finger than the first.
        fun curve(covers: Float): Float =
            if (covers <= 1f) covers else 1f - 0.5f * (1f - 1f / covers)
        val covers = -dragPx / coverPx
        return if (covers >= 0f) curve(covers) else -curve(-covers)
    }

    /** Alpha for the cover while it is being dragged away: never fully invisible. */
    fun offsetAlpha(offsetFraction: Float): Float =
        1f - 0.45f * kotlin.math.abs(offsetFraction).coerceIn(0f, 1f)
}
