package com.lyricssync.app

import com.lyricssync.app.ui.ActiveLyricFocus
import org.junit.Assert.assertEquals
import org.junit.Test

class ActiveLyricFocusTest {
    @Test
    fun activeLineIsCrispAndEmphasized() {
        assertEquals(1f, ActiveLyricFocus.opacity(0))
        assertEquals(1.05f, ActiveLyricFocus.scale(0))
        assertEquals(0f, ActiveLyricFocus.blurDp(0))
    }

    @Test
    fun adjacentLineIsReadableButSecondary() {
        assertEquals(0.45f, ActiveLyricFocus.opacity(1))
        assertEquals(1f, ActiveLyricFocus.scale(1))
        assertEquals(1f, ActiveLyricFocus.blurDp(1))
    }

    @Test
    fun distantLinesUseQuietTreatment() {
        assertEquals(0.20f, ActiveLyricFocus.opacity(2))
        assertEquals(0.20f, ActiveLyricFocus.opacity(20))
        assertEquals(0.96f, ActiveLyricFocus.scale(2))
        assertEquals(2.5f, ActiveLyricFocus.blurDp(2))
    }

    @Test
    fun scrollTargetPlacesRowCenterAtThirtyPercent() {
        val viewport = 1000f
        val rowTop = 420f
        val rowHeight = 80f
        val scroll = ActiveLyricFocus.focalScrollY(viewport, rowTop, rowHeight)
        val screenCenter = viewport / 2f + scroll + rowTop + rowHeight / 2f
        assertEquals(300f, screenCenter, 0.001f)
    }
}
