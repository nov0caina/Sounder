package org.nov0caina.sounder.online

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.repository.OnlineMusicRepositoryImpl

class OnlineMusicRepositorySearchTest {

    @Test
    fun searchCategorizedHoldsSearchingUntilPhase2CompletesWhileQuickLookupUsesPhase1() = runTest {
        val phase1Delivered = CompletableDeferred<Unit>()
        val allowPhase2 = CompletableDeferred<Unit>()

        val phase1 = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_1", "Single Phase1 Artist", "https://art/1.jpg", "2M")),
            tracks = listOf(OnlineTrack("t1", "Song 1", "Artist 1", "Album 1", 200_000L, null)),
        )
        val phase2 = OnlineSearchResult(
            artists = (1..80).map { i ->
                OnlineArtistSummary("UC_$i", "Artist $i", "https://art/$i.jpg", "${i}K monthly audience")
            },
            tracks = (1..60).map { i ->
                OnlineTrack("t$i", "Song $i", "Artist $i", "Album $i", 200_000L, null)
            },
        )

        val client = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                emit(phase1)
                phase1Delivered.complete(Unit)
                allowPhase2.await()
                emit(phase2)
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)

        val searchJob = launch {
            repo.searchCategorized("Rock artists", isCategory = true)
        }
        phase1Delivered.await()

        // Single-shot delivery: Phase 1 must NOT be published prematurely or drop isSearching
        assertTrue(repo.isSearching.value)
        assertTrue(repo.categorizedResults.value.artists.isEmpty())
        assertTrue(repo.categorizedResults.value.tracks.isEmpty())

        allowPhase2.complete(Unit)
        searchJob.join()

        assertFalse(repo.isSearching.value)
        assertEquals(80, repo.categorizedResults.value.artists.size)
        assertEquals(60, repo.categorizedResults.value.tracks.size)

        // Internal quick lookup still resolves immediately on first emission without blocking on phase 2
        val quickGate = CompletableDeferred<Unit>()
        val quickClient = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                emit(phase1)
                quickGate.await()
                emit(phase2)
            }
        }
        val quickRepo = OnlineMusicRepositoryImpl(client = quickClient)
        val quick = quickRepo.queryQuickCategorized("Artist 1")
        assertEquals(1, quick.artists.size)
    }

    @Test
    fun forceRefreshPreservesPreviousResultsUntilFreshPhase2CompletesAtomically() = runTest {
        val initialResult = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_init", "Initial Artist", "https://art/init.jpg", "3M")),
            tracks = listOf(OnlineTrack("t_init", "Initial Track", "Initial Artist", null, 180_000L, null)),
        )
        val freshPhase1 = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_p1", "Partial Refresh Artist", "https://art/p1.jpg", "1M")),
            tracks = listOf(OnlineTrack("t_p1", "Partial Refresh Track", "Partial Refresh Artist", null, 190_000L, null)),
        )
        val freshPhase2 = OnlineSearchResult(
            artists = listOf(
                OnlineArtistSummary("UC_f1", "Fresh Artist 1", "https://art/f1.jpg", "8M"),
                OnlineArtistSummary("UC_f2", "Fresh Artist 2", "https://art/f2.jpg", "6M"),
            ),
            tracks = listOf(
                OnlineTrack("t_f1", "Fresh Track 1", "Fresh Artist 1", null, 200_000L, null),
                OnlineTrack("t_f2", "Fresh Track 2", "Fresh Artist 2", null, 210_000L, null),
            ),
        )

        var callCount = 0
        val refreshPhase1Delivered = CompletableDeferred<Unit>()
        val allowRefreshPhase2 = CompletableDeferred<Unit>()
        val client = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                callCount++
                if (callCount == 1) {
                    emit(initialResult)
                } else {
                    emit(freshPhase1)
                    refreshPhase1Delivered.complete(Unit)
                    allowRefreshPhase2.await()
                    emit(freshPhase2)
                }
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        repo.searchCategorized("Rock", isCategory = true, forceRefresh = false)
        assertEquals("Initial Artist", repo.categorizedResults.value.artists.first().name)

        val refreshJob = launch {
            repo.searchCategorized("Rock", isCategory = true, forceRefresh = true)
        }
        refreshPhase1Delivered.await()

        // During forceRefresh, old complete results stay intact without flashing freshPhase1
        assertTrue(repo.isSearching.value)
        assertEquals("Initial Artist", repo.categorizedResults.value.artists.first().name)

        allowRefreshPhase2.complete(Unit)
        refreshJob.join()

        assertFalse(repo.isSearching.value)
        assertEquals(listOf("Fresh Artist 1", "Fresh Artist 2"), repo.categorizedResults.value.artists.map { it.name })
    }

    @Test
    fun newerSearchRequestDropsStaleResponseAndPublishesLatestAtomically() = runTest {
        val releaseFirst = CompletableDeferred<Unit>()
        val firstResult = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_old", "Old Artist", "https://art/old.jpg", "1M")),
            tracks = listOf(OnlineTrack("old_t", "Old Track", "Old Artist", null, 180_000L, null)),
        )
        val latestResult = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_new", "New Artist", "https://art/new.jpg", "5M")),
            tracks = listOf(OnlineTrack("new_t", "New Track", "New Artist", null, 210_000L, null)),
        )

        val client = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                if (query == "first") {
                    releaseFirst.await()
                    emit(firstResult)
                } else {
                    emit(latestResult)
                }
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        val firstJob = launch { repo.searchCategorized("first", isCategory = false) }
        val secondJob = launch { repo.searchCategorized("second", isCategory = false) }
        secondJob.join()

        assertEquals("New Artist", repo.categorizedResults.value.artists.first().name)
        releaseFirst.complete(Unit)
        firstJob.join()

        // Stale response must NOT overwrite the newer search result
        assertEquals("New Artist", repo.categorizedResults.value.artists.first().name)
        assertFalse(repo.isSearching.value)
    }

    @Test
    fun categoryDiskSnapshotCacheHydratesAcrossColdRepositoryInstancesAndBypassesOnForceRefresh() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("cat_repo_cache_test").toFile()
        try {
            val diskCache = org.nov0caina.sounder.online.cache.CategoryResultsSnapshotCache(
                cacheDir = tempDir,
                ttlMs = 4L * 60L * 60L * 1000L,
            )
            var networkCalls = 0
            val client = object : InnerTubeClient() {
                override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                    networkCalls++
                    emit(
                        OnlineSearchResult(
                            artists = listOf(OnlineArtistSummary("UC_$networkCalls", "Artist $networkCalls", "https://art/$networkCalls.jpg", "5M")),
                            tracks = listOf(OnlineTrack("t_$networkCalls", "Track $networkCalls", "Artist $networkCalls", null, 200_000L, null)),
                        )
                    )
                }
            }

            // Cold repo #1 fetches Rock category once and persists disk snapshot
            val repo1 = OnlineMusicRepositoryImpl(client = client, categorySnapshotCache = diskCache).apply {
                clockMs = { 500_000L }
            }
            val first = repo1.searchCategorized("Rock", isCategory = true)
            assertEquals(1, networkCalls)
            assertEquals("Artist 1", first.artists.first().name)

            // Cold repo #2 (empty RAM cache) hits disk snapshot with ZERO network calls
            val repo2 = OnlineMusicRepositoryImpl(client = client, categorySnapshotCache = diskCache).apply {
                clockMs = { 500_500L }
            }
            val fromDisk = repo2.searchCategorized("Rock", isCategory = true)
            assertEquals(1, networkCalls)
            assertEquals("Artist 1", fromDisk.artists.first().name)
            assertFalse(repo2.isSearching.value)

            // Pull-to-refresh (forceRefresh = true) bypasses disk cache and refreshes snapshot
            val refreshed = repo2.searchCategorized("Rock", isCategory = true, forceRefresh = true)
            assertEquals(2, networkCalls)
            assertEquals("Artist 2", refreshed.artists.first().name)

            // Cold repo #3 sees updated Artist 2 snapshot
            val repo3 = OnlineMusicRepositoryImpl(client = client, categorySnapshotCache = diskCache).apply {
                clockMs = { 501_000L }
            }
            val afterRefresh = repo3.searchCategorized("Rock", isCategory = true)
            assertEquals(2, networkCalls)
            assertEquals("Artist 2", afterRefresh.artists.first().name)

            // Manual search (isCategory = false) does NOT persist or read category disk snapshots
            repo3.searchCategorized("Metallica", isCategory = false)
            assertEquals(3, networkCalls)
            val repo4 = OnlineMusicRepositoryImpl(client = client, categorySnapshotCache = diskCache).apply {
                clockMs = { 501_500L }
            }
            repo4.searchCategorized("Metallica", isCategory = false)
            assertEquals(4, networkCalls)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
