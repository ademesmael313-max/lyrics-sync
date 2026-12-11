package com.lyricssync.app.player

/**
 * When to hand one song over to the next, and how loud each of them is while that
 * happens.
 *
 * The app had a DJ **filter** sweep — the last seven seconds were high-passed away
 * and the track ended — but never two songs playing at once, which is what a
 * crossfade is. Doing that needs a second player, and once two players exist the
 * rules that matter are timing ones: how long before the end the next song starts,
 * how the two gains move, and what happens if the user taps Next or pauses halfway
 * through.
 *
 * All of that arithmetic lives here, free of Android, so it can be tested. The
 * players and the ticker are the caller's problem.
 */
object Crossfade {

    /** The transition the user picked. */
    enum class Mode(val label: String) {
        /** Next song starts early and both fade across [seconds]. */
        OVERLAP("Overlap"),

        /** The current song is cut [seconds] early; the next one starts immediately. */
        JOIN("Join"),

        /** No hand-over: songs end, then the next starts. */
        OFF("Off")
    }

    /** How long the hand-over lasts, in ms. Zero when off. */
    fun durationMs(mode: Mode, seconds: Int): Long = when (mode) {
        Mode.OFF -> 0L
        else -> (seconds.coerceIn(1, 20) * 1000L)
    }

    /**
     * Whether a transition should start now.
     *
     * [remainingMs] is how much of the current song is left, [durationMs] the
     * transition length. A song shorter than the transition never triggers one: it
     * would start fading the moment it began, which sounds like a mistake rather
     * than a mix. That is the same rule the filter sweep had by accident (it simply
     * swept from the first tick) and it is the one thing that most obviously needs
     * saying out loud.
     */
    fun shouldStart(
        mode: Mode,
        remainingMs: Long,
        transitionMs: Long,
        trackMs: Long,
        alreadyRunning: Boolean,
        hasNext: Boolean
    ): Boolean {
        if (mode == Mode.OFF) return false
        if (!hasNext) return false
        if (alreadyRunning) return false
        if (transitionMs <= 0L) return false
        if (remainingMs <= 0L) return false
        // A track shorter than the transition would be faded away from its first
        // second, which sounds like a fault rather than a mix.
        if (trackMs in 1..(transitionMs + 1_000L)) return false
        return remainingMs <= transitionMs
    }

    /**
     * Gain for the outgoing player at [elapsedMs] into a transition of [lengthMs].
     *
     * Equal-power rather than linear: a linear crossfade dips in the middle because
     * two correlated signals at 50 % do not sum to the same loudness, and the dip is
     * audible as a hole in the mix. cos/sin keeps the perceived level flat.
     */
    fun outgoingGain(elapsedMs: Long, lengthMs: Long): Float {
        if (lengthMs <= 0L) return 1f
        val progress = (elapsedMs.toFloat() / lengthMs).coerceIn(0f, 1f)
        return kotlin.math.cos(progress * (Math.PI / 2).toFloat()).coerceIn(0f, 1f)
    }

    /** Gain for the incoming player, the equal-power partner of [outgoingGain]. */
    fun incomingGain(elapsedMs: Long, lengthMs: Long): Float {
        if (lengthMs <= 0L) return 1f
        val progress = (elapsedMs.toFloat() / lengthMs).coerceIn(0f, 1f)
        return kotlin.math.sin(progress * (Math.PI / 2).toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Where the incoming song should start playing.
     *
     * Pre-roll: the next song is loaded and *not* started until the transition
     * begins, so its audio must begin at 0. A resume point is deliberately ignored
     * here — starting the next track 40 seconds in, because it was left there last
     * week, would delete the first verse of a crossfade.
     */
    fun incomingStartMs(): Long = 0L

    /**
     * The outgoing track is muted from this point, so a song that ends before the
     * transition does cannot leave a silent tail playing over the new one.
     */
    fun finished(elapsedMs: Long, lengthMs: Long): Boolean = elapsedMs >= lengthMs
}
