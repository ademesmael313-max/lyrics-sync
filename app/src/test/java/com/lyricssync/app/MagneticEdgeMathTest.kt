package com.lyricssync.app

import com.lyricssync.app.ui.MagneticEdgeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MagneticEdgeMathTest {

    @Test
    fun positionChoosesTheNearestSideWithoutAFling() {
        assertEquals(
            MagneticEdgeMath.Side.LEFT,
            MagneticEdgeMath.chooseSide(100f, 500f, 0f)
        )
        assertEquals(
            MagneticEdgeMath.Side.RIGHT,
            MagneticEdgeMath.chooseSide(900f, 500f, 0f)
        )
    }

    @Test
    fun flingLookAheadCanChooseTheOtherSide() {
        assertEquals(
            MagneticEdgeMath.Side.RIGHT,
            MagneticEdgeMath.chooseSide(400f, 500f, 2_000f)
        )
        assertEquals(
            MagneticEdgeMath.Side.LEFT,
            MagneticEdgeMath.chooseSide(600f, 500f, -2_000f)
        )
    }

    @Test
    fun nonFiniteVelocityFallsBackToPosition() {
        assertEquals(
            MagneticEdgeMath.Side.LEFT,
            MagneticEdgeMath.chooseSide(400f, 500f, Float.NaN)
        )
    }

    @Test
    fun springStartsAtTheSuppliedPositionAndFingerVelocity() {
        val state = MagneticEdgeMath.springState(
            start = 120f,
            target = 0f,
            initialVelocity = 2_400f,
            elapsedSeconds = 0f
        )
        assertEquals(120f, state.position, 0.001f)
        assertEquals(2_400f, state.velocity, 0.001f)
    }

    @Test
    fun springSettlesEvenAfterAVeryFastFling() {
        var state = MagneticEdgeMath.springState(0f, 100f, 12_000f, 0f)
        for (frame in 1..180) {
            state = MagneticEdgeMath.springState(0f, 100f, 12_000f, frame / 60f)
        }
        assertTrue(state.position.isFinite())
        assertTrue(state.velocity.isFinite())
        assertTrue(MagneticEdgeMath.isSettled(state, 100f))
    }
}
