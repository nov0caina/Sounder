package org.nov0caina.sounder.online.ui

import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.online.artist.ArtistCoverResolver
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.state.ShuffleMode
import kotlin.random.Random

class OnlineArtistViewModelTest {

    private class FakeFavoriteArtistDao : FavoriteArtistDao {
        val storage = MutableStateFlow<Map<String, FavoriteArtistEntity>>(emptyMap())

        override fun observeFavoriteArtists(): Flow<List<FavoriteArtistEntity>> =
            storage.map { it.values.toList() }

        override suspend fun getAll(): List<FavoriteArtistEntity> =
            storage.value.values.toList()

        override fun observeIsFavorite(id: String): Flow<Boolean> =
            storage.map { it.containsKey(id) }

        override suspend fun isFavorite(id: String): Boolean =
            storage.value.containsKey(id)

        override suspend fun insertOrUpdate(artist: FavoriteArtistEntity) {
            storage.value = storage.value + (artist.id to artist)
        }

        override suspend fun deleteById(id: String) {
            storage.value = storage.value - id
        }

        override suspend fun clearAll() {
            storage.value = emptyMap()
        }
    }

    @Test
    fun performToggleFavorite_addsAndRemovesFavoriteArtistCleanly() = runTest {
        val dao = FakeFavoriteArtistDao()
        val artist = OnlineArtistDetail(
            id = "UC_TOOL",
            name = "TOOL",
            avatarUrl = "https://img/tool.jpg",
            description = "Progressive metal band",
            subscribers = "7.01M monthly audience"
        )

        assertFalse(dao.isFavorite("UC_TOOL"))

        // First toggle: adds to favorites
        val added = OnlineArtistViewModel.performToggleFavorite(artist, dao, timestamp = 9999L)
        assertTrue(added)
        assertTrue(dao.isFavorite("UC_TOOL"))

        val stored = dao.getAll().first()
        assertEquals("UC_TOOL", stored.id)
        assertEquals("TOOL", stored.name)
        assertEquals("https://img/tool.jpg", stored.avatarUrl)
        assertEquals("7.01M monthly audience", stored.subtitle)
        assertEquals(9999L, stored.addedAt)

        // Second toggle: removes from favorites
        val removed = OnlineArtistViewModel.performToggleFavorite(artist, dao)
        assertFalse(removed)
        assertFalse(dao.isFavorite("UC_TOOL"))
        assertTrue(dao.getAll().isEmpty())
    }

    @Test
    fun isArtistMatch_strictlyValidatesArtistAttribution() {
        // True matches: same artist or featuring credit
        assertTrue(OnlineArtistViewModel.isArtistMatch("Audioslave", "Audioslave"))
        assertTrue(OnlineArtistViewModel.isArtistMatch("Audioslave ft. Guest", "Audioslave"))
        assertTrue(OnlineArtistViewModel.isArtistMatch("Guest with Audioslave", "Audioslave"))

        // False matches: related bands, solo spin-offs, and cover artists
        assertFalse(OnlineArtistViewModel.isArtistMatch("Pearl Jam", "Audioslave"))
        assertFalse(OnlineArtistViewModel.isArtistMatch("Chris Cornell", "Audioslave"))
        assertFalse(OnlineArtistViewModel.isArtistMatch("Soundgarden", "Audioslave"))
        assertFalse(OnlineArtistViewModel.isArtistMatch("Miledi", "Audioslave"))
        assertFalse(OnlineArtistViewModel.isArtistMatch("Kenia OS", "Placebo"))
        assertFalse(OnlineArtistViewModel.isArtistMatch("TAXMEN, PUNPEE", "Placebo"))
    }

    @Test
    fun isDuplicateTrack_identifiesDuplicateTitlesAndIds() {
        val baseList = listOf(
            OnlineTrack(id = "track_1", title = "Like a Stone", artist = "Audioslave", album = "Audioslave", durationMs = 300000L, artworkUrl = null),
            OnlineTrack(id = "track_2", title = "Cochise", artist = "Audioslave", album = "Audioslave", durationMs = 220000L, artworkUrl = null)
        )

        // Exact ID match is duplicate
        assertTrue(OnlineArtistViewModel.isDuplicateTrack(baseList, OnlineTrack(id = "track_1", title = "Different Title", artist = "Audioslave", album = null, durationMs = 0L, artworkUrl = null)))

        // Same title with video suffix and different ID is duplicate
        assertTrue(OnlineArtistViewModel.isDuplicateTrack(baseList, OnlineTrack(id = "track_99", title = "Cochise (Official Video)", artist = "Audioslave", album = null, durationMs = 220000L, artworkUrl = null)))
        assertTrue(OnlineArtistViewModel.isDuplicateTrack(baseList, OnlineTrack(id = "track_98", title = "like a stone", artist = "Audioslave", album = null, durationMs = 300000L, artworkUrl = null)))

        // Distinct title is not duplicate
        assertFalse(OnlineArtistViewModel.isDuplicateTrack(baseList, OnlineTrack(id = "track_3", title = "Be Yourself", artist = "Audioslave", album = null, durationMs = 280000L, artworkUrl = null)))
    }

    @Test
    fun cacheOnlineArtistAvatar_cachesWhenAllowedAndRespectsManualOverride() = runTest {
        ArtistCoverManager.clearMemoryCacheForTests()
        val tempDir = Files.createTempDirectory("online_artist_avatar_cache").toFile()
        try {
            val expectedBytes = ByteArray(640) { 0x6A }
            val emptyRecentDao =
                object : RecentArtistsDao {
                    override fun getRecentArtistsFlow(): Flow<List<RecentArtistEntity>> = emptyFlow()
                    override suspend fun getRecentArtists(): List<RecentArtistEntity> = emptyList()
                    override suspend fun insertOrUpdate(artist: RecentArtistEntity) {}
                    override suspend fun pruneOldArtists() {}
                    override suspend fun deleteById(artistId: String) {}
                    override suspend fun deleteByName(name: String) {}
                    override suspend fun clearAll() {}
                }
            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = InnerTubeClient(),
                    favoriteArtistDao = FakeFavoriteArtistDao(),
                    recentArtistsDao = emptyRecentDao,
                    canFetchProvider = { true },
                    imageDownloader = { url -> if (url == "https://img/tool.jpg") expectedBytes else null },
                )

            val detail =
                OnlineArtistDetail(
                    id = "UC_TOOL",
                    name = "TOOL",
                    avatarUrl = "https://img/tool.jpg",
                    description = null,
                )

            OnlineArtistViewModel.cacheOnlineArtistAvatar(detail, resolver)
            val saved = ArtistCoverManager.getCoverFile(tempDir, "TOOL")
            assertNotNull(saved)
            assertArrayEquals(expectedBytes, saved!!.readBytes())

            // Manual choice must NOT be overwritten when visiting online artist
            val manualBytes = byteArrayOf(1, 3, 5, 7)
            ArtistCoverManager.saveManualCoverBytes(tempDir, "TOOL", manualBytes)
            OnlineArtistViewModel.cacheOnlineArtistAvatar(
                detail.copy(avatarUrl = "https://img/tool_other.jpg"),
                resolver,
            )
            assertArrayEquals(manualBytes, ArtistCoverManager.getCoverFile(tempDir, "TOOL")!!.readBytes())
        } finally {
            ArtistCoverManager.clearMemoryCacheForTests()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun uiStateHolder_retainsStateForSameArtistAndResetsOnDistinctArtist() {
        val holder = OnlineArtistUiStateHolder()
        holder.onArtistLoadStarted("UC_ARTIST_A")

        holder.toggleTopSongsExpanded()
        holder.toggleAlbumsGridMode()
        holder.toggleAlbumsGridExpanded()
        holder.toggleSinglesGridMode()
        holder.toggleSinglesGridExpanded()
        holder.toggleDescriptionExpanded()
        holder.saveScrollState(scrollY = 1420, isAppBarCollapsed = true)

        val saved = holder.uiState.value
        assertTrue(saved.isTopSongsExpanded)
        assertTrue(saved.isAlbumsGridMode)
        assertTrue(saved.isAlbumsGridExpanded)
        assertTrue(saved.isSinglesGridMode)
        assertTrue(saved.isSinglesGridExpanded)
        assertTrue(saved.isDescriptionExpanded)
        assertEquals(1420, saved.scrollY)
        assertTrue(saved.isAppBarCollapsed)

        // Reloading the same artist ID retains all flags and scroll state
        holder.onArtistLoadStarted("UC_ARTIST_A")
        assertEquals(saved, holder.uiState.value)

        // Returning from albums/singles grid to carousel collapses grid expansion
        holder.toggleAlbumsGridMode()
        holder.toggleSinglesGridMode()
        assertFalse(holder.uiState.value.isAlbumsGridMode)
        assertFalse(holder.uiState.value.isAlbumsGridExpanded)
        assertFalse(holder.uiState.value.isSinglesGridMode)
        assertFalse(holder.uiState.value.isSinglesGridExpanded)

        // Loading a different artist ID resets all flags and scroll/collapse state
        holder.onArtistLoadStarted("UC_ARTIST_B")
        assertEquals(OnlineArtistUiState(), holder.uiState.value)
    }

    @Test
    fun playTopSongsPlan_enablesShuffleModeOnAndPicksRandomStarter() {
        val tracks = (1..5).map { index ->
            OnlineTrack(
                id = "track_$index",
                title = "Track $index",
                artist = "TOOL",
                album = "Lateralus",
                durationMs = 180_000L,
                artworkUrl = null,
            )
        }

        assertEquals(null, OnlineArtistViewModel.resolvePlayTopSongsPlan(emptyList(), shuffle = true))

        val ordered = OnlineArtistViewModel.resolvePlayTopSongsPlan(tracks, shuffle = false)
        assertNotNull(ordered)
        assertEquals("track_1", ordered!!.first.id)
        assertEquals(ShuffleMode.OFF, ordered.second)

        val pickedIds = (0..10).map { seed ->
            val plan = OnlineArtistViewModel.resolvePlayTopSongsPlan(
                tracks = tracks,
                shuffle = true,
                random = Random(seed),
            )
            assertNotNull(plan)
            assertEquals(ShuffleMode.ON, plan!!.second)
            plan.first.id
        }.toSet()
        assertTrue("Shuffle should pick more than one starting track across seeds", pickedIds.size > 1)
    }

    @Test
    fun mergeArtistOverviewWithFull_preservesRicherTopSongsAndMetadata() {
        val overviewSongs = (1..22).map { idx ->
            OnlineTrack("ov_$idx", "Song $idx", "TOOL", "Lateralus", 200_000L, null)
        }
        val overview = OnlineArtistDetail(
            id = "UC_TOOL",
            name = "TOOL",
            avatarUrl = "https://img/overview.jpg",
            description = "Overview bio",
            subscribers = "7M",
            topSongs = overviewSongs,
        )
        val full = OnlineArtistDetail(
            id = "UC_TOOL",
            name = "TOOL",
            avatarUrl = null,
            description = "Full detailed biography",
            subscribers = null,
            topSongs = overviewSongs.take(5),
            albums = listOf(org.nov0caina.sounder.online.model.OnlineAlbumSummary("alb_1", "Lateralus", "2001", null)),
            singles = listOf(org.nov0caina.sounder.online.model.OnlineAlbumSummary("sgl_1", "Fear Inoculum", "2019", null)),
            relatedArtists = listOf(org.nov0caina.sounder.online.model.OnlineArtistSummary("UC_APC", "A Perfect Circle", null)),
        )

        val merged = OnlineArtistViewModel.mergeArtistOverviewWithFull(overview, full)
        assertEquals("https://img/overview.jpg", merged.avatarUrl)
        assertEquals("Full detailed biography", merged.description)
        assertEquals("7M", merged.subscribers)
        assertEquals(22, merged.topSongs.size)
        assertEquals(1, merged.albums.size)
        assertEquals(1, merged.singles.size)
        assertEquals(1, merged.relatedArtists.size)
    }
}
