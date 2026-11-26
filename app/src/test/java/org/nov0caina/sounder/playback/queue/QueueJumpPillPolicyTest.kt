package org.nov0caina.sounder.playback.queue

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueJumpPillPolicyTest {

    @Test
    fun resolveDirection_handlesVisibleAboveBelowEdgeAndInvalidInputs() {
        // Active item visible -> HIDDEN
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 12, firstVisible = 10, lastVisible = 18, itemCount = 50),
        )

        // Fewer than 3 items offscreen -> HIDDEN
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 8, firstVisible = 10, lastVisible = 18, itemCount = 50),
        )
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 20, firstVisible = 10, lastVisible = 18, itemCount = 50),
        )

        // At least 3 items above viewport -> UP
        assertEquals(
            QueueJumpPillPolicy.Direction.UP,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 7, firstVisible = 10, lastVisible = 18, itemCount = 50),
        )

        // At least 3 items below viewport -> DOWN
        assertEquals(
            QueueJumpPillPolicy.Direction.DOWN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 21, firstVisible = 10, lastVisible = 18, itemCount = 50),
        )

        // Invalid / empty states -> HIDDEN
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 0, firstVisible = 0, lastVisible = 5, itemCount = 0),
        )
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = -1, firstVisible = 0, lastVisible = 5, itemCount = 10),
        )
        assertEquals(
            QueueJumpPillPolicy.Direction.HIDDEN,
            QueueJumpPillPolicy.resolveDirection(activeIndex = 5, firstVisible = -1, lastVisible = -1, itemCount = 10),
        )
    }
}
