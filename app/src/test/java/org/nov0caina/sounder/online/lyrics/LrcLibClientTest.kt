package org.nov0caina.sounder.online.lyrics

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.LrcLine
import org.nov0caina.sounder.online.model.LyricsResult

class LrcLibClientTest {

    private val client = LrcLibClient()

    @Test
    fun testParseLyricsJsonWithSyncedLyrics() {
        val json = JSONObject().apply {
            put("id", 12345)
            put("trackName", "Bohemian Rhapsody")
            put("artistName", "Queen")
            put("albumName", "A Night at the Opera")
            put("duration", 354.0)
            put("instrumental", false)
            put("plainLyrics", "Is this the real life?\nIs this just fantasy?")
            put("syncedLyrics", "[00:00.80] Is this the real life?\n[00:04.50] Is this just fantasy?")
        }

        val result = client.parseLyricsJson(json)
        assertTrue(result.hasSyncedLyrics)
        assertTrue(result.hasPlainLyrics)
        assertFalse(result.isInstrumental)
        assertEquals(2, result.syncedLyrics.size)
        assertEquals(800L, result.syncedLyrics[0].timeMs)
        assertEquals("Is this the real life?", result.syncedLyrics[0].text)
        assertEquals(4500L, result.syncedLyrics[1].timeMs)
        assertEquals("Is this just fantasy?", result.syncedLyrics[1].text)
    }

    @Test
    fun testParseLyricsJsonInstrumental() {
        val json = JSONObject().apply {
            put("id", 99999)
            put("instrumental", true)
            put("plainLyrics", "")
            put("syncedLyrics", "")
        }

        val result = client.parseLyricsJson(json)
        assertTrue(result.isInstrumental)
        assertFalse(result.hasSyncedLyrics)
        assertFalse(result.hasPlainLyrics)
        assertFalse(result.isEmpty)
    }

    @Test
    fun testParseLyricsJsonPlainOnly() {
        val json = JSONObject().apply {
            put("id", 88888)
            put("instrumental", false)
            put("plainLyrics", "Only plain lyrics here")
            put("syncedLyrics", "")
        }

        val result = client.parseLyricsJson(json)
        assertFalse(result.isInstrumental)
        assertFalse(result.hasSyncedLyrics)
        assertTrue(result.hasPlainLyrics)
        assertEquals("Only plain lyrics here", result.plainLyrics)
    }

    @Test
    fun testParseLyricsJsonEmpty() {
        val json = JSONObject()
        val result = client.parseLyricsJson(json)
        assertTrue(result.isEmpty)
        assertFalse(result.hasSyncedLyrics)
        assertFalse(result.hasPlainLyrics)
        assertFalse(result.isInstrumental)
    }

    @Test
    fun testParseLyricsJsonPrefersLyricsfileOverCorruptedLegacyFields() {
        // Simulates LRCLIB record id=537030 for Tool's Rosetta Stoned
        val json = JSONObject().apply {
            put("id", 537030)
            put("trackName", "Rosetta Stoned")
            put("artistName", "Tool")
            put("albumName", "10,000 Days")
            put("duration", 671.0)
            put("instrumental", false)
            put("plainLyrics", "Excuse me? Doctor? Do you have a moment?")
            put("syncedLyrics", "[02:38.54] Excuse me? Doctor? Do you have a moment?\n[03:42.43] What's happened? Tell me everything.")
            put(
                "lyricsfile",
                """
                version: '1.0'
                metadata:
                  title: Rosetta Stoned
                  artist: Tool
                lines:
                - text: Alrighty then, picture this, if you will
                  start_ms: 9390
                  words:
                  - text: 'Alrighty '
                    start_ms: 9390
                - text: Goddamn, shit the bed!
                  start_ms: 667440
                """.trimIndent()
            )
        }

        val candidate = client.parseCandidate(json)
        assertTrue(candidate.usedLyricsFile)
        assertEquals(2, candidate.result.syncedLyrics.size)
        assertEquals("Alrighty then, picture this, if you will", candidate.result.syncedLyrics[0].text)
        assertEquals("Goddamn, shit the bed!", candidate.result.syncedLyrics[1].text)
        assertFalse(candidate.result.plainLyrics.orEmpty().contains("Excuse me? Doctor?"))
        assertTrue(candidate.result.plainLyrics.orEmpty().contains("Alrighty then, picture this, if you will"))
    }

    @Test
    fun testGetLyricsTier1Success() = runBlocking {
        val calls = mutableListOf<String>()
        val mockClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                calls.add("exact(track=$trackName, artist=$artistName, album=$albumName)")
                return LyricsCandidate(
                    trackName = "Bohemian Rhapsody",
                    artistName = "Queen",
                    albumName = "A Night at the Opera",
                    durationSeconds = 354.0,
                    result = LyricsResult(
                        syncedLyrics = listOf(
                            LrcLine(1000L, "Hello world"),
                            LrcLine(340_000L, "Nothing really matters")
                        )
                    )
                )
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("structured(track=$trackName, artist=$artistName)")
                return emptyList()
            }

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("free(track=$trackName, artist=$artistName)")
                return emptyList()
            }
        }

        val result = mockClient.getLyrics(
            trackName = "Bohemian Rhapsody (Official Video)",
            artistName = "Queen",
            albumName = "A Night at the Opera",
            durationSeconds = 354
        )

        assertTrue(result.hasSyncedLyrics)
        assertEquals(1, calls.size)
        assertEquals("exact(track=Bohemian Rhapsody, artist=Queen, album=null)", calls[0])
    }

    @Test
    fun testGetLyricsTier1bAlbumLookupWhenTier1aFails() = runBlocking {
        val calls = mutableListOf<String>()
        val mockClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                calls.add("exact(track=$trackName, artist=$artistName, album=$albumName)")
                return if (albumName != null) {
                    LyricsCandidate(
                        trackName = "That Funny Feeling",
                        artistName = "Bo Burnham",
                        albumName = "Inside",
                        durationSeconds = 300.0,
                        result = LyricsResult(
                            syncedLyrics = listOf(
                                LrcLine(500L, "Found on album"),
                                LrcLine(290_000L, "That funny feeling")
                            )
                        )
                    )
                } else {
                    null
                }
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("structured")
                return emptyList()
            }
        }

        val result = mockClient.getLyrics(
            trackName = "That Funny Feeling",
            artistName = "Bo Burnham",
            albumName = "Inside",
            durationSeconds = 301
        )

        assertTrue(result.hasSyncedLyrics)
        assertEquals(2, calls.size)
        assertEquals("exact(track=That Funny Feeling, artist=Bo Burnham, album=null)", calls[0])
        assertEquals("exact(track=That Funny Feeling, artist=Bo Burnham, album=Inside)", calls[1])
    }

    @Test
    fun testGetLyricsRescuesAnomalousTier1ViaStructuredSearch() = runBlocking {
        val calls = mutableListOf<String>()
        val mockClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                calls.add("exact")
                // Corrupted legacy record without lyricsfile (02:38..03:42 on 671s track)
                return LyricsCandidate(
                    trackName = "Rosetta Stoned",
                    artistName = "Tool",
                    albumName = "10,000 Days",
                    durationSeconds = 671.0,
                    result = LyricsResult(
                        syncedLyrics = listOf(
                            LrcLine(158_540L, "Excuse me? Doctor? Do you have a moment?"),
                            LrcLine(222_430L, "What's happened? Tell me everything.")
                        )
                    )
                )
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("structured")
                return listOf(
                    LyricsCandidate(
                        trackName = "Rosetta Stoned",
                        artistName = "TOOL;Tool",
                        albumName = "10,000 Days",
                        durationSeconds = 671.0,
                        result = LyricsResult(
                            syncedLyrics = listOf(
                                LrcLine(9_330L, "Alrighty then, picture this, if you will"),
                                LrcLine(667_440L, "Goddamn, shit the bed!")
                            )
                        )
                    )
                )
            }

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("free")
                return emptyList()
            }
        }

        val result = mockClient.getLyrics(
            trackName = "Rosetta Stoned",
            artistName = "TOOL",
            albumName = "10,000 Days",
            durationSeconds = 671
        )

        assertTrue(result.hasSyncedLyrics)
        assertEquals("Alrighty then, picture this, if you will", result.syncedLyrics.first().text)
        assertEquals(listOf("exact", "structured"), calls)
    }

    @Test
    fun testGetLyricsRejectsDurationMismatchedLiveCutAndUnrelatedSearchResults() = runBlocking {
        val mockClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                // Studio version (671s) returned when user is playing an 832s live recording
                return LyricsCandidate(
                    trackName = "Rosetta Stoned",
                    artistName = "Tool",
                    albumName = "10,000 Days",
                    durationSeconds = 671.0,
                    result = LyricsResult(syncedLyrics = listOf(LrcLine(9_330L, "Studio lyrics")))
                )
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                return listOf(
                    // Wrong artist and wrong track in search response
                    LyricsCandidate(
                        trackName = "Lost Keys (Blame Hofmann)",
                        artistName = "Tool",
                        albumName = "10,000 Days",
                        durationSeconds = 226.0,
                        result = LyricsResult(syncedLyrics = listOf(LrcLine(1000L, "Wrong track")))
                    )
                )
            }

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                return listOf(
                    LyricsCandidate(
                        trackName = "Rosetta Stoned",
                        artistName = "Cover Band",
                        albumName = "Tribute",
                        durationSeconds = 832.0,
                        result = LyricsResult(syncedLyrics = listOf(LrcLine(1000L, "Wrong artist")))
                    )
                )
            }
        }

        val result = mockClient.getLyrics(
            trackName = "Rosetta Stoned",
            artistName = "TOOL",
            albumName = "Live",
            durationSeconds = 832
        )

        assertTrue("Incompatible/unrelated candidates must yield empty result", result.isEmpty)
    }

    @Test
    fun testGetLyricsFallsBackToValidatedFreeSearchOnlyWhenStructuredEmpty() = runBlocking {
        val calls = mutableListOf<String>()
        val mockClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                calls.add("exact")
                return null
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("structured")
                return emptyList()
            }

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> {
                calls.add("free")
                return listOf(
                    LyricsCandidate(
                        trackName = "California Love",
                        artistName = "2Pac",
                        albumName = "All Eyez on Me",
                        durationSeconds = 285.0,
                        result = LyricsResult(plainLyrics = "Valid search result")
                    )
                )
            }
        }

        val result = mockClient.getLyrics(
            trackName = "California Love",
            artistName = "2Pac",
            albumName = "California Love",
            durationSeconds = 284
        )

        assertTrue(result.hasPlainLyrics)
        assertEquals("Valid search result", result.plainLyrics)
        assertEquals(listOf("exact", "structured", "free"), calls)
    }

    @Test
    fun testGetLyricsBlankTitleReturnsEmpty() = runBlocking {
        val result = client.getLyrics("   ", "Artist")
        assertTrue(result.isEmpty)
    }

    @Test
    fun testGetLyricsCachesValidHitsAndShortTtlMissesWithoutCachingTransientErrors() = runBlocking {
        val nowMs = AtomicLong(1_000L)
        val exactCalls = AtomicInteger(0)
        var failTransient = false
        var returnValidHit = true

        val cachedClient = object : LrcLibClient({ nowMs.get() }) {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                exactCalls.incrementAndGet()
                if (failTransient) throw IOException("503 / timeout")
                return if (returnValidHit) {
                    LyricsCandidate(
                        trackName = trackName,
                        artistName = artistName,
                        albumName = albumName ?: "Test Album",
                        durationSeconds = (durationSeconds ?: 200).toDouble(),
                        result = LyricsResult(plainLyrics = "Lyrics for $trackName")
                    )
                } else {
                    null
                }
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()
        }

        // Valid hit is cached
        val first = cachedClient.getLyrics("Bohemian Rhapsody", "Queen", "A Night at the Opera", 200)
        val second = cachedClient.getLyrics("Bohemian Rhapsody", "Queen", "A Night at the Opera", 200)
        assertTrue(first.hasPlainLyrics)
        assertEquals("Lyrics for Bohemian Rhapsody", first.plainLyrics)
        assertEquals(first, second)
        assertEquals(1, exactCalls.get())

        // Transient IOException miss must NOT be cached
        returnValidHit = true
        failTransient = true
        val transientMiss = cachedClient.getLyrics("Transient Song", "Some Artist", null, 200)
        assertTrue(transientMiss.isEmpty)
        assertEquals(2, exactCalls.get())

        // Retry same client on same key recovers with a real hit because failure wasn't cached
        failTransient = false
        val recovered = cachedClient.getLyrics("Transient Song", "Some Artist", null, 200)
        assertTrue(recovered.hasPlainLyrics)
        assertEquals("Lyrics for Transient Song", recovered.plainLyrics)
        assertEquals(3, exactCalls.get())

        // Confirmed miss caches within MISS_TTL_MS and expires after TTL
        returnValidHit = false
        val miss1 = cachedClient.getLyrics("Unknown Song", "Unknown Artist", null, 200)
        val miss2 = cachedClient.getLyrics("Unknown Song", "Unknown Artist", null, 200)
        assertTrue(miss1.isEmpty)
        assertTrue(miss2.isEmpty)
        assertEquals(4, exactCalls.get())

        nowMs.addAndGet(LrcLibClient.MISS_TTL_MS + 1L)
        returnValidHit = true
        val expiredNowHit = cachedClient.getLyrics("Unknown Song", "Unknown Artist", null, 200)
        assertTrue(expiredNowHit.hasPlainLyrics)
        assertEquals(5, exactCalls.get())
    }

    @Test
    fun testGetLyricsDeduplicatesConcurrentInFlightLookups() = runBlocking {
        val callCount = AtomicInteger(0)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val concurrentClient = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                callCount.incrementAndGet()
                entered.countDown()
                release.await(2, TimeUnit.SECONDS)
                return LyricsCandidate(
                    trackName = "One",
                    artistName = "U2",
                    albumName = "Achtung Baby",
                    durationSeconds = 276.0,
                    result = LyricsResult(plainLyrics = "Is it getting better")
                )
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()
        }

        val d1 = async(Dispatchers.IO) { concurrentClient.getLyrics("One", "U2", "Achtung Baby", 276) }
        val d2 = async(Dispatchers.IO) { concurrentClient.getLyrics("One", "U2", "Achtung Baby", 276) }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        Thread.sleep(50)
        release.countDown()

        assertEquals("Is it getting better", d1.await().plainLyrics)
        assertEquals("Is it getting better", d2.await().plainLyrics)
        assertEquals(1, callCount.get())
    }

    @Test
    fun testGetLyricsDoesNotLivelockWhenCreatorIsCancelled() = runBlocking {
        val callCount = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val firstRelease = CountDownLatch(1)
        val secondResult = LyricsCandidate(
            trackName = "Two",
            artistName = "Band",
            albumName = "Album",
            durationSeconds = 200.0,
            result = LyricsResult(plainLyrics = "Recovered after cancellation"),
        )

        val clientWithCancel = object : LrcLibClient() {
            override fun fetchExactCandidate(
                trackName: String,
                artistName: String,
                albumName: String?,
                durationSeconds: Int?
            ): LyricsCandidate? {
                val n = callCount.incrementAndGet()
                if (n == 1) {
                    firstEntered.countDown()
                    firstRelease.await(2, TimeUnit.SECONDS)
                    return null
                }
                return secondResult
            }

            override fun fetchStructuredSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()

            override fun fetchFreeSearchCandidates(
                trackName: String,
                artistName: String
            ): List<LyricsCandidate> = emptyList()
        }

        val job1 = launch(Dispatchers.IO) {
            clientWithCancel.getLyrics("Two", "Band", "Album", 200)
        }
        assertTrue(firstEntered.await(2, TimeUnit.SECONDS))

        val waiter = async(Dispatchers.IO) {
            clientWithCancel.getLyrics("Two", "Band", "Album", 200)
        }
        Thread.sleep(30)
        job1.cancel()
        firstRelease.countDown()

        val recovered = withTimeout(3_000L) { waiter.await() }
        assertEquals("Recovered after cancellation", recovered.plainLyrics)
    }
}
