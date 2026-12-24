package com.lyricssync.app.ui

/** Distance-based focus targets and upper-third scroll geometry for a lyric row. */
object ActiveLyricFocus {
    data class Target(val opacity: Float, val scale: Float, val blurDp: Float)

    fun target(distance: Int): Target = Target(opacity(distance), scale(distance), blurDp(distance))

    fun opacity(distance: Int): Float = when {
        distance <= 0 -> 1f
        distance == 1 -> 0.45f
        else -> 0.20f
    }

    fun scale(distance: Int): Float = when {
        distance <= 0 -> 1.05f
        distance == 1 -> 1f
        else -> 0.96f
    }

    fun blurDp(distance: Int): Float = when {
        distance <= 0 -> 0f
        distance == 1 -> 1f
        else -> 2.5f
    }

    /** Scroll offset that places the row's centre at [focusFraction] of viewport height. */
    fun focalScrollY(
        viewportHeight: Float,
        rowTop: Float,
        rowHeight: Float,
        focusFraction: Float = 0.30f
    ): Float = viewportHeight * focusFraction - viewportHeight / 2f - rowTop - rowHeight / 2f
}
