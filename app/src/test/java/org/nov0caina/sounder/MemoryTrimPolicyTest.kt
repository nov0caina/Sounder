package org.nov0caina.sounder

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryTrimPolicyTest {

    @Test
    fun evaluate_handlesUiHiddenAndMemoryPressureByRamTier() {
        // Moderate running pressure does not discard active foreground cache
        assertEquals(
            MemoryTrimAction.NONE,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
                isLowRamTier = false,
            ),
        )
        assertEquals(
            MemoryTrimAction.NONE,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
                isLowRamTier = true,
            ),
        )

        // Running low/critical always clears in-memory artwork cache
        assertEquals(
            MemoryTrimAction.CLEAR,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
                isLowRamTier = false,
            ),
        )
        assertEquals(
            MemoryTrimAction.CLEAR,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                isLowRamTier = false,
            ),
        )

        // UI hidden trims to 25% on high-RAM devices, clears completely on <= 4 GiB / low-RAM devices
        assertEquals(
            MemoryTrimAction.TRIM_TO_QUARTER,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                isLowRamTier = false,
            ),
        )
        assertEquals(
            MemoryTrimAction.CLEAR,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                isLowRamTier = true,
            ),
        )

        // Background/moderate/complete trim signals always clear
        assertEquals(
            MemoryTrimAction.CLEAR,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
                isLowRamTier = false,
            ),
        )
        assertEquals(
            MemoryTrimAction.CLEAR,
            MemoryTrimPolicy.evaluate(
                level = ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
                isLowRamTier = false,
            ),
        )
    }
}
