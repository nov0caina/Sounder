package org.nov0caina.sounder.online.cache

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack

class CategoryResultsSnapshotCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeAndReadFreshRoundTripsWithinTtlAndExpiresAfterTtl() {
        val dir = tempFolder.newFolder("cat_cache")
        val cache = CategoryResultsSnapshotCache(cacheDir = dir, ttlMs = 10_000L, maxEntries = 5)
        val result = OnlineSearchResult(
            artists = listOf(
                OnlineArtistSummary("UC_1", "Queen", "https://art/q.jpg", "40M monthly audience")
            ),
            tracks = listOf(
                OnlineTrack(
                    id = "v_1",
                    title = "Bohemian Rhapsody",
                    artist = "Queen",
                    album = "A Night at the Opera",
                    durationMs = 354_000L,
                    artworkUrl = "https://art/br.jpg",
                    trackNumber = 11,
                    year = 1975,
                    isStudioTrack = true,
                    albumId = "MPREb_1",
                    artistId = "UC_1",
                    isExplicit = false,
                )
            ),
        )

        cache.write("true|en|rock", result, nowMs = 100_000L)

        val fresh = cache.readFresh("true|en|rock", nowMs = 109_999L)
        assertNotNull(fresh)
        assertEquals(result, fresh)

        val expired = cache.readFresh("true|en|rock", nowMs = 110_001L)
        assertNull(expired)
    }

    @Test
    fun corruptFileSelfHealsAndEvictionCapsMaxEntries() {
        val dir = tempFolder.newFolder("cat_cache_evict")
        val cache = CategoryResultsSnapshotCache(cacheDir = dir, ttlMs = 60_000L, maxEntries = 2)
        val sample = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_1", "Artist", "https://art/1.jpg", "1M"))
        )

        cache.write("k1", sample, nowMs = 1_000L)
        cache.write("k2", sample, nowMs = 2_000L)
        cache.write("k3", sample, nowMs = 3_000L)

        // k1 evicted as oldest; k2 and k3 remain
        assertNull(cache.readFresh("k1", nowMs = 4_000L))
        assertNotNull(cache.readFresh("k2", nowMs = 4_000L))
        assertNotNull(cache.readFresh("k3", nowMs = 4_000L))

        // Remove explicitly evicts single entry
        cache.remove("k2")
        assertNull(cache.readFresh("k2", nowMs = 4_000L))
        assertNotNull(cache.readFresh("k3", nowMs = 4_000L))

        // Corrupt JSON is deleted cleanly on read
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        assertEquals(1, files.size)
        files.first().writeText("{not-valid-json", Charsets.UTF_8)
        assertNull(cache.readFresh("k3", nowMs = 4_000L))
        assertFalse(files.first().exists())
    }
}
