package org.nov0caina.sounder.online.cache

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class HomeFeedSnapshotCacheTest {

    private lateinit var tempDir: File
    private lateinit var cacheFile: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("home_snapshot_test").toFile()
        cacheFile = File(tempDir, HomeFeedSnapshotCache.FILE_NAME)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun sampleTrack(id: String, title: String, artist: String) = OnlineTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album $id",
        durationMs = 210_000L,
        artworkUrl = "https://img/$id.jpg",
        trackNumber = 1,
        year = 2024,
        isStudioTrack = true,
        albumId = "MPREb_$id",
        artistId = "UC_$id",
        isExplicit = true,
    )

    private fun sampleSnapshot(
        savedAtMs: Long = 1_000_000L,
        locale: String = "es-MX",
    ) = HomeFeedSnapshot(
        savedAtMs = savedAtMs,
        locale = locale,
        becauseYouListenArtist = "Tame Impala",
        becauseYouListenTracks = listOf(sampleTrack("t1", "Let It Happen", "Tame Impala")),
        multiSeedDiscoveryTracks = listOf(sampleTrack("t2", "The Bay", "Metronomy")),
        favoriteArtistTracks = listOf(sampleTrack("t3", "Borderline", "Tame Impala")),
        heroTimeRadioTracks = listOf(sampleTrack("t4", "Genesis", "Grimes")),
        artistRecommendedAlbums = listOf(
            OnlineAlbumSummary(
                id = "MPREb_currents",
                title = "Currents",
                year = "2015",
                coverUrl = "https://img/currents.jpg",
                artistName = "Tame Impala",
                artistId = "UC_tame",
            )
        ),
        recommendedPopularArtists = listOf(
            OnlineArtistSummary(
                id = "UC_metro",
                name = "Metronomy",
                avatarUrl = "https://img/metro.jpg",
                subtitle = "3.2M monthly audience",
            )
        ),
        feedData = HomeFeedData(
            trendingTracks = listOf(sampleTrack("tr1", "Trend 1", "Pop Artist")),
            trendingAlbums = listOf(OnlineAlbumSummary("MPREb_tr", "Trend Album", "2026", "https://img/tr.jpg", "Pop Artist", "UC_pop")),
            popularArtists = listOf(OnlineArtistSummary("UC_pop", "Pop Artist", "https://img/pop.jpg", "10M")),
            quickPicks = listOf(sampleTrack("qp1", "Quick Pick", "Indie Act")),
        ),
    )

    @Test
    fun roundTripWriteAndReadFreshPreservesAllFields() {
        val cache = HomeFeedSnapshotCache(cacheFile, ttlMs = HomeFeedSnapshotCache.DEFAULT_TTL_MS)
        val snapshot = sampleSnapshot(savedAtMs = 1_000_000L, locale = "es-MX")

        cache.write(snapshot)
        assertTrue(cacheFile.exists())

        val restored = cache.readFresh(nowMs = 1_500_000L, expectedLocale = "es-MX")
        assertNotNull(restored)
        assertEquals(snapshot, restored)
    }

    @Test
    fun readFreshReturnsNullWhenExpiredOrLocaleMismatched() {
        val ttlMs = 60_000L
        val cache = HomeFeedSnapshotCache(cacheFile, ttlMs = ttlMs)
        cache.write(sampleSnapshot(savedAtMs = 1_000_000L, locale = "es-MX"))

        assertNull(cache.readFresh(nowMs = 1_060_001L, expectedLocale = "es-MX"))
        assertNull(cache.readFresh(nowMs = 1_010_000L, expectedLocale = "en-US"))
    }

    @Test
    fun readFreshRecoversFromCorruptJsonByDeletingCacheFile() {
        cacheFile.writeText("{not valid json!!!")
        assertTrue(cacheFile.exists())

        val cache = HomeFeedSnapshotCache(cacheFile)
        val restored = cache.readFresh(nowMs = 1_000_000L, expectedLocale = "es-MX")

        assertNull(restored)
        assertFalse(cacheFile.exists())
    }

    @Test
    fun writeSkipsSnapshotWithoutPersonalizedContent() {
        val cache = HomeFeedSnapshotCache(cacheFile)
        val emptyPersonalized = HomeFeedSnapshot(
            savedAtMs = 1_000_000L,
            locale = "es-MX",
            becauseYouListenArtist = null,
            becauseYouListenTracks = emptyList(),
            multiSeedDiscoveryTracks = emptyList(),
            favoriteArtistTracks = emptyList(),
            heroTimeRadioTracks = emptyList(),
            artistRecommendedAlbums = emptyList(),
            recommendedPopularArtists = emptyList(),
            feedData = HomeFeedData(trendingTracks = listOf(sampleTrack("tr1", "Generic", "Country"))),
        )

        cache.write(emptyPersonalized)
        assertFalse(cacheFile.exists())
    }
}
