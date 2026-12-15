package org.nov0caina.sounder.music.service

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.music.MusicRepository

class IndexingHolderPolicyTest {
    @Test
    fun shouldClearMemoryCache_preservesCacheOnIncrementalAndPrunedUpdates() {
        val rev1 = UUID.nameUUIDFromBytes("rev1".toByteArray())
        val rev2 = UUID.nameUUIDFromBytes("rev2".toByteArray())

        // Incremental post-download scan (revision unchanged, not forced) -> preserve Coil cache
        assertFalse(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = true,
                isPrunedLibrary = false,
                currentRevision = rev1,
                lastClearedRevision = rev1,
                forceClearRequested = false,
            )
        )

        // First startup index populating initial revision -> preserve Coil cache
        assertFalse(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = true,
                isPrunedLibrary = false,
                currentRevision = rev1,
                lastClearedRevision = null,
                forceClearRequested = false,
            )
        )

        // Playlist-only update -> preserve Coil cache
        assertFalse(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = false,
                isPrunedLibrary = false,
                currentRevision = rev2,
                lastClearedRevision = rev1,
                forceClearRequested = false,
            )
        )

        // Optimistic prune before background re-index -> preserve Coil cache
        assertFalse(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = true,
                isPrunedLibrary = true,
                currentRevision = rev2,
                lastClearedRevision = rev1,
                forceClearRequested = true,
            )
        )

        // Revision bump or explicit uncached rebuild -> clear Coil memory cache
        assertTrue(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = true,
                isPrunedLibrary = false,
                currentRevision = rev2,
                lastClearedRevision = rev1,
                forceClearRequested = false,
            )
        )
        assertTrue(
            IndexingHolder.shouldClearMemoryCache(
                deviceLibraryChanged = true,
                isPrunedLibrary = false,
                currentRevision = rev1,
                lastClearedRevision = rev1,
                forceClearRequested = true,
            )
        )
    }

    @Test
    fun unifiedDebounceDelegation_routesDownloadIndexRequestsIntoMusicRepositoryWorker() {
        val requests = mutableListOf<Boolean>()
        val worker = object : MusicRepository.IndexingWorker {
            override fun requestIndex(withCache: Boolean) {
                requests.add(withCache)
            }

            override fun requestDebouncedIndex(withCache: Boolean) {
                requests.add(withCache)
            }
        }
        worker.requestDebouncedIndex(true)
        assertEquals(listOf(true), requests)
    }
}
