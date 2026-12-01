package org.nov0caina.sounder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics.QuickAccessLayoutMode
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics.Tier

class ResponsiveLayoutMetricsTest {

    @Test
    fun `standard 411dp viewport at default font scale resolves to REGULAR tier with COMPACT_TWO_COLUMN quick access`() {
        val metrics = ResponsiveLayoutMetrics.from(screenWidthDp = 411, fontScale = 1.0f)

        assertEquals(411f, metrics.effectiveWidthDp, 0.01f)
        assertEquals(Tier.REGULAR, metrics.tier)
        assertFalse(metrics.isHeroActionsStacked)
        assertFalse(metrics.shouldStackDualButtons)
        assertEquals(QuickAccessLayoutMode.COMPACT_TWO_COLUMN, metrics.quickAccessMode)
        assertEquals(2, metrics.quickAccessSpanCount)
        assertEquals(3, metrics.mediaGridSpanCount)
        assertEquals(2, metrics.compactTwoColumnSpanCount)
    }

    @Test
    fun `wide 460dp viewport at default font scale resolves to REGULAR_TWO_COLUMN quick access`() {
        val metrics = ResponsiveLayoutMetrics.from(screenWidthDp = 460, fontScale = 1.0f)

        assertEquals(460f, metrics.effectiveWidthDp, 0.01f)
        assertEquals(Tier.REGULAR, metrics.tier)
        assertEquals(QuickAccessLayoutMode.REGULAR_TWO_COLUMN, metrics.quickAccessMode)
        assertEquals(2, metrics.quickAccessSpanCount)
    }

    @Test
    fun `narrow 320dp viewport at default font scale resolves to TIGHT`() {
        val metrics = ResponsiveLayoutMetrics.from(screenWidthDp = 320, fontScale = 1.0f)

        assertEquals(320f, metrics.effectiveWidthDp, 0.01f)
        assertEquals(Tier.TIGHT, metrics.tier)
        assertTrue(metrics.isHeroActionsStacked)
        assertFalse(metrics.shouldStackDualButtons)
        assertEquals(QuickAccessLayoutMode.COMPACT_TWO_COLUMN, metrics.quickAccessMode)
        assertEquals(2, metrics.quickAccessSpanCount)
        assertEquals(2, metrics.mediaGridSpanCount)
        assertEquals(2, metrics.compactTwoColumnSpanCount)
    }

    @Test
    fun `standard viewports with large accessibility font scales resolve to COMPACT`() {
        val wideLargeFont = ResponsiveLayoutMetrics.from(screenWidthDp = 411, fontScale = 1.5f)
        assertEquals(274f, wideLargeFont.effectiveWidthDp, 0.01f)
        assertEquals(Tier.COMPACT, wideLargeFont.tier)
        assertTrue(wideLargeFont.isHeroActionsStacked)
        assertTrue(wideLargeFont.shouldStackDualButtons)
        assertEquals(QuickAccessLayoutMode.SINGLE_COLUMN, wideLargeFont.quickAccessMode)
        assertEquals(1, wideLargeFont.quickAccessSpanCount)
        assertEquals(2, wideLargeFont.mediaGridSpanCount)
        assertEquals(1, wideLargeFont.compactTwoColumnSpanCount)

        val midLargeFont = ResponsiveLayoutMetrics.from(screenWidthDp = 360, fontScale = 1.3f)
        assertTrue(midLargeFont.effectiveWidthDp < 300f)
        assertEquals(Tier.COMPACT, midLargeFont.tier)
        assertTrue(midLargeFont.shouldStackDualButtons)
        assertEquals(QuickAccessLayoutMode.SINGLE_COLUMN, midLargeFont.quickAccessMode)
        assertEquals(1, midLargeFont.quickAccessSpanCount)
    }

    @Test
    fun `exact boundary thresholds switch tiers and dual button stacking accurately`() {
        assertEquals(Tier.COMPACT, ResponsiveLayoutMetrics.from(299, 1.0f).tier)
        assertEquals(Tier.TIGHT, ResponsiveLayoutMetrics.from(300, 1.0f).tier)
        assertEquals(Tier.TIGHT, ResponsiveLayoutMetrics.from(339, 1.0f).tier)
        assertEquals(Tier.REGULAR, ResponsiveLayoutMetrics.from(340, 1.0f).tier)

        assertTrue(ResponsiveLayoutMetrics.from(319, 1.0f).shouldStackDualButtons)
        assertFalse(ResponsiveLayoutMetrics.from(320, 1.0f).shouldStackDualButtons)
        assertTrue(ResponsiveLayoutMetrics.from(339, 1.0f).isHeroActionsStacked)
        assertFalse(ResponsiveLayoutMetrics.from(340, 1.0f).isHeroActionsStacked)
    }

    @Test
    fun `sub-unit fontScale clamps divisor to 1_0f`() {
        val metrics = ResponsiveLayoutMetrics.from(screenWidthDp = 360, fontScale = 0.85f)

        assertEquals(360f, metrics.effectiveWidthDp, 0.01f)
        assertEquals(Tier.REGULAR, metrics.tier)
    }

    @Test
    fun `adaptiveSpanCount clamps cleanly between 1 and maxSpans`() {
        val regular = ResponsiveLayoutMetrics.from(screenWidthDp = 411, fontScale = 1.0f)
        val tight = ResponsiveLayoutMetrics.from(screenWidthDp = 320, fontScale = 1.0f)
        val compact = ResponsiveLayoutMetrics.from(screenWidthDp = 240, fontScale = 1.5f) // 160dp

        assertEquals(3, regular.adaptiveSpanCount(minItemWidthDp = 112, maxSpans = 3))
        assertEquals(2, tight.adaptiveSpanCount(minItemWidthDp = 112, maxSpans = 3))
        assertEquals(1, compact.adaptiveSpanCount(minItemWidthDp = 112, maxSpans = 3))
        assertEquals(1, compact.adaptiveSpanCount(minItemWidthDp = 155, maxSpans = 2))
        assertEquals(2, regular.adaptiveSpanCount(minItemWidthDp = 155, maxSpans = 2))
    }

    @Test
    fun `quickPicksColumnWidthPx caps at 320dp and scales proportionally on narrow viewports`() {
        val narrow = ResponsiveLayoutMetrics.from(screenWidthDp = 320, fontScale = 1.0f)
        assertEquals(826, narrow.quickPicksColumnWidthPx(parentWidthPx = 960, density = 3.0f))

        val regular = ResponsiveLayoutMetrics.from(screenWidthDp = 411, fontScale = 1.0f)
        assertEquals(960, regular.quickPicksColumnWidthPx(parentWidthPx = 1233, density = 3.0f))

        // When parentWidthPx is not yet laid out (0), fall back to screenWidthDp * density
        assertEquals(826, narrow.quickPicksColumnWidthPx(parentWidthPx = 0, density = 3.0f))
        assertEquals(960, regular.quickPicksColumnWidthPx(parentWidthPx = 0, density = 3.0f))
    }
}
