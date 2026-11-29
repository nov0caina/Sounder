package org.nov0caina.sounder.online.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.repository.OnlineMusicRepository

class DiscoverViewModelTest {

    private class FakeOnlineMusicRepository : OnlineMusicRepository {
        val recordedCalls = mutableListOf<Triple<String, Boolean, Boolean>>()
        val removedRecentArtists = mutableListOf<RecentArtist>()

        override val searchResults: StateFlow<List<OnlineTrack>> = MutableStateFlow(emptyList())
        override val categorizedResults: StateFlow<OnlineSearchResult> =
            MutableStateFlow(OnlineSearchResult())
        override val recentArtists: Flow<List<RecentArtist>> = emptyFlow()
        override val isSearching: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun search(query: String): List<OnlineTrack> = emptyList()
        override suspend fun searchCategorized(query: String): OnlineSearchResult =
            searchCategorized(query, isCategory = false, forceRefresh = false)

        override suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult =
            searchCategorized(query, isCategory = isCategory, forceRefresh = false)

        override suspend fun searchCategorized(
            query: String,
            isCategory: Boolean,
            forceRefresh: Boolean
        ): OnlineSearchResult {
            recordedCalls.add(Triple(query, isCategory, forceRefresh))
            return OnlineSearchResult()
        }

        override suspend fun queryCategorized(query: String): OnlineSearchResult = OnlineSearchResult()
        override suspend fun recordRecentArtist(artist: RecentArtist) {}
        override suspend fun removeRecentArtist(artist: RecentArtist) {
            removedRecentArtists.add(artist)
        }
        override suspend fun browseArtist(browseId: String): OnlineArtistDetail =
            OnlineArtistDetail(browseId, "", null, null)

        override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail =
            OnlineAlbumDetail(browseId, "", "", null, null)

        override suspend fun getHomeFeed(forceRefresh: Boolean): HomeFeedData = HomeFeedData()
        override suspend fun getHomeFeed(category: String?, forceRefresh: Boolean): HomeFeedData =
            HomeFeedData()

        override suspend fun resolveStreamInfo(
            trackId: String,
            quality: AudioQuality,
            title: String?,
            artist: String?
        ): StreamInfo? = null

        override suspend fun resolveStreamInfo(
            trackId: String,
            title: String?,
            artist: String?
        ): StreamInfo? = null

        override suspend fun resolveStreamUrl(
            trackId: String,
            quality: AudioQuality,
            title: String?,
            artist: String?
        ): String? = null

        override suspend fun resolveStreamUrl(
            trackId: String,
            title: String?,
            artist: String?
        ): String? = null

        override fun getCachedTrack(trackId: String): OnlineTrack? = null
        override fun cacheTrack(track: OnlineTrack) {}
    }

    @Test
    fun categorySelectionSearchOverrideRetryAndClear_transitionCleanly() = runTest {
        val repo = FakeOnlineMusicRepository()
        val coordinator = DiscoverQueryCoordinator(repo)

        assertEquals(DiscoverQueryState.Idle, coordinator.activeQueryState.value)

        // 1. Category / mood selection stores display title & apiQuery without search text mutation
        coordinator.selectCategory(this, title = "Metal", apiQuery = "Metal artists")
        advanceUntilIdle()
        assertEquals(
            DiscoverQueryState.Category(title = "Metal", apiQuery = "Metal artists"),
            coordinator.activeQueryState.value
        )
        assertEquals(listOf(Triple("Metal artists", true, false)), repo.recordedCalls)

        // 2. Refresh re-runs active category query with forceRefresh = true (pull-to-refresh)
        coordinator.retryActiveQuery(this, forceRefresh = true)
        advanceUntilIdle()
        assertEquals(
            listOf(
                Triple("Metal artists", true, false),
                Triple("Metal artists", true, true)
            ),
            repo.recordedCalls
        )

        // 3. Submitting a manual text search exits Category state to Search state
        coordinator.search(this, "  Metallica  ")
        advanceUntilIdle()
        assertEquals(DiscoverQueryState.Search("Metallica"), coordinator.activeQueryState.value)
        assertEquals(Triple("Metallica", false, false), repo.recordedCalls.last())

        // 4. Clear / Back returns to Idle and clears repository results
        coordinator.clearSearch(this)
        advanceUntilIdle()
        assertEquals(DiscoverQueryState.Idle, coordinator.activeQueryState.value)
        assertEquals(Triple("", false, false), repo.recordedCalls.last())
    }

    @Test
    fun presentationState_preservesAcrossPullToRefreshAndResetsOnlyOnNewQueryOrClear() = runTest {
        val repo = FakeOnlineMusicRepository()
        var resetCallbacks = 0
        val coordinator = DiscoverQueryCoordinator(repo) { resetCallbacks++ }

        coordinator.saveHomeScrollY(480)
        coordinator.search(this, "Deftones")
        advanceUntilIdle()
        assertEquals(1, resetCallbacks)

        // User switches filter tab, expands sections, reveals results, and scrolls down
        coordinator.setFilter(DiscoverResultFilter.ARTISTS)
        coordinator.toggleAllTracksExpanded()
        coordinator.toggleArtistsExpanded()
        coordinator.toggleSongsExpanded()
        coordinator.markResultsRevealed()
        coordinator.saveAllResultsScrollY(1250)

        val stateBeforeRefresh = coordinator.presentationState.value
        assertEquals(DiscoverResultFilter.ARTISTS, stateBeforeRefresh.activeFilter)
        assertTrue(stateBeforeRefresh.isAllTracksExpanded)
        assertTrue(stateBeforeRefresh.isArtistsExpanded)
        assertTrue(stateBeforeRefresh.isSongsExpanded)
        assertTrue(stateBeforeRefresh.hasRevealedResultsForActiveQuery)
        assertEquals(480, stateBeforeRefresh.homeScrollY)
        assertEquals(1250, stateBeforeRefresh.allResultsScrollY)

        // Pull-to-refresh (retryActiveQuery) MUST preserve active filter, expansions, and revealed state
        coordinator.retryActiveQuery(this, forceRefresh = true)
        advanceUntilIdle()
        assertEquals(stateBeforeRefresh, coordinator.presentationState.value)
        assertEquals(1, resetCallbacks)

        // New search query resets result filter/expansions/scroll while keeping homeScrollY
        coordinator.search(this, "Tool")
        advanceUntilIdle()
        assertEquals(2, resetCallbacks)
        val afterNewSearch = coordinator.presentationState.value
        assertEquals(DiscoverResultFilter.ALL, afterNewSearch.activeFilter)
        assertFalse(afterNewSearch.isAllTracksExpanded)
        assertFalse(afterNewSearch.isArtistsExpanded)
        assertFalse(afterNewSearch.isSongsExpanded)
        assertFalse(afterNewSearch.hasRevealedResultsForActiveQuery)
        assertEquals(0, afterNewSearch.allResultsScrollY)
        assertEquals(480, afterNewSearch.homeScrollY)

        // Select category also resets result presentation state
        coordinator.setFilter(DiscoverResultFilter.SONGS)
        coordinator.toggleSongsExpanded()
        coordinator.selectCategory(this, title = "Metal", apiQuery = "Metal artists")
        advanceUntilIdle()
        assertEquals(3, resetCallbacks)
        assertEquals(DiscoverResultFilter.ALL, coordinator.presentationState.value.activeFilter)
        assertFalse(coordinator.presentationState.value.isSongsExpanded)

        // Clearing search returns to Idle and resets result state while preserving homeScrollY
        coordinator.setFilter(DiscoverResultFilter.ARTISTS)
        coordinator.clearSearch(this)
        advanceUntilIdle()
        assertEquals(4, resetCallbacks)
        assertEquals(DiscoverResultFilter.ALL, coordinator.presentationState.value.activeFilter)
        assertEquals(480, coordinator.presentationState.value.homeScrollY)
    }

    @Test
    fun applyDiscoverExclusions_filtersCategoryExploration_whilePreservingManualSearch() = runTest {
        val excludedArtist = OnlineArtistSummary("UC_EX", "Excluded", "https://img/ex.jpg")
        val keptArtist = OnlineArtistSummary("UC_OK", "Kept", "https://img/ok.jpg")
        val excludedTrack = OnlineTrack("t_ex", "Hidden Song", "Kept", null, 180_000L, null)
        val artistCascadedTrack = OnlineTrack("t_art", "Artist Track", "Excluded", null, 180_000L, null)
        val keptTrack = OnlineTrack("t_ok", "Visible Song", "Kept", null, 180_000L, null)
        val rawResult = OnlineSearchResult(
            artists = listOf(excludedArtist, keptArtist),
            tracks = listOf(excludedTrack, artistCascadedTrack, keptTrack),
        )
        val filter = RecommendationExclusionFilter(
            listOf(
                ExcludedRecommendationEntity.fromArtist(excludedArtist),
                ExcludedRecommendationEntity.fromTrack(excludedTrack),
            )
        )

        val categoryFiltered = DiscoverViewModel.applyDiscoverExclusions(
            result = rawResult,
            queryState = DiscoverQueryState.Category("Rock", "Rock artists"),
            filter = filter,
        )
        assertEquals(listOf("UC_OK"), categoryFiltered.artists.map { it.id })
        assertEquals(listOf("t_ok"), categoryFiltered.tracks.map { it.id })

        // Manual text search keeps all results visible
        val searchUnfiltered = DiscoverViewModel.applyDiscoverExclusions(
            result = rawResult,
            queryState = DiscoverQueryState.Search("Excluded"),
            filter = filter,
        )
        assertEquals(listOf("UC_EX", "UC_OK"), searchUnfiltered.artists.map { it.id })
        assertEquals(listOf("t_ex", "t_art", "t_ok"), searchUnfiltered.tracks.map { it.id })

        // Removing a recent artist targets repository without affecting exclusions
        val repo = FakeOnlineMusicRepository()
        repo.removeRecentArtist(excludedArtist)
        assertEquals(listOf(excludedArtist), repo.removedRecentArtists)
    }
}
