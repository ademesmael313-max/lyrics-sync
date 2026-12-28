package com.lyricssync.app.ui

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Android-free geometry and spring math for the lyric island's magnetic edges. */
object MagneticEdgeMath {

    enum class Side { LEFT, RIGHT }

    data class SpringState(val position: Float, val velocity: Float)

    /** Look ahead briefly so a deliberate fling can outweigh the current position. */
    const val VELOCITY_LOOK_AHEAD_SECONDS = 0.12f

    fun chooseSide(centerX: Float, screenCenterX: Float, velocityX: Float): Side {
        val safeVelocity = if (velocityX.isFinite()) velocityX else 0f
        val projectedCenter = centerX + safeVelocity * VELOCITY_LOOK_AHEAD_SECONDS
        return if (projectedCenter < screenCenterX) Side.LEFT else Side.RIGHT
    }

    /**
     * Analytic damped-spring position and velocity. At elapsed time zero this
     * returns the supplied position and exactly the supplied initial velocity.
     * The under-damped spring gives a small, physical overshoot without a
     * library or a frame-rate-dependent integrator.
     */
    fun springState(
        start: Float,
        target: Float,
        initialVelocity: Float,
        elapsedSeconds: Float
    ): SpringState {
        val t = elapsedSeconds.coerceAtLeast(0f)
        val omega = 14f
        val damping = 0.78f
        val decay = damping * omega
        val oscillating = omega * sqrt(1f - damping * damping)
        val offset = start - target
        val d = (initialVelocity + decay * offset) / oscillating
        val decayFactor = exp(-decay * t)
        val cosine = cos(oscillating * t)
        val sine = sin(oscillating * t)
        val position = target + decayFactor * (offset * cosine + d * sine)
        val velocity = decayFactor *
            (initialVelocity * cosine - (decay * d + oscillating * offset) * sine)
        return SpringState(position, velocity)
    }

    fun isSettled(state: SpringState, target: Float): Boolean =
        kotlin.math.abs(state.position - target) <= 0.75f &&
            kotlin.math.abs(state.velocity) <= 35f
}
