package org.nov0caina.sounder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollToTopPillStyleTest {

    @Test
    fun lightThemeProducesFrostedTranslucentFillAndHairlineStroke() {
        val colors =
            ScrollToTopPillStyle.computeFrostedPillColors(
                surfaceColor = 0xFFFFFFFF.toInt(),
                onSurfaceColor = 0xFF0F172A.toInt(),
                primaryColor = 0xFF0D9488.toInt(),
            )

        val bgAlpha = (colors.backgroundColor ushr 24) and 0xFF
        val strokeAlpha = (colors.strokeColor ushr 24) and 0xFF
        assertEquals(224, bgAlpha)
        assertTrue(strokeAlpha in 24..48)
        assertEquals(0x0F172A, colors.strokeColor and 0x00FFFFFF)
    }

    @Test
    fun darkAndAmoledThemesLiftSurfaceSlightlyWithTranslucentGlassRim() {
        val darkColors =
            ScrollToTopPillStyle.computeFrostedPillColors(
                surfaceColor = 0xFF1C242E.toInt(),
                onSurfaceColor = 0xFFF1F5F9.toInt(),
                primaryColor = 0xFF2DD4BF.toInt(),
            )
        val amoledColors =
            ScrollToTopPillStyle.computeFrostedPillColors(
                surfaceColor = 0xFF000000.toInt(),
                onSurfaceColor = 0xFFFFFFFF.toInt(),
                primaryColor = 0xFF2DD4BF.toInt(),
            )

        val darkBgAlpha = (darkColors.backgroundColor ushr 24) and 0xFF
        val amoledBgAlpha = (amoledColors.backgroundColor ushr 24) and 0xFF
        assertEquals(214, darkBgAlpha)
        assertEquals(214, amoledBgAlpha)

        // AMOLED pure black receives subtle glass luminance lift so the capsule remains distinct
        val amoledRed = (amoledColors.backgroundColor ushr 16) and 0xFF
        assertTrue("Expected subtle glass lift on pure black surface", amoledRed > 0)
        assertTrue(((amoledColors.strokeColor ushr 24) and 0xFF) in 36..64)
    }
}
