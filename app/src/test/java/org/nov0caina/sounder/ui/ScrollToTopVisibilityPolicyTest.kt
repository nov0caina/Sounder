package org.nov0caina.sounder.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollToTopVisibilityPolicyTest {

    @Test
    fun onScroll_revealsOnUpwardIntentPastThresholdAndHidesOnDownwardOrTop() {
        val policy =
            ScrollToTopVisibilityPolicy(
                revealOffsetMultiplier = 1.5f,
                topHideOffsetMultiplier = 0.5f,
                upwardRevealSlopPx = 60,
                downwardHideSlopPx = 40,
            )
        val viewport = 1000 // reveal >= 1500, topHide < 500

        // Downward scrolling deep into list never reveals pill
        assertFalse(policy.onScroll(offsetPx = 1800, dy = 300, viewportHeightPx = viewport))

        // Tiny upward jitter below slop does not reveal pill
        assertFalse(policy.onScroll(offsetPx = 1760, dy = -40, viewportHeightPx = viewport))

        // Additional upward scroll crossing slop reveals pill
        assertTrue(policy.onScroll(offsetPx = 1730, dy = -30, viewportHeightPx = viewport))

        // Below 1.5x viewport while already visible -> stays visible if still >= 0.5x and moving up
        assertTrue(policy.onScroll(offsetPx = 900, dy = -20, viewportHeightPx = viewport))

        // Downward jitter < hide slop keeps pill visible
        assertTrue(policy.onScroll(offsetPx = 920, dy = 20, viewportHeightPx = viewport))

        // Crossing downward hide slop hides pill
        assertFalse(policy.onScroll(offsetPx = 950, dy = 30, viewportHeightPx = viewport))

        // Returning within top half-viewport hides pill even on upward scroll
        assertTrue(policy.onScroll(offsetPx = 1600, dy = -80, viewportHeightPx = viewport))
        assertFalse(policy.onScroll(offsetPx = 400, dy = -80, viewportHeightPx = viewport))

        // Upward scroll when below 1.5x viewport does not reveal
        assertFalse(policy.onScroll(offsetPx = 1200, dy = -100, viewportHeightPx = viewport))
    }

    @Test
    fun suppressionTapAndReset_immediatelyHideAndClearAccumulators() {
        val policy = ScrollToTopVisibilityPolicy(upwardRevealSlopPx = 50, downwardHideSlopPx = 40)
        val viewport = 800 // reveal >= 1200

        assertTrue(policy.onScroll(offsetPx = 1500, dy = -60, viewportHeightPx = viewport))

        // Fast-scroll suppression hides pill immediately and ignores subsequent upward scrolls
        assertFalse(policy.setSuppressed(true))
        assertFalse(policy.onScroll(offsetPx = 1400, dy = -120, viewportHeightPx = viewport))

        // Releasing suppression requires fresh upward slop
        assertFalse(policy.setSuppressed(false))
        assertFalse(policy.onScroll(offsetPx = 1370, dy = -30, viewportHeightPx = viewport))
        assertTrue(policy.onScroll(offsetPx = 1340, dy = -30, viewportHeightPx = viewport))

        // Tapping pill hides and clears accumulators
        assertFalse(policy.onPillTapped())
        assertFalse(policy.isVisible)

        // Reset hides visible pill cleanly
        assertTrue(policy.onScroll(offsetPx = 1600, dy = -70, viewportHeightPx = viewport))
        assertFalse(policy.reset())
        assertFalse(policy.isVisible)
    }
}
