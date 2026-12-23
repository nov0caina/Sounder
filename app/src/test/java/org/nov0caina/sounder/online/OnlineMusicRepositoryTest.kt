package org.nov0caina.sounder.online

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.RecentArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.repository.OnlineMusicRepositoryImpl

class OnlineMusicRepositoryTest {

    private class FakeRecentArtistsDao : RecentArtistsDao {
        private val list = mutableListOf<RecentArtistEntity>()
        private val flow = MutableStateFlow<List<RecentArtistEntity>>(emptyList())

        override fun getRecentArtistsFlow(): Flow<List<RecentArtistEntity>> = flow

        override suspend fun getRecentArtists(): List<RecentArtistEntity> = list

        override suspend fun insertOrUpdate(artist: RecentArtistEntity) {
            list.removeAll { it.id == artist.id }
            list.add(0, artist)
            pruneOldArtists()
        }

        override suspend fun pruneOldArtists() {
            list.sortByDescending { it.lastViewedAt }
            while (list.size > 20) {
                list.removeAt(list.size - 1)
            }
            flow.value = list.toList()
        }

        override suspend fun recordArtistVisit(artist: RecentArtistEntity) {
            insertOrUpdate(artist)
        }

        override suspend fun deleteById(artistId: String) {
            list.removeAll { it.id == artistId }
            flow.value = list.toList()
        }

        override suspend fun deleteByName(name: String) {
            list.removeAll { it.name.equals(name, ignoreCase = true) }
            flow.value = list.toList()
        }

        override suspend fun clearAll() {
            list.clear()
            flow.value = emptyList()
        }
    }

    @Test
    fun testCacheAndRetrieveTrack() = runTest {
        val repo = OnlineMusicRepositoryImpl(InnerTubeClient())
        val track = OnlineTrack(
            id = "test_1",
            title = "Test Song",
            artist = "Test Artist",
            album = "Test Album",
            durationMs = 180000,
            artworkUrl = "https://example.com/art.jpg"
        )

        repo.cacheTrack(track)
        val cached = repo.getCachedTrack("test_1")

        assertNotNull(cached)
        assertEquals("Test Song", cached?.title)
        assertEquals("3:00", cached?.formattedDuration())
    }

    @Test
    fun testRecentArtistsDaoCapAndSorting() = runTest {
        val fakeDao = FakeRecentArtistsDao()
        val repo = OnlineMusicRepositoryImpl(
            client = InnerTubeClient(),
            recentArtistsDao = fakeDao
        )

        // Insert 25 artists
        for (i in 1..25) {
            repo.recordRecentArtist(
                RecentArtist(
                    id = "artist_$i",
                    name = "Artist $i",
                    avatarUrl = "https://example.com/avatar_$i.jpg",
                    subtitle = "Genre $i"
                )
            )
        }

        val recents = repo.recentArtists.first()
        // Must be capped at 20
        assertEquals(20, recents.size)
        // Most recent must be artist_25
        assertEquals("artist_25", recents.first().id)
        assertEquals("Artist 25", recents.first().name)
    }

    @Test
    fun testBrowseArtistRecordsRecentArtist() = runTest {
        val fakeDao = FakeRecentArtistsDao()
        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String): OnlineArtistDetail {
                return OnlineArtistDetail(
                    id = browseId,
                    name = "Rammstein",
                    avatarUrl = "https://example.com/rammstein.jpg",
                    description = "German Band",
                    topSongs = listOf(
                        OnlineTrack("s1", "Du Hast", "Rammstein", "Sehnsucht", 234000, null)
                    )
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client, recentArtistsDao = fakeDao)
        val detail = repo.browseArtist("UC_rammstein")

        assertEquals("Rammstein", detail.name)
        val recents = repo.recentArtists.first()
        assertEquals(1, recents.size)
        assertEquals("UC_rammstein", recents[0].id)
        assertEquals("Rammstein", recents[0].name)
    }

    @Test
    fun testSearchCategorizedUsesInMemoryCacheUntilForceRefresh() = runTest {
        var clientCalls = 0
        val client = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(
                query: String,
                isCategory: Boolean
            ): Flow<OnlineSearchResult> = flow {
                clientCalls++
                emit(
                    OnlineSearchResult(
                        tracks = listOf(
                            OnlineTrack("t_$clientCalls", "Track $clientCalls", "Artist", "Album", 200_000L, null)
                        )
                    )
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        val first = repo.searchCategorized("Metal", isCategory = true)
        val cached = repo.searchCategorized("Metal", isCategory = true)
        assertEquals(1, clientCalls)
        assertEquals(first, cached)

        val refreshed = repo.searchCategorized("Metal", isCategory = true, forceRefresh = true)
        assertEquals(2, clientCalls)
        assertEquals("Track 2", refreshed.tracks.first().title)
    }

    @Test
    fun testSingleShotSearchHoldsLoadingUntilPhase2CompletesAndPopulatesCache() = runTest {
        val phase1Delivered = CompletableDeferred<Unit>()
        val allowPhase2 = CompletableDeferred<Unit>()
        val phase1Result = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_1", "Focus", "https://art/1.jpg", "172K monthly audience")),
            tracks = listOf(OnlineTrack("v1", "Track 1", "Focus", "Album", 180_000L, null))
        )
        val phase2Result = OnlineSearchResult(
            artists = phase1Result.artists + (2..55).map { i ->
                OnlineArtistSummary("UC_$i", "Artist $i", "https://art/$i.jpg", "${i}K monthly audience")
            },
            tracks = phase1Result.tracks + OnlineTrack("v2", "Track 2", "Artist 2", "Album 2", 200_000L, null)
        )

        val client = object : InnerTubeClient() {
            override fun searchCategorizedProgressive(
                query: String,
                isCategory: Boolean
            ): Flow<OnlineSearchResult> = flow {
                emit(phase1Result)
                phase1Delivered.complete(Unit)
                allowPhase2.await()
                emit(phase2Result)
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        val job = launch {
            repo.searchCategorized("Focus", isCategory = true)
        }
        phase1Delivered.await()

        // After Phase 1 only, loading stays true and results remain empty until Phase 2 completes
        assertTrue(repo.isSearching.value)
        assertTrue(repo.categorizedResults.value.artists.isEmpty())
        assertTrue(repo.categorizedResults.value.tracks.isEmpty())

        allowPhase2.complete(Unit)
        job.join()

        assertFalse(repo.isSearching.value)
        assertEquals(55, repo.categorizedResults.value.artists.size)
        assertEquals(2, repo.categorizedResults.value.tracks.size)
        val fromCache = repo.searchCategorized("Focus", isCategory = true)
        assertEquals(55, fromCache.artists.size)
    }

    @Test
    fun testStreamInfoCacheReusesUrlIsolatesQualitiesRespectsExpiryAndEvicts() = runTest {
        var nowMs = 1_000_000L
        var calls = 0
        val client = object : InnerTubeClient() {
            override suspend fun resolveStreamInfo(
                videoId: String,
                quality: AudioQuality,
                title: String?,
                artist: String?,
            ): StreamInfo {
                calls++
                return when {
                    quality == AudioQuality.DATA_SAVER ->
                        StreamInfo(url = "https://cdn.example.com/audio?id=$videoId&q=low&call=$calls", durationMs = 200_000L)
                    videoId == "v_exp" ->
                        StreamInfo(url = "https://rr.googlevideo.com/videoplayback?expire=1100&call=$calls", durationMs = 180_000L)
                    else ->
                        StreamInfo(url = "https://cdn.example.com/audio?id=$videoId&q=high&call=$calls", durationMs = 210_000L)
                }
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client).apply { clockMs = { nowMs } }

        // First resolution populates cache; repeated info and url calls hit cache without extra network calls
        val firstHigh = repo.resolveStreamInfo("v1", AudioQuality.HIGH_QUALITY)
        val cachedInfo = repo.resolveStreamInfo("v1", AudioQuality.HIGH_QUALITY)
        val cachedUrl = repo.resolveStreamUrl("v1", AudioQuality.HIGH_QUALITY)
        assertEquals(1, calls)
        assertEquals(firstHigh, cachedInfo)
        assertEquals(firstHigh?.url, cachedUrl)

        // Different quality uses isolated cache entry
        val firstLow = repo.resolveStreamInfo("v1", AudioQuality.DATA_SAVER)
        assertEquals(2, calls)
        assertTrue(firstLow?.url?.contains("q=low") == true)

        // Explicit expire=1100s with 60s safety margin expires at 1,040,000 ms
        val expInitial = repo.resolveStreamInfo("v_exp", AudioQuality.HIGH_QUALITY)
        assertEquals(3, calls)
        nowMs = 1_039_999L
        assertEquals(expInitial, repo.resolveStreamInfo("v_exp", AudioQuality.HIGH_QUALITY))
        assertEquals(3, calls)
        nowMs = 1_040_000L
        val expRefreshed = repo.resolveStreamInfo("v_exp", AudioQuality.HIGH_QUALITY)
        assertEquals(4, calls)
        assertFalse(expRefreshed?.url == expInitial?.url)

        // Default 10-minute TTL without expire param
        nowMs = 1_000_000L
        val ttlInitial = repo.resolveStreamInfo("v_ttl", AudioQuality.HIGH_QUALITY)
        assertEquals(5, calls)
        nowMs = 1_599_999L
        assertEquals(ttlInitial, repo.resolveStreamInfo("v_ttl", AudioQuality.HIGH_QUALITY))
        assertEquals(5, calls)
        nowMs = 1_600_000L
        repo.resolveStreamInfo("v_ttl", AudioQuality.HIGH_QUALITY)
        assertEquals(6, calls)

        // Manual eviction clears across qualities
        repo.evictStreamCache("v1")
        repo.resolveStreamInfo("v1", AudioQuality.HIGH_QUALITY)
        repo.resolveStreamInfo("v1", AudioQuality.DATA_SAVER)
        assertEquals(8, calls)
    }

    @Test
    fun testQueryCategorizedHitsCacheAndQuickQueryReturnsPhase1WithoutPollutingFullCache() = runTest {
        var categorizedCalls = 0
        var phase2Reached = false
        val allowPhase2 = CompletableDeferred<Unit>()
        val phase1Result = OnlineSearchResult(
            tracks = listOf(OnlineTrack("q1", "Quick Track", "Artist", "Album", 180_000L, null))
        )
        val phase2Result = OnlineSearchResult(
            tracks = phase1Result.tracks + OnlineTrack("q2", "Phase 2 Track", "Artist", "Album", 190_000L, null)
        )

        val client = object : InnerTubeClient() {
            override suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult {
                categorizedCalls++
                return phase2Result
            }

            override fun searchCategorizedProgressive(query: String, isCategory: Boolean): Flow<OnlineSearchResult> = flow {
                emit(phase1Result)
                allowPhase2.await()
                phase2Reached = true
                emit(phase2Result)
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)

        // Quick query returns Phase 1 immediately without waiting on Phase 2 and caches quick result separately
        val quick1 = repo.queryQuickCategorized("artist radio")
        val quick2 = repo.queryQuickCategorized("artist radio")
        assertFalse(phase2Reached)
        assertEquals(1, quick1.tracks.size)
        assertEquals("q1", quick2.tracks.first().id)

        // Full queryCategorized must NOT reuse Phase-1 quick cache; it runs full search then caches hits
        val full1 = repo.queryCategorized("artist radio")
        val full2 = repo.queryCategorized("artist radio")
        assertEquals(1, categorizedCalls)
        assertEquals(2, full1.tracks.size)
        assertEquals(2, full2.tracks.size)
        allowPhase2.complete(Unit)
    }

    @Test
    fun testResolveStreamInfoUpdatesCachedTrackDurationWhenSelfHealed() = runTest {
        val client = object : InnerTubeClient() {
            override suspend fun resolveStreamInfo(
                videoId: String,
                quality: AudioQuality,
                title: String?,
                artist: String?,
            ): StreamInfo {
                return StreamInfo(
                    url = "https://atv.cdn/stream",
                    durationMs = 215_000L,
                    resolvedVideoId = "new_atv_id",
                    musicVideoType = "MUSIC_VIDEO_TYPE_ATV",
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)
        repo.cacheTrack(
            OnlineTrack(
                id = "legacy_omv_id",
                title = "Song",
                artist = "Artist",
                album = "Album",
                durationMs = 290_000L,
                artworkUrl = null,
            )
        )

        val info = repo.resolveStreamInfo("legacy_omv_id", AudioQuality.HIGH_QUALITY, "Song", "Artist")
        assertNotNull(info)
        assertEquals("new_atv_id", info?.resolvedVideoId)
        assertEquals(215_000L, repo.getCachedTrack("legacy_omv_id")?.durationMs)
    }

    @Test
    fun testGetTrackRadioCachesResultsAppliesExclusionsAndBridgesLocalTracks() = runTest {
        var nowMs = 1_000_000L
        var radioCalls = 0
        var counterpartCalls = 0

        val client = object : InnerTubeClient() {
            override suspend fun findAtvCounterpart(
                title: String,
                artist: String?,
                excludeVideoId: String?
            ): OnlineTrack {
                counterpartCalls++
                return OnlineTrack("dQw4w9WgXcQ", title, artist ?: "Artist", "Album", 200_000L, null)
            }

            override suspend fun fetchWatchNextRadio(
                videoId: String,
                playlistId: String,
                maxTracks: Int
            ): List<OnlineTrack> {
                radioCalls++
                return listOf(
                    OnlineTrack("r_ok_111111", "Good Radio", "Peer Artist", null, 200_000L, null),
                    OnlineTrack("r_ex_222222", "Blocked Radio", "Blocked Artist", null, 200_000L, null),
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client).apply { clockMs = { nowMs } }
        val exclusion = RecommendationExclusionFilter(
            listOf(
                ExcludedRecommendationEntity.fromArtist(
                    OnlineArtistSummary("UC_blk", "Blocked Artist", null, null)
                )
            )
        )

        // Local synthetic UID bridges via findAtvCounterpart -> fetchWatchNextRadio
        val localSeed = OnlineTrack("auxio-local-uuid-1234", "Local Song", "Local Band", null, 200_000L, null)
        val radio1 = repo.getTrackRadio(localSeed, maxTracks = 20, exclusionFilter = exclusion)
        val radio2 = repo.getTrackRadio(localSeed, maxTracks = 20, exclusionFilter = exclusion)

        assertEquals(1, counterpartCalls)
        assertEquals(1, radioCalls)
        assertEquals(listOf("r_ok_111111"), radio1.map { it.id })
        assertEquals(listOf("r_ok_111111"), radio2.map { it.id })

        // Cache expiry triggers fresh fetch
        nowMs += 31L * 60L * 1000L
        repo.getTrackRadio(localSeed, maxTracks = 20, exclusionFilter = exclusion)
        assertEquals(2, radioCalls)
        assertEquals(1, counterpartCalls)
    }

    @Test
    fun testResolveFreshStreamInfoEvictsStaleCacheAndRotatesClients() = runTest {
        val calls = mutableListOf<String>()
        val client = object : InnerTubeClient() {
            override fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("VISIONOS")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=VISIONOS&call=${calls.size}", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("IOS_PRODUCER")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS_PRODUCER&call=${calls.size}", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveIosPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("IOS")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS&call=${calls.size}", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveAndroidPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("ANDROID")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=ANDROID&call=${calls.size}", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveAlternativeTrack(
                title: String,
                artist: String?,
                quality: AudioQuality,
                excludeVideoId: String
            ): StreamInfo {
                calls.add("ALT")
                return StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS_PRODUCER&alt=1", resolvedVideoId = "alt_$excludeVideoId")
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)

        // Initial resolution hits cache cleanly via primary IOS_PRODUCER and tracks last resolved URL
        val initial = repo.resolveStreamInfo("v_rot", AudioQuality.HIGH_QUALITY, "Song", "Artist")
        assertEquals(listOf("IOS_PRODUCER"), calls)
        assertEquals(initial?.url, repo.resolveStreamUrl("v_rot", AudioQuality.HIGH_QUALITY))
        assertEquals(initial?.url, repo.getLastResolvedStreamUrl("v_rot"))

        // First fresh retry avoids IOS_PRODUCER and tries VISIONOS immediately
        val retry1 = repo.resolveFreshStreamInfo(
            trackId = "v_rot",
            title = "Song",
            artist = "Artist",
            failedUrl = initial?.url,
            attempt = 1,
        )
        assertEquals(listOf("IOS_PRODUCER", "VISIONOS"), calls)
        assertTrue(retry1?.url?.contains("c=VISIONOS") == true)
        assertEquals(retry1?.url, repo.resolveStreamUrl("v_rot", AudioQuality.HIGH_QUALITY))
        assertEquals(retry1?.url, repo.getLastResolvedStreamUrl("v_rot"))

        // Attempt 2 prioritizes alternate official ATV track
        val retry2 = repo.resolveFreshStreamInfo(
            trackId = "v_rot",
            title = "Song",
            artist = "Artist",
            failedUrl = retry1?.url,
            attempt = 2,
        )
        assertEquals(listOf("IOS_PRODUCER", "VISIONOS", "ALT"), calls)
        assertEquals("alt_v_rot", retry2?.resolvedVideoId)

        // Fresh retry after a VISIONOS failure rotates immediately to IOS_PRODUCER
        calls.clear()
        val retryFromVisionOs = repo.resolveFreshStreamInfo(
            trackId = "v_rot_2",
            title = "Song 2",
            artist = "Artist 2",
            failedUrl = "https://rr.googlevideo.com/videoplayback?c=VISIONOS",
            attempt = 1,
        )
        assertEquals(listOf("IOS_PRODUCER"), calls)
        assertTrue(retryFromVisionOs?.url?.contains("c=IOS_PRODUCER") == true)
    }

    @Test
    fun testReportStreamClientFailureAppliesBoundedSessionCooldownAndRecovers() = runTest {
        var nowMs = 1_000_000L
        val calls = mutableListOf<String>()
        val client = object : InnerTubeClient() {
            override fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("IOS_PRODUCER")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=IOS_PRODUCER&id=$videoId", resolvedVideoId = videoId)
                )
            }

            override fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult {
                calls.add("VISIONOS")
                return PlayerResolutionResult(
                    StreamInfo("https://rr.googlevideo.com/videoplayback?c=VISIONOS&id=$videoId", resolvedVideoId = videoId)
                )
            }
        }.apply {
            clockMs = { nowMs }
        }
        val repo = OnlineMusicRepositoryImpl(client = client).apply {
            clockMs = { nowMs }
        }

        // Non-403 HTTP failures do NOT demote the primary client
        repo.reportStreamClientFailure("https://rr.googlevideo.com/videoplayback?c=IOS_PRODUCER", httpCode = 503)
        val first = repo.resolveStreamInfo("t1", AudioQuality.HIGH_QUALITY)
        assertEquals(listOf("IOS_PRODUCER"), calls)
        assertEquals(first?.url, repo.getLastResolvedStreamUrl("t1"))

        // HTTP 403 demotes IOS_PRODUCER so subsequent tracks pick VISIONOS first without tripping 403 again
        calls.clear()
        repo.reportStreamClientFailure(first?.url, httpCode = 403)
        val second = repo.resolveStreamInfo("t2", AudioQuality.HIGH_QUALITY)
        assertEquals(listOf("VISIONOS"), calls)
        assertTrue(second?.url?.contains("c=VISIONOS") == true)

        // Evicting stream cache preserves getLastResolvedStreamUrl until replaced
        repo.evictStreamCache("t2")
        assertEquals(second?.url, repo.getLastResolvedStreamUrl("t2"))

        // After cooldown expires, IOS_PRODUCER resumes as primary
        nowMs += InnerTubeClient.CLIENT_COOLDOWN_MS + 1L
        calls.clear()
        val third = repo.resolveStreamInfo("t3", AudioQuality.HIGH_QUALITY)
        assertEquals(listOf("IOS_PRODUCER"), calls)
        assertTrue(third?.url?.contains("c=IOS_PRODUCER") == true)
    }

    @Test
    fun testBrowseArtistAndAlbumCoalesceConcurrentCallsRespectTtlAndStillRecordRecent() = runTest {
        var nowMs = 5_000_000L
        var artistCalls = 0
        var albumCalls = 0
        val gate = CompletableDeferred<Unit>()
        val fakeDao = FakeRecentArtistsDao()

        val client = object : InnerTubeClient() {
            override suspend fun browseArtist(browseId: String): OnlineArtistDetail {
                artistCalls++
                gate.await()
                return OnlineArtistDetail(
                    id = browseId,
                    name = "Artist #$artistCalls",
                    avatarUrl = "https://example.com/a.jpg",
                    description = null,
                )
            }

            override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail {
                albumCalls++
                gate.await()
                return OnlineAlbumDetail(
                    id = browseId,
                    title = "Album #$albumCalls",
                    artist = "Artist",
                    year = "2024",
                    coverUrl = "https://example.com/alb.jpg",
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client, recentArtistsDao = fakeDao).apply {
            clockMs = { nowMs }
        }

        // Concurrent in-flight calls coalesce to a single network fetch each
        val a1 = async { repo.browseArtist("UC_COALESCE", recordRecent = true) }
        val a2 = async { repo.browseArtist("UC_COALESCE", recordRecent = false) }
        val b1 = async { repo.browseAlbum("MPREb_COALESCE") }
        val b2 = async { repo.browseAlbum("MPREb_COALESCE") }
        delay(20)
        gate.complete(Unit)

        assertEquals("Artist #1", a1.await().name)
        assertEquals("Artist #1", a2.await().name)
        assertEquals(1, artistCalls)
        assertEquals("Album #1", b1.await().title)
        assertEquals("Album #1", b2.await().title)
        assertEquals(1, albumCalls)
        assertEquals(1, repo.recentArtists.first().size)

        // Cached hit still records recent when recordRecent == true
        repo.removeRecentArtist(RecentArtist("UC_COALESCE", "Artist #1", null, null))
        assertEquals(0, repo.recentArtists.first().size)
        repo.browseArtist("UC_COALESCE", recordRecent = true)
        assertEquals(1, artistCalls)
        assertEquals(1, repo.recentArtists.first().size)

        // Advancing past 10m expires artist cache and triggers a fresh fetch
        nowMs += 10L * 60L * 1000L + 1L
        val refreshedArtist = repo.browseArtist("UC_COALESCE", recordRecent = false)
        assertEquals("Artist #2", refreshedArtist.name)
        assertEquals(2, artistCalls)
    }

    @Test
    fun testCoalesceDoesNotLivelockWhenCreatorCancelledWithUnconfinedWaiter() = runBlocking {
        var albumCalls = 0
        val firstCallStarted = CompletableDeferred<Unit>()
        val firstCallGate = CompletableDeferred<Unit>()
        val secondCallGate = CompletableDeferred<Unit>()

        val client = object : InnerTubeClient() {
            override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail {
                val callIndex = ++albumCalls
                if (callIndex == 1) {
                    firstCallStarted.complete(Unit)
                    firstCallGate.await()
                } else {
                    secondCallGate.await()
                }
                return OnlineAlbumDetail(
                    id = browseId,
                    title = "Album #$callIndex",
                    artist = "Artist",
                    year = "2024",
                    coverUrl = null,
                )
            }
        }

        val repo = OnlineMusicRepositoryImpl(client = client)

        val job1 = launch(Dispatchers.Unconfined) {
            repo.browseAlbum("MPREb_ANR_GUARD")
        }
        firstCallStarted.await()

        val waiter2 = async(Dispatchers.Unconfined) {
            repo.browseAlbum("MPREb_ANR_GUARD")
        }

        secondCallGate.complete(Unit)
        job1.cancel()

        val resolved = withTimeout(2_000L) {
            waiter2.await()
        }
        assertEquals("Album #2", resolved.title)
        assertEquals(2, albumCalls)
    }
}
