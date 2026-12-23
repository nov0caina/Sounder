package org.nov0caina.sounder.online.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelLoadingTest {

    private class FakeRepo : OnlineMusicRepository {
        var categoryStarted = false
        override val searchResults: StateFlow<List<OnlineTrack>> = MutableStateFlow(emptyList())
        override val categorizedResults: StateFlow<OnlineSearchResult> = MutableStateFlow(OnlineSearchResult())
        override val recentArtists: Flow<List<RecentArtist>> = emptyFlow()
        override val isSearching: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun search(query: String): List<OnlineTrack> = emptyList()
        override suspend fun searchCategorized(query: String): OnlineSearchResult = OnlineSearchResult()
        override suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult =
            searchCategorized(query, isCategory, forceRefresh = false)
        override suspend fun searchCategorized(query: String, isCategory: Boolean, forceRefresh: Boolean): OnlineSearchResult {
            categoryStarted = isCategory
            return OnlineSearchResult()
        }
        override suspend fun queryCategorized(query: String): OnlineSearchResult = OnlineSearchResult()
        override suspend fun recordRecentArtist(artist: RecentArtist) {}
        override suspend fun browseArtist(browseId: String): OnlineArtistDetail = OnlineArtistDetail(browseId, "", null, null)
        override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail = OnlineAlbumDetail(browseId, "", "", null, null)
        override suspend fun getHomeFeed(forceRefresh: Boolean): HomeFeedData = HomeFeedData()
        override suspend fun getHomeFeed(category: String?, forceRefresh: Boolean): HomeFeedData = HomeFeedData()
        override suspend fun resolveStreamInfo(trackId: String, quality: AudioQuality, title: String?, artist: String?): StreamInfo? = null
        override suspend fun resolveStreamInfo(trackId: String, title: String?, artist: String?): StreamInfo? = null
        override suspend fun resolveStreamUrl(trackId: String, quality: AudioQuality, title: String?, artist: String?): String? = null
        override suspend fun resolveStreamUrl(trackId: String, title: String?, artist: String?): String? = null
        override fun getCachedTrack(trackId: String): OnlineTrack? = null
        override fun cacheTrack(track: OnlineTrack) {}
    }

    @Test
    fun categoryOverlayGateHoldsSearchingTrueUntilOverlayFinishesWithinBudget() = runTest {
        val repoSearching = MutableStateFlow(false)
        val gate = DiscoverCategoryOverlayGate(timeoutMs = DiscoverViewModel.CATEGORY_OVERLAY_TIMEOUT_MS)
        val combinedSearching = combine(repoSearching, gate.isAwaitingOverlay) { r, o -> r || o }

        val emittedStates = mutableListOf<Boolean>()
        val collectJob = launch {
            combinedSearching.collect { emittedStates.add(it) }
        }
        runCurrent()
        assertFalse(emittedStates.last())

        // Simulate category selected with affinity signals: gate raises wait before repo finishes
        gate.beginCategoryWait(hasAffinitySignals = true)
        repoSearching.value = true
        runCurrent()
        assertTrue(gate.isAwaitingOverlay.value)

        // Repo finishes single-shot fetch; combined gate must remain true until overlay finishes
        repoSearching.value = false
        val overlayResult = gate.resolveWithinBudget(
            hasCanonicalResults = true,
            repoSearching = false,
        ) {
            delay(300)
            "rock|rock" to OnlineSearchResult(
                artists = listOf(OnlineArtistSummary("UC_1", "Queen", "https://art/q.jpg", "40M"))
            )
        }

        assertEquals("Queen", overlayResult?.second?.artists?.first()?.name)
        assertFalse(gate.isAwaitingOverlay.value)
        collectJob.cancel()
    }

    @Test
    fun categoryOverlayGateEnforces1200msTimeoutAndReleasesWithoutBlocking() = runTest {
        val gate = DiscoverCategoryOverlayGate(timeoutMs = 1200L)
        gate.beginCategoryWait(hasAffinitySignals = true)

        var resolved: Pair<String, OnlineSearchResult>? = Pair("placeholder", OnlineSearchResult())
        val job = launch {
            resolved = gate.resolveWithinBudget(
                hasCanonicalResults = true,
                repoSearching = false,
            ) {
                delay(5000)
                "k" to OnlineSearchResult()
            }
        }

        runCurrent()
        assertTrue(gate.isAwaitingOverlay.value)

        advanceTimeBy(1250)
        job.join()

        assertNull(resolved)
        assertFalse(gate.isAwaitingOverlay.value)
    }

    @Test
    fun coordinatorInvokesCategoryCallbackAndClearsGateOnManualSearchOrClear() = runTest {
        val repo = FakeRepo()
        val gate = DiscoverCategoryOverlayGate(timeoutMs = 1200L)
        var categoryStartedCount = 0
        val coordinator = DiscoverQueryCoordinator(
            repository = repo,
            onCategoryStarted = { _, _ ->
                categoryStartedCount++
                gate.beginCategoryWait(hasAffinitySignals = true)
            },
            onSearchOrClear = {
                gate.clearWait()
            },
        )

        coordinator.selectCategory(this, "Rock", "Rock artists")
        runCurrent()
        assertEquals(1, categoryStartedCount)
        assertTrue(gate.isAwaitingOverlay.value)

        coordinator.search(this, "Metallica")
        runCurrent()
        assertFalse(gate.isAwaitingOverlay.value)

        coordinator.selectCategory(this, "Pop", "Pop artists")
        runCurrent()
        assertTrue(gate.isAwaitingOverlay.value)

        coordinator.clearSearch(this)
        runCurrent()
        assertFalse(gate.isAwaitingOverlay.value)
        assertEquals(0L, coordinator.categorySessionId.value)
    }

    @Test
    fun overlayCommitsStrictlyBeforeGateReleasesToPreventUnblendedFlash() = runTest {
        val gate = DiscoverCategoryOverlayGate(timeoutMs = 1200L)
        val events = mutableListOf<String>()
        var committedOverlay: String? = null

        val observeJob = launch {
            gate.isAwaitingOverlay.collect { awaiting ->
                events.add("awaiting=$awaiting|overlay=$committedOverlay")
            }
        }
        runCurrent()

        gate.beginCategoryWait(hasAffinitySignals = true)
        runCurrent()

        gate.resolveWithinBudget(
            hasCanonicalResults = true,
            repoSearching = false,
            onCommit = { resolved ->
                committedOverlay = resolved
                events.add("commit=$resolved|awaiting=${gate.isAwaitingOverlay.value}")
            },
        ) {
            delay(150)
            "rock|rock"
        }
        runCurrent()

        val commitIdx = events.indexOfFirst { it.startsWith("commit=rock|rock") }
        val releaseIdx = events.indexOfLast { it.startsWith("awaiting=false|") }
        assertTrue("Expected commit event to be recorded: $events", commitIdx >= 0)
        assertTrue("Expected gate release event to be recorded: $events", releaseIdx > commitIdx)
        assertTrue(
            "Overlay must be committed while awaiting is still true: ${events[commitIdx]}",
            events[commitIdx].endsWith("awaiting=true")
        )
        assertEquals("awaiting=false|overlay=rock|rock", events[releaseIdx])
        observeJob.cancel()
    }

    @Test
    fun categoryOverlaySessionFreezesAcrossAffinityUpdatesAndRecomputesOnlyOnRefreshOrReentry() = runTest {
        val gate = DiscoverCategoryOverlayGate(timeoutMs = 1200L)
        val canonical = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_1", "Queen", "https://art/q.jpg", "40M")),
            tracks = listOf(OnlineTrack("t1", "Bohemian Rhapsody", "Queen", "A Night at the Opera", 354_000L, "https://art/t1.jpg")),
        )
        var currentAffinityVersion = "v1"
        var computeCalls = 0
        var committedOverlay: Pair<String, OnlineSearchResult>? = null

        val controller = DiscoverCategoryOverlaySessionController<Pair<String, OnlineSearchResult>>(
            overlayGate = gate,
            insightsEnabledProvider = { true },
            onCommitOverlay = { committedOverlay = it },
        )

        val category = DiscoverQueryState.Category("Rock", "Rock artists")

        // 1. Initial category load: while repoSearching=true, controller waits without resolving
        gate.beginCategoryWait(hasAffinitySignals = true)
        controller.handleTrigger(canonical, repoSearching = true, queryState = category, sessionId = 1L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult()
        }
        assertEquals(0, computeCalls)
        assertTrue(gate.isAwaitingOverlay.value)

        // 2. Repo completes: resolves once for session 1 and freezes
        controller.handleTrigger(canonical, repoSearching = false, queryState = category, sessionId = 1L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult(
                artists = listOf(OnlineArtistSummary("UC_p1", "Affinity $currentAffinityVersion", "https://art/p1.jpg", "5M"))
            )
        }
        assertEquals(1, computeCalls)
        assertFalse(gate.isAwaitingOverlay.value)
        assertEquals("Affinity v1", committedOverlay?.second?.artists?.first()?.name)

        // 3. Background affinity changes (e.g. 30s playback record): same session must NOT recompute or mutate overlay
        currentAffinityVersion = "v2"
        controller.handleTrigger(canonical, repoSearching = false, queryState = category, sessionId = 1L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult(
                artists = listOf(OnlineArtistSummary("UC_p2", "Affinity $currentAffinityVersion", "https://art/p2.jpg", "6M"))
            )
        }
        assertEquals(1, computeCalls)
        assertEquals("Affinity v1", committedOverlay?.second?.artists?.first()?.name)

        // 4. Pull-to-refresh bumps session to 2: while repoSearching=true, keeps old overlay untouched
        gate.beginCategoryWait(hasAffinitySignals = true)
        controller.handleTrigger(canonical, repoSearching = true, queryState = category, sessionId = 2L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult()
        }
        assertEquals(1, computeCalls)
        assertEquals("Affinity v1", committedOverlay?.second?.artists?.first()?.name)
        assertTrue(gate.isAwaitingOverlay.value)

        // Repo finishes pull-to-refresh: recomputes fresh overlay with latest affinity v2
        controller.handleTrigger(canonical, repoSearching = false, queryState = category, sessionId = 2L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult(
                artists = listOf(OnlineArtistSummary("UC_p2", "Affinity $currentAffinityVersion", "https://art/p2.jpg", "6M"))
            )
        }
        assertEquals(2, computeCalls)
        assertFalse(gate.isAwaitingOverlay.value)
        assertEquals("Affinity v2", committedOverlay?.second?.artists?.first()?.name)

        // 5. Exit category and re-enter (new session 3): recomputes again with v3
        controller.handleTrigger(OnlineSearchResult(), repoSearching = false, queryState = DiscoverQueryState.Idle, sessionId = 0L) { _, _ ->
            computeCalls++
            null
        }
        assertNull(committedOverlay)
        currentAffinityVersion = "v3"
        gate.beginCategoryWait(hasAffinitySignals = true)
        controller.handleTrigger(canonical, repoSearching = false, queryState = category, sessionId = 3L) { _, _ ->
            computeCalls++
            "rock|rock" to OnlineSearchResult(
                artists = listOf(OnlineArtistSummary("UC_p3", "Affinity $currentAffinityVersion", "https://art/p3.jpg", "7M"))
            )
        }
        assertEquals(3, computeCalls)
        assertFalse(gate.isAwaitingOverlay.value)
        assertEquals("Affinity v3", committedOverlay?.second?.artists?.first()?.name)
    }

    @Test
    fun queryCoordinatorIncrementsCategorySessionOnEntryRefreshAndReentry() = runTest {
        val repo = FakeRepo()
        val coordinator = DiscoverQueryCoordinator(repository = repo)

        assertEquals(0L, coordinator.categorySessionId.value)

        coordinator.selectCategory(this, "Rock", "Rock artists")
        val s1 = coordinator.categorySessionId.value
        assertTrue(s1 > 0L)

        // Pull-to-refresh increments session ID
        coordinator.retryActiveQuery(this, forceRefresh = true)
        val s2 = coordinator.categorySessionId.value
        assertTrue(s2 > s1)

        // Clearing resets active session to 0; re-entering produces a brand new monotonic ID > s2
        coordinator.clearSearch(this)
        assertEquals(0L, coordinator.categorySessionId.value)

        coordinator.selectCategory(this, "Rock", "Rock artists")
        val s3 = coordinator.categorySessionId.value
        assertTrue(s3 > s2)

        // Manual search clears category session to 0
        coordinator.search(this, "Metallica")
        assertEquals(0L, coordinator.categorySessionId.value)
    }
}
