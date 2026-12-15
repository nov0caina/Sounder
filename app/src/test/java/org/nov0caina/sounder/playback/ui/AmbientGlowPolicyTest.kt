package org.nov0caina.sounder.playback.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientGlowPolicyTest {

    @Test
    fun radialMask_reachesZeroStrictlyInsideBoundedEdgesAndStaysFullAtCenter() {
        val size = AmbientGlowProcessor.BAKE_SIZE
        val centerAlpha = AmbientGlowProcessor.computeRadialMaskAlpha(31, 31, size)
        assertEquals(1f, centerAlpha, 0.001f)

        for (i in 0 until size) {
            assertEquals("Top edge must be 0", 0f, AmbientGlowProcessor.computeRadialMaskAlpha(i, 0, size), 0.0001f)
            assertEquals("Bottom edge must be 0", 0f, AmbientGlowProcessor.computeRadialMaskAlpha(i, size - 1, size), 0.0001f)
            assertEquals("Left edge must be 0", 0f, AmbientGlowProcessor.computeRadialMaskAlpha(0, i, size), 0.0001f)
            assertEquals("Right edge must be 0", 0f, AmbientGlowProcessor.computeRadialMaskAlpha(size - 1, i, size), 0.0001f)
        }
    }

    @Test
    fun computeBaseAlpha_scalesDarkThemeDownForBrightCoversAndKeepsLightConstant() {
        val darkDim = AmbientGlowProcessor.computeBaseAlpha(isDarkTheme = true, glowLuminance = 0.2f)
        val darkBright = AmbientGlowProcessor.computeBaseAlpha(isDarkTheme = true, glowLuminance = 1.0f)
        assertEquals(0.85f, darkDim, 0.001f)
        assertEquals(0.47f, darkBright, 0.001f)
        assertTrue(darkDim > darkBright)

        assertEquals(0.40f, AmbientGlowProcessor.computeBaseAlpha(isDarkTheme = false, glowLuminance = 0.1f), 0.001f)
        assertEquals(0.40f, AmbientGlowProcessor.computeBaseAlpha(isDarkTheme = false, glowLuminance = 0.9f), 0.001f)
    }

    @Test
    fun bakeGlowPixels_computesAccurateLuminanceAndTransparentBorders() {
        val size = AmbientGlowProcessor.BAKE_SIZE
        val whitePixels = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        val (bakedWhite, lumWhite) = AmbientGlowProcessor.bakeGlowPixels(whitePixels, size = size)
        assertEquals(1.0f, lumWhite, 0.001f)
        assertEquals(0, (bakedWhite[0] ushr 24) and 0xFF)
        assertEquals(0, (bakedWhite[size * (size / 2)] ushr 24) and 0xFF)
        assertEquals(255, (bakedWhite[(size / 2) * size + (size / 2)] ushr 24) and 0xFF)

        val blackPixels = IntArray(size * size) { 0xFF000000.toInt() }
        val (_, lumBlack) = AmbientGlowProcessor.bakeGlowPixels(blackPixels, size = size)
        assertEquals(0.0f, lumBlack, 0.001f)
    }
}
