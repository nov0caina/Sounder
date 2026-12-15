package org.nov0caina.sounder.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.playback.ui.PlaybackBarGlassPolicy

class PlaybackBarGlassPolicyTest {

    @Test
    fun `sheetBackgroundAlpha stays translucent when collapsed and smoothly ramps to solid`() {
        assertEquals(PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA, PlaybackBarGlassPolicy.sheetBackgroundAlpha(-0.2f))
        assertEquals(PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0f))
        assertEquals(PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.02f))

        val midEarly = PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.15f)
        val midLate = PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.35f)
        assertTrue(midEarly in (PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA + 1)..254)
        assertTrue(midLate in (PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA + 1)..254)
        assertTrue(midLate > midEarly)

        assertEquals(255, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.45f))
        assertEquals(255, PlaybackBarGlassPolicy.sheetBackgroundAlpha(1.0f))
        assertEquals(255, PlaybackBarGlassPolicy.sheetBackgroundAlpha(1.2f))
    }

    @Test
    fun `glassViewAlpha acts as smooth complement to sheet background fade`() {
        assertEquals(1.0f, PlaybackBarGlassPolicy.glassViewAlpha(0f), 0.0001f)
        assertEquals(0.0f, PlaybackBarGlassPolicy.glassViewAlpha(0.45f), 0.0001f)
        val midGlass = PlaybackBarGlassPolicy.glassViewAlpha(0.25f)
        assertTrue(midGlass > 0f && midGlass < 1f)
    }

    @Test
    fun `isGlassActive only enables blur while visible and below solid threshold`() {
        assertTrue(PlaybackBarGlassPolicy.isGlassActive(playbackRatio = 0f, sheetVisible = true))
        assertTrue(PlaybackBarGlassPolicy.isGlassActive(playbackRatio = 0.25f, sheetVisible = true))
        assertFalse(PlaybackBarGlassPolicy.isGlassActive(playbackRatio = 0.45f, sheetVisible = true))
        assertFalse(PlaybackBarGlassPolicy.isGlassActive(playbackRatio = 1.0f, sheetVisible = true))
        assertFalse(PlaybackBarGlassPolicy.isGlassActive(playbackRatio = 0f, sheetVisible = false))
    }

    @Test
    fun `unified bottom nav and playback glass avoid double blur and fill when sheet is hidden`() {
        val bottomNavTop = 2000

        // Collapsed playback bar active: playback glass owns the continuous bottom region, standalone nav glass stays off
        assertTrue(
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0f,
                sheetVisible = true,
                sheetTop = 1800,
                bottomNavTop = bottomNavTop,
            )
        )
        assertFalse(
            PlaybackBarGlassPolicy.isBottomNavGlassActive(
                bottomNavVisible = true,
                sheetVisible = true,
                sheetTop = 1800,
                bottomNavTop = bottomNavTop,
            )
        )

        // No active song / hidden playback bar: standalone bottom-nav glass renders
        assertFalse(
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0f,
                sheetVisible = false,
                sheetTop = 2200,
                bottomNavTop = bottomNavTop,
            )
        )
        assertTrue(
            PlaybackBarGlassPolicy.isBottomNavGlassActive(
                bottomNavVisible = true,
                sheetVisible = false,
                sheetTop = 2200,
                bottomNavTop = bottomNavTop,
            )
        )

        // Sheet slid below bottomNavTop: standalone bottom-nav glass takes over seamlessly
        assertFalse(
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0f,
                sheetVisible = true,
                sheetTop = 2000,
                bottomNavTop = bottomNavTop,
            )
        )
        assertTrue(
            PlaybackBarGlassPolicy.isBottomNavGlassActive(
                bottomNavVisible = true,
                sheetVisible = true,
                sheetTop = 2000,
                bottomNavTop = bottomNavTop,
            )
        )

        // Expanded player (bottom nav faded out & sheet past solid threshold): both glass layers disabled
        assertFalse(
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0.50f,
                sheetVisible = true,
                sheetTop = 900,
                bottomNavTop = bottomNavTop,
            )
        )
        assertFalse(
            PlaybackBarGlassPolicy.isBottomNavGlassActive(
                bottomNavVisible = false,
                sheetVisible = true,
                sheetTop = 900,
                bottomNavTop = bottomNavTop,
            )
        )
    }

    @Test
    fun `resolveTintAlpha keeps hardware blur more translucent than fallback across themes`() {
        val luminances = listOf(0.0f, 0.12f, 0.92f) // AMOLED, Dark, Light
        for (lum in luminances) {
            val blurAlpha = PlaybackBarGlassPolicy.resolveTintAlpha(lum, hasHardwareBlur = true)
            val fallbackAlpha = PlaybackBarGlassPolicy.resolveTintAlpha(lum, hasHardwareBlur = false)
            assertTrue(blurAlpha in 1..255)
            assertTrue(fallbackAlpha in 1..255)
            assertTrue(blurAlpha < fallbackAlpha)
        }
    }

    @Test
    fun `resolveRimAlpha returns visible subtle stroke alpha for light and dark themes`() {
        val darkRim = PlaybackBarGlassPolicy.resolveRimAlpha(isDarkTheme = true)
        val lightRim = PlaybackBarGlassPolicy.resolveRimAlpha(isDarkTheme = false)
        assertTrue(darkRim in 1..255)
        assertTrue(lightRim in 1..255)
        assertTrue(lightRim > darkRim)
    }

    @Test
    fun `downscaled blur geometry helpers clamp safely to minimum positive bounds`() {
        assertEquals(1, PlaybackBarGlassPolicy.computeScaledDimension(0))
        assertEquals(270, PlaybackBarGlassPolicy.computeScaledDimension(1080, 0.25f))
        assertEquals(1f, PlaybackBarGlassPolicy.computeScaledBlurRadius(density = 0f), 0.0001f)
        assertEquals(18f, PlaybackBarGlassPolicy.computeScaledBlurRadius(density = 3f, 24f, 0.25f), 0.0001f)
        assertEquals(28f, PlaybackBarGlassPolicy.BLUR_RADIUS_DP, 0.0001f)
        assertEquals(21f, PlaybackBarGlassPolicy.computeScaledBlurRadius(density = 3f), 0.0001f)
    }

    @Test
    fun `sheetBackgroundAlpha with backdrop blur starts at zero and ramps smoothly to solid`() {
        assertEquals(0, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0f, hasBackdropBlur = true))
        assertEquals(0, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.02f, hasBackdropBlur = true))

        val midEarly = PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.15f, hasBackdropBlur = true)
        val midLate = PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.35f, hasBackdropBlur = true)
        assertTrue(midEarly in 1..254)
        assertTrue(midLate in 1..254)
        assertTrue(midLate > midEarly)

        assertEquals(255, PlaybackBarGlassPolicy.sheetBackgroundAlpha(0.45f, hasBackdropBlur = true))
        assertEquals(255, PlaybackBarGlassPolicy.sheetBackgroundAlpha(1.0f, hasBackdropBlur = true))
    }

    @Test
    fun `resolveTintAlpha yields 72 percent wash with hardware blur and dense fallback without`() {
        assertEquals(184, PlaybackBarGlassPolicy.resolveTintAlpha(0.12f, hasHardwareBlur = true))
        assertEquals(184, PlaybackBarGlassPolicy.resolveTintAlpha(0.92f, hasHardwareBlur = true))
        assertEquals(224, PlaybackBarGlassPolicy.resolveTintAlpha(0.12f, hasHardwareBlur = false))
    }

    @Test
    fun `bottomNavBackgroundAlpha avoids double-layer opacity stacking when playback sheet is visible`() {
        val bottomNavTop = 2000
        val isCoveredBySheet =
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0f,
                sheetVisible = true,
                sheetTop = 1800,
                bottomNavTop = bottomNavTop,
            )
        val coveredAlpha = if (isCoveredBySheet) 0 else PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA
        assertEquals(0, coveredAlpha)

        val isNotCovered =
            PlaybackBarGlassPolicy.isPlaybackGlassCoveringBottomNav(
                playbackRatio = 0f,
                sheetVisible = false,
                sheetTop = 2200,
                bottomNavTop = bottomNavTop,
            )
        val standaloneAlpha = if (isNotCovered) 0 else PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA
        assertEquals(PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA, standaloneAlpha)
    }

    @Test
    fun `sheetTranslationZ stays zero while sheet background is transparent or translucent`() {
        val elevationNormal = 3f
        val translucentRatios = listOf(-0.2f, 0f, 0.02f, 0.15f, 0.35f, 0.40f)
        for (ratio in translucentRatios) {
            assertTrue(PlaybackBarGlassPolicy.sheetBackgroundAlpha(ratio, hasBackdropBlur = true) < 255)
            assertTrue(PlaybackBarGlassPolicy.sheetBackgroundAlpha(ratio, hasBackdropBlur = false) < 255)
            assertEquals(
                0f,
                PlaybackBarGlassPolicy.sheetTranslationZ(
                    playbackRatio = ratio,
                    playbackLastStretchRatio = 0f,
                    elevationNormal = elevationNormal,
                    hasBackdropBlur = true,
                ),
                0.0001f,
            )
            assertEquals(
                0f,
                PlaybackBarGlassPolicy.sheetTranslationZ(
                    playbackRatio = ratio,
                    playbackLastStretchRatio = 0f,
                    elevationNormal = elevationNormal,
                    hasBackdropBlur = false,
                ),
                0.0001f,
            )
        }
    }

    @Test
    fun `sheetTranslationZ applies elevation once opaque and fades during top stretch`() {
        val elevationNormal = 3f
        assertEquals(
            elevationNormal,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 0.45f,
                playbackLastStretchRatio = 0f,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        assertEquals(
            elevationNormal,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 0.90f,
                playbackLastStretchRatio = 0f,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        assertEquals(
            1.5f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 0.95f,
                playbackLastStretchRatio = 0.5f,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 1.0f,
                playbackLastStretchRatio = 1.0f,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        // Clamping guards for out-of-range stretch or negative elevation
        assertEquals(
            0f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 1.0f,
                playbackLastStretchRatio = 1.5f,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 0.6f,
                playbackLastStretchRatio = -0.5f,
                elevationNormal = -2f,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
    }

    @Test
    fun `sheetTranslationZ returns to zero across expand then collapse round-trip`() {
        val elevationNormal = 3f
        val sequence =
            listOf(
                Triple(0f, 0f, 0f),
                Triple(0.25f, 0f, 0f),
                Triple(0.45f, 0f, elevationNormal),
                Triple(1.0f, 1.0f, 0f),
                Triple(0.50f, 0f, elevationNormal),
                Triple(0.25f, 0f, 0f),
                Triple(0f, 0f, 0f),
            )
        for ((ratio, stretch, expectedZ) in sequence) {
            assertEquals(
                expectedZ,
                PlaybackBarGlassPolicy.sheetTranslationZ(
                    playbackRatio = ratio,
                    playbackLastStretchRatio = stretch,
                    elevationNormal = elevationNormal,
                    hasBackdropBlur = true,
                ),
                0.0001f,
            )
        }
    }

    @Test
    fun `glass policy safely handles NaN and infinite inputs`() {
        val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (value in nonFinite) {
            assertEquals(
                0,
                PlaybackBarGlassPolicy.sheetBackgroundAlpha(value, hasBackdropBlur = true),
            )
            assertEquals(
                PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA,
                PlaybackBarGlassPolicy.sheetBackgroundAlpha(value, hasBackdropBlur = false),
            )
            assertEquals(1.0f, PlaybackBarGlassPolicy.glassViewAlpha(value), 0.0001f)
            assertEquals(
                0f,
                PlaybackBarGlassPolicy.sheetTranslationZ(
                    playbackRatio = value,
                    playbackLastStretchRatio = value,
                    elevationNormal = value,
                    hasBackdropBlur = true,
                ),
                0.0001f,
            )
            assertTrue(PlaybackBarGlassPolicy.isGlassActive(value, sheetVisible = true))
            assertFalse(PlaybackBarGlassPolicy.isGlassActive(value, sheetVisible = false))
        }
        assertEquals(
            3f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 1.0f,
                playbackLastStretchRatio = Float.NaN,
                elevationNormal = 3f,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
        assertEquals(
            0f,
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = 1.0f,
                playbackLastStretchRatio = 0f,
                elevationNormal = Float.NaN,
                hasBackdropBlur = true,
            ),
            0.0001f,
        )
    }
}
