package org.nov0caina.sounder.playback.service

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueUnscrambleTest {

    @Test
    fun unscrambleTimelineIndices_emptyAndUnshuffledFastPath() {
        assertEquals(
            emptyList<Int>(),
            ExoPlaybackStateHolder.unscrambleTimelineIndices(
                windowCount = 0,
                shuffleModeEnabled = false,
                firstWindowIndex = { error("Should not traverse empty timeline") },
                nextWindowIndex = { error("Should not traverse empty timeline") },
            ),
        )

        assertEquals(
            listOf(0, 1, 2, 3, 4),
            ExoPlaybackStateHolder.unscrambleTimelineIndices(
                windowCount = 5,
                shuffleModeEnabled = false,
                firstWindowIndex = { error("Should not traverse unshuffled timeline") },
                nextWindowIndex = { error("Should not traverse unshuffled timeline") },
            ),
        )
    }

    @Test
    fun unscrambleTimelineIndices_shuffledPreservesExactLinearOrderAndGuardsCycles() {
        val shuffleOrder = listOf(3, 0, 4, 1, 2)
        val result = ExoPlaybackStateHolder.unscrambleTimelineIndices(
            windowCount = shuffleOrder.size,
            shuffleModeEnabled = true,
            firstWindowIndex = { shuffleOrder.first() },
            nextWindowIndex = { current ->
                val pos = shuffleOrder.indexOf(current)
                if (pos >= 0 && pos + 1 < shuffleOrder.size) shuffleOrder[pos + 1] else C.INDEX_UNSET
            },
        )
        assertEquals(shuffleOrder, result)

        // Cycle safety: never loops beyond windowCount
        val cyclic = ExoPlaybackStateHolder.unscrambleTimelineIndices(
            windowCount = 3,
            shuffleModeEnabled = true,
            firstWindowIndex = { 1 },
            nextWindowIndex = { idx -> (idx + 1) % 3 },
        )
        assertEquals(listOf(1, 2, 0), cyclic)
    }
}
