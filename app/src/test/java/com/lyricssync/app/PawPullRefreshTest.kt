package com.lyricssync.app

import com.lyricssync.app.ui.PawPullMath
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM coverage for the paw gesture's timing and motion boundaries. */
class PawPullRefreshTest {

    @Test
    fun gestureMathKeepsTheOriginalResistanceThresholdAndMaximum() {
        assertEquals(74, PawPullMath.THRESHOLD_DP)
        assertEquals(118, PawPullMath.MAX_PULL_DP)
        assertEquals(110, PawPullMath.REST_DP)
        assertEquals(0f, PawPullMath.resistedDistance(10f, 20f, 118f), 0.0001f)
        assertEquals(62f, PawPullMath.resistedDistance(120f, 20f, 118f), 0.0001f)
        assertEquals(118f, PawPullMath.resistedDistance(1_000f, 20f, 118f), 0.0001f)
    }

    @Test
    fun instantScanWaitsForMinimumButLongScanCanGripImmediately() {
        val launchedAt = 1_000L
        assertFalse(PawPullMath.shouldStartGrip(launchedAt + 899L, launchedAt, true))
        assertTrue(PawPullMath.shouldStartGrip(launchedAt + 900L, launchedAt, true))
        assertFalse(PawPullMath.shouldStartGrip(launchedAt + 10_000L, launchedAt, false))
        assertTrue(PawPullMath.shouldStartGrip(launchedAt + 10_000L, launchedAt, true))
    }

    @Test
    fun gripAndYankUseTheirSpecifiedDurations() {
        assertEquals(900L, PawPullMath.MIN_VISIBLE_MS)
        assertEquals(200L, PawPullMath.GRIP_MS)
        assertEquals(350L, PawPullMath.YANK_MS)
        assertEquals(0f, PawPullMath.gripProgress(-1L), 0.0001f)
        assertEquals(1f, PawPullMath.gripProgress(200L), 0.0001f)
        assertEquals(0f, PawPullMath.yankProgress(0L), 0.0001f)
        assertEquals(1f, PawPullMath.yankProgress(350L), 0.0001f)
    }

    @Test
    fun swayAndToeRelaxStayWithinTheirRanges() {
        for (elapsed in 0L..10_000L step 100L) {
            assertTrue(abs(PawPullMath.swayAngle(elapsed)) <= PawPullMath.SWAY_DEGREES + 0.001f)
            assertTrue(PawPullMath.toeRelax(elapsed) in 0f..1f)
        }
    }

    @Test
    fun yankEndsAtZeroWithOneSmallBounce() {
        val rest = 110f
        val bounce = 4f
        assertEquals(rest, PawPullMath.yankOffset(rest, 0L, bounce), 0.001f)
        assertEquals(0f, PawPullMath.yankOffset(rest, 350L, bounce), 0.001f)
        var minimum = 0f
        for (elapsed in 0L..350L) {
            minimum = minOf(minimum, PawPullMath.yankOffset(rest, elapsed, bounce))
        }
        assertTrue(minimum < 0f)
        assertTrue(minimum >= -bounce - 0.001f)
    }
}
