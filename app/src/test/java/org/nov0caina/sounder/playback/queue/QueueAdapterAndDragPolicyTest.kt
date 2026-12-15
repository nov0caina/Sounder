package org.nov0caina.sounder.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueAdapterAndDragPolicyTest {

    @Test
    fun remapActiveIndexOnMove_tracksActiveItemAcrossAllDragDirections() {
        // Dragging the active item itself
        assertEquals(4, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 1, from = 1, to = 4))
        assertEquals(0, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 3, to = 0))

        // Dragging an earlier item down past the active item decrements active index
        assertEquals(2, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 1, to = 5))
        assertEquals(2, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 0, to = 3))

        // Dragging a later item up past the active item increments active index
        assertEquals(4, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 5, to = 1))
        assertEquals(4, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 5, to = 3))

        // Dragging entirely above or below leaves active index untouched
        assertEquals(3, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 0, to = 2))
        assertEquals(3, QueuePositionPolicy.remapActiveIndexOnMove(activeIndex = 3, from = 4, to = 6))
    }

    @Test
    fun computeInvalidationRange_earlyReturnsUnchangedAndNarrowsMovedRanges() {
        // Empty queue returns null
        assertNull(QueuePositionPolicy.computeInvalidationRange(0, 0, false, true, itemCount = 0))

        // Identical index and play state skips notification completely
        assertNull(QueuePositionPolicy.computeInvalidationRange(5, 5, true, true, itemCount = 20))

        // Play/pause toggle only invalidates the single active row
        assertEquals(5..5, QueuePositionPolicy.computeInvalidationRange(5, 5, true, false, itemCount = 20))

        // Forward or backward skip invalidates only [min..max] clamped to itemCount
        assertEquals(4..7, QueuePositionPolicy.computeInvalidationRange(4, 7, true, true, itemCount = 20))
        assertEquals(4..7, QueuePositionPolicy.computeInvalidationRange(7, 4, true, true, itemCount = 20))

        // Clamps out-of-bounds indices safely
        assertEquals(0..9, QueuePositionPolicy.computeInvalidationRange(-1, 15, true, true, itemCount = 10))
    }
}
