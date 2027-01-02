package com.lyricssync.app.ui

/** Pure timing and easing rules for [LiquidHeartView]. */
object LiquidHeartMath {
    const val LIKE_DURATION_MS = 1_800L
    const val FILL_RISE_MS = 900f
    const val UNLIKE_DURATION_MS = 400L

    const val OUTLINE_FADE_START_MS = 700f
    const val OUTLINE_FADE_END_MS = 1_000f
    const val SWELL_PEAK_MS = 850f

    const val DROPS_START_MS = 950f
    const val DROPS_END_MS = 1_700f
    const val DROP_STAGGER_MS = 35f
    const val DROP_COUNT = 7

    fun clamp01(value: Float): Float = value.coerceIn(0f, 1f)

    fun smooth(value: Float): Float {
        val t = clamp01(value)
        return t * t * (3f - 2f * t)
    }

    /** The liquid reaches the top at 900 ms and remains full through the burst. */
    fun liquidAt(likeTimeMs: Float): Float = clamp01(likeTimeMs / FILL_RISE_MS)

    /** The outline starts disappearing at 700 ms and is gone at 1000 ms. */
    fun outlineAt(likeTimeMs: Float): Float =
        1f - smooth((likeTimeMs - OUTLINE_FADE_START_MS) /
            (OUTLINE_FADE_END_MS - OUTLINE_FADE_START_MS))

    /** A restrained 1.08 swell, peaking at 850 ms and landing at 1000 ms. */
    fun scaleAt(likeTimeMs: Float): Float = when {
        likeTimeMs <= 700f -> 1f
        likeTimeMs < SWELL_PEAK_MS ->
            1f + 0.08f * smooth((likeTimeMs - 700f) / (SWELL_PEAK_MS - 700f))
        likeTimeMs < OUTLINE_FADE_END_MS ->
            1.08f - 0.08f * smooth((likeTimeMs - SWELL_PEAK_MS) /
                (OUTLINE_FADE_END_MS - SWELL_PEAK_MS))
        else -> 1f
    }

    /** Waves lose amplitude on the way to the full, flat heart. */
    fun waveStrengthAt(likeTimeMs: Float): Float =
        if (likeTimeMs >= FILL_RISE_MS) 0f
        else 1f - smooth((likeTimeMs - 600f) / (FILL_RISE_MS - 600f))

    fun dropDelayMs(index: Int): Float = index * DROP_STAGGER_MS

    fun dropActive(likeTimeMs: Float, index: Int): Boolean {
        if (index < 0 || index >= DROP_COUNT) return false
        val start = DROPS_START_MS + dropDelayMs(index)
        return likeTimeMs >= start && likeTimeMs < DROPS_END_MS
    }

    /** 0 at birth, 1 when this drop has shrunk away; all drops end by 1700 ms. */
    fun dropProgress(likeTimeMs: Float, index: Int): Float {
        if (index < 0 || index >= DROP_COUNT) return 0f
        if (likeTimeMs >= DROPS_END_MS) return 1f
        if (!dropActive(likeTimeMs, index)) return 0f
        val start = DROPS_START_MS + dropDelayMs(index)
        return clamp01((likeTimeMs - start) / (DROPS_END_MS - start))
    }

    /** Resume the remaining like timeline instead of restarting a reversed fill. */
    fun fillingDuration(fromLikeTimeMs: Float): Long =
        (LIKE_DURATION_MS.toFloat() - fromLikeTimeMs.coerceIn(0f, LIKE_DURATION_MS.toFloat()))
            .toLong().coerceAtLeast(1L)
}
