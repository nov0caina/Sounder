package org.nov0caina.sounder.online.lyrics

import kotlinx.coroutines.runBlocking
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
}
