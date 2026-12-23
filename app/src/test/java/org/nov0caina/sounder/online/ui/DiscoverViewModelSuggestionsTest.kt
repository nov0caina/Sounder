package org.nov0caina.sounder.online.ui

import android.net.TestUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.SearchHistoryStore
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.ExcludedRecommendationType
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.SearchQuerySuggestion
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.repository.OnlineMusicRepository

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelSuggestionsTest {

    private class FakeSuggestionsRepository(
        private val responder: suspend (String) -> OnlineSearchSuggestions,
        private val extraSongsResponder: suspend (String) -> List<OnlineTrack> = { emptyList() },
    ) : OnlineMusicRepository {
        val requestedInputs = mutableListOf<String>()
        val requestedExtraSongQueries = mutableListOf<String>()

        override val searchResults: StateFlow<List<OnlineTrack>> = MutableStateFlow(emptyList())
        override val categorizedResults: StateFlow<OnlineSearchResult> = MutableStateFlow(OnlineSearchResult())
        override val recentArtists: Flow<List<RecentArtist>> = emptyFlow()
        override val isSearching: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun search(query: String): List<OnlineTrack> = emptyList()
        override suspend fun getSearchSuggestions(query: String): OnlineSearchSuggestions {
            requestedInputs.add(query)
            return responder(query)
        }
        override suspend fun querySongs(query: String): List<OnlineTrack> {
            requestedExtraSongQueries.add(query)
            return extraSongsResponder(query)
        }
        override suspend fun searchCategorized(query: String): OnlineSearchResult = OnlineSearchResult()
        override suspend fun queryCategorized(query: String): OnlineSearchResult = OnlineSearchResult()
        override suspend fun recordRecentArtist(artist: RecentArtist) {}
        override suspend fun browseArtist(browseId: String): OnlineArtistDetail =
            OnlineArtistDetail(browseId, "", null, null)
        override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail =
            OnlineAlbumDetail(browseId, "", "", null, null)
        override suspend fun getHomeFeed(forceRefresh: Boolean): HomeFeedData = HomeFeedData()
        override suspend fun getHomeFeed(category: String?, forceRefresh: Boolean): HomeFeedData = HomeFeedData()
        override suspend fun resolveStreamInfo(trackId: String, quality: AudioQuality, title: String?, artist: String?): StreamInfo? = null
        override suspend fun resolveStreamInfo(trackId: String, title: String?, artist: String?): StreamInfo? = null
        override suspend fun resolveStreamUrl(trackId: String, quality: AudioQuality, title: String?, artist: String?): String? = null
        override suspend fun resolveStreamUrl(trackId: String, title: String?, artist: String?): String? = null
        override fun getCachedTrack(trackId: String): OnlineTrack? = null
        override fun cacheTrack(track: OnlineTrack) {}
    }

    private fun newHistoryStore(): SearchHistoryStore {
        var raw: String? = null
        return SearchHistoryStore(readRaw = { raw }, writeRaw = { raw = it })
    }

    @Test
    fun emptyFocus_hidesOverlayWhenHistoryEmptyAndShowsRecentHeaderWhenPopulated() = runTest {
        val history = newHistoryStore()
        val repo = FakeSuggestionsRepository(responder = { OnlineSearchSuggestions.EMPTY })
        val exclusions = MutableStateFlow(RecommendationExclusionFilter.EMPTY)

        val coordinator = DiscoverSuggestionsCoordinator(
            scope = backgroundScope,
            repository = repo,
            searchHistoryStore = history,
            exclusionFilterFlow = exclusions,
        )

        // No history -> empty focus stays hidden
        coordinator.open("")
        advanceUntilIdle()
        assertFalse(coordinator.isSuggestionsVisible.value)
        assertTrue(coordinator.suggestionItems.value.isEmpty())

        // Record manual searches -> empty focus displays header + entries
        coordinator.recordManualSearch("Radiohead")
        coordinator.recordManualSearch("Coldplay")
        advanceUntilIdle()

        assertTrue(coordinator.isSuggestionsVisible.value)
        assertEquals(
            listOf(
                DiscoverSuggestionItem.RecentHeader,
                DiscoverSuggestionItem.RecentQuery("Coldplay"),
                DiscoverSuggestionItem.RecentQuery("Radiohead"),
            ),
            coordinator.suggestionItems.value,
        )

        // Removing one entry updates immediately; clearing hides overlay
        coordinator.removeRecentSearch("Coldplay")
        advanceUntilIdle()
        assertEquals(
            listOf(
                DiscoverSuggestionItem.RecentHeader,
                DiscoverSuggestionItem.RecentQuery("Radiohead"),
            ),
            coordinator.suggestionItems.value,
        )

        coordinator.clearRecentSearches()
        advanceUntilIdle()
        assertFalse(coordinator.isSuggestionsVisible.value)
        assertTrue(coordinator.suggestionItems.value.isEmpty())
    }

    @Test
    fun typing_debouncesCancelsSupersededRequestsAndMergesDeduplicatedResultsWithExclusions() = runTest {
        val history = newHistoryStore().apply {
            record("Coldplay")
            record("Coldplay live")
            record("Muse")
        }

        val coldplayArtist = OnlineArtistSummary("UC_coldplay", "Coldplay", "https://art/c.jpg", "80M")
        val blockedArtist = OnlineArtistSummary("UC_blocked", "Coldplay Tribute", "https://art/b.jpg", "1M")
        val yellowTrack = OnlineTrack("vid_yellow", "Yellow", "Coldplay", "Parachutes", 267_000L, "https://art/y.jpg")
        val blockedTrack = OnlineTrack("vid_blocked", "Blocked Song", "Coldplay", null, 200_000L, null)
        val parachutesAlbum = OnlineAlbumSummary("MPREb_para", "Parachutes", "2000", "https://art/p.jpg", "Coldplay", "UC_coldplay")

        val repo = FakeSuggestionsRepository(
            responder = { input ->
                OnlineSearchSuggestions(
                    queries = listOf(
                        SearchQuerySuggestion("coldplay"), // duplicates history
                        SearchQuerySuggestion("coldplay yellow"),
                        SearchQuerySuggestion("coldplay viva la vida"),
                    ),
                    entities = listOf(
                        OnlineSearchSuggestionEntity.Artist(coldplayArtist),
                        OnlineSearchSuggestionEntity.Artist(blockedArtist),
                        OnlineSearchSuggestionEntity.Song(yellowTrack),
                        OnlineSearchSuggestionEntity.Song(blockedTrack),
                        OnlineSearchSuggestionEntity.Album(parachutesAlbum),
                    ),
                )
            }
        )

        val exclusions = MutableStateFlow(
            RecommendationExclusionFilter(
                listOf(
                    ExcludedRecommendationEntity(
                        entryKey = ExcludedRecommendationEntity.artistKey("UC_blocked", "Coldplay Tribute"),
                        type = ExcludedRecommendationType.ARTIST.name,
                        itemId = "UC_blocked",
                        title = "Coldplay Tribute",
                        excludedAt = 1L,
                    ),
                    ExcludedRecommendationEntity(
                        entryKey = ExcludedRecommendationEntity.songKey("vid_blocked", "Blocked Song", "Coldplay"),
                        type = ExcludedRecommendationType.SONG.name,
                        itemId = "vid_blocked",
                        title = "Blocked Song",
                        subtitle = "Coldplay",
                        excludedAt = 1L,
                    ),
                )
            )
        )

        val coordinator = DiscoverSuggestionsCoordinator(
            scope = backgroundScope,
            repository = repo,
            searchHistoryStore = history,
            exclusionFilterFlow = exclusions,
            debounceMs = 200L,
        )

        // Rapid typing supersedes intermediate prefixes before debounce fires
        coordinator.open("")
        coordinator.updateDraft("c")
        advanceTimeBy(80L)
        coordinator.updateDraft("co")
        advanceTimeBy(80L)
        coordinator.updateDraft("cold")
        advanceTimeBy(250L)
        advanceUntilIdle()

        // Only final debounced query hit repository
        assertEquals(listOf("cold"), repo.requestedInputs)

        val items = coordinator.suggestionItems.value
        assertEquals(
            listOf(
                DiscoverSuggestionItem.RecentQuery("Coldplay live"),
                DiscoverSuggestionItem.RecentQuery("Coldplay"),
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("coldplay yellow")),
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("coldplay viva la vida")),
                DiscoverSuggestionItem.EntityDivider,
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Artist(coldplayArtist)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Song(yellowTrack)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Album(parachutesAlbum)),
            ),
            items,
        )

        // Dismiss hides overlay cleanly
        coordinator.dismiss()
        advanceUntilIdle()
        assertFalse(coordinator.isSuggestionsVisible.value)
        assertTrue(coordinator.suggestionItems.value.isEmpty())
    }

    @Test
    fun typing_appendsDeduplicatedExtraSongsAtBottomWithoutShiftingTopItems() = runTest {
        val history = newHistoryStore()
        val rammsteinArtist = OnlineArtistSummary("UC_ramm", "Rammstein", "https://art/r.jpg", "50.4M")
        val sonneTrack = OnlineTrack("vid_sonne", "Sonne", "Rammstein", "Mutter", 272_000L, "https://art/s.jpg")
        val ichWillTrack = OnlineTrack("vid_ich", "Ich will", "Rammstein", "Mutter", 217_000L, "https://art/i.jpg")
        val amerikaTrack = OnlineTrack("vid_ame", "Amerika", "Rammstein", "Reise, Reise", 226_000L, "https://art/a.jpg")

        val repo = FakeSuggestionsRepository(
            responder = {
                OnlineSearchSuggestions(
                    queries = listOf(
                        SearchQuerySuggestion("rammstein"),
                        SearchQuerySuggestion("rammstein sonne"),
                    ),
                    entities = listOf(
                        OnlineSearchSuggestionEntity.Artist(rammsteinArtist),
                        OnlineSearchSuggestionEntity.Song(sonneTrack),
                    ),
                )
            },
            extraSongsResponder = {
                listOf(
                    sonneTrack, // duplicate ID must be skipped
                    OnlineTrack("vid_sonne_dup", "Sonne", "Rammstein", "Mutter", 272_000L, null), // duplicate title|artist skipped
                    ichWillTrack,
                    amerikaTrack,
                )
            },
        )
        val exclusions = MutableStateFlow(RecommendationExclusionFilter.EMPTY)

        val coordinator = DiscoverSuggestionsCoordinator(
            scope = backgroundScope,
            repository = repo,
            searchHistoryStore = history,
            exclusionFilterFlow = exclusions,
            debounceMs = 200L,
            enrichDelayMs = 220L,
        )

        coordinator.open("")
        coordinator.updateDraft("ramms")

        // Stage 1: fast suggestions arrive right after initial debounce
        advanceTimeBy(210L)
        assertEquals(listOf("ramms"), repo.requestedInputs)
        assertTrue(repo.requestedExtraSongQueries.isEmpty())
        assertEquals(
            listOf(
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("rammstein")),
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("rammstein sonne")),
                DiscoverSuggestionItem.EntityDivider,
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Artist(rammsteinArtist)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Song(sonneTrack)),
            ),
            coordinator.suggestionItems.value,
        )

        // Stage 2: extra ATV songs append strictly at the bottom using top predicted query
        advanceTimeBy(250L)
        advanceUntilIdle()
        assertEquals(listOf("rammstein"), repo.requestedExtraSongQueries)
        assertEquals(
            listOf(
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("rammstein")),
                DiscoverSuggestionItem.QueryPrediction(SearchQuerySuggestion("rammstein sonne")),
                DiscoverSuggestionItem.EntityDivider,
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Artist(rammsteinArtist)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Song(sonneTrack)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Song(ichWillTrack)),
                DiscoverSuggestionItem.DirectEntity(OnlineSearchSuggestionEntity.Song(amerikaTrack)),
            ),
            coordinator.suggestionItems.value,
        )
    }

    @Test
    fun suggestedSongPlayback_showsLoadingGuardsDuplicateTapsAndSupersedesOnTrackSwitch() = runTest {
        val trackA = OnlineTrack("vid_lost", "Lost Weekend", "Q Lazzarus", null, 251_000L, null)
        val trackB = OnlineTrack("vid_other", "Lost Weekend (Remix)", "Other Artist", null, 220_000L, null)
        val loadingTrackId = MutableStateFlow<String?>(null)
        val playbackCoordinator = OnlinePlaybackJobCoordinator()
        val gateA = CompletableDeferred<OnlineSong>()
        val gateB = CompletableDeferred<OnlineSong>()
        val playedTrackIds = mutableListOf<String>()

        val firstJob = DiscoverViewModel.launchSingleTrackPlayback(
            scope = this,
            loadingTrackId = loadingTrackId,
            track = trackA,
            coordinator = playbackCoordinator,
        ) {
            DiscoverViewModel.executeDiscoverTrackPlayback(
                track = trackA,
                queryState = DiscoverQueryState.Search(trackA.title),
                listTracks = emptyList(),
                exclusionFilter = RecommendationExclusionFilter.EMPTY,
                coordinator = playbackCoordinator,
                scope = this,
                resolvePlayableSong = { gateA.await() },
                toQuickSong = { OnlineSong(it, TestUri.parse("https://music.youtube.com/watch?v=${it.id}")) },
                fetchRadioTracks = { _, _ -> emptyList() },
                isStillActiveTrack = { _, _ -> true },
                onPlayImmediate = { song, _ ->
                    playedTrackIds.add((song as OnlineSong).onlineTrack.id)
                },
                onAppendQueue = { _, _ -> },
                onScheduleInitialPrefetch = { _, _ -> },
            )
        }
        assertNotNull(firstJob)
        assertEquals(trackA.id, loadingTrackId.value)

        // Duplicate tap on the same loading song is ignored
        val duplicateJob = DiscoverViewModel.launchSingleTrackPlayback(
            scope = this,
            loadingTrackId = loadingTrackId,
            track = trackA,
            coordinator = playbackCoordinator,
        ) {
            playedTrackIds.add("duplicate_should_not_run")
        }
        assertNull(duplicateJob)
        runCurrent()

        // Tapping another song in the still-open suggestions list cancels Track A and plays Track B
        val secondJob = DiscoverViewModel.launchSingleTrackPlayback(
            scope = this,
            loadingTrackId = loadingTrackId,
            track = trackB,
            coordinator = playbackCoordinator,
        ) {
            DiscoverViewModel.executeDiscoverTrackPlayback(
                track = trackB,
                queryState = DiscoverQueryState.Search(trackB.title),
                listTracks = emptyList(),
                exclusionFilter = RecommendationExclusionFilter.EMPTY,
                coordinator = playbackCoordinator,
                scope = this,
                resolvePlayableSong = { gateB.await() },
                toQuickSong = { OnlineSong(it, TestUri.parse("https://music.youtube.com/watch?v=${it.id}")) },
                fetchRadioTracks = { _, _ -> emptyList() },
                isStillActiveTrack = { _, _ -> true },
                onPlayImmediate = { song, _ ->
                    playedTrackIds.add((song as OnlineSong).onlineTrack.id)
                },
                onAppendQueue = { _, _ -> },
                onScheduleInitialPrefetch = { _, _ -> },
            )
        }
        assertNotNull(secondJob)
        assertTrue(firstJob!!.isCancelled)
        assertEquals(trackB.id, loadingTrackId.value)

        gateB.complete(OnlineSong(trackB, TestUri.parse("https://stream.example/other.m4a")))
        gateA.complete(OnlineSong(trackA, TestUri.parse("https://stream.example/lost.m4a")))
        advanceUntilIdle()

        assertEquals(listOf(trackB.id), playedTrackIds)
        assertNull(loadingTrackId.value)
    }

    @Test
    fun suggestedSongPlayback_clearsLoadingStateWhenResolutionFails() = runTest {
        val track = OnlineTrack("vid_fail", "Broken Stream", "Artist", null, 180_000L, null)
        val loadingTrackId = MutableStateFlow<String?>(null)
        val playbackCoordinator = OnlinePlaybackJobCoordinator()
        var played = false

        val job = DiscoverViewModel.launchSingleTrackPlayback(
            scope = this,
            loadingTrackId = loadingTrackId,
            track = track,
            coordinator = playbackCoordinator,
        ) {
            DiscoverViewModel.executeDiscoverTrackPlayback(
                track = track,
                queryState = DiscoverQueryState.Search(track.title),
                listTracks = emptyList(),
                exclusionFilter = RecommendationExclusionFilter.EMPTY,
                coordinator = playbackCoordinator,
                scope = this,
                resolvePlayableSong = { throw IllegalStateException("Network failure") },
                toQuickSong = { OnlineSong(it, TestUri.parse("https://music.youtube.com/watch?v=${it.id}")) },
                fetchRadioTracks = { _, _ -> emptyList() },
                isStillActiveTrack = { _, _ -> false },
                onPlayImmediate = { _, _ -> played = true },
                onAppendQueue = { _, _ -> },
                onScheduleInitialPrefetch = { _, _ -> },
            )
        }
        assertNotNull(job)
        advanceUntilIdle()

        assertFalse(played)
        assertNull(loadingTrackId.value)
    }
}
