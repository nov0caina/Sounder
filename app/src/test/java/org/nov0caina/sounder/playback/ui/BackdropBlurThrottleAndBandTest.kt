package org.nov0caina.sounder.playback.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.ui.EatInsetsFrameLayout

class BackdropBlurThrottleAndBandTest {

    @Test
    fun shouldNotifyContentChange_ignoresInvalidationsAboveBottomGlassBand() {
        val bandTopY = 1800

        // Unconfigured/hidden glass band ignores all invalidations
        assertFalse(EatInsetsFrameLayout.shouldNotifyContentChange(1900, Int.MAX_VALUE))

        // Invalidations strictly above or ending exactly at bandTopY are ignored
        assertFalse(EatInsetsFrameLayout.shouldNotifyContentChange(400, bandTopY))
        assertFalse(EatInsetsFrameLayout.shouldNotifyContentChange(bandTopY, bandTopY))

        // Invalidations overlapping into the bottom glass band trigger dirty marking
        assertTrue(EatInsetsFrameLayout.shouldNotifyContentChange(bandTopY + 1, bandTopY))
        assertTrue(EatInsetsFrameLayout.shouldNotifyContentChange(2200, bandTopY))
    }

    @Test
    fun backdropCaptureThrottle_capsBurstsToIntervalAndReportsRemainingDelay() {
        val throttle = BackdropCaptureThrottle(minIntervalMs = 32L)

        // First capture is allowed immediately
        assertTrue(throttle.tryConsumeNow(1000L))
        assertEquals(32L, throttle.remainingDelayMs(1000L))

        // Bursts inside the 32ms window are deferred with remaining cooldown
        assertFalse(throttle.tryConsumeNow(1010L))
        assertEquals(22L, throttle.remainingDelayMs(1010L))
        assertFalse(throttle.tryConsumeNow(1031L))
        assertEquals(1L, throttle.remainingDelayMs(1031L))

        // At 32ms elapsed, next capture succeeds cleanly
        assertTrue(throttle.tryConsumeNow(1032L))
        assertEquals(32L, throttle.remainingDelayMs(1032L))

        // Reset clears cooldown state
        throttle.reset()
        assertEquals(0L, throttle.remainingDelayMs(1033L))
        assertTrue(throttle.tryConsumeNow(1033L))
    }
}
