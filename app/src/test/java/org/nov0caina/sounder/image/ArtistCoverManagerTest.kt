package org.nov0caina.sounder.image

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ArtistCoverManagerTest {

    @Before
    fun setUp() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @After
    fun tearDown() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @Test
    fun normalizeKey_handlesWhitespaceCaseAndNonAsciiDistinctly() {
        assertEquals(
            ArtistCoverManager.normalizeKey("Abel Meza"),
            ArtistCoverManager.normalizeKey("  abel   meza "),
        )
        assertNotEquals(
            ArtistCoverManager.normalizeKey("방탄소년단"),
            ArtistCoverManager.normalizeKey("あいみょん"),
        )
    }

    @Test
    fun isPlaceholderArtistName_identifiesUnknownAndCompilationBuckets() {
        assertTrue(ArtistCoverManager.isPlaceholderArtistName(null))
        assertTrue(ArtistCoverManager.isPlaceholderArtistName("   "))
        assertTrue(ArtistCoverManager.isPlaceholderArtistName("Unknown Artist"))
        assertTrue(ArtistCoverManager.isPlaceholderArtistName("<unknown>"))
        assertTrue(ArtistCoverManager.isPlaceholderArtistName("Various Artists"))
        assertTrue(ArtistCoverManager.isPlaceholderArtistName("Varios Artistas"))
        assertFalse(ArtistCoverManager.isPlaceholderArtistName("Tupac"))
        assertFalse(ArtistCoverManager.isPlaceholderArtistName("Abel Meza"))
    }

    @Test
    fun autoAndManualLifecycle_persistsAcrossReloadAndProtectsManualSelection() {
        val tempDir = Files.createTempDirectory("artist_covers_test").toFile()
        try {
            val autoBytes = byteArrayOf(1, 2, 3, 4, 5)
            val manualBytes = byteArrayOf(9, 8, 7, 6, 5)
            val revBefore = ArtistCoverManager.coverChanges.value

            val savedAuto =
                ArtistCoverManager.saveAutoCoverBytes(
                    baseFilesDir = tempDir,
                    artistName = "Abel Meza",
                    bytes = autoBytes,
                    ytmArtistId = "UC_ABEL",
                    nowMs = 10_000L,
                )
            assertNotNull(savedAuto)
            assertTrue(savedAuto!!.exists())
            assertTrue(ArtistCoverManager.coverChanges.value > revBefore)
            assertEquals("UC_ABEL", ArtistCoverManager.getMetadata(tempDir, "Abel Meza")?.ytmArtistId)
            assertEquals(ArtistCoverSource.AUTO, ArtistCoverManager.getMetadata(tempDir, "Abel Meza")?.source)
            assertTrue(ArtistCoverManager.getCoverSignature(tempDir, "Abel Meza") > 0L)

            // Save manual override
            val savedManual =
                ArtistCoverManager.saveManualCoverBytes(
                    baseFilesDir = tempDir,
                    artistName = "Abel Meza",
                    bytes = manualBytes,
                    ytmArtistId = "UC_ABEL_MANUAL",
                    nowMs = 20_000L,
                )
            assertNotNull(savedManual)
            assertFalse(ArtistCoverManager.canAutoUpdate(tempDir, "Abel Meza"))
            assertArrayEquals(manualBytes, ArtistCoverManager.getCoverFile(tempDir, "Abel Meza")!!.readBytes())

            // Auto updates must never overwrite a MANUAL choice
            val rejectedAuto =
                ArtistCoverManager.saveAutoCoverBytes(
                    baseFilesDir = tempDir,
                    artistName = "Abel Meza",
                    bytes = byteArrayOf(4, 4, 4),
                    ytmArtistId = "UC_OTHER",
                    nowMs = 30_000L,
                )
            assertNull(rejectedAuto)
            assertArrayEquals(manualBytes, ArtistCoverManager.getCoverFile(tempDir, "Abel Meza")!!.readBytes())

            // Simulate process restart by clearing in-memory cache and re-reading metadata.json
            ArtistCoverManager.clearMemoryCacheForTests()
            val reloadedMeta = ArtistCoverManager.getMetadata(tempDir, "Abel Meza")
            assertEquals(ArtistCoverSource.MANUAL, reloadedMeta?.source)
            assertEquals("UC_ABEL_MANUAL", reloadedMeta?.ytmArtistId)
            assertFalse(ArtistCoverManager.canAutoUpdate(tempDir, "Abel Meza"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resetCover_transitionsCorrectlyAndRespectsLocalFallback() {
        val tempDir = Files.createTempDirectory("artist_covers_reset_test").toFile()
        try {
            // MANUAL -> reset -> REVERTED_TO_AUTO (deletes file, allows auto update again)
            ArtistCoverManager.saveManualCoverBytes(tempDir, "2Pac", byteArrayOf(1, 2, 3), nowMs = 1_000L)
            assertEquals(ArtistCoverResetResult.REVERTED_TO_AUTO, ArtistCoverManager.resetCover(tempDir, "2Pac", nowMs = 2_000L))
            assertNull(ArtistCoverManager.getCoverFile(tempDir, "2Pac"))
            assertNull(ArtistCoverManager.getMetadata(tempDir, "2Pac"))
            assertTrue(ArtistCoverManager.canAutoUpdate(tempDir, "2Pac"))

            // AUTO -> reset -> SET_LOCAL_FALLBACK (deletes file, blocks auto overwrite)
            ArtistCoverManager.saveAutoCoverBytes(tempDir, "2Pac", byteArrayOf(5, 6, 7), ytmArtistId = "UC_2PAC", nowMs = 3_000L)
            assertEquals(ArtistCoverResetResult.SET_LOCAL_FALLBACK, ArtistCoverManager.resetCover(tempDir, "2Pac", nowMs = 4_000L))
            assertNull(ArtistCoverManager.getCoverFile(tempDir, "2Pac"))
            assertEquals(ArtistCoverSource.LOCAL_FALLBACK, ArtistCoverManager.getMetadata(tempDir, "2Pac")?.source)
            assertFalse(ArtistCoverManager.canAutoUpdate(tempDir, "2Pac"))
            assertNull(ArtistCoverManager.saveAutoCoverBytes(tempDir, "2Pac", byteArrayOf(8, 9), nowMs = 5_000L))

            // LOCAL_FALLBACK -> reset -> REVERTED_TO_AUTO
            assertEquals(ArtistCoverResetResult.REVERTED_TO_AUTO, ArtistCoverManager.resetCover(tempDir, "2Pac", nowMs = 6_000L))
            assertTrue(ArtistCoverManager.canAutoUpdate(tempDir, "2Pac"))
            assertEquals(ArtistCoverResetResult.NO_OP, ArtistCoverManager.resetCover(tempDir, "2Pac", nowMs = 7_000L))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun negativeCache_expiresAfterTtl() {
        val tempDir = Files.createTempDirectory("artist_covers_ttl_test").toFile()
        try {
            val t0 = 1_000_000L
            ArtistCoverManager.recordNotFound(tempDir, "Local Garage Band", nowMs = t0)
            assertTrue(ArtistCoverManager.isNegativeCacheActive(tempDir, "Local Garage Band", nowMs = t0 + 1_000L))
            assertFalse(
                ArtistCoverManager.isNegativeCacheActive(
                    tempDir,
                    "Local Garage Band",
                    nowMs = t0 + ArtistCoverManager.NOT_FOUND_TTL_MS,
                )
            )
            assertTrue(ArtistCoverManager.canAutoUpdate(tempDir, "Local Garage Band"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun inMemoryIndex_andTargetedKeyFlow_workWithoutStaleMissesAfterRestart() = runTest {
        val tempDir = Files.createTempDirectory("artist_covers_index_test").toFile()
        try {
            val bytes = byteArrayOf(11, 22, 33, 44)
            ArtistCoverManager.saveAutoCoverBytes(tempDir, "Daft Punk", bytes, nowMs = 5_000L)

            val savedFile = ArtistCoverManager.getCoverFile(tempDir, "  daft  punk ")
            assertNotNull(savedFile)
            assertArrayEquals(bytes, savedFile!!.readBytes())

            // Simulate fresh process by wiping RAM caches and warming index back from disk
            ArtistCoverManager.clearMemoryCacheForTests()
            val reloadedFile = ArtistCoverManager.getCoverFile(tempDir, "Daft Punk")
            assertNotNull(reloadedFile)
            assertArrayEquals(bytes, reloadedFile!!.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
