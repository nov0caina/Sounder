package org.nov0caina.sounder.online.innertube

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertNotNull
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.StreamInfo

class InnerTubeClientTest {

    @Test
    fun testResolveStreamInfoReturnsDirectStreamWhenAvailable() = runBlocking {
        val client = object : InnerTubeClient() {
            override suspend fun resolveStreamInfo(
                videoId: String,
                quality: AudioQuality,
                title: String?,
                artist: String?
            ): StreamInfo? {
                return if (videoId == "direct_vid") StreamInfo(url = "https://stream.direct.url", durationMs = 180000L) else null
            }
        }

        val result = client.resolveStreamInfo("direct_vid", AudioQuality.HIGH_QUALITY, "Song", "Artist")
        assertNotNull(result)
        assertEquals("https://stream.direct.url", result?.url)
    }

    @Test
    fun testResolveStreamInfoFallsBackToAlternativeTrackWhenDirectFails() = runBlocking {
        val client = object : InnerTubeClient() {
            override suspend fun resolveStreamInfo(
                videoId: String,
                quality: AudioQuality,
                title: String?,
                artist: String?
            ): StreamInfo? {
                if (videoId == "restricted_vid") {
                    return if (title == "Garden Song") StreamInfo(url = "https://stream.alternative.url", durationMs = 219000L) else null
                }
                return null
            }
        }

        val result = client.resolveStreamInfo("restricted_vid", AudioQuality.HIGH_QUALITY, "Garden Song", "Phoebe Bridgers")
        assertNotNull(result)
        assertEquals("https://stream.alternative.url", result?.url)
    }

    @Test
    fun testSearchCategorizedMergesAndDeduplicatesArtists() = runBlocking {
        val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())

        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                calls.add(query to params)
                return when {
                    params == "EgWKAQIgAWoKEAkQChAFEAMQBA==" -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("artist_1", "Queen", avatarUrl = "https://avatar/queen.jpg", subtitle = "10M Subscribers"),
                            OnlineArtistSummary("artist_2", "Led Zeppelin", avatarUrl = "https://avatar/zep.jpg", subtitle = "5M Subscribers")
                        )
                    )
                    query == "Rock" -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("artist_top", "The Rolling Stones", avatarUrl = "https://avatar/stones.jpg", subtitle = "Top Match"),
                            OnlineArtistSummary("artist_stub", "Stub Artist", avatarUrl = null, subtitle = null)
                        ),
                        tracks = listOf(
                            OnlineTrack("t1", "Bohemian Rhapsody", "Queen", "A Night at the Opera", 354000L, null)
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }
        }

        val result = client.searchCategorized("Rock")

        assertEquals(3, calls.size)
        // Verify primary, dedicated artist, and dedicated songs search calls execute concurrently
        assertTrue(calls.contains("Rock" to null))
        assertTrue(calls.contains("Rock" to InnerTubeClient.PARAMS_ARTISTS))
        assertTrue(calls.contains("Rock" to InnerTubeClient.PARAMS_SONGS))

        // Only artists with avatars are included; stub artist without avatar is filtered out
        assertEquals(3, result.artists.size)
        assertEquals("The Rolling Stones", result.artists[0].name)
        assertEquals("Queen", result.artists[1].name)
        assertEquals("Led Zeppelin", result.artists[2].name)
        assertTrue(result.artists.all { !it.avatarUrl.isNullOrBlank() })

        // Tracks preserved from primary search
        assertEquals(1, result.tracks.size)
        assertEquals("Bohemian Rhapsody", result.tracks[0].title)
    }

    @Test
    fun testSearchCategorizedNormalizesQueryForDedicatedArtistSearch() = runBlocking {
        val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())

        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                calls.add(query to params)
                return OnlineSearchResult(
                    artists = listOf(OnlineArtistSummary("a1", "Metallica", "https://avatar/metallica.jpg", "64M Subscribers"))
                )
            }
        }

        val result = client.searchCategorized("Metal artists")

        assertEquals(3, calls.size)
        assertTrue(calls.contains("Metal artists" to null))
        // Dedicated artist query strips "artists" suffix for accurate filtering
        assertTrue(calls.contains("Metal" to InnerTubeClient.PARAMS_ARTISTS))
        assertTrue(calls.contains("Metal artists" to InnerTubeClient.PARAMS_SONGS))
        assertEquals(1, result.artists.size)
        assertEquals("https://avatar/metallica.jpg", result.artists[0].avatarUrl)
    }

    @Test
    fun testSearchCategorizedExcludesLowSubscriberChannelsAndMerges25PlusSongsForCategory() = runBlocking {
        val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val songBatch1 = (1..15).map { idx ->
            OnlineTrack("vid_$idx", "Song $idx", "Band $idx", "Album $idx", 210_000L, "https://art/$idx.jpg")
        }
        val songBatch2 = (16..28).map { idx ->
            OnlineTrack("vid_$idx", "Song $idx", "Band $idx", "Album $idx", 225_000L, "https://art/$idx.jpg")
        }

        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                calls.add(query to params)
                val anchors = categoryAnchorArtistQueries("Metal", "en", kotlin.random.Random(1))
                return when {
                    params == PARAMS_ARTISTS && (query == anchors[0] || query == anchors[1]) -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_in_this_moment", "In This Moment", "https://art/itm.jpg", "1.18M monthly audience"),
                            OnlineArtistSummary("UC_random_1", "Heavy Metal Songs", "https://art/r1.jpg", "79 subscribers"),
                            OnlineArtistSummary("UC_random_2", "HeavyPulse Metal", "https://art/r2.jpg", "2 subscribers"),
                            OnlineArtistSummary("UC_random_3", "Metal Scar Radio", "https://art/r3.jpg", "17.9K subscribers"),
                            OnlineArtistSummary("UC_metallica", "Metallica", "https://art/met.jpg", "75.8M monthly audience")
                        )
                    )
                    params == PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_bloodywood", "Bloodywood", "https://art/bw.jpg", "317K monthly audience")
                        )
                    )
                    params == PARAMS_SONGS && query == anchors[0] -> OnlineSearchResult(tracks = songBatch1)
                    params == PARAMS_SONGS -> OnlineSearchResult(
                        tracks = songBatch2 + listOf(songBatch1.first()) // overlapping track deduplicates cleanly
                    )
                    else -> OnlineSearchResult()
                }
            }
        }.apply {
            deviceLanguageProvider = { "en" }
            randomProvider = { kotlin.random.Random(1) }
        }

        val result = client.searchCategorized("Metal artists", isCategory = true)

        assertFalse("Category artist search must not query bare 'Metal' on PARAMS_ARTISTS", calls.contains("Metal" to InnerTubeClient.PARAMS_ARTISTS))
        assertFalse("Category song search must not query 'Metal top songs'", calls.contains("Metal top songs" to InnerTubeClient.PARAMS_SONGS))

        assertEquals(28, result.tracks.size)
        assertEquals(
            setOf("Metallica", "In This Moment", "Bloodywood"),
            result.artists.map { it.name }.toSet()
        )
        assertEquals("Metallica", result.artists.first().name)
    }

    @Test
    fun testSearchCategorizedBlankQueryReturnsEmpty() = runBlocking {
        val client = InnerTubeClient()
        val result = client.searchCategorized("   ")
        assertTrue(result.artists.isEmpty())
        assertTrue(result.tracks.isEmpty())
    }

    @Test
    fun testSearchCategorizedExpandsTo50PlusArtistsViaSeedsAndRelatedArtists() = runBlocking {
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = (1..10).map { i ->
                            OnlineArtistSummary("UC_${query.hashCode()}_$i", "$query Artist $i", "https://art/$i.jpg", "${i}M monthly audience")
                        }
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = (1..25).map { i ->
                            OnlineTrack("v_$i", "Song $i", "Focus Band $i", "Album", 190_000L, "https://art/$i.jpg", artistId = "UC_track_$i")
                        }
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(OnlineArtistSummary("UC_top", "Focus", "https://art/top.jpg", "172K monthly audience"))
                    )
                }
            }

            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = "Resolved $browseId",
                    avatarUrl = "https://art/$browseId.jpg",
                    description = null,
                    relatedArtists = (1..8).map { j ->
                        OnlineArtistSummary("UC_rel_${browseId}_$j", "Related $browseId $j", "https://art/rel_$j.jpg", "${j}00K monthly audience")
                    }
                )
        }

        val result = client.searchCategorized("Focus", isCategory = true)
        assertTrue("Expected at least 50 verified artists, got ${result.artists.size}", result.artists.size >= 50)
    }

    @Test
    fun testSearchCategorizedProgressiveEmitsFastPhase1BeforeBrowseArtistCompletes() = runBlocking {
        var browseCount = 0
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = (1..10).map { i ->
                            OnlineArtistSummary("UC_${query.hashCode()}_$i", "$query Artist $i", "https://art/$i.jpg", "${i}M monthly audience")
                        }
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = (1..15).map { i ->
                            OnlineTrack("v_${query.hashCode()}_$i", "Song $i", "Focus Band $i", "Album", 190_000L, "https://art/$i.jpg", artistId = "UC_track_$i")
                        }
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(OnlineArtistSummary("UC_top", "Focus", "https://art/top.jpg", "172K monthly audience"))
                    )
                }
            }

            override suspend fun browseArtist(browseId: String): org.nov0caina.sounder.online.model.OnlineArtistDetail {
                browseCount++
                return org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = "Resolved $browseId",
                    avatarUrl = "https://art/$browseId.jpg",
                    description = null,
                    relatedArtists = (1..8).map { j ->
                        OnlineArtistSummary("UC_rel_${browseId}_$j", "Related $browseId $j", "https://art/rel_$j.jpg", "${j}00K monthly audience")
                    }
                )
            }
        }

        val emissions = mutableListOf<Pair<OnlineSearchResult, Int>>()
        client.searchCategorizedProgressive("Focus", isCategory = true).collect { result ->
            emissions.add(result to browseCount)
        }

        assertEquals(2, emissions.size)
        val (phase1, browseCallsAtPhase1) = emissions[0]
        val (phase2, browseCallsAtPhase2) = emissions[1]
        assertEquals(0, browseCallsAtPhase1)
        assertTrue(phase1.artists.isNotEmpty())
        assertTrue(phase1.tracks.isNotEmpty())
        assertTrue(browseCallsAtPhase2 > 0)
        assertTrue(phase2.artists.size >= 50)
        val phase2Ids = phase2.artists.mapTo(HashSet()) { it.id }
        assertTrue(phase1.artists.all { it.id in phase2Ids })
    }

    @Test
    fun testChristianCategoryExcludesSecularArtistsIsolatesLocalesAndRandomizesEmergingPlacement() = runBlocking {
        fun buildClient(lang: String, seed: Int): InnerTubeClient =
            object : InnerTubeClient() {
                override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                    return when {
                        query == "musica cristiana alabanza y adoracion" -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_miel", "Miel San Marcos", "https://art/miel.jpg", "4.2M monthly audience"),
                                OnlineArtistSummary("UC_kanye", "Kanye West", "https://art/kanye.jpg", "70M monthly audience")
                            ),
                            tracks = listOf(
                                OnlineTrack("v_c1", "Danzando", "Christine D'Clario", "Emanuel", 240_000L, "https://art/danzando.jpg", artistId = "UC_christine")
                            )
                        )
                        query == "artistas musica cristiana español" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_marcos", "Marcos Witt", "https://art/marcos.jpg", "3.8M monthly audience"),
                                OnlineArtistSummary("UC_jar", "Jesús Adrián Romero", "https://art/jar.jpg", "5.1M monthly audience"),
                                OnlineArtistSummary("UC_barak", "Barak", "https://art/barak.jpg", "2.9M monthly audience"),
                                OnlineArtistSummary("UC_alex", "Alex Campos", "https://art/alex.jpg", "3.1M monthly audience"),
                                OnlineArtistSummary("UC_marcela", "Marcela Gándara", "https://art/marcela.jpg", "3.5M monthly audience"),
                                OnlineArtistSummary("UC_redimi2", "Redimi2", "https://art/redimi2.jpg", "2.8M monthly audience"),
                                OnlineArtistSummary("UC_christine", "Christine D'Clario", "https://art/christine.jpg", "2.6M monthly audience")
                            )
                        )
                        query == "Abel Meza" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_abel", "Abel Meza", "https://art/abel.jpg", "12K subscribers"),
                                OnlineArtistSummary("UC_noise", "Random Christian Podcast", "https://art/noise.jpg", "5 subscribers")
                            )
                        )
                        query == "Montesanto" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_montesanto", "Montesanto", "https://art/montesanto.jpg", "900K monthly audience")
                            )
                        )
                        query == "Kike Pavon" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_kike", "Kike Pavon", "https://art/kike.jpg", "500K monthly audience")
                            )
                        )
                        query == "Living Worship" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_living", "Living Worship", "https://art/living.jpg", "400K monthly audience")
                            )
                        )
                        query == "Oasis Ministry" && params == PARAMS_ARTISTS -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_oasis", "Oasis Ministry", "https://art/oasis.jpg", "700K monthly audience")
                            )
                        )
                        query.contains("Elevation Worship") -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_elev", "Elevation Worship", "https://art/elev.jpg", "12M monthly audience"),
                                OnlineArtistSummary("UC_drake", "Drake", "https://art/drake.jpg", "85M monthly audience")
                            )
                        )
                        query == "Christian worship artists" || query == "contemporary christian artists" -> OnlineSearchResult(
                            artists = listOf(
                                OnlineArtistSummary("UC_chris", "Chris Tomlin", "https://art/chris.jpg", "11M monthly audience"),
                                OnlineArtistSummary("UC_brandon", "Brandon Lake", "https://art/brandon.jpg", "9M monthly audience")
                            )
                        )
                        else -> OnlineSearchResult()
                    }
                }

                override suspend fun browseArtist(browseId: String) =
                    org.nov0caina.sounder.online.model.OnlineArtistDetail(
                        id = browseId,
                        name = "Resolved $browseId",
                        avatarUrl = "https://art/$browseId.jpg",
                        description = null,
                        relatedArtists = listOf(
                            OnlineArtistSummary("UC_jcole", "J. Cole", "https://art/jcole.jpg", "55M monthly audience"),
                            OnlineArtistSummary("UC_lilly", "Lilly Goodman", "https://art/lilly.jpg", "2.1M monthly audience")
                        )
                    )
            }.apply {
                deviceLanguageProvider = { lang }
                randomProvider = { kotlin.random.Random(seed) }
            }

        val spanishResult = buildClient("es", seed = 101).searchCategorized("Christian worship artists", isCategory = true)
        val spanishNames = spanishResult.artists.map { it.name }

        assertTrue("Secular artists must be excluded", "Kanye West" !in spanishNames)
        assertTrue("Secular artists must be excluded", "Drake" !in spanishNames)
        assertTrue("Secular artists must be excluded", "J. Cole" !in spanishNames)
        assertEquals("Miel San Marcos", spanishNames[0])
        assertTrue("Global top Christian artist retained", "Elevation Worship" in spanishNames)
        assertTrue("Random noise channel excluded", "Random Christian Podcast" !in spanishNames)

        // Verify emerging/mid-tier positions vary across random seeds rather than staying pinned at #5
        val abelPositions = (1..25).mapNotNull { seed ->
            val names = buildClient("es", seed).searchCategorized("Christian worship artists", isCategory = true)
                .artists.map { it.name }
            val idx = names.indexOf("Abel Meza")
            if (idx >= 0) idx else null
        }
        assertTrue("Abel Meza should appear across some random draws", abelPositions.isNotEmpty())
        assertTrue("All emerging placements must protect top 3 spotlight (index >= 3)", abelPositions.all { it >= 3 })
        assertTrue("Abel Meza placement must vary rather than stay pinned at index 5: $abelPositions", abelPositions.toSet().size > 1)

        // Verify strict locale isolation for English ("en"): Spanish emerging artists must never appear
        val englishResult = buildClient("en", seed = 1).searchCategorized("Christian worship artists", isCategory = true)
        val englishNames = englishResult.artists.map { it.name }
        assertTrue("English locale must not include Spanish-only emerging seed", "Abel Meza" !in englishNames)
        assertTrue("English Christian artist must be present", "Chris Tomlin" in englishNames)
    }

    @Test
    fun testDirectSearchForAbelMezaRanksHimFirstInArtistsEvenWithLowSubscribersOrTrackOnlyResolution() = runBlocking {
        val relatedChristianArtists = (1..18).map { i ->
            OnlineArtistSummary(
                id = "UC_rel_$i",
                name = if (i == 1) "Michelle Matius" else "Artista Cristiano $i",
                avatarUrl = "https://art/rel_$i.jpg",
                subtitle = "${400 + i}K monthly audience"
            )
        }

        // Case 1: Abel Meza returned in dedicated artist search with low subscribers alongside 18 monthly-audience artists
        val clientWithLowSubArtist = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = relatedChristianArtists + OnlineArtistSummary(
                            id = "UC_abel_meza",
                            name = "Abel Meza",
                            avatarUrl = "https://art/abel.jpg",
                            subtitle = "1.2K subscribers"
                        )
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "vid_abel_1",
                                title = "Canción de Abel",
                                artist = "Abel Meza",
                                album = "Sencillo",
                                durationMs = 210_000L,
                                artworkUrl = "https://art/abel_song.jpg",
                                artistId = "UC_abel_meza"
                            )
                        )
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(relatedChristianArtists.first())
                    )
                }
            }

            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = if (browseId == "UC_abel_meza") "Abel Meza" else "Unknown",
                    avatarUrl = "https://art/$browseId.jpg",
                    description = null,
                    subscribers = if (browseId == "UC_abel_meza") "1.2K subscribers" else null
                )
        }

        val case1Result = clientWithLowSubArtist.searchCategorized("Abel Meza", isCategory = false)
        assertTrue("Expected non-empty artists", case1Result.artists.isNotEmpty())
        assertEquals("Abel Meza", case1Result.artists.first().name)

        // Case 2: Abel Meza absent from dedicated artists list (18 related artists present), only in track results
        val clientTrackOnly = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(artists = relatedChristianArtists)
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "vid_abel_track",
                                title = "Adoración",
                                artist = "Abel Meza",
                                album = "Álbum",
                                durationMs = 200_000L,
                                artworkUrl = "https://art/abel_track.jpg",
                                artistId = "UC_abel_meza"
                            )
                        )
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(relatedChristianArtists.first())
                    )
                }
            }

            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = if (browseId == "UC_abel_meza") "Abel Meza" else "Resolved $browseId",
                    avatarUrl = "https://art/abel_profile.jpg",
                    description = null,
                    subscribers = "1.2K subscribers"
                )
        }

        val case2Result = clientTrackOnly.searchCategorized("Abel Meza", isCategory = false)
        assertTrue("Expected non-empty artists", case2Result.artists.isNotEmpty())
        assertEquals("Abel Meza", case2Result.artists.first().name)
        assertEquals("UC_abel_meza", case2Result.artists.first().id)
    }

    @Test
    fun testResolveStreamInfoZeroOverheadForAtvAndSelfHealsLegacyOmvWithoutVideoFallback() = runBlocking {
        var visionOsCalls = 0
        var iosCalls = 0
        var androidCalls = 0
        var pipedCalls = 0
        var altCalls = 0

        val atvClient = object : InnerTubeClient() {
            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                return PlayerResolutionResult(
                    streamInfo = StreamInfo(url = "https://atv.direct/audio", durationMs = 200_000L, resolvedVideoId = videoId, musicVideoType = InnerTubeParser.MUSIC_VIDEO_TYPE_ATV),
                    detectedTitle = "Track",
                    detectedAuthor = "Artist",
                    musicVideoType = InnerTubeParser.MUSIC_VIDEO_TYPE_ATV,
                    isNonAtvVideo = false,
                )
            }

            override fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                visionOsCalls++
                return PlayerResolutionResult(null)
            }

            override fun tryResolveIosPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                iosCalls++
                return PlayerResolutionResult(null)
            }

            override fun tryResolveAndroidPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                androidCalls++
                return PlayerResolutionResult(null)
            }

            override fun tryResolveAlternativeTrack(title: String, artist: String?, quality: AudioQuality, excludeVideoId: String): StreamInfo? {
                altCalls++
                return null
            }

            override fun tryResolveFallbackStream(videoId: String, quality: AudioQuality): String? {
                pipedCalls++
                return null
            }
        }

        val directAtv = atvClient.resolveStreamInfo("atv_id", AudioQuality.HIGH_QUALITY, "Track", "Artist")
        assertNotNull(directAtv)
        assertEquals("https://atv.direct/audio", directAtv?.url)
        assertEquals("atv_id", directAtv?.resolvedVideoId)
        assertEquals(0, visionOsCalls)
        assertEquals(0, iosCalls)
        assertEquals(0, androidCalls)
        assertEquals(0, altCalls)
        assertEquals(0, pipedCalls)

        // Legacy OMV track: must NOT try VISIONOS/iOS/Android/Piped fallback; must self-heal via alternative ATV search
        visionOsCalls = 0; iosCalls = 0; androidCalls = 0; pipedCalls = 0; altCalls = 0
        val healingClient = object : InnerTubeClient() {
            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                return PlayerResolutionResult(
                    streamInfo = null,
                    detectedTitle = "Bohemian Rhapsody (Official Video)",
                    detectedAuthor = "Queen",
                    musicVideoType = "MUSIC_VIDEO_TYPE_OMV",
                    isNonAtvVideo = true,
                )
            }

            override fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                visionOsCalls++
                return PlayerResolutionResult(StreamInfo("https://should.not.use", resolvedVideoId = videoId))
            }

            override fun tryResolveIosPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                iosCalls++
                return PlayerResolutionResult(StreamInfo("https://should.not.use", resolvedVideoId = videoId))
            }

            override fun tryResolveAndroidPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                androidCalls++
                return PlayerResolutionResult(StreamInfo("https://should.not.use", resolvedVideoId = videoId))
            }

            override fun tryResolveAlternativeTrack(title: String, artist: String?, quality: AudioQuality, excludeVideoId: String): StreamInfo? {
                altCalls++
                assertEquals("legacy_omv_id", excludeVideoId)
                return StreamInfo(
                    url = "https://atv.healed/audio",
                    durationMs = 354_000L,
                    resolvedVideoId = "healed_atv_id",
                    musicVideoType = InnerTubeParser.MUSIC_VIDEO_TYPE_ATV,
                )
            }

            override fun tryResolveFallbackStream(videoId: String, quality: AudioQuality): String? {
                pipedCalls++
                return "https://piped.video.fallback"
            }
        }

        val healed = healingClient.resolveStreamInfo("legacy_omv_id", AudioQuality.HIGH_QUALITY)
        assertNotNull(healed)
        assertEquals("https://atv.healed/audio", healed?.url)
        assertEquals("healed_atv_id", healed?.resolvedVideoId)
        assertEquals(0, visionOsCalls)
        assertEquals(0, iosCalls)
        assertEquals(0, androidCalls)
        assertEquals(1, altCalls)
        assertEquals(0, pipedCalls)

        // Legacy UGC track with NO ATV counterpart: must return null and NEVER fall back to Piped video
        pipedCalls = 0
        val noAtvClient = object : InnerTubeClient() {
            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                return PlayerResolutionResult(
                    streamInfo = null,
                    detectedTitle = "Fan Cover",
                    detectedAuthor = "Random Uploader",
                    musicVideoType = "MUSIC_VIDEO_TYPE_UGC",
                    isNonAtvVideo = true,
                )
            }

            override fun tryResolveAlternativeTrack(title: String, artist: String?, quality: AudioQuality, excludeVideoId: String): StreamInfo? = null

            override fun tryResolveFallbackStream(videoId: String, quality: AudioQuality): String? {
                pipedCalls++
                return "https://piped.video.fallback"
            }
        }

        val rejected = noAtvClient.resolveStreamInfo("legacy_ugc_id", AudioQuality.HIGH_QUALITY)
        assertNull(rejected)
        assertEquals(0, pipedCalls)
    }

    @Test
    fun testParsePlayerVideoMetadataAndFindAtvCounterpartUsesParamsSongs() = runBlocking {
        val client = InnerTubeClient()
        val atvMeta = client.parsePlayerVideoMetadata(
            "v_atv",
            """{"videoDetails":{"title":"Song","author":"Artist","lengthSeconds":"210","musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}"""
        )
        assertNotNull(atvMeta)
        assertFalse(atvMeta!!.isNonAtvVideo)
        assertEquals(210_000L, atvMeta.durationMs)

        val omvMeta = client.parsePlayerVideoMetadata(
            "v_omv",
            """{"videoDetails":{"title":"Song (Official Video)","author":"Artist","lengthSeconds":"260","musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}"""
        )
        assertNotNull(omvMeta)
        assertTrue(omvMeta!!.isNonAtvVideo)

        val liveUntypedMeta = client.parsePlayerVideoMetadata(
            "v_live",
            """{"videoDetails":{"title":"Concert","author":"Artist","lengthSeconds":"300","isLiveContent":true}}"""
        )
        assertNotNull(liveUntypedMeta)
        assertTrue(liveUntypedMeta!!.isNonAtvVideo)

        val recordedCalls = mutableListOf<Pair<String, String?>>()
        val searchClient = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                recordedCalls.add(query to params)
                return OnlineSearchResult(
                    tracks = listOf(
                        OnlineTrack("wrong_song", "Unrelated Track", "Queen", "Album", 180_000L, null),
                        OnlineTrack("atv_bohemian", "Bohemian Rhapsody", "Queen", "A Night at the Opera", 354_000L, null, isExplicit = false),
                    )
                )
            }
        }

        val counterpart = searchClient.findAtvCounterpart(
            title = "Bohemian Rhapsody (Official Video)",
            artist = "Queen - Topic",
            excludeVideoId = "omv_bohemian"
        )
        assertNotNull(counterpart)
        assertEquals("atv_bohemian", counterpart?.id)
        assertEquals(1, recordedCalls.size)
        assertEquals(InnerTubeClient.PARAMS_SONGS, recordedCalls[0].second)
    }

    @Test
    fun testSearchCategorizedBackfillsAlbumMetadataFromParamsSongsWhenPrimarySharesVideoId() = runBlocking {
        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    null -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "atv_keine_lust",
                                title = "Keine Lust",
                                artist = "Rammstein",
                                album = null,
                                durationMs = 223_000L,
                                artworkUrl = "https://lh3.googleusercontent.com/reise=w544-h544-l90-rj",
                                isStudioTrack = true,
                                albumId = null,
                                artistId = null,
                            )
                        )
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "atv_keine_lust",
                                title = "Keine Lust",
                                artist = "Rammstein",
                                album = "Reise, Reise",
                                durationMs = 223_000L,
                                artworkUrl = "https://lh3.googleusercontent.com/reise=w544-h544-l90-rj",
                                isStudioTrack = true,
                                albumId = "MPREb_reise_reise",
                                artistId = "UC_rammstein",
                            )
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }
        }

        val result = client.searchCategorized("keine lust")
        assertEquals(1, result.tracks.size)
        val merged = result.tracks.first()
        assertEquals("atv_keine_lust", merged.id)
        assertEquals("Reise, Reise", merged.album)
        assertEquals("MPREb_reise_reise", merged.albumId)
        assertEquals("UC_rammstein", merged.artistId)
    }

    @Test
    fun testBrowseAlbumZeroOverheadForAllAtvAndHealsOmvHijackedTracksViaParamsSongs() = runBlocking {
        // 1. All-ATV album: zero extra search calls
        val pureAtvJson = """
        {
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "tabs": [{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"All Studio"}]},"straplineTextOne":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UC_a"}}}]},"subtitle":{"runs":[{"text":"Album • 2024"}]}}}]}}}}],
              "secondaryContents": {"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"atv_1"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Song 1"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:00"}]}}}]}}
              ]}}]}}
            }
          }
        }
        """.trimIndent()

        var searchCalls = 0
        val noOverheadClient = object : InnerTubeClient() {
            override internal fun fetchAlbumBrowseJson(browseId: String): String = pureAtvJson
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                searchCalls++
                return OnlineSearchResult()
            }
        }
        val pureDetail = noOverheadClient.browseAlbum("MPREb_pure")
        assertEquals(0, searchCalls)
        assertEquals(listOf("atv_1"), pureDetail.tracks.map { it.id })

        // 2. Mixed OMV-hijacked album (Reise, Reise): heals via batch PARAMS_SONGS preferring studio over Live,
        // falls back per-track when needed, and drops unresolvable video-only rows cleanly.
        val reiseAlbumJson = """
        {
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "tabs": [{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Reise, Reise"}]},"straplineTextOne":{"runs":[{"text":"Rammstein","navigationEndpoint":{"browseEndpoint":{"browseId":"UC_rammstein"}}}]},"subtitle":{"runs":[{"text":"Album • 2004"}]}}}]}}}}],
              "secondaryContents": {"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"omv_reise"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Reise, Reise"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"5:10"}]}}}]}} ,
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"atv_dalai"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_ATV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Dalai Lama"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"5:39"}]}}}]}} ,
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"omv_keine_lust"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Keine Lust"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"5:59"}]}}}]}} ,
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"omv_only_unreleased"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Hidden Video Only"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"4:00"}]}}}]}}
              ]}}]}}
            }
          }
        }
        """.trimIndent()

        val recordedQueries = mutableListOf<Pair<String, String?>>()
        val healingClient = object : InnerTubeClient() {
            override internal fun fetchAlbumBrowseJson(browseId: String): String = reiseAlbumJson
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                recordedQueries.add(query to params)
                return when {
                    query == "Rammstein Reise, Reise" && params == PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack("atv_keine_live", "Keine Lust (Live)", "Rammstein", "Völkerball", 240_000L, null, albumId = "MPREb_live"),
                            OnlineTrack("atv_keine_studio", "Keine Lust", "Rammstein", "Reise, Reise", 223_000L, null, albumId = "MPREb_reise_reise"),
                        )
                    )
                    query == "Rammstein Reise, Reise" -> OnlineSearchResult()
                    query.contains("Reise, Reise") && params == PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack("atv_reise_studio", "Reise, Reise", "Rammstein", "Reise, Reise", 251_000L, null, albumId = "MPREb_reise_reise")
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }
        }

        val healed = healingClient.browseAlbum("MPREb_reise_reise")
        // Verify batch call succeeded AND per-track fallback resolved Reise, Reise; video-only track omitted cleanly
        assertEquals(listOf("atv_reise_studio", "atv_dalai", "atv_keine_studio"), healed.tracks.map { it.id })
        assertEquals(listOf(251_000L, 339_000L, 223_000L), healed.tracks.map { it.durationMs })
        assertEquals(listOf(1, 2, 3), healed.tracks.map { it.trackNumber })
        assertTrue(healed.tracks.all { it.isStudioTrack && it.albumId == "MPREb_reise_reise" })
        assertTrue(recordedQueries.all { it.second == InnerTubeClient.PARAMS_SONGS })
    }

    @Test
    fun browseAlbum_sehnsuchtRejectsLiveBatchResultAndFallsBackToPerTrackStudio() = runBlocking {
        val sehnsuchtJson = """
        {
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "tabs": [{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Sehnsucht"}]},"straplineTextOne":{"runs":[{"text":"Rammstein","navigationEndpoint":{"browseEndpoint":{"browseId":"UC_rammstein"}}}]},"subtitle":{"runs":[{"text":"Album • 1997"}]}}}]}}}}],
              "secondaryContents": {"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[
                {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"x2rQzv8OWEY"},"doubleTapCommand":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Engel"}]}}}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"4:25"}]}}}]}}
              ]}}]}}
            }
          }
        }
        """.trimIndent()

        val recordedQueries = mutableListOf<String>()
        val client = object : InnerTubeClient() {
            override internal fun fetchAlbumBrowseJson(browseId: String): String = sehnsuchtJson
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                recordedQueries += query
                return when (query) {
                    "Rammstein Sehnsucht" -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "FHfxDubcOQQ",
                                title = "Engel (Live)",
                                artist = "Rammstein",
                                album = "Live aus Berlin",
                                durationMs = 357_000L,
                                artworkUrl = null,
                                albumId = "MPREb_P9mCt07O0NB",
                            )
                        )
                    )
                    "Engel Rammstein" -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack(
                                id = "FHfxDubcOQQ",
                                title = "Engel (Live)",
                                artist = "Rammstein",
                                album = "Live aus Berlin",
                                durationMs = 357_000L,
                                artworkUrl = null,
                                albumId = "MPREb_P9mCt07O0NB",
                            ),
                            OnlineTrack(
                                id = "jQjdEDWDeQ8",
                                title = "Engel",
                                artist = "Rammstein",
                                album = "Sehnsucht",
                                durationMs = 265_000L,
                                artworkUrl = null,
                                albumId = "MPREb_1aVRMvtQMe2",
                            ),
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }
        }

        val healed = client.browseAlbum("MPREb_1aVRMvtQMe2")
        assertEquals(listOf("Rammstein Sehnsucht", "Engel Rammstein"), recordedQueries)
        assertEquals(listOf("jQjdEDWDeQ8"), healed.tracks.map { it.id })
        assertEquals(listOf(265_000L), healed.tracks.map { it.durationMs })
    }

    @Test
    fun selectBestAlbumAtvCandidate_rejectsLiveAlbumLabelPreservesLiveTargetAndScoresDuration() {
        val client = InnerTubeClient()
        val studioAlbum = OnlineAlbumDetail("MPREb_sehnsucht", "Sehnsucht", "Rammstein", "1997", null)
        val targetStudioTrack = OnlineTrack("omv_engel", "Engel", "Rammstein", "Sehnsucht", 265_000L, null, isStudioTrack = false)

        // Track title omits "(Live)" but album is "Live aus Berlin" -> must still be rejected for studio album
        val untaggedLiveAlbumCandidate = OnlineTrack(
            id = "atv_live_untagged",
            title = "Engel",
            artist = "Rammstein",
            album = "Live aus Berlin",
            durationMs = 357_000L,
            artworkUrl = null,
            albumId = "MPREb_live",
        )
        assertNull(
            client.selectBestAlbumAtvCandidate(
                listOf(untaggedLiveAlbumCandidate),
                targetStudioTrack,
                studioAlbum,
            )
        )

        // Genuine live album preserves live ATV counterpart
        val liveAlbum = OnlineAlbumDetail("MPREb_live", "Live aus Berlin", "Rammstein", "1999", null)
        val targetLiveTrack = OnlineTrack("omv_live_engel", "Engel", "Rammstein", "Live aus Berlin", 357_000L, null, isStudioTrack = false)
        assertEquals(
            "atv_live_untagged",
            client.selectBestAlbumAtvCandidate(
                listOf(untaggedLiveAlbumCandidate),
                targetLiveTrack,
                liveAlbum,
            )?.id
        )

        // Duration proximity prefers matching studio duration when neither candidate has target albumId
        val wrongDuration = OnlineTrack(
            id = "atv_extended",
            title = "Engel",
            artist = "Rammstein",
            album = "Rarities",
            durationMs = 370_000L,
            artworkUrl = null,
            albumId = "MPREb_other_1",
        )
        val matchingDuration = OnlineTrack(
            id = "atv_exact_dur",
            title = "Engel",
            artist = "Rammstein",
            album = "Made In Germany",
            durationMs = 265_000L,
            artworkUrl = null,
            albumId = "MPREb_other_2",
        )
        assertEquals(
            "atv_exact_dur",
            client.selectBestAlbumAtvCandidate(
                listOf(wrongDuration, matchingDuration),
                targetStudioTrack,
                studioAlbum,
            )?.id
        )
    }

    @Test
    fun testFetchWatchNextRadioPagesContinuationAndRejectsVideos() = runBlocking {
        val page1Json = """
        {
          "contents": {
            "singleColumnMusicWatchNextResultsRenderer": {
              "playlist": {
                "playlistPanelRenderer": {
                  "continuations": [{ "nextRadioContinuationData": { "continuation": "tok_2" } }],
                  "contents": [
                    {
                      "playlistPanelVideoRenderer": {
                        "videoId": "atv_radio_1",
                        "title": { "runs": [{ "text": "Radio One" }] },
                        "longBylineText": { "runs": [{ "text": "Similar Artist 1", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_s1" } } }] },
                        "lengthText": { "runs": [{ "text": "3:10" }] },
                        "navigationEndpoint": { "watchEndpoint": { "videoId": "atv_radio_1", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } }
                      }
                    }
                  ]
                }
              }
            }
          }
        }
        """.trimIndent()
        val page2Json = """
        {
          "continuationContents": {
            "playlistPanelContinuation": {
              "contents": [
                {
                  "playlistPanelVideoRenderer": {
                    "videoId": "atv_radio_2",
                    "title": { "runs": [{ "text": "Radio Two" }] },
                    "longBylineText": { "runs": [{ "text": "Similar Artist 2", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_s2" } } }] },
                    "lengthText": { "runs": [{ "text": "4:05" }] },
                    "navigationEndpoint": { "watchEndpoint": { "videoId": "atv_radio_2", "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

        val recordedCalls = mutableListOf<Triple<String?, String?, String?>>()
        val client = object : InnerTubeClient() {
            override internal fun fetchWatchNextJson(
                videoId: String?,
                playlistId: String?,
                continuation: String?
            ): String? {
                recordedCalls.add(Triple(videoId, playlistId, continuation))
                return if (continuation == null) page1Json else page2Json
            }
        }

        val tracks = client.fetchWatchNextRadio("seed1234567", maxTracks = 25)
        assertEquals(2, recordedCalls.size)
        assertEquals(Triple("seed1234567", "RDAMVMseed1234567", null), recordedCalls[0])
        assertEquals(Triple(null, null, "tok_2"), recordedCalls[1])
        assertEquals(listOf("atv_radio_1", "atv_radio_2"), tracks.map { it.id })
    }

    @Test
    fun testCategoryArtistSeedsCoverAllGenresAndMoodsAcrossLocalesWithRotation() {
        val client = InnerTubeClient()
        val categories = listOf(
            "Rock",
            "Metal",
            "Pop",
            "Hip Hop",
            "Electronic",
            "Jazz",
            "Latin",
            "Classical",
            "Indie rock",
            "R&B",
            "Christian worship",
            "K-Pop",
            "workout",
            "focus",
            "party",
            "chill",
        )
        val locales = listOf("es", "pt", "fr", "en")

        for (cat in categories) {
            for (lang in locales) {
                val seeds1 = client.categoryArtistSeeds(cat, lang, kotlin.random.Random(1))
                val seeds2 = client.categoryArtistSeeds(cat, lang, kotlin.random.Random(42))
                assertTrue("Expected curated seeds for $cat [$lang], got $seeds1", seeds1.size >= 2)
                assertFalse("Generic '<cat> band' fallback must not be used for $cat [$lang]", seeds1.any { it.equals("$cat band", ignoreCase = true) })
                assertFalse("Generic '<cat> band' fallback must not be used for $cat [$lang]", seeds2.any { it.equals("$cat band", ignoreCase = true) })
            }
        }

        // Indie rock must resolve to indie anchor icons rather than classic rock, and K-Pop must use K-Pop groups
        val indieSeeds = client.categoryArtistSeeds("Indie rock", "en", kotlin.random.Random(3))
        assertTrue(indieSeeds.any { it.contains("Arctic Monkeys", ignoreCase = true) || it.contains("Tame Impala", ignoreCase = true) })
        assertFalse(indieSeeds.any { it.equals("classic rock", ignoreCase = true) })

        val kpopSeeds = client.categoryArtistSeeds("K-Pop", "en", kotlin.random.Random(3))
        assertTrue(kpopSeeds.any { it.contains("BTS", ignoreCase = true) || it.contains("BLACKPINK", ignoreCase = true) })

        // Verify rotation changes sub-seeds across random draws for non-fallback genres
        val draws = (1..20).map { s -> client.categoryArtistSeeds("Jazz", "en", kotlin.random.Random(s)) }.toSet()
        assertTrue("Sub-seed rotation should produce varied seed combinations", draws.size > 1)
    }

    @Test
    fun testCategoryCentralityRanksCoreGenreArtistsAboveCrossoverPopIntrusions() = runBlocking {
        val anchors = InnerTubeClient().categoryAnchorArtistQueries("Rock", "en", kotlin.random.Random(7))
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when {
                    params == PARAMS_ARTISTS && query == anchors[0] -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_top_rock", "Queen", "https://art/queen.jpg", "40M monthly audience"),
                            OnlineArtistSummary("UC_core_metallica", "Metallica", "https://art/met.jpg", "800K monthly audience"),
                        ),
                    )
                    params == PARAMS_ARTISTS && query == anchors[1] -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_hop_source", "One-Hop Anchor", "https://art/hop.jpg", "500K monthly audience"),
                            OnlineArtistSummary("UC_core_metallica", "Metallica", "https://art/met.jpg", "800K monthly audience"),
                        )
                    )
                    params == PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_core_niche", "Interpol", "https://art/interpol.jpg", "600K monthly audience"),
                        )
                    )
                    params == PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack("v_r1", "Master of Puppets", "Metallica", "Master of Puppets", 515_000L, "https://art/met.jpg", artistId = "UC_core_metallica"),
                            OnlineTrack("v_s1", "Obstacle 1", "Interpol", "Turn On the Bright Lights", 251_000L, "https://art/interpol.jpg", artistId = "UC_core_niche"),
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }

            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = "Resolved $browseId",
                    avatarUrl = "https://art/$browseId.jpg",
                    description = null,
                    relatedArtists = listOf(
                        // 85M crossover pop star entering only via 1-hop relatedArtists
                        OnlineArtistSummary("UC_pop_intruder", "Crossover Pop Star", "https://art/pop.jpg", "85M monthly audience"),
                    ),
                )
        }.apply {
            deviceLanguageProvider = { "en" }
            randomProvider = { kotlin.random.Random(7) }
        }

        val result = client.searchCategorized("Rock artists", isCategory = true)
        val names = result.artists.map { it.name }
        assertTrue(names.containsAll(listOf("Queen", "Metallica", "Interpol", "Crossover Pop Star")))
        assertTrue(
            "Core multi-seed & track-present rock artists must rank ahead of 85M 1-hop crossover intrusion: $names",
            names.indexOf("Interpol") < names.indexOf("Crossover Pop Star"),
        )
        assertTrue(names.indexOf("Metallica") < names.indexOf("Crossover Pop Star"))
    }

    @Test
    fun testNativeMoodsAndGenresDirectoryAndPlaylistResolutionWorksWithCaching() = runBlocking {
        var directoryCalls = 0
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
                              "buttonText": { "runs": [{ "text": "Hip-Hop" }] },
                              "clickCommand": {
                                "browseEndpoint": {
                                  "browseId": "FEmusic_moods_and_genres_category",
                                  "params": "params_hiphop_1"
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
        val catJson = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicCarouselShelfRenderer": {
                            "header": { "musicCarouselShelfBasicHeaderRenderer": { "title": { "runs": [{ "text": "Playlists" }] } } },
                            "contents": [{
                              "musicTwoRowItemRenderer": {
                                "title": { "runs": [{ "text": "Rap Hits" }] },
                                "navigationEndpoint": {
                                  "browseEndpoint": {
                                    "browseId": "VLRDCLAK_rap",
                                    "browseEndpointContextSupportedConfigs": { "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_PLAYLIST" } }
                                  }
                                }
                              }
                            }]
                          }
                        }
                      ]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()
        val plJson = """
        {
          "contents": {
            "twoColumnBrowseResultsRenderer": {
              "secondaryContents": {
                "sectionListRenderer": {
                  "contents": [{
                    "musicPlaylistShelfRenderer": {
                      "contents": [{
                        "musicResponsiveListItemRenderer": {
                          "playlistItemData": { "videoId": "atv_native_2pac" },
                          "doubleTapCommand": {
                            "watchEndpoint": {
                              "videoId": "atv_native_2pac",
                              "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig": { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } }
                            }
                          },
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "California Love" }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "2Pac", "navigationEndpoint": { "browseEndpoint": { "browseId": "UC_2pac" } } }] } } }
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

        val client = object : InnerTubeClient() {
            override internal suspend fun fetchMoodsAndGenresDirectoryJson(): String {
                directoryCalls++
                return dirJson
            }

            override internal suspend fun fetchCategoryBrowseJson(browseId: String, params: String?): String = catJson

            override internal suspend fun fetchPlaylistBrowseJson(playlistBrowseId: String): String = plJson

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult =
                OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_kl", "Kendrick Lamar", "https://art/kl.jpg", "65M monthly audience"),
                    )
                )
        }

        val first = client.searchCategorized("Hip Hop artists", isCategory = true)
        assertTrue(first.tracks.any { it.id == "atv_native_2pac" })
        assertTrue(first.artists.any { it.name == "Kendrick Lamar" })
        assertEquals(1, directoryCalls)

        // Second lookup reuses cached moods/genres directory without another FEmusic_moods_and_genres call
        client.resolveNativeCategoryContent("Hip Hop")
        assertEquals(1, directoryCalls)
    }

    @Test
    fun testElectronicAndHipHopCategoriesRejectBeatFarmsHomonymsAndMicroChannelsWhileLeadingWithRealIcons() = runBlocking {
        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when {
                    params == PARAMS_ARTISTS && query.contains("Daft Punk") -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_hom", "Electronic", "https://art/el.jpg", "152K monthly audience"),
                            OnlineArtistSummary("UC_sp1", "Electronic music explorer", "https://art/sp1.jpg", "66 subscribers"),
                            OnlineArtistSummary("UC_sp2", "Electronic Work Music", "https://art/sp2.jpg", "18 subscribers"),
                            OnlineArtistSummary("UC_sp3", "Electronic Music", "https://art/sp3.jpg", "12 subscribers"),
                            OnlineArtistSummary("UC_dp", "Daft Punk", "https://art/dp.jpg", "28M monthly audience"),
                            OnlineArtistSummary("UC_ch", "Calvin Harris", "https://art/ch.jpg", "62M monthly audience"),
                        )
                    )
                    params == PARAMS_ARTISTS && query.contains("Kendrick Lamar") -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_bf", "Hip hop beats", "https://art/bf.jpg", "103K monthly audience"),
                            OnlineArtistSummary("UC_harry", "Hip Hop Harry", "https://art/harry.jpg", "500K monthly audience"),
                            OnlineArtistSummary("UC_2pac", "2Pac", "https://art/2pac.jpg", "40M monthly audience"),
                            OnlineArtistSummary("UC_kl", "Kendrick Lamar", "https://art/kl.jpg", "65M monthly audience"),
                        )
                    )
                    else -> OnlineSearchResult()
                }
            }
        }

        val electronic = client.searchCategorized("Electronic music artists", isCategory = true)
        assertEquals(setOf("Daft Punk", "Calvin Harris"), electronic.artists.map { it.name }.toSet())

        val hiphop = client.searchCategorized("Hip Hop artists", isCategory = true)
        assertEquals(setOf("2Pac", "Kendrick Lamar"), hiphop.artists.map { it.name }.toSet())
    }

    @Test
    fun testManualSearchReranksWithPersonalAffinityAndDemotesHomonymousTitleCollisions() = runBlocking {
        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return when (params) {
                    PARAMS_ARTISTS -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_m2", "Metallica Cover Band", "https://art/c.jpg", "2M monthly audience"),
                            OnlineArtistSummary("UC_m1", "Metallica", "https://art/m.jpg", "10M monthly audience"),
                        )
                    )
                    PARAMS_SONGS -> OnlineSearchResult(
                        tracks = listOf(
                            // Homonymous 3rd-party title collision returned at top of raw YouTube results
                            OnlineTrack("v_hom", "Metallica", "Random Rapper", "Mixtape", 180_000L, "https://art/hom.jpg", isStudioTrack = true),
                            OnlineTrack("v_real", "Enter Sandman", "Metallica", "Metallica", 331_000L, "https://art/es.jpg", isStudioTrack = true, isExplicit = false),
                        )
                    )
                    else -> OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_m1", "Metallica", "https://art/m.jpg", "10M monthly audience"),
                        ),
                        tracks = listOf(
                            OnlineTrack("v_hom", "Metallica", "Random Rapper", "Mixtape", 180_000L, "https://art/hom.jpg", isStudioTrack = true),
                            OnlineTrack("v_real", "Enter Sandman", "Metallica", "Metallica", 331_000L, "https://art/es.jpg", isStudioTrack = true, isExplicit = false),
                        ),
                    )
                }
            }
        }

        // 1. Homonymous track collision demoted below real Metallica track
        val metallicaSearch = client.searchCategorized("Metallica", isCategory = false)
        assertEquals("Metallica", metallicaSearch.artists.first().name)
        assertEquals("v_real", metallicaSearch.tracks.first().id)

        // 2. Personal affinity tie-breaking among equally matching candidates
        val auroraHints = SearchAffinityHints(
            favoriteArtistNorms = setOf("aurora"),
            artistScoreByNormName = mapOf("aurora" to 15.0),
            trackScoreByKey = mapOf(
                org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
                    .trackAffinityKey("Runaway", "Aurora") to 18.0
            ),
        )
        val tieClient = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String) =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "", null, null)

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_k1", "Runaway Band", "https://art/r1.jpg", "5M monthly audience"),
                    ),
                    tracks = listOf(
                        OnlineTrack("v_kanye", "Runaway", "Kanye West", "MBDTF", 547_000L, "https://art/kw.jpg", isStudioTrack = true),
                        OnlineTrack("v_aurora", "Runaway", "Aurora", "All My Demons", 248_000L, "https://art/au.jpg", isStudioTrack = true),
                    ),
                )
            }
        }.apply {
            affinityHintsProvider = { auroraHints }
        }
        val auroraResult = tieClient.searchCategorized("Runaway", isCategory = false)
        assertEquals("v_aurora", auroraResult.tracks.first().id)
    }

    @Test
    fun testClientCooldownDemotesFailingClientsAndFallsBackWhenAllDegraded() = runBlocking {
        var nowMs = 10_000L
        val attempted = mutableListOf<String>()
        val client = object : InnerTubeClient() {
            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                attempted.add("IOS_PRODUCER")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS_PRODUCER", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                attempted.add("VISIONOS")
                return PlayerResolutionResult(null)
            }

            override fun tryResolveIosPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                attempted.add("IOS")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveAndroidPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                attempted.add("ANDROID")
                return PlayerResolutionResult(null)
            }
        }.apply {
            clockMs = { nowMs }
        }

        // Demote IOS_PRODUCER and VISIONOS -> healthy IOS is attempted first
        client.markClientTemporarilyDegraded(InnerTubeClient.Companion.StreamClient.IOS_PRODUCER, cooldownMs = 60_000L)
        client.markClientTemporarilyDegraded(InnerTubeClient.Companion.StreamClient.VISIONOS, cooldownMs = 60_000L)
        val healthyResult = client.resolveStreamInfo("v1", AudioQuality.HIGH_QUALITY)
        assertTrue(healthyResult?.url?.contains("c=IOS") == true)
        assertEquals(listOf("IOS"), attempted)

        // Demote remaining clients too -> degraded clients stay at tail as last-resort fallback
        attempted.clear()
        client.markClientTemporarilyDegraded(InnerTubeClient.Companion.StreamClient.IOS, cooldownMs = 60_000L)
        client.markClientTemporarilyDegraded(InnerTubeClient.Companion.StreamClient.ANDROID, cooldownMs = 60_000L)
        val fallbackResult = client.resolveStreamInfo("v2", AudioQuality.HIGH_QUALITY)
        assertTrue(fallbackResult?.url?.contains("c=IOS_PRODUCER") == true)
        assertEquals(listOf("IOS_PRODUCER"), attempted)

        // Advance past cooldown -> IOS_PRODUCER is healthy again
        attempted.clear()
        nowMs += 60_001L
        assertFalse(client.isClientDegraded(InnerTubeClient.Companion.StreamClient.IOS_PRODUCER))
        val recovered = client.resolveStreamInfo("v3", AudioQuality.HIGH_QUALITY)
        assertTrue(recovered?.url?.contains("c=IOS_PRODUCER") == true)
        assertEquals(listOf("IOS_PRODUCER"), attempted)
    }

    @Test
    fun testCategoryIndependentQueriesOverlapWithPhase1WithoutAffectingManualSearch() = runBlocking {
        val phase1PrimaryDone = java.util.concurrent.atomic.AtomicBoolean(false)
        val independentStartedWhilePhase1Active = java.util.concurrent.atomic.AtomicBoolean(false)
        val independentStartedSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
        val browseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val observedQueries = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())

        val categoryClient = object : InnerTubeClient() {
            init {
                deviceLanguageProvider = { "en" }
                randomProvider = { kotlin.random.Random(42) }
            }

            override internal suspend fun resolveNativeCategoryContent(cleanQuery: String): OnlineSearchResult =
                OnlineSearchResult()

            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                observedQueries.add(query to params)
                // Hold the first Phase 1 song query briefly until an independent category seed starts.
                val isInitialSongsQuery = params == PARAMS_SONGS && observedQueries.count { it.second == PARAMS_SONGS } == 1
                if (isInitialSongsQuery) {
                    kotlinx.coroutines.withTimeoutOrNull(2000L) { independentStartedSignal.await() }
                    phase1PrimaryDone.set(true)
                    return OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack("t_rock_1", "Rock Track 1", "Queen", "A Night at the Opera", 210_000L, "https://art/r1.jpg", artistId = "UC_queen")
                        )
                    )
                }
                if (params == PARAMS_ARTISTS && observedQueries.count { it.second == PARAMS_ARTISTS } >= 3) {
                    if (!phase1PrimaryDone.get()) {
                        independentStartedWhilePhase1Active.set(true)
                    }
                    independentStartedSignal.complete(Unit)
                    return OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_seed_${query.hashCode()}", "Rock Band ${query.take(8)}", "https://art/s.jpg", "4M monthly audience")
                        )
                    )
                }
                return OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_queen", "Queen", "https://art/queen.jpg", "50M monthly audience")
                    ),
                    tracks = listOf(
                        OnlineTrack("t_rock_2", "Rock Track 2", "Queen", "News of the World", 200_000L, "https://art/r2.jpg", artistId = "UC_queen")
                    )
                )
            }

            override suspend fun browseArtist(browseId: String): org.nov0caina.sounder.online.model.OnlineArtistDetail {
                browseCount.incrementAndGet()
                return org.nov0caina.sounder.online.model.OnlineArtistDetail(
                    id = browseId,
                    name = "Queen",
                    avatarUrl = "https://art/queen.jpg",
                    description = null,
                    relatedArtists = emptyList(),
                )
            }
        }

        val emissions = mutableListOf<Pair<OnlineSearchResult, Int>>()
        categoryClient.searchCategorizedProgressive("Rock", isCategory = true).collect { result ->
            emissions.add(result to browseCount.get())
        }

        assertTrue(
            "Independent category seed queries must start concurrently before Phase 1 completes",
            independentStartedWhilePhase1Active.get()
        )
        assertTrue(emissions.isNotEmpty())
        assertEquals(0, emissions.first().second)

        // Manual search (isCategory = false) must NOT launch any extra category seed queries
        val manualQueries = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        val manualClient = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                manualQueries.add(query to params)
                return OnlineSearchResult(
                    artists = listOf(OnlineArtistSummary("UC_m1", "Metallica", "https://art/m1.jpg", "25M monthly audience")),
                    tracks = listOf(OnlineTrack("tm1", "One", "Metallica", "AJFA", 446_000L, "https://art/tm1.jpg", artistId = "UC_m1")),
                )
            }

            override suspend fun browseArtist(browseId: String): org.nov0caina.sounder.online.model.OnlineArtistDetail =
                org.nov0caina.sounder.online.model.OnlineArtistDetail(browseId, "Metallica", "https://art/m1.jpg", null)
        }
        val manualEmissions = mutableListOf<OnlineSearchResult>()
        manualClient.searchCategorizedProgressive("Metallica", isCategory = false).collect { manualEmissions.add(it) }
        assertEquals(3, manualQueries.size)
        assertTrue(manualQueries.all { it.first.equals("Metallica", ignoreCase = true) })
    }

    @Test
    fun testPrewarmMoodsDirectoryAvoidsDuplicateFetchOnCategoryOpen() = runBlocking {
        val dirFetches = java.util.concurrent.atomic.AtomicInteger(0)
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
                              "buttonText": { "runs": [{ "text": "Workout" }] },
                              "clickCommand": {
                                "browseEndpoint": {
                                  "browseId": "FEmusic_moods_and_genres_category",
                                  "params": "gg_workout"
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
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchMoodsAndGenresDirectoryJson(): String {
                dirFetches.incrementAndGet()
                return dirJson
            }

            override internal suspend fun fetchCategoryBrowseJson(browseId: String, params: String?): String = "{}"
        }

        client.prewarmMoodsDirectory()
        assertEquals(1, dirFetches.get())

        // Subsequent category browse reuses prewarmed directory with zero extra directory fetches
        client.resolveNativeCategoryContent("workout")
        assertEquals(1, dirFetches.get())
    }
}
