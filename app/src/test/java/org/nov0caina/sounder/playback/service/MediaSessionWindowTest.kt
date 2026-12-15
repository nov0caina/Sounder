package org.nov0caina.sounder.playback.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionWindowTest {

    @Test
    fun computeWindow_clampsSmallAndLargeQueuesToBoundedAbsoluteRanges() {
        assertNull(MediaSessionQueueWindowPolicy.computeWindow(queueSize = 0, activeIndex = 0))

        // Small queue fits completely inside window
        assertEquals(
            MediaSessionQueueWindowPolicy.WindowBounds(0, 19),
            MediaSessionQueueWindowPolicy.computeWindow(queueSize = 20, activeIndex = 10),
        )

        // Start of large queue clamps lower bound to 0
        assertEquals(
            MediaSessionQueueWindowPolicy.WindowBounds(0, 50),
            MediaSessionQueueWindowPolicy.computeWindow(queueSize = 1000, activeIndex = 0),
        )

        // Middle of large queue spans [index - 25, index + 50]
        assertEquals(
            MediaSessionQueueWindowPolicy.WindowBounds(475, 550),
            MediaSessionQueueWindowPolicy.computeWindow(queueSize = 1000, activeIndex = 500),
        )

        // End of large queue clamps upper bound to queueSize - 1
        assertEquals(
            MediaSessionQueueWindowPolicy.WindowBounds(974, 999),
            MediaSessionQueueWindowPolicy.computeWindow(queueSize = 1000, activeIndex = 999),
        )
    }

    @Test
    fun shouldRecenter_appliesHysteresisMarginAndBoundaryGuards() {
        val middleWindow = MediaSessionQueueWindowPolicy.WindowBounds(475, 550)

        // Safe interior stays inside window
        assertFalse(MediaSessionQueueWindowPolicy.shouldRecenter(500, 1000, middleWindow))
        assertFalse(MediaSessionQueueWindowPolicy.shouldRecenter(485, 1000, middleWindow))
        assertFalse(MediaSessionQueueWindowPolicy.shouldRecenter(540, 1000, middleWindow))

        // Approaching start or end edge margin triggers re-center
        assertTrue(MediaSessionQueueWindowPolicy.shouldRecenter(484, 1000, middleWindow))
        assertTrue(MediaSessionQueueWindowPolicy.shouldRecenter(541, 1000, middleWindow))

        // Jumping outside window triggers re-center
        assertTrue(MediaSessionQueueWindowPolicy.shouldRecenter(12, 1000, middleWindow))
        assertTrue(MediaSessionQueueWindowPolicy.shouldRecenter(900, 1000, middleWindow))

        // Already clamped at index 0 or queue end does NOT thrash
        val headWindow = MediaSessionQueueWindowPolicy.WindowBounds(0, 50)
        assertFalse(MediaSessionQueueWindowPolicy.shouldRecenter(0, 1000, headWindow))
        val tailWindow = MediaSessionQueueWindowPolicy.WindowBounds(974, 999)
        assertFalse(MediaSessionQueueWindowPolicy.shouldRecenter(999, 1000, tailWindow))
    }
}
