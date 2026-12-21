package org.nov0caina.sounder.image.coil

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoilModuleTest {

    @Test
    fun computeMemoryCachePercent_scalesConservativelyAcrossRamTiers() {
        val gib = 1024L * 1024L * 1024L

        // Low-RAM flag always selects conservative 12%
        assertEquals(
            CoilModule.LOW_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = true, totalRamBytes = 12L * gib),
            0.0001,
        )
        assertTrue(CoilModule.isLowRamTier(isLowRamDevice = true, totalRamBytes = 12L * gib))

        // <= 4 GiB devices (e.g., Galaxy A22 5G ~3.7 GiB totalMem) select 12%
        assertEquals(
            CoilModule.LOW_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = false, totalRamBytes = 3_900_000_000L),
            0.0001,
        )
        assertEquals(
            CoilModule.LOW_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = false, totalRamBytes = 4L * gib),
            0.0001,
        )
        assertTrue(CoilModule.isLowRamTier(isLowRamDevice = false, totalRamBytes = 4L * gib))

        // Mid-tier (4 GiB < RAM <= 6 GiB) selects 16%
        assertEquals(
            CoilModule.MID_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = false, totalRamBytes = 6L * gib),
            0.0001,
        )
        assertFalse(CoilModule.isLowRamTier(isLowRamDevice = false, totalRamBytes = 6L * gib))

        // High-RAM devices (e.g., Pixel 7 Pro 12 GiB) select 20%
        assertEquals(
            CoilModule.HIGH_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = false, totalRamBytes = 12L * gib),
            0.0001,
        )

        // Unknown/zero totalMem falls back safely to 20% when not marked low-RAM
        assertEquals(
            CoilModule.HIGH_RAM_MEMORY_CACHE_PERCENT,
            CoilModule.computeMemoryCachePercent(isLowRamDevice = false, totalRamBytes = 0L),
            0.0001,
        )
    }
}
