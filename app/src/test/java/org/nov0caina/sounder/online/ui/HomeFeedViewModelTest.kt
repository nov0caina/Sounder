package org.nov0caina.sounder.online.ui

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.nov0caina.sounder.online.cache.HomeFeedSnapshot
import org.nov0caina.sounder.online.cache.HomeFeedSnapshotCache
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

@OptIn(ExperimentalCoroutinesApi::class)
class HomeFeedViewModelTest {

    private lateinit var tempDir: File
    private lateinit var snapshotCache: HomeFeedSnapshotCache

    @Before
    fun setUp() {
        tempDir = createTempDirectory("home_vm_gate_test").toFile()
        snapshotCache = HomeFeedSnapshotCache(
            cacheFile = File(tempDir, HomeFeedSnapshotCache.FILE_NAME),
            ttlMs = 60_000L,
        )
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun track(id: String, title: String, artist: String) = OnlineTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        durationMs = 200_000L,
        artworkUrl = "https://img/$id.jpg",
    )

    private fun sampleFeed(tag: String) = HomeFeedData(
        trendingTracks = listOf(track("tr_$tag", "Trending $tag", "Generic Country Artist")),
        trendingAlbums = listOf(OnlineAlbumSummary("alb_$tag", "Trend Album", "2026", "https://img/a.jpg", "Generic", "UC_g")),
        popularArtists = listOf(OnlineArtistSummary("art_$tag", "Popular $tag", "https://img/p.jpg", "1M")),
        quickPicks = listOf(track("qp_$tag", "Catalog Pick", "Generic")),
    )

    private fun samplePersonal(artist: String = "Radiohead") = HomePersonalizationPayload(
        seedKey = "key_$artist",
        becauseYouListenArtist = artist,
        becauseYouListenTracks = listOf(track("p1", "Paranoid Android", artist)),
        multiSeedDiscoveryTracks = listOf(track("p2", "Everything In Its Right Place", artist)),
        favoriteArtistTracks = listOf(track("p3", "Karma Police", artist)),
        heroTimeRadioTracks = listOf(track("p4", "Teardrop", "Massive Attack")),
        artistRecommendedAlbums = listOf(OnlineAlbumSummary("MPREb_ok", "OK Computer", "1997", "https://img/ok.jpg", artist, "UC_rh")),
        recommendedPopularArtists = listOf(OnlineArtistSummary("UC_ma", "Massive Attack", "https://img/ma.jpg", "9M")),
    )

    @Test
    fun warmCacheHitHydratesPersonalizedStateImmediatelyWithoutNetworkCalls() = runTest {
        val nowMs = 1_000_000L
        snapshotCache.write(
            HomeFeedSnapshot(
                savedAtMs = nowMs - 10_000L,
                locale = "es-MX",
                becauseYouListenArtist = "Tame Impala",
                becauseYouListenTracks = listOf(track("c1", "Let It Happen", "Tame Impala")),
                multiSeedDiscoveryTracks = listOf(track("c2", "Breathe Deeper", "Tame Impala")),
                favoriteArtistTracks = emptyList(),
                heroTimeRadioTracks = listOf(track("c3", "Veridis Quo", "Daft Punk")),
                artistRecommendedAlbums = emptyList(),
                recommendedPopularArtists = emptyList(),
                feedData = sampleFeed("warm"),
            )
        )

        var networkCalled = false
        var hydrated: HomeFeedSnapshot? = null
        var atomicResolved = false
        val awaitingHistory = mutableListOf<Boolean>()

        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 4500L,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )

        coordinator.executeStartupLoad(
            hasExistingData = false,
            force = false,
            insightsEnabled = true,
            hasLocalSignals = true,
            readFreshSnapshot = { snapshotCache.readFresh(nowMs = nowMs, expectedLocale = "es-MX") },
            fetchCatalogFeed = {
                networkCalled = true
                sampleFeed("net")
            },
            fetchPersonalization = {
                networkCalled = true
                samplePersonal()
            },
            writeSnapshot = { snapshotCache.write(it) },
            onAwaitingPersonalizationChanged = { awaitingHistory.add(it) },
            onHydratedFromSnapshot = { hydrated = it },
            onResolvedAtomic = { _, _ -> atomicResolved = true },
        )

        assertFalse(networkCalled)
        assertFalse(atomicResolved)
        assertNotNull(hydrated)
        assertEquals("Tame Impala", hydrated?.becauseYouListenArtist)
        assertEquals(listOf(false), awaitingHistory)
    }

    @Test
    fun coldStartWithHistoryHoldsSkeletonUntilBothCatalogAndPersonalizationResolveAndWritesCache() = runTest {
        val nowMs = 2_000_000L
        val catalogGate = CompletableDeferred<Unit>()
        val personalGate = CompletableDeferred<Unit>()
        val awaitingFlag = AtomicBoolean(false)
        var resolvedPersonal: HomePersonalizationPayload? = null
        var resolvedFeed: HomeFeedData? = null

        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 4500L,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )

        val job = launch {
            coordinator.executeStartupLoad(
                hasExistingData = false,
                force = false,
                insightsEnabled = true,
                hasLocalSignals = true,
                readFreshSnapshot = { null },
                fetchCatalogFeed = {
                    catalogGate.await()
                    sampleFeed("cold")
                },
                fetchPersonalization = {
                    personalGate.await()
                    samplePersonal("Deftones")
                },
                writeSnapshot = { snapshotCache.write(it) },
                onAwaitingPersonalizationChanged = { awaitingFlag.set(it) },
                onHydratedFromSnapshot = {},
                onResolvedAtomic = { feed, personal ->
                    // Even after catalog finished earlier, UI must not reveal before personalization
                    assertTrue(awaitingFlag.get())
                    resolvedFeed = feed
                    resolvedPersonal = personal
                },
            )
        }

        runCurrent()
        assertTrue(awaitingFlag.get())

        // Catalog finishes first: personalization gate must remain true so generic feed never flashes
        catalogGate.complete(Unit)
        runCurrent()
        assertTrue(awaitingFlag.get())
        assertNull(resolvedFeed)

        // Personalization finishes: both publish atomically, gate releases, and snapshot is persisted
        personalGate.complete(Unit)
        job.join()

        assertFalse(awaitingFlag.get())
        assertNotNull(resolvedFeed)
        assertEquals("Deftones", resolvedPersonal?.becauseYouListenArtist)

        val written = snapshotCache.readFresh(nowMs = nowMs + 1000L, expectedLocale = "es-MX")
        assertNotNull(written)
        assertEquals("Deftones", written?.becauseYouListenArtist)
    }

    @Test
    fun slowPersonalizationHitsTimeoutGracefullyAndReleasesGateWithCatalogFallback() = runTest {
        val awaitingFlag = AtomicBoolean(false)
        var resolvedFeed: HomeFeedData? = null
        var resolvedPersonal: HomePersonalizationPayload? = null

        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 1500L,
            nowProvider = { 3_000_000L },
            localeProvider = { "en-US" },
        )

        val job = launch {
            coordinator.executeStartupLoad(
                hasExistingData = false,
                force = false,
                insightsEnabled = true,
                hasLocalSignals = true,
                readFreshSnapshot = { null },
                fetchCatalogFeed = {
                    delay(100)
                    sampleFeed("fallback")
                },
                fetchPersonalization = {
                    delay(20_000)
                    samplePersonal("NeverReached")
                },
                writeSnapshot = { snapshotCache.write(it) },
                onAwaitingPersonalizationChanged = { awaitingFlag.set(it) },
                onHydratedFromSnapshot = {},
                onResolvedAtomic = { feed, personal ->
                    resolvedFeed = feed
                    resolvedPersonal = personal
                },
            )
        }

        advanceTimeBy(1600)
        job.join()

        assertFalse(awaitingFlag.get())
        assertNotNull(resolvedFeed)
        assertNull(resolvedPersonal)
        assertNull(snapshotCache.readFresh(nowMs = 3_000_000L, expectedLocale = "en-US"))
    }

    @Test
    fun defaultCoordinatorTimeoutIs1500ms() {
        assertEquals(1500L, HomeStartupGateCoordinator().timeoutMs)
    }

    @Test
    fun coldStartInitialConnectivityEmissionDoesNotBypassInFlightSnapshotLoad() {
        assertEquals(
            HomeConnectivityAction.NO_OP,
            HomeConnectivityReloadPolicy.decideAction(
                isFirstEmission = true,
                connected = true,
                wasOffline = false,
                hasExistingData = false,
                isLoadFeedActive = true,
            ),
        )
        assertEquals(
            HomeConnectivityAction.RELOAD_ON_RECONNECT,
            HomeConnectivityReloadPolicy.decideAction(
                isFirstEmission = false,
                connected = true,
                wasOffline = true,
                hasExistingData = false,
                isLoadFeedActive = false,
            ),
        )
        assertEquals(
            HomeConnectivityAction.LOAD_SOFT,
            HomeConnectivityReloadPolicy.decideAction(
                isFirstEmission = false,
                connected = true,
                wasOffline = false,
                hasExistingData = false,
                isLoadFeedActive = false,
            ),
        )
    }

    @Test
    fun softStaleSnapshotHydratesImmediatelyAndTriggersBackgroundSwrRefresh() = runTest {
        val nowMs = 10_000_000L
        val softRefreshAgeMs = 60L * 60L * 1000L
        val agedCache = HomeFeedSnapshotCache(
            cacheFile = File(tempDir, "swr_snapshot.json"),
            ttlMs = HomeFeedSnapshotCache.DEFAULT_TTL_MS,
        )
        agedCache.write(
            HomeFeedSnapshot(
                savedAtMs = nowMs - softRefreshAgeMs - 5_000L,
                locale = "es-MX",
                becauseYouListenArtist = "Aged Seed",
                becauseYouListenTracks = listOf(track("s1", "Aged Song", "Aged Seed")),
                multiSeedDiscoveryTracks = emptyList(),
                favoriteArtistTracks = emptyList(),
                heroTimeRadioTracks = emptyList(),
                artistRecommendedAlbums = emptyList(),
                recommendedPopularArtists = emptyList(),
                feedData = sampleFeed("swr"),
            )
        )

        var hydratedArtist: String? = null
        var swrTriggered = false
        var foregroundFetchCalled = false
        val coordinator = HomeStartupGateCoordinator(
            softRefreshAgeMs = softRefreshAgeMs,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )

        coordinator.executeStartupLoad(
            hasExistingData = false,
            force = false,
            insightsEnabled = true,
            hasLocalSignals = true,
            readFreshSnapshot = { agedCache.readFresh(nowMs = nowMs, expectedLocale = "es-MX") },
            fetchCatalogFeed = {
                foregroundFetchCalled = true
                sampleFeed("fg")
            },
            fetchPersonalization = {
                foregroundFetchCalled = true
                samplePersonal()
            },
            writeSnapshot = {},
            onAwaitingPersonalizationChanged = {},
            onHydratedFromSnapshot = { hydratedArtist = it.becauseYouListenArtist },
            onResolvedAtomic = { _, _ -> foregroundFetchCalled = true },
            onStaleWhileRevalidateRefresh = { swrTriggered = true },
        )

        assertEquals("Aged Seed", hydratedArtist)
        assertTrue(swrTriggered)
        assertFalse(foregroundFetchCalled)
    }

    @Test
    fun brandNewUserWithoutSignalsSkipsPersonalizationWaitImmediately() = runTest {
        var personalCalled = false
        var awaitingSetTrue = false
        var resolvedFeed: HomeFeedData? = null

        val coordinator = HomeStartupGateCoordinator()
        coordinator.executeStartupLoad(
            hasExistingData = false,
            force = false,
            insightsEnabled = true,
            hasLocalSignals = false,
            readFreshSnapshot = { null },
            fetchCatalogFeed = { sampleFeed("new_user") },
            fetchPersonalization = {
                personalCalled = true
                samplePersonal()
            },
            writeSnapshot = {},
            onAwaitingPersonalizationChanged = { if (it) awaitingSetTrue = true },
            onHydratedFromSnapshot = {},
            onResolvedAtomic = { feed, _ -> resolvedFeed = feed },
        )

        assertFalse(personalCalled)
        assertFalse(awaitingSetTrue)
        assertNotNull(resolvedFeed)
    }

    @Test
    fun forcePullToRefreshBypassesFreshSnapshotCacheAndUpdatesDisk() = runTest {
        val nowMs = 5_000_000L
        snapshotCache.write(
            HomeFeedSnapshot(
                savedAtMs = nowMs - 1000L,
                locale = "es-MX",
                becauseYouListenArtist = "Old Seed",
                becauseYouListenTracks = listOf(track("old1", "Old Song", "Old Seed")),
                multiSeedDiscoveryTracks = emptyList(),
                favoriteArtistTracks = emptyList(),
                heroTimeRadioTracks = emptyList(),
                artistRecommendedAlbums = emptyList(),
                recommendedPopularArtists = emptyList(),
                feedData = sampleFeed("old"),
            )
        )

        var resolvedArtist: String? = null
        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 4500L,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )
        coordinator.executeStartupLoad(
            hasExistingData = true,
            force = true,
            insightsEnabled = true,
            hasLocalSignals = true,
            readFreshSnapshot = { error("Force refresh must bypass snapshot read") },
            fetchCatalogFeed = { sampleFeed("refreshed") },
            fetchPersonalization = { samplePersonal("Fresh Seed") },
            writeSnapshot = { snapshotCache.write(it) },
            onAwaitingPersonalizationChanged = {},
            onHydratedFromSnapshot = { error("Force refresh must not hydrate old snapshot") },
            onResolvedAtomic = { _, personal -> resolvedArtist = personal?.becauseYouListenArtist },
        )

        assertEquals("Fresh Seed", resolvedArtist)
        assertEquals("Fresh Seed", snapshotCache.readFresh(nowMs + 10L, "es-MX")?.becauseYouListenArtist)
    }

    @Test
    fun warmSnapshotHydrationAwaitsSuspendingShelfComputationBeforeReleasingGate() = runTest {
        val nowMs = 8_000_000L
        snapshotCache.write(
            HomeFeedSnapshot(
                savedAtMs = nowMs - 5_000L,
                locale = "es-MX",
                becauseYouListenArtist = "Linkin Park",
                becauseYouListenTracks = listOf(track("lp1", "Somewhere I Belong", "Linkin Park")),
                multiSeedDiscoveryTracks = listOf(track("t1", "Forty Six & 2", "TOOL")),
                favoriteArtistTracks = emptyList(),
                heroTimeRadioTracks = listOf(track("lp1", "Somewhere I Belong", "Linkin Park")),
                artistRecommendedAlbums = emptyList(),
                recommendedPopularArtists = emptyList(),
                feedData = sampleFeed("warm_atomic"),
            )
        )

        val shelfComputeGate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 4500L,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )

        val job = launch {
            coordinator.executeStartupLoad(
                hasExistingData = false,
                force = false,
                insightsEnabled = true,
                hasLocalSignals = true,
                readFreshSnapshot = { snapshotCache.readFresh(nowMs = nowMs, expectedLocale = "es-MX") },
                fetchCatalogFeed = { error("Warm snapshot must not call network") },
                fetchPersonalization = { error("Warm snapshot must not call network") },
                writeSnapshot = {},
                onAwaitingPersonalizationChanged = { awaiting -> events.add("awaiting=$awaiting") },
                onHydratedFromSnapshot = {
                    events.add("hydrate_start")
                    shelfComputeGate.await()
                    events.add("shelves_committed")
                },
                onResolvedAtomic = { _, _ -> error("Should hydrate from snapshot") },
            )
        }

        runCurrent()
        // While shelf computation is suspended, gate MUST NOT have been released yet
        assertEquals(listOf("hydrate_start"), events)

        shelfComputeGate.complete(Unit)
        job.join()

        assertEquals(listOf("hydrate_start", "shelves_committed", "awaiting=false"), events)
    }

    @Test
    fun coldStartAwaitsSuspendingShelfComputationBeforeReleasingGate() = runTest {
        val nowMs = 9_000_000L
        val shelfComputeGate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val coordinator = HomeStartupGateCoordinator(
            timeoutMs = 4500L,
            nowProvider = { nowMs },
            localeProvider = { "es-MX" },
        )

        val job = launch {
            coordinator.executeStartupLoad(
                hasExistingData = false,
                force = false,
                insightsEnabled = true,
                hasLocalSignals = true,
                readFreshSnapshot = { null },
                fetchCatalogFeed = { sampleFeed("cold_atomic") },
                fetchPersonalization = { samplePersonal("Deftones") },
                writeSnapshot = {},
                onAwaitingPersonalizationChanged = { awaiting -> events.add("awaiting=$awaiting") },
                onHydratedFromSnapshot = {},
                onResolvedAtomic = { _, _ ->
                    events.add("resolve_start")
                    shelfComputeGate.await()
                    events.add("shelves_committed")
                },
            )
        }

        runCurrent()
        assertEquals(listOf("awaiting=true", "resolve_start"), events)

        shelfComputeGate.complete(Unit)
        job.join()

        assertEquals(listOf("awaiting=true", "resolve_start", "shelves_committed", "awaiting=false"), events)
    }
}
