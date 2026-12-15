package org.nov0caina.sounder.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetOptimizationTest {

    @Test
    fun widgetUpdatePolicy_skipsZeroWidgetsIgnoresSeekAndReusesBitmap() {
        assertTrue(WidgetUpdatePolicy.shouldSkipUpdate(hasActiveWidgets = false))
        assertFalse(WidgetUpdatePolicy.shouldSkipUpdate(hasActiveWidgets = true))

        // First update or play/pause flip triggers update; seek/buffering with same isPlaying is ignored
        assertTrue(WidgetUpdatePolicy.shouldRespondToProgression(null, true))
        assertFalse(WidgetUpdatePolicy.shouldRespondToProgression(true, true))
        assertTrue(WidgetUpdatePolicy.shouldRespondToProgression(true, false))

        val cfgA = WidgetUpdatePolicy.computeConfigKey(forceSquareCovers = true, roundMode = true, sdkInt = 31)
        val cfgB = WidgetUpdatePolicy.computeConfigKey(forceSquareCovers = false, roundMode = true, sdkInt = 31)

        assertTrue(
            WidgetUpdatePolicy.canReuseCachedBitmap(
                songUid = "uid_1",
                cachedSongUid = "uid_1",
                configKey = cfgA,
                cachedConfigKey = cfgA,
                hasLiveBitmap = true,
            )
        )
        assertFalse(
            WidgetUpdatePolicy.canReuseCachedBitmap(
                songUid = "uid_2",
                cachedSongUid = "uid_1",
                configKey = cfgA,
                cachedConfigKey = cfgA,
                hasLiveBitmap = true,
            )
        )
        assertFalse(
            WidgetUpdatePolicy.canReuseCachedBitmap(
                songUid = "uid_1",
                cachedSongUid = "uid_1",
                configKey = cfgB,
                cachedConfigKey = cfgA,
                hasLiveBitmap = true,
            )
        )
    }

    @Test
    fun widgetBitmapTransformation_neverUpscalesSmallCoversAndDownscalesOversized() {
        val small = WidgetBitmapTransformation.computeTargetDimensions(width = 500, height = 500, maxArea = 1_296_000)
        assertNull(small)

        val exact = WidgetBitmapTransformation.computeTargetDimensions(width = 1000, height = 1000, maxArea = 1_000_000)
        assertNull(exact)

        val oversized = WidgetBitmapTransformation.computeTargetDimensions(width = 2000, height = 1000, maxArea = 500_000)
        assertEquals(1000 to 500, oversized)
    }

    @Test
    fun widgetProviderLoop_exitsCleanlyOnGenericExceptionWithoutInfiniteLoop() {
        val victims = linkedSetOf(1, 2, 3)
        var attempts = 0
        var resets = 0

        WidgetProvider.executeWidgetUpdateLoop(
            victims = victims,
            tryUpdate = {
                attempts++
                throw RuntimeException("TransactionTooLargeException")
            },
            onDiscardCover = {},
            onReset = { resets++ },
        )

        assertEquals(1, attempts)
        assertEquals(1, resets)
    }

    @Test
    fun widgetProviderLoop_stripsBitmapVictimsOnOversizedRemoteViewsException() {
        val victims = linkedSetOf(10, 20)
        val discarded = mutableListOf<Int>()
        var attempts = 0

        WidgetProvider.executeWidgetUpdateLoop(
            victims = victims,
            tryUpdate = {
                attempts++
                if (victims.size > 1) {
                    throw IllegalArgumentException(
                        "RemoteViews for widget update exceeds maximum bitmap memory usage"
                    )
                }
            },
            onDiscardCover = { discarded.add(it) },
            onReset = { error("Should succeed after discarding first victim") },
        )

        assertEquals(2, attempts)
        assertEquals(listOf(10), discarded)
    }
}
