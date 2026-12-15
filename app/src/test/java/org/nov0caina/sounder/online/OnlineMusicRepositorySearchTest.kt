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
    fun searchCategorizedEmitsPhase1ImmediatelyAndMergesPhase2Seamlessly() = runTest {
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

        assertFalse(repo.isSearching.value)
        assertEquals(1, repo.categorizedResults.value.artists.size)
        assertEquals(1, repo.categorizedResults.value.tracks.size)
        assertEquals("Single Phase1 Artist", repo.categorizedResults.value.artists.first().name)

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
}
