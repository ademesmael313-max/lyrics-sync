package com.lyricssync.app

import com.lyricssync.app.ui.LiquidHeartMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidHeartTest {
    @Test
    fun liquidRisesFromTipToTopIn900Ms() {
        assertEquals(0f, LiquidHeartMath.liquidAt(0f), 0.0001f)
        assertEquals(0.5f, LiquidHeartMath.liquidAt(450f), 0.0001f)
        assertEquals(1f, LiquidHeartMath.liquidAt(900f), 0.0001f)
        assertEquals(1f, LiquidHeartMath.liquidAt(1800f), 0.0001f)
    }

    @Test
    fun outlineAndSwellFinishTogether() {
        assertEquals(1f, LiquidHeartMath.outlineAt(700f), 0.0001f)
        assertEquals(0f, LiquidHeartMath.outlineAt(1000f), 0.0001f)
        assertEquals(1.08f, LiquidHeartMath.scaleAt(850f), 0.0001f)
        assertEquals(1f, LiquidHeartMath.scaleAt(1000f), 0.0001f)
    }

    @Test
    fun sevenDropsBurstAndAllVanishBy1700Ms() {
        var activeAtStart = 0
        var index = 0
        while (index < LiquidHeartMath.DROP_COUNT) {
            if (LiquidHeartMath.dropActive(950f, index)) activeAtStart++
            assertFalse(LiquidHeartMath.dropActive(1700f, index))
            index++
        }
        assertEquals(1, activeAtStart)
        assertTrue(LiquidHeartMath.dropActive(1100f, 4))
        assertEquals(1f, LiquidHeartMath.dropProgress(1700f, 0), 0.0001f)
    }

    @Test
    fun reversedFillKeepsRemainingTimeline() {
        assertEquals(1800L, LiquidHeartMath.fillingDuration(0f))
        assertEquals(1350L, LiquidHeartMath.fillingDuration(450f))
        assertEquals(1L, LiquidHeartMath.fillingDuration(1800f))
        assertEquals(400L, LiquidHeartMath.UNLIKE_DURATION_MS)
    }

    @Test
    fun wavesFlattenAsHeartBecomesFull() {
        assertEquals(1f, LiquidHeartMath.waveStrengthAt(0f), 0.0001f)
        assertEquals(0f, LiquidHeartMath.waveStrengthAt(900f), 0.0001f)
        assertTrue(LiquidHeartMath.waveStrengthAt(750f) < 1f)
    }
}
