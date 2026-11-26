package org.nov0caina.sounder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartScrollToTopTest {

    @Test
    fun resolveJumpPositionForTop_jumpsOnlyWhenPastThreshold() {
        assertNull(SmartScrollToTop.resolveJumpPositionForTop(-1))
        assertNull(SmartScrollToTop.resolveJumpPositionForTop(0))
        assertNull(SmartScrollToTop.resolveJumpPositionForTop(18))
        assertEquals(15, SmartScrollToTop.resolveJumpPositionForTop(19))
        assertEquals(15, SmartScrollToTop.resolveJumpPositionForTop(500))
    }

    @Test
    fun resolveJumpPositionForIndex_boundsWithinListAndTriggersBeyondThreshold() {
        // Within threshold: no pre-jump needed
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(20, 10, 100))
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(10, 28, 100))

        // Invalid or empty inputs
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(-1, 5, 100))
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(10, -1, 100))
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(10, 100, 100))
        assertNull(SmartScrollToTop.resolveJumpPositionForIndex(0, 0, 0))

        // Target is far above visible viewport
        assertEquals(35, SmartScrollToTop.resolveJumpPositionForIndex(200, 20, 300))

        // Target is far below visible viewport
        assertEquals(185, SmartScrollToTop.resolveJumpPositionForIndex(10, 200, 300))
        // Clamps to >= 0 when target is at index 20
        assertEquals(5, SmartScrollToTop.resolveJumpPositionForIndex(0, 20, 300))
    }
}
