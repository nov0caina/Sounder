package org.nov0caina.sounder.online.artist

import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.image.ArtistCoverSource
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class ArtistCoverResolverTest {

    private class FakeFavoriteArtistDao(
        initial: List<FavoriteArtistEntity> = emptyList()
    ) : FavoriteArtistDao {
        private val items = MutableStateFlow(initial.associateBy { it.id })

        override fun observeFavoriteArtists(): Flow<List<FavoriteArtistEntity>> =
            items.map { it.values.toList() }

        override suspend fun getAll(): List<FavoriteArtistEntity> = items.value.values.toList()

        override fun observeIsFavorite(id: String): Flow<Boolean> =
            items.map { it.containsKey(id) }

        override suspend fun isFavorite(id: String): Boolean = items.value.containsKey(id)

        override suspend fun insertOrUpdate(artist: FavoriteArtistEntity) {
            items.value = items.value + (artist.id to artist)
        }

        override suspend fun deleteById(id: String) {
            items.value = items.value - id
        }

        override suspend fun clearAll() {
            items.value = emptyMap()
        }
    }

    private class FakeRecentArtistsDao(
        initial: List<RecentArtistEntity> = emptyList()
    ) : RecentArtistsDao {
        private val items = MutableStateFlow(initial)

        override fun getRecentArtistsFlow(): Flow<List<RecentArtistEntity>> = items

        override suspend fun getRecentArtists(): List<RecentArtistEntity> = items.value

        override suspend fun insertOrUpdate(artist: RecentArtistEntity) {
            items.value = (items.value.filterNot { it.id == artist.id } + artist)
        }

        override suspend fun pruneOldArtists() {}

        override suspend fun deleteById(artistId: String) {
            items.value = items.value.filterNot { it.id == artistId }
        }

        override suspend fun deleteByName(name: String) {
            items.value = items.value.filterNot { it.name.equals(name, ignoreCase = true) }
        }

        override suspend fun clearAll() {
            items.value = emptyList()
        }
    }

    @Before
    fun setUp() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @After
    fun tearDown() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @Test
    fun resolveArtist_directStrongMatchSavesAutoCover() = runTest {
        val tempDir = Files.createTempDirectory("resolver_direct").toFile()
        try {
            val expectedBytes = ByteArray(600) { 0x42 }
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String) =
                        listOf(
                            OnlineArtistSummary(
                                id = "UC_ABEL_MEZA",
                                name = "Abel Meza",
                                avatarUrl = "https://img/abel.jpg",
                                subtitle = "500K monthly audience",
                            )
                        )
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { url -> if (url == "https://img/abel.jpg") expectedBytes else null },
                    nowProvider = { 100_000L },
                )

            val file = resolver.resolveArtist("Abel Meza", listOf("Cancion 1"))
            assertNotNull(file)
            assertArrayEquals(expectedBytes, file!!.readBytes())
            val meta = ArtistCoverManager.getMetadata(tempDir, "Abel Meza")
            assertEquals(ArtistCoverSource.AUTO, meta?.source)
            assertEquals("UC_ABEL_MEZA", meta?.ytmArtistId)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveArtist_resolvesGenericAliasViaLocalSongs_TupacTo2Pac() = runTest {
        val tempDir = Files.createTempDirectory("resolver_alias").toFile()
        try {
            val expectedBytes = ByteArray(700) { 0x2A }
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> {
                        return if (query == "Tupac") {
                            listOf(
                                OnlineArtistSummary(
                                    id = "UC_2PAC",
                                    name = "2Pac",
                                    avatarUrl = "https://img/2pac_square.jpg",
                                    subtitle = "18M monthly audience",
                                )
                            )
                        } else {
                            emptyList()
                        }
                    }

                    override suspend fun searchSongsLightweight(query: String): List<OnlineTrack> {
                        return if (query.contains("Changes", ignoreCase = true)) {
                            listOf(
                                OnlineTrack(
                                    id = "vid_changes",
                                    title = "Changes",
                                    artist = "2Pac",
                                    album = "Greatest Hits",
                                    durationMs = 268_000L,
                                    artworkUrl = "https://img/changes_album.jpg",
                                    artistId = "UC_2PAC",
                                )
                            )
                        } else {
                            emptyList()
                        }
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { url ->
                        if (url == "https://img/2pac_square.jpg") expectedBytes else null
                    },
                    nowProvider = { 200_000L },
                )

            val file = resolver.resolveArtist("Tupac", listOf("01 - Changes (Official Video)"))
            assertNotNull(file)
            assertArrayEquals(expectedBytes, file!!.readBytes())
            assertEquals("UC_2PAC", ArtistCoverManager.getMetadata(tempDir, "Tupac")?.ytmArtistId)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveArtist_rejectsUnknownLocalArtistAndAppliesNegativeCacheTtl() = runTest {
        val tempDir = Files.createTempDirectory("resolver_unknown").toFile()
        try {
            var searchCalls = 0
            var now = 1_000_000L
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> {
                        searchCalls++
                        // Unrelated celebrity channel must not auto-match an indie local band
                        return listOf(
                            OnlineArtistSummary(
                                id = "UC_UNRELATED",
                                name = "Completely Different Star",
                                avatarUrl = "https://img/unrelated.jpg",
                            )
                        )
                    }

                    override suspend fun searchSongsLightweight(query: String): List<OnlineTrack> {
                        return listOf(
                            OnlineTrack(
                                id = "vid_other",
                                title = "Unrelated Hit",
                                artist = "Completely Different Star",
                                album = null,
                                durationMs = 200_000L,
                                artworkUrl = null,
                                artistId = "UC_UNRELATED",
                            )
                        )
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { ByteArray(600) { 0x11 } },
                    nowProvider = { now },
                )

            // First call fails verification and records NOT_FOUND
            assertNull(resolver.resolveArtist("Mi Banda De Garage", listOf("Ensayo En Casa")))
            assertEquals(1, searchCalls)
            assertEquals(ArtistCoverSource.NOT_FOUND, ArtistCoverManager.getMetadata(tempDir, "Mi Banda De Garage")?.source)

            // Second call inside TTL skips network completely
            now += 60_000L
            assertNull(resolver.resolveArtist("Mi Banda De Garage", listOf("Ensayo En Casa")))
            assertEquals(1, searchCalls)

            // After TTL expires, resolver retries
            now += ArtistCoverManager.NOT_FOUND_TTL_MS + 1L
            assertNull(resolver.resolveArtist("Mi Banda De Garage", listOf("Ensayo En Casa")))
            assertEquals(2, searchCalls)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveArtist_skipsPlaceholdersOfflineAndManualOverrides() = runTest {
        val tempDir = Files.createTempDirectory("resolver_guardrails").toFile()
        try {
            var networkCalls = 0
            var isOnline = false
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> {
                        networkCalls++
                        return emptyList()
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { isOnline },
                    imageDownloader = { ByteArray(600) { 0x77 } },
                    nowProvider = { 500_000L },
                )

            // Placeholders never trigger network
            isOnline = true
            assertNull(resolver.resolveArtist("Various Artists", listOf("Track 1")))
            assertNull(resolver.resolveArtist("Unknown Artist", listOf("Track 2")))
            assertEquals(0, networkCalls)

            // Offline skips without recording NOT_FOUND
            isOnline = false
            assertNull(resolver.resolveArtist("Abel Meza", listOf("Song")))
            assertEquals(0, networkCalls)
            assertNull(ArtistCoverManager.getMetadata(tempDir, "Abel Meza"))

            // MANUAL choice is never overwritten by resolveArtist or cacheFromKnownArtist
            isOnline = true
            val manualBytes = byteArrayOf(5, 5, 5, 5)
            ArtistCoverManager.saveManualCoverBytes(tempDir, "Abel Meza", manualBytes, nowMs = 600_000L)
            val resolvedFile = resolver.cacheFromKnownArtist("Abel Meza", "UC_ABEL", "https://img/new.jpg")
            assertNotNull(resolvedFile)
            assertArrayEquals(manualBytes, resolvedFile!!.readBytes())
            assertEquals(0, networkCalls)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveArtist_usesRoomFavoritesBeforeSearchingNetwork() = runTest {
        val tempDir = Files.createTempDirectory("resolver_room").toFile()
        try {
            var searchCalls = 0
            val favBytes = ByteArray(640) { 0x33 }
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> {
                        searchCalls++
                        return emptyList()
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao =
                        FakeFavoriteArtistDao(
                            listOf(
                                FavoriteArtistEntity(
                                    id = "UC_FAV_ARTIST",
                                    name = "Cafeta",
                                    avatarUrl = "https://img/fav_cafeta.jpg",
                                    subtitle = null,
                                )
                            )
                        ),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { url -> if (url == "https://img/fav_cafeta.jpg") favBytes else null },
                )

            val file = resolver.resolveArtist("Cafeta")
            assertNotNull(file)
            assertArrayEquals(favBytes, file!!.readBytes())
            assertEquals(0, searchCalls)
            assertEquals("UC_FAV_ARTIST", ArtistCoverManager.getMetadata(tempDir, "Cafeta")?.ytmArtistId)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cacheFromKnownArtist_usesKnownArtistIdAndRespectsLocalFallback() = runTest {
        val tempDir = Files.createTempDirectory("resolver_known_id").toFile()
        try {
            val expectedBytes = ByteArray(640) { 0x55 }
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String) = emptyList<OnlineArtistSummary>()

                    override suspend fun browseArtistOverview(browseId: String): OnlineArtistDetail {
                        return OnlineArtistDetail(
                            id = browseId,
                            name = "2Pac",
                            avatarUrl = "https://img/2pac_overview.jpg",
                            description = null,
                        )
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { url ->
                        if (url == "https://img/2pac_overview.jpg") expectedBytes else null
                    },
                )

            val saved = resolver.cacheFromKnownArtist("Tupac", "UC_2PAC", null)
            assertNotNull(saved)
            assertArrayEquals(expectedBytes, saved!!.readBytes())
            assertTrue(saved.exists())

            // Reset to LOCAL_FALLBACK -> subsequent cacheFromKnownArtist must NOT re-download
            ArtistCoverManager.resetCover(tempDir, "Tupac")
            assertNull(resolver.cacheFromKnownArtist("Tupac", "UC_2PAC", "https://img/2pac_overview.jpg"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun shouldAttemptSchedule_respectsPlaceholdersCacheManualAndNetworkPolicy() = runTest {
        val tempDir = Files.createTempDirectory("resolver_schedule_gate").toFile()
        try {
            var now = 1_000_000L
            var online = true
            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = InnerTubeClient(),
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { online },
                    imageDownloader = { null },
                    nowProvider = { now },
                )

            // Placeholder rejected
            assertFalse(resolver.shouldAttemptSchedule("Various Artists"))
            // Clean eligible artist accepted
            assertTrue(resolver.shouldAttemptSchedule("Miel San Marcos"))

            // Negative cache blocks scheduling within TTL
            ArtistCoverManager.recordNotFound(tempDir, "Miel San Marcos", nowMs = now)
            assertFalse(resolver.shouldAttemptSchedule("Miel San Marcos"))
            now += ArtistCoverManager.NOT_FOUND_TTL_MS + 1L
            assertTrue(resolver.shouldAttemptSchedule("Miel San Marcos"))

            // Offline skips when checkNetwork = true, bypassed only when batch pre-checked network
            online = false
            assertFalse(resolver.shouldAttemptSchedule("Otra Banda", checkNetwork = true))
            assertTrue(resolver.shouldAttemptSchedule("Otra Banda", checkNetwork = false))

            // Manual cover disables auto-scheduling even without network check
            online = true
            ArtistCoverManager.saveManualCoverBytes(tempDir, "Manual Band", byteArrayOf(1, 2, 3, 4), nowMs = now)
            assertFalse(resolver.shouldAttemptSchedule("Manual Band", checkNetwork = false))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun resolveArtist_doesNotRecordNotFoundOnTransientNetworkFailure() = runTest {
        val tempDir = Files.createTempDirectory("resolver_transient_err").toFile()
        try {
            var searchCalls = 0
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> {
                        searchCalls++
                        throw IOException("Simulated 503 / socket timeout")
                    }
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = FakeRecentArtistsDao(),
                    canFetchProvider = { true },
                    imageDownloader = { null },
                    nowProvider = { 900_000L },
                )

            assertNull(resolver.resolveArtist("Transient Artist", emptyList()))
            assertEquals(1, searchCalls)
            assertFalse(ArtistCoverManager.isNegativeCacheActive(tempDir, "Transient Artist", 901_000L))
            assertNull(ArtistCoverManager.getMetadata(tempDir, "Transient Artist"))
            assertTrue(resolver.shouldAttemptSchedule("Transient Artist"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
