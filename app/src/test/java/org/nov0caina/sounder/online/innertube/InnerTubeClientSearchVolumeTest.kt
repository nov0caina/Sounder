package org.nov0caina.sounder.online.innertube

import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack

class InnerTubeClientSearchVolumeTest {

    @Test
    fun httpDispatcherAndTargetArtistsRaisedForExpandedConcurrencyAndVolume() {
        val client = InnerTubeClient()
        assertEquals(16, client.httpMaxRequestsPerHost())
        assertTrue(InnerTubeClient.MIN_TARGET_ARTISTS >= 90)
    }

    @Test
    fun compactCategoryAnchorsAvoidFiveArtistMegaStringsAcrossGenresAndMoods() {
        val client = InnerTubeClient()
        val categories = listOf(
            "Rock", "Metal", "Pop", "Hip-Hop & Rap", "Electronic / Dance",
            "Jazz & Blues", "Latin", "Classical", "Indie & Alternative", "R&B & Soul",
            "K-Pop", "workout", "focus", "party", "chill",
        )
        for (cat in categories) {
            for (lang in listOf("en", "es", "pt", "fr")) {
                val anchors = client.categoryAnchorArtistQueries(cat, lang, kotlin.random.Random(11))
                assertTrue("Expected >= 6 compact anchors for $cat [$lang], got $anchors", anchors.size >= 6)
                assertTrue(
                    "Anchors must remain compact instead of 5-artist concatenated strings for $cat [$lang]: $anchors",
                    anchors.all { q -> q.split(" ").size <= 7 },
                )
            }
        }
    }

    @Test
    fun resolveNativeCategoryContentFetchesUpToFiveOfficialPlaylistsInParallel() = runBlocking {
        val fetchedPlaylistIds = Collections.synchronizedList(mutableListOf<String>())
        val dirJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "gridRenderer": {
                          "items": [{
                            "musicNavigationButtonRenderer": {
                              "buttonText": { "runs": [{ "text": "Rock" }] },
                              "clickCommand": {
                                "browseEndpoint": {
                                  "browseId": "FEmusic_moods_and_genres_category",
                                  "params": "gg_rock"
                                }
                              }
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val playlistItemsJson = (1..6).joinToString(",") { idx ->
            """
            {
              "musicTwoRowItemRenderer": {
                "title": { "runs": [{ "text": "Rock Essentials $idx" }] },
                "navigationEndpoint": {
                  "browseEndpoint": {
                    "browseId": "RDCLAK5uy_rock_$idx",
                    "browseEndpointContextSupportedConfigs": {
                      "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" }
                    }
                  }
                }
              }
            }
            """.trimIndent()
        }
        val categoryJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicCarouselShelfRenderer": {
                          "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Playlists" }] } } },
                          "contents": [$playlistItemsJson]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val client = object : InnerTubeClient() {
            override internal suspend fun fetchMoodsAndGenresDirectoryJson(): String = dirJson
            override internal suspend fun fetchCategoryBrowseJson(browseId: String, params: String?): String = categoryJson
            override internal suspend fun fetchPlaylistBrowseJson(playlistBrowseId: String): String {
                fetchedPlaylistIds.add(playlistBrowseId)
                val idx = playlistBrowseId.substringAfterLast('_')
                return """
                {
                  "contents": {
                    "twoColumnBrowseResultsRenderer": {
                      "secondaryContents": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicPlaylistShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "atv_rock_$idx" },
                                  "doubleTapCommand": {
                                    "watchEndpoint": {
                                      "videoId": "atv_rock_$idx",
                                      "watchEndpointMusicSupportedConfigs": {
                                        "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" }
                                      }
                                    }
                                  },
                                  "flexColumns": [
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Rock Song $idx" }] } } },
                                    { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Rock Artist $idx", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_rock_$idx" } } }] } } }
                                  ]
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }
                }
                """.trimIndent()
            }
        }

        val native = client.resolveNativeCategoryContent("Rock")
        assertEquals(5, fetchedPlaylistIds.size)
        assertEquals(5, native.tracks.size)
        assertTrue(native.tracks.all { it.isStudioTrack })
    }

    @Test
    fun extraCategorySongQueriesRunEvenWhenPhase1Exceeds28TracksAndPreserveSpamGuards() = runBlocking {
        val songQueries = Collections.synchronizedList(mutableListOf<String>())
        val phase1Songs = (1..30).map { i ->
            OnlineTrack("p1_$i", "Phase1 Song $i", "Band $i", "Album $i", 200_000L, "https://img/p1_$i.jpg", artistId = "UC_b_$i")
        }
        val extraSongs = (31..55).map { i ->
            OnlineTrack("p2_$i", "Extra Song $i", "Band $i", "Album $i", 210_000L, "https://img/p2_$i.jpg", artistId = "UC_b_$i")
        }

        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                if (params == PARAMS_SONGS) {
                    songQueries.add(query)
                    val anchors = categoryAnchorArtistQueries("Rock", "en", kotlin.random.Random(1))
                    return if (query == anchors[0]) {
                        OnlineSearchResult(tracks = phase1Songs)
                    } else {
                        OnlineSearchResult(tracks = extraSongs)
                    }
                }
                return OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_queen", "Queen", "https://img/q.jpg", "40M monthly audience"),
                        OnlineArtistSummary("UC_spam", "Rock Music Mixes", "https://img/s.jpg", "50 subscribers"),
                    )
                )
            }

            override suspend fun browseArtist(browseId: String) =
                OnlineArtistDetail(browseId, "Band", "https://img/$browseId.jpg", null)
        }.apply {
            deviceLanguageProvider = { "en" }
            randomProvider = { kotlin.random.Random(1) }
        }

        val result = client.searchCategorized("Rock", isCategory = true)
        assertTrue("Expected extra category song queries beyond Phase 1 even with >= 28 Phase 1 tracks, got $songQueries", songQueries.size >= 2)
        assertEquals(55, result.tracks.size)
        assertFalse(result.artists.any { it.name.contains("Rock Music Mixes") })
        assertTrue(result.artists.any { it.name == "Queen" })
    }
}
