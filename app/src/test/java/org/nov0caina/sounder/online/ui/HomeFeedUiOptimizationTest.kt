package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.support.SupportMilestoneManager.HeroBannerPlacement

class HomeFeedUiOptimizationTest {

    @Test
    fun supportHeroPlacementCache_avoidsRepeatedSynchronizedLookupsDuringScroll() {
        val cache = SupportHeroPlacementCache()
        var lookups = 0
        val fetcher = {
            lookups++
            HeroBannerPlacement.BOTTOM
        }

        // First scroll lookup populates cache
        assertEquals(HeroBannerPlacement.BOTTOM, cache.resolveForScroll(fetcher))
        assertEquals(1, lookups)

        // Subsequent scroll frames reuse cached placement without calling manager
        repeat(20) {
            assertEquals(HeroBannerPlacement.BOTTOM, cache.resolveForScroll(fetcher))
        }
        assertEquals(1, lookups)

        // Explicit visibility update overwrites cached placement
        cache.updateCachedPlacement(HeroBannerPlacement.TOP)
        assertEquals(HeroBannerPlacement.TOP, cache.resolveForScroll(fetcher))
        assertEquals(1, lookups)

        cache.reset()
        assertNull(cache.cachedPlacement)
    }

    @Test
    fun supportHeroPlacementCache_guardsUnchangedMarginRelayouts() {
        val cache = SupportHeroPlacementCache()

        // First layout always applies
        assertTrue(cache.shouldApplyLayout(HeroBannerPlacement.TOP, 16, 24))
        // Repeated call with identical placement and margins must skip relayout
        assertFalse(cache.shouldApplyLayout(HeroBannerPlacement.TOP, 16, 24))

        // Changing placement or margin triggers relayout once
        assertTrue(cache.shouldApplyLayout(HeroBannerPlacement.BOTTOM, 32, 64))
        assertFalse(cache.shouldApplyLayout(HeroBannerPlacement.BOTTOM, 32, 64))

        // Hiding resets and guards repeated hidden calls
        assertTrue(cache.shouldApplyLayout(HeroBannerPlacement.HIDDEN, 0, 0))
        assertFalse(cache.shouldApplyLayout(HeroBannerPlacement.HIDDEN, 0, 0))
    }
}
