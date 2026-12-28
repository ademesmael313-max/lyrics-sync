package com.lyricssync.app.ui

import android.os.SystemClock
import android.view.Choreographer

/**
 * A small framework-only two-dimensional spring driver.
 *
 * Choreographer supplies frames, while [MagneticEdgeMath] supplies the actual
 * spring state. Cancelling only stops callbacks; it deliberately does not move
 * the window, so a new touch can take over at the current position.
 */
class EdgeSpring(
    private val onFrame: (x: Float, y: Float, velocityX: Float, velocityY: Float) -> Unit,
    private val onSettled: () -> Unit
) {

    var isRunning: Boolean = false
        private set

    private var generation = 0L
    private var frameCallback: Choreographer.FrameCallback? = null
    private var startedAtMs = 0L
    private var startX = 0f
    private var startY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var velocityX = 0f
    private var velocityY = 0f

    fun start(
        startX: Float,
        startY: Float,
        targetX: Float,
        targetY: Float,
        initialVelocityX: Float,
        initialVelocityY: Float
    ) {
        cancel()
        this.startX = startX
        this.startY = startY
        this.targetX = targetX
        this.targetY = targetY
        velocityX = initialVelocityX.ifFiniteOrZero()
        velocityY = initialVelocityY.ifFiniteOrZero()
        startedAtMs = SystemClock.uptimeMillis()
        isRunning = true
        val myGeneration = ++generation
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!isRunning || myGeneration != generation) return
                val elapsed = ((SystemClock.uptimeMillis() - startedAtMs) / 1000f).coerceAtLeast(0f)
                val x = MagneticEdgeMath.springState(startX, targetX, velocityX, elapsed)
                val y = MagneticEdgeMath.springState(startY, targetY, velocityY, elapsed)
                onFrame(x.position, y.position, x.velocity, y.velocity)
                val settled = MagneticEdgeMath.isSettled(x, targetX) &&
                    MagneticEdgeMath.isSettled(y, targetY)
                if (settled || elapsed >= MAX_DURATION_SECONDS) {
                    isRunning = false
                    frameCallback = null
                    onFrame(targetX, targetY, 0f, 0f)
                    onSettled()
                } else {
                    frameCallback = this
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
        frameCallback = callback
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun cancel() {
        generation++
        isRunning = false
        frameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        frameCallback = null
    }

    private fun Float.ifFiniteOrZero(): Float = if (isFinite()) this else 0f

    private companion object {
        const val MAX_DURATION_SECONDS = 3f
    }
}
