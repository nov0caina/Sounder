package org.nov0caina.sounder.online.ui

import android.net.TestUri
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
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.recommendation.CategoryPersonalizationBlender
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.oxycblt.musikr.Song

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

    @Test
    fun categoryPersonalizationBlender_blends7030RespectsAnchorsArtistCapAndChristianBoundary() {
        val canonicalTracks = (1..10).map { i ->
            OnlineTrack("cat_$i", "Canonical $i", "Canonical Artist $i", "Album", 200_000L, "https://img/c$i.jpg", artistId = "UC_c$i")
        }
        val canonicalArtists = (1..10).map { i ->
            OnlineArtistSummary("UC_c$i", "Canonical Artist $i", "https://img/ca$i.jpg", "${10 - i}M monthly audience")
        }
        val canonical = OnlineSearchResult(artists = canonicalArtists, tracks = canonicalTracks)

        // User tracks include 3 by "InGenre Artist" (should cap at 2), 1 excluded, 1 secular blocked
        val excludedTrack = OnlineTrack("pers_ex", "Hidden User Track", "InGenre Artist", "Alb", 190_000L, "https://img/pe.jpg")
        val personalTracks = listOf(
            OnlineTrack("pers_1", "Personal Rock 1", "InGenre Artist", "Alb", 210_000L, "https://img/p1.jpg"),
            OnlineTrack("pers_2", "Personal Rock 2", "InGenre Artist", "Alb", 210_000L, "https://img/p2.jpg"),
            OnlineTrack("pers_3", "Personal Rock 3 OverCap", "InGenre Artist", "Alb", 210_000L, "https://img/p3.jpg"),
            OnlineTrack("pers_4", "Personal Rock 4", "Second Seed Band", "Alb", 210_000L, "https://img/p4.jpg"),
            OnlineTrack("pers_5", "Personal Rock 5", "Third Seed Band", "Alb", 210_000L, "https://img/p5.jpg"),
            excludedTrack,
        )
        val personalArtists = listOf(
            OnlineArtistSummary("UC_p1", "Related Rock Peer", "https://img/rp.jpg", "900K monthly audience"),
            OnlineArtistSummary("UC_p2", "Another Rock Peer", "https://img/ap.jpg", "700K monthly audience"),
        )
        val filter = RecommendationExclusionFilter(
            listOf(ExcludedRecommendationEntity.fromTrack(excludedTrack))
        )

        val blended = CategoryPersonalizationBlender.blendCategoryResults(
            canonical = canonical,
            personalTracks = personalTracks,
            personalArtists = personalArtists,
            isChristianCategory = false,
            exclusionFilter = filter,
        )

        // Top 2 canonical anchors stay in position
        assertEquals(listOf("cat_1", "cat_2"), blended.tracks.take(2).map { it.id })
        assertEquals(listOf("UC_c1", "UC_c2"), blended.artists.take(2).map { it.id })
        assertFalse(blended.tracks.any { it.id == "pers_ex" })
        assertFalse("Personal track per artist must cap at 2", blended.tracks.any { it.id == "pers_3" })
        val personalCount = blended.tracks.count { it.id.startsWith("pers_") }
        val share = personalCount.toDouble() / blended.tracks.size.toDouble()
        assertTrue("Expected <=30% personal share (was $share, $personalCount/${blended.tracks.size})", share in 0.15..0.32)

        // Christian boundary must block secular artists even if they were in personal pools
        val christianBlended = CategoryPersonalizationBlender.blendCategoryResults(
            canonical = canonical,
            personalTracks = listOf(
                OnlineTrack("sec_1", "Secular Song", "Kanye West", "Alb", 200_000L, null),
                OnlineTrack("chr_1", "Worship Song", "Miel San Marcos", "Alb", 200_000L, null),
            ),
            personalArtists = listOf(
                OnlineArtistSummary("UC_drake", "Drake", "https://img/dr.jpg"),
                OnlineArtistSummary("UC_miel", "Miel San Marcos", "https://img/mi.jpg"),
            ),
            isChristianCategory = true,
        )
        assertFalse(christianBlended.tracks.any { it.artist == "Kanye West" })
        assertFalse(christianBlended.artists.any { it.name == "Drake" })
        assertTrue(christianBlended.tracks.any { it.id == "chr_1" })

        // Genre compatibility guard rejects off-genre favorite (Hip-Hop) during Metal exploration
        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = listOf(
                PlaybackRecord(trackId = "r1", title = "Rap Song", artist = "HipHop Star", genre = "Hip-Hop", durationMs = 200_000L, playedMs = 200_000L, timestamp = 1_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "r2", title = "Rap Song 2", artist = "HipHop Star", genre = "Hip-Hop", durationMs = 200_000L, playedMs = 200_000L, timestamp = 2_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "r3", title = "Metal Song", artist = "Gojira", genre = "Metal", durationMs = 240_000L, playedMs = 240_000L, timestamp = 1_500L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "r4", title = "Metal Song 2", artist = "Gojira", genre = "Metal", durationMs = 240_000L, playedMs = 240_000L, timestamp = 2_500L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
            ),
            insightsEnabled = true,
            nowMs = 3_000L,
        )
        val metalSeeds = CategoryPersonalizationBlender.selectCompatibleSeeds(
            snapshot = snapshot,
            categoryTitle = "Metal",
            categoryApiQuery = "Metal artists",
            canonicalResult = canonical,
        )
        assertEquals(listOf("Gojira"), metalSeeds.map { it.displayName })
    }

    @Test
    fun executeDiscoverTrackPlayback_launchesRadioInSearchAndListQueueInCategory() = runTest {
        fun track(id: String, artist: String = "Muse") =
            OnlineTrack(id, "Title $id", artist, "Origin", 210_000L, "https://img/$id.jpg", isStudioTrack = true)

        fun song(t: OnlineTrack): Song = OnlineSong(t, TestUri.parse("https://stream/${t.id}"))

        val coordinator = OnlinePlaybackJobCoordinator()
        val clicked = track("seed1111111", "Muse")
        val searchList = listOf(clicked, track("other_in_search", "Different Artist"))
        val radioTracks = listOf(track("rad_1", "Radiohead"), track("rad_2", "Royal Blood"))

        var playedImmediate: Pair<Song, List<Song>>? = null
        var appendedSongs: List<Song>? = null
        var fetchedRadioCalls = 0
        var initialPrefetchCalls = 0

        assertTrue(DiscoverViewModel.shouldUseContextualRadioQueue(DiscoverQueryState.Search("Muse")))
        assertFalse(DiscoverViewModel.shouldUseContextualRadioQueue(DiscoverQueryState.Category("Rock", "Rock artists")))

        // 1. Manual search click plays only target immediately and enriches via RDAMVM radio asynchronously
        DiscoverViewModel.executeDiscoverTrackPlayback(
            track = clicked,
            queryState = DiscoverQueryState.Search("Muse"),
            listTracks = searchList,
            exclusionFilter = RecommendationExclusionFilter.EMPTY,
            coordinator = coordinator,
            scope = this,
            resolvePlayableSong = { song(it) },
            toQuickSong = { song(it) },
            fetchRadioTracks = { _, _ ->
                fetchedRadioCalls++
                radioTracks
            },
            isStillActiveTrack = { id, _ -> id == clicked.id },
            onPlayImmediate = { s, q -> playedImmediate = s to q },
            onAppendQueue = { songs, _ -> appendedSongs = songs },
            onScheduleInitialPrefetch = { _, _ -> initialPrefetchCalls++ },
        )
        advanceUntilIdle()
        assertEquals(1, fetchedRadioCalls)
        assertEquals(1, playedImmediate!!.second.size)
        assertEquals("Title seed1111111", playedImmediate!!.first.name.toString().substringAfter("'").let { playedImmediate!!.first.name.toString() }.let { (playedImmediate!!.first as OnlineSong).onlineTrack.title })
        assertEquals(listOf("rad_1", "rad_2"), appendedSongs?.map { (it as OnlineSong).onlineTrack.id })
        assertEquals(0, initialPrefetchCalls)

        // 2. Category exploration click plays the curated category list directly without spawning search radio
        fetchedRadioCalls = 0
        appendedSongs = null
        playedImmediate = null
        DiscoverViewModel.executeDiscoverTrackPlayback(
            track = clicked,
            queryState = DiscoverQueryState.Category("Rock", "Rock artists"),
            listTracks = searchList,
            exclusionFilter = RecommendationExclusionFilter.EMPTY,
            coordinator = coordinator,
            scope = this,
            resolvePlayableSong = { song(it) },
            toQuickSong = { song(it) },
            fetchRadioTracks = { _, _ ->
                fetchedRadioCalls++
                radioTracks
            },
            isStillActiveTrack = { _, _ -> true },
            onPlayImmediate = { s, q -> playedImmediate = s to q },
            onAppendQueue = { songs, _ -> appendedSongs = songs },
            onScheduleInitialPrefetch = { _, _ -> initialPrefetchCalls++ },
        )
        advanceUntilIdle()
        assertEquals(0, fetchedRadioCalls)
        assertEquals(listOf("seed1111111", "other_in_search"), playedImmediate!!.second.map { (it as OnlineSong).onlineTrack.id })
        assertEquals(1, initialPrefetchCalls)
    }

    @Test
    fun selectCompatibleSeeds_matchesStreamingArtistsWithoutId3GenreViaAnchorRosterAndGraphOverlap() {
        val canonical = OnlineSearchResult(
            artists = listOf(
                OnlineArtistSummary("UC_kl", "Kendrick Lamar", "https://img/kl.jpg", "65M monthly audience"),
                OnlineArtistSummary("UC_dre", "Dr. Dre", "https://img/dre.jpg", "30M monthly audience"),
            ),
            tracks = listOf(
                OnlineTrack("t1", "HUMBLE.", "Kendrick Lamar", "DAMN.", 177_000L, "https://img/kl.jpg"),
            ),
        )

        // Streaming playback records have genre = null
        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = listOf(
                PlaybackRecord(trackId = "s_2pac", title = "All Eyez On Me", artist = "2Pac", genre = null, durationMs = 307_000L, playedMs = 300_000L, timestamp = 5_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "s_2pac2", title = "California Love", artist = "2Pac", genre = null, durationMs = 284_000L, playedMs = 280_000L, timestamp = 6_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "s_2pac", title = "All Eyez On Me", artist = "2Pac", genre = null, durationMs = 307_000L, playedMs = 300_000L, timestamp = 6_500L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "s_ug", title = "Deep Bars", artist = "Custom Rapper", genre = null, durationMs = 200_000L, playedMs = 190_000L, timestamp = 3_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
                PlaybackRecord(trackId = "s_ug2", title = "Night Rhyme", artist = "Custom Rapper", genre = null, durationMs = 200_000L, playedMs = 190_000L, timestamp = 4_000L, timeOfDay = PlaybackRecord.TIME_MORNING, dayOfWeek = 2, sourceType = PlaybackRecord.SOURCE_STREAM),
            ),
            insightsEnabled = true,
            nowMs = 7_000L,
        )

        // 1. 2Pac matches Hip-Hop & Rap immediately via canonical anchor roster despite null genre & missing from sparse canonical list
        val matchedViaAnchors = CategoryPersonalizationBlender.selectCompatibleSeeds(
            snapshot = snapshot,
            categoryTitle = "Hip-Hop & Rap",
            categoryApiQuery = "Hip Hop artists",
            canonicalResult = canonical,
            relatedArtistNormsBySeedNorm = mapOf(
                "customrapper" to setOf("kendricklamar", "drdre"),
            ),
        )
        assertEquals(listOf("2Pac", "Custom Rapper"), matchedViaAnchors.map { it.displayName })

        // 2. Both Hip-Hop artists MUST be rejected when exploring Classical or Christian & Worship
        val classicalSeeds = CategoryPersonalizationBlender.selectCompatibleSeeds(
            snapshot = snapshot,
            categoryTitle = "Classical",
            categoryApiQuery = "Classical music composers",
            canonicalResult = OnlineSearchResult(artists = listOf(OnlineArtistSummary("UC_lv", "Beethoven", "https://img/b.jpg"))),
        )
        assertTrue(classicalSeeds.isEmpty())

        val christianSeeds = CategoryPersonalizationBlender.selectCompatibleSeeds(
            snapshot = snapshot,
            categoryTitle = "Christian & Worship",
            categoryApiQuery = "Christian worship artists",
            canonicalResult = OnlineSearchResult(artists = listOf(OnlineArtistSummary("UC_mw", "Marcos Witt", "https://img/mw.jpg"))),
            relatedArtistNormsBySeedNorm = mapOf("customrapper" to setOf("kendricklamar", "drdre")),
        )
        assertTrue(christianSeeds.isEmpty())
    }

    @Test
    fun computeArtistPresentationSlice_hidesHeroAndUsesGridInCategoryWhilePreservingManualSearch() {
        val artists = (1..12).map { i ->
            OnlineArtistSummary("UC_$i", "Artist $i", "https://img/a$i.jpg", "${20 - i}M monthly audience")
        } + OnlineArtistSummary("UC_no_avatar", "No Avatar", null, null)

        // 1. Category / Mood: NO singular hero, 9-artist 3-col grid in All tab, Show more button shown,
        //    and Artists tab grid starts at index 0
        val categorySlice = DiscoverViewModel.computeArtistPresentationSlice(
            queryState = DiscoverQueryState.Category("Hip-Hop & Rap", "Hip Hop artists"),
            artists = artists,
            categoryAllGridCap = 9,
        )
        assertFalse(categorySlice.showTopResultHero)
        assertEquals(null, categorySlice.topHeroArtist)
        assertTrue(categorySlice.allTabUsesGrid)
        assertEquals((1..9).map { "UC_$it" }, categorySlice.allTabArtists.map { it.id })
        assertTrue(categorySlice.showAllTabMoreArtistsButton)
        assertEquals((1..12).map { "UC_$it" }, categorySlice.artistsTabGridArtists.map { it.id })

        // 2. Manual text search: Top Result hero visible, All tab uses horizontal carousel,
        //    Artists tab grid drops index 0 hero
        val searchSlice = DiscoverViewModel.computeArtistPresentationSlice(
            queryState = DiscoverQueryState.Search("Metallica"),
            artists = artists,
            categoryAllGridCap = 9,
        )
        assertTrue(searchSlice.showTopResultHero)
        assertEquals("UC_1", searchSlice.topHeroArtist?.id)
        assertFalse(searchSlice.allTabUsesGrid)
        assertFalse(searchSlice.showAllTabMoreArtistsButton)
        assertEquals((1..12).map { "UC_$it" }, searchSlice.allTabArtists.map { it.id })
        assertEquals((2..12).map { "UC_$it" }, searchSlice.artistsTabGridArtists.map { it.id })
    }

    @Test
    fun frozenCategoryOverlay_appliesLiveManualExclusionsImmediatelyWithoutRecomputation() {
        val canonical = OnlineSearchResult(
            artists = (1..6).map { i ->
                OnlineArtistSummary("UC_c$i", "Canonical $i", "https://img/c$i.jpg", "${10 - i}M monthly audience")
            },
            tracks = (1..6).map { i ->
                OnlineTrack("t_c$i", "Canon Song $i", "Canonical $i", "Alb", 200_000L, "https://img/tc$i.jpg", artistId = "UC_c$i")
            },
        )
        val frozenPersonalArtists = listOf(
            OnlineArtistSummary("UC_p1", "Personal Artist", "https://img/p1.jpg", "5M monthly audience")
        )
        val frozenPersonalTracks = listOf(
            OnlineTrack("t_p1", "Personal Song", "Personal Artist", "Alb", 195_000L, "https://img/tp1.jpg", artistId = "UC_p1")
        )

        val beforeExclusion = CategoryPersonalizationBlender.blendCategoryResults(
            canonical = canonical,
            personalTracks = frozenPersonalTracks,
            personalArtists = frozenPersonalArtists,
            isChristianCategory = false,
            categoryApiQuery = "Rock artists",
            exclusionFilter = RecommendationExclusionFilter.EMPTY,
        )
        assertTrue(beforeExclusion.artists.any { it.id == "UC_p1" })
        assertTrue(beforeExclusion.tracks.any { it.id == "t_p1" })

        val updatedFilter = RecommendationExclusionFilter(
            listOf(ExcludedRecommendationEntity.fromArtist(frozenPersonalArtists.first()))
        )
        val afterExclusion = CategoryPersonalizationBlender.blendCategoryResults(
            canonical = canonical,
            personalTracks = frozenPersonalTracks,
            personalArtists = frozenPersonalArtists,
            isChristianCategory = false,
            categoryApiQuery = "Rock artists",
            exclusionFilter = updatedFilter,
        )
        assertFalse(afterExclusion.artists.any { it.id == "UC_p1" })
        assertFalse(afterExclusion.tracks.any { it.id == "t_p1" })
        assertEquals((1..6).map { "UC_c$it" }, afterExclusion.artists.map { it.id })
    }
}
