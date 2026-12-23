package org.nov0caina.sounder.online

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.SearchQuerySuggestion
import org.nov0caina.sounder.online.repository.OnlineMusicRepositoryImpl

class OnlineMusicRepositorySuggestionsTest {

    @Test
    fun getSearchSuggestions_cachesNormalizedPrefixesAndCoalescesConcurrentRequests() = runTest {
        val callCount = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val track = OnlineTrack(
            id = "yKNxeF4KMsY",
            title = "Yellow",
            artist = "Coldplay",
            album = "Parachutes",
            durationMs = 267_000L,
            artworkUrl = "https://img/yellow.jpg",
        )
        val payload = OnlineSearchSuggestions(
            queries = listOf(SearchQuerySuggestion("coldplay")),
            entities = listOf(OnlineSearchSuggestionEntity.Song(track)),
        )

        val client = object : InnerTubeClient() {
            override suspend fun fetchSearchSuggestions(input: String): OnlineSearchSuggestions {
                callCount.incrementAndGet()
                release.await()
                return payload
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        val req1 = async { repo.getSearchSuggestions("Cold") }
        val req2 = async { repo.getSearchSuggestions("  cold  ") }
        release.complete(Unit)

        val (res1, res2) = awaitAll(req1, req2)
        assertEquals(payload, res1)
        assertEquals(payload, res2)
        assertEquals(1, callCount.get())

        // Subsequent cached call hits memory without calling InnerTube again
        val res3 = repo.getSearchSuggestions("COLD")
        assertEquals(payload, res3)
        assertEquals(1, callCount.get())

        // Direct song entity metadata is also cached for immediate playback lookup
        assertEquals(track, repo.getCachedTrack("yKNxeF4KMsY"))
    }

    @Test
    fun getSearchSuggestions_emptyResultsAreNotCachedAndErrorsDegradeSilently() = runTest {
        val callCount = AtomicInteger(0)
        val client = object : InnerTubeClient() {
            override suspend fun fetchSearchSuggestions(input: String): OnlineSearchSuggestions {
                val n = callCount.incrementAndGet()
                if (n == 1) throw RuntimeException("Simulated transient failure")
                return OnlineSearchSuggestions(
                    queries = listOf(SearchQuerySuggestion("radiohead"))
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)

        // Blank input short-circuits immediately
        assertTrue(repo.getSearchSuggestions("   ").isEmpty)
        assertEquals(0, callCount.get())

        // First call fails silently and does not poison cache
        assertTrue(repo.getSearchSuggestions("radio").isEmpty)
        assertEquals(1, callCount.get())

        // Second call retries and succeeds
        val recovered = repo.getSearchSuggestions("radio")
        assertEquals(listOf("radiohead"), recovered.queries.map { it.query })
        assertEquals(2, callCount.get())
    }
}
