package org.nov0caina.sounder.online

import org.junit.Assert.assertEquals
import org.junit.Test
import org.nov0caina.sounder.online.model.AudioQuality

class OnlineSettingsTest {

    @Test
    fun testAudioQualityFromString() {
        assertEquals(AudioQuality.HIGH_QUALITY, AudioQuality.fromString("HIGH_QUALITY"))
        assertEquals(AudioQuality.DATA_SAVER, AudioQuality.fromString("DATA_SAVER"))
        assertEquals(AudioQuality.HIGH_QUALITY, AudioQuality.fromString("invalid"))
        assertEquals(AudioQuality.HIGH_QUALITY, AudioQuality.fromString(null))
    }

    @Test
    fun testStreamingCacheSizeBounds() {
        assertEquals(100, OnlineSettingsImpl.MIN_STREAMING_CACHE_MB)
        assertEquals(700, OnlineSettingsImpl.MAX_STREAMING_CACHE_MB)
        assertEquals(300, OnlineSettingsImpl.DEFAULT_STREAMING_CACHE_MB)

        fun clamp(raw: String?): Int {
            val parsed = raw?.toIntOrNull() ?: OnlineSettingsImpl.DEFAULT_STREAMING_CACHE_MB
            return parsed.coerceIn(
                OnlineSettingsImpl.MIN_STREAMING_CACHE_MB,
                OnlineSettingsImpl.MAX_STREAMING_CACHE_MB,
            )
        }

        assertEquals(300, clamp(null))
        assertEquals(100, clamp("50"))
        assertEquals(100, clamp("100"))
        assertEquals(500, clamp("500"))
        assertEquals(700, clamp("700"))
        assertEquals(700, clamp("1024"))
    }

    @Test
    fun testSeedRotationCursorAndRingBuffer() {
        assertEquals(1, OnlineSettingsImpl.nextRotationCursor(0, 4))
        assertEquals(2, OnlineSettingsImpl.nextRotationCursor(1, 4))
        assertEquals(0, OnlineSettingsImpl.nextRotationCursor(3, 4))
        assertEquals(0, OnlineSettingsImpl.nextRotationCursor(5, 1))

        val ring1 = OnlineSettingsImpl.appendRotatedSeedRing(emptyList(), " Tool ")
        assertEquals(listOf("tool"), ring1)
        val ring2 = OnlineSettingsImpl.appendRotatedSeedRing(ring1, "Deftones")
        val ring3 = OnlineSettingsImpl.appendRotatedSeedRing(ring2, "Placebo")
        val ring4 = OnlineSettingsImpl.appendRotatedSeedRing(ring3, "Opeth")
        val ring5 = OnlineSettingsImpl.appendRotatedSeedRing(ring4, "Katatonia")
        assertEquals(listOf("katatonia", "opeth", "placebo", "deftones"), ring5)
        // Re-inserting moves item to front without duplicating
        val ring6 = OnlineSettingsImpl.appendRotatedSeedRing(ring5, "Placebo")
        assertEquals(listOf("placebo", "katatonia", "opeth", "deftones"), ring6)
    }
}

