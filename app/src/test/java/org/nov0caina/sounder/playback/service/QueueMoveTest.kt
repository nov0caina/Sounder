package org.nov0caina.sounder.playback.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueMoveTest {

    private class FakePlayerTimeline(
        items: List<String>,
        var currentMediaItemIndex: Int,
        private val shuffleOrder: List<Int>? = null,
    ) {
        val timeline = items.toMutableList()

        fun moveMediaItem(from: Int, to: Int) {
            val moved = timeline.removeAt(from)
            timeline.add(to, moved)
            currentMediaItemIndex =
                when {
                    currentMediaItemIndex == from -> to
                    from < currentMediaItemIndex && to >= currentMediaItemIndex ->
                        currentMediaItemIndex - 1
                    from > currentMediaItemIndex && to <= currentMediaItemIndex ->
                        currentMediaItemIndex + 1
                    else -> currentMediaItemIndex
                }
        }

        fun logicalQueue(): List<String> =
            shuffleOrder?.map { timeline[it] } ?: timeline.toList()

        fun logicalActiveIndex(): Int =
            shuffleOrder?.indexOf(currentMediaItemIndex) ?: currentMediaItemIndex
    }

    @Test
    fun unshuffledMove_shiftsMultiRowDownwardAndUpwardWhileTrackingActiveIndex() {
        val player = FakePlayerTimeline(listOf("A", "B", "C", "D", "E", "F"), currentMediaItemIndex = 2)

        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 0,
                to = 4,
                itemCount = player.timeline.size,
                shuffleIndices = null,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("B", "C", "D", "E", "A", "F"), player.logicalQueue())
        assertEquals(1, player.logicalActiveIndex()) // "C" shifted from 2 -> 1

        // Move active item "C" upward/downward from 1 -> 5
        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 1,
                to = 5,
                itemCount = player.timeline.size,
                shuffleIndices = null,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("B", "D", "E", "A", "F", "C"), player.logicalQueue())
        assertEquals(5, player.logicalActiveIndex())

        // Upward multi-row shift: 4 ("F") -> 1
        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 4,
                to = 1,
                itemCount = player.timeline.size,
                shuffleIndices = null,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("B", "F", "D", "E", "A", "C"), player.logicalQueue())
        assertEquals(5, player.logicalActiveIndex())
    }

    @Test
    fun shuffledMove_shiftsMultiRowWithoutBreakingShuffleOrderAndTracksActiveItem() {
        val shuffleOrder = listOf(3, 0, 5, 1, 4, 2)
        // Logical initial order: [D, A, F, B, E, C]; active = slot 1 ("B") at logical index 3
        val player =
            FakePlayerTimeline(
                items = listOf("A", "B", "C", "D", "E", "F"),
                currentMediaItemIndex = 1,
                shuffleOrder = shuffleOrder,
            )
        assertEquals(listOf("D", "A", "F", "B", "E", "C"), player.logicalQueue())
        assertEquals(3, player.logicalActiveIndex())

        // Downward multi-row shift: logical 0 ("D") -> 4
        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 0,
                to = 4,
                itemCount = player.timeline.size,
                shuffleIndices = shuffleOrder,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("A", "F", "B", "E", "D", "C"), player.logicalQueue())
        assertEquals(2, player.logicalActiveIndex()) // "B" is now at logical 2

        // Upward multi-row shift across active: logical 5 ("C") -> 1
        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 5,
                to = 1,
                itemCount = player.timeline.size,
                shuffleIndices = shuffleOrder,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("A", "C", "F", "B", "E", "D"), player.logicalQueue())
        assertEquals(3, player.logicalActiveIndex()) // "B" shifted from 2 -> 3

        // Moving active item itself: logical 3 ("B") -> 0
        assertTrue(
            ExoPlaybackStateHolder.executeShiftMove(
                from = 3,
                to = 0,
                itemCount = player.timeline.size,
                shuffleIndices = shuffleOrder,
                moveMediaItem = player::moveMediaItem,
            )
        )
        assertEquals(listOf("B", "A", "C", "F", "E", "D"), player.logicalQueue())
        assertEquals(0, player.logicalActiveIndex())
    }

    @Test
    fun executeShiftMove_ignoresNoOpAndOutOfBoundsIndices() {
        var calls = 0
        assertFalse(
            ExoPlaybackStateHolder.executeShiftMove(2, 2, 5, null) { _, _ -> calls++ }
        )
        assertFalse(
            ExoPlaybackStateHolder.executeShiftMove(-1, 2, 5, null) { _, _ -> calls++ }
        )
        assertFalse(
            ExoPlaybackStateHolder.executeShiftMove(1, 5, 5, listOf(0, 1, 2, 3, 4)) { _, _ -> calls++ }
        )
        assertEquals(0, calls)
    }

    @Test
    fun selectLookaheadTimelineIndices_resolvesLinearAndShuffledNextTwoAtBoundary() {
        val linear = listOf(0, 1, 2, 3, 4)
        assertEquals(
            listOf(2, 3),
            ExoPlaybackStateHolder.selectLookaheadTimelineIndices(linear, currentTimelineIndex = 1),
        )
        assertEquals(
            listOf(4),
            ExoPlaybackStateHolder.selectLookaheadTimelineIndices(linear, currentTimelineIndex = 3),
        )
        assertTrue(
            ExoPlaybackStateHolder.selectLookaheadTimelineIndices(linear, currentTimelineIndex = 4).isEmpty()
        )

        val shuffled = listOf(3, 0, 4, 1, 2)
        // Playing timeline slot 0 (shuffled position 1) -> next two along shuffle order are 4, 1
        assertEquals(
            listOf(4, 1),
            ExoPlaybackStateHolder.selectLookaheadTimelineIndices(shuffled, currentTimelineIndex = 0),
        )
        // Playing timeline slot 2 (shuffled tail) -> empty
        assertTrue(
            ExoPlaybackStateHolder.selectLookaheadTimelineIndices(shuffled, currentTimelineIndex = 2).isEmpty()
        )
    }
}
