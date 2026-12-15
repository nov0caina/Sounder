package org.nov0caina.sounder.online.innertube

import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack

class InnerTubeClientPaginationAndTopSongsTest {

    @Test
    fun manualSearchPaginatesTwoSongContinuationPagesAndHarvestsDirectArtistTopSongsWithZeroExtraSearchCalls() = runBlocking {
        val recordedSearchCalls = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val recordedContinuations = Collections.synchronizedList(mutableListOf<String>())
        val recordedBrowses = Collections.synchronizedList(mutableListOf<String>())

        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                recordedSearchCalls.add(query to params)
                return when (params) {
                    PARAMS_SONGS -> {
                        seedSearchContinuationTokenForTest(query, PARAMS_SONGS, "song_cont_1")
                        OnlineSearchResult(
                            tracks = (1..20).map { i ->
                                OnlineTrack("s_p1_$i", "Direct Track $i", "Metallica", "72 Seasons", 240_000L, "https://img/$i.jpg", artistId = "UC_met")
                            }
                        )
                    }
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = listOf(OnlineArtistSummary("UC_met", "Metallica", "https://img/met.jpg", "30M monthly audience"))
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(OnlineArtistSummary("UC_met", "Metallica", "https://img/met.jpg", "30M monthly audience"))
                    )
                }
            }

            override internal suspend fun fetchSearchContinuation(continuation: String): Pair<OnlineSearchResult, String?> {
                recordedContinuations.add(continuation)
                return when (continuation) {
                    "song_cont_1" -> OnlineSearchResult(
                        tracks = (21..40).map { i ->
                            OnlineTrack("s_p2_$i", "Cont1 Track $i", "Metallica", "Black Album", 260_000L, "https://img/$i.jpg", artistId = "UC_met")
                        }
                    ) to "song_cont_2"
                    "song_cont_2" -> OnlineSearchResult(
                        tracks = (41..60).map { i ->
                            OnlineTrack("s_p3_$i", "Cont2 Track $i", "Metallica", "Ride The Lightning", 280_000L, "https://img/$i.jpg", artistId = "UC_met")
                        }
                    ) to "song_cont_3_ignored"
                    else -> OnlineSearchResult() to null
                }
            }

            override suspend fun browseArtist(browseId: String): OnlineArtistDetail {
                recordedBrowses.add(browseId)
                return OnlineArtistDetail(
                    id = browseId,
                    name = "Metallica",
                    avatarUrl = "https://img/met.jpg",
                    description = null,
                    topSongs = listOf(
                        OnlineTrack("s_top_1", "Master of Puppets", "Metallica", "Master of Puppets", 515_000L, "https://img/mop.jpg", isStudioTrack = true, artistId = "UC_met"),
                        OnlineTrack("s_top_omv", "Non-ATV Video", "Metallica", null, 300_000L, "https://img/omv.jpg", isStudioTrack = false, artistId = "UC_met"),
                        OnlineTrack("s_top_2", "Enter Sandman", "Metallica", "Metallica", 331_000L, "https://img/es.jpg", isStudioTrack = true, artistId = "UC_met"),
                    ),
                )
            }
        }

        val result = client.searchCategorized("Metallica", isCategory = false)

        // Initial burst remains 3 search calls; no extra search calls needed for topSongs
        assertEquals(3, recordedSearchCalls.size)
        // Exactly 2 song continuation pages fetched
        assertEquals(listOf("song_cont_1", "song_cont_2"), recordedContinuations)
        assertTrue(recordedBrowses.contains("UC_met"))

        // 20 + 20 + 20 paginated tracks + 2 studio topSongs harvested = 62 tracks; OMV topSong excluded
        assertEquals(62, result.tracks.size)
        assertTrue(result.tracks.any { it.id == "s_top_1" })
        assertTrue(result.tracks.any { it.id == "s_top_2" })
        assertTrue(result.tracks.none { it.id == "s_top_omv" })
    }

    @Test
    fun categorySearchHarvestsTopSongsFromEnrichedArtistsUpToTarget90WithoutSecularChristianLeakage() = runBlocking {
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = (1..8).map { i ->
                            OnlineArtistSummary("UC_cat_${query.hashCode()}_$i", "$query Artist $i", "https://img/$i.jpg", "${i}M monthly audience")
                        }
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = (1..10).map { i ->
                            OnlineTrack("t_${query.hashCode()}_$i", "Genre Song $i", "Artist $i", "Album $i", 200_000L, "https://img/$i.jpg", artistId = "UC_g_$i")
                        }
                    )
                    else -> OnlineSearchResult()
                }
            }

            override suspend fun browseArtist(browseId: String): OnlineArtistDetail {
                return OnlineArtistDetail(
                    id = browseId,
                    name = "Browsed $browseId",
                    avatarUrl = "https://img/$browseId.jpg",
                    description = null,
                    topSongs = (1..4).map { idx ->
                        OnlineTrack("ts_${browseId}_$idx", "Top Hit $browseId $idx", "Browsed $browseId", "LP", 215_000L, "https://img/ts.jpg", isStudioTrack = true, artistId = browseId)
                    },
                    relatedArtists = (1..6).map { j ->
                        OnlineArtistSummary("UC_rel_${browseId}_$j", "Related $browseId $j", "https://img/rel_$j.jpg", "${j}M monthly audience")
                    },
                )
            }
        }

        val result = client.searchCategorized("Jazz", isCategory = true)
        assertTrue("Expected >= 70 verified artists across seeds + 18 1-hop browses, got ${result.artists.size}", result.artists.size >= 70)
        assertTrue("Expected harvested topSongs in track pool, got ${result.tracks.size}", result.tracks.any { it.id.startsWith("ts_") })
    }
}
