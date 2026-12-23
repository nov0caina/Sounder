package org.nov0caina.sounder.list.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlexibleListAdapterSafetyTest {

    @Test
    fun addInstruction_allowsMatchingDeltaAndFallsBackToReplaceOnConflatedQueueSize() {
        // Normal contextual radio append: 1 -> 25 with Add(at=1, size=24)
        assertEquals(
            UpdateInstructions.Add(at = 1, size = 24),
            resolveSafeUpdateInstructions(
                oldSize = 1,
                newSize = 25,
                instructions = UpdateInstructions.Add(at = 1, size = 24),
            ),
        )

        // Conflated NewPlayback + Add: adapter still holds 25 items and receives 25 items with Add(1, 24)
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(
                oldSize = 25,
                newSize = 25,
                instructions = UpdateInstructions.Add(at = 1, size = 24),
            ),
        )

        // Out-of-bounds insertion index
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(
                oldSize = 1,
                newSize = 25,
                instructions = UpdateInstructions.Add(at = 5, size = 24),
            ),
        )
    }

    @Test
    fun removeMoveReplaceAndSilentInstructions_validateBoundsAndSizeInvariants() {
        assertEquals(
            UpdateInstructions.Remove(at = 2, size = 1),
            resolveSafeUpdateInstructions(5, 4, UpdateInstructions.Remove(at = 2, size = 1)),
        )
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(5, 5, UpdateInstructions.Remove(at = 2, size = 1)),
        )

        assertEquals(
            UpdateInstructions.Move(from = 0, to = 3),
            resolveSafeUpdateInstructions(5, 5, UpdateInstructions.Move(from = 0, to = 3)),
        )
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(5, 4, UpdateInstructions.Move(from = 0, to = 3)),
        )

        assertEquals(
            UpdateInstructions.Replace(1),
            resolveSafeUpdateInstructions(5, 3, UpdateInstructions.Replace(1)),
        )
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(2, 5, UpdateInstructions.Replace(3)),
        )

        assertEquals(
            UpdateInstructions.Silent,
            resolveSafeUpdateInstructions(5, 5, UpdateInstructions.Silent),
        )
        assertEquals(
            UpdateInstructions.Replace(0),
            resolveSafeUpdateInstructions(5, 6, UpdateInstructions.Silent),
        )

        assertEquals(UpdateInstructions.Diff, resolveSafeUpdateInstructions(1, 25, UpdateInstructions.Diff))
        assertNull(resolveSafeUpdateInstructions(1, 25, null))
    }
}
