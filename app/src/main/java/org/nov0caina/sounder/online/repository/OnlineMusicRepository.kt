package org.nov0caina.sounder.online.repository

import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.map
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.cache.CategoryResultsSnapshotCache
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.db.RecentArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.util.SongMatcher
import timber.log.Timber as L

/**
 * Repository interface for discovering online music and resolving audio stream endpoints.
 */
interface OnlineMusicRepository {
    val searchResults: StateFlow<List<OnlineTrack>>
    val categorizedResults: StateFlow<OnlineSearchResult>
    val recentArtists: Flow<List<RecentArtist>>
    val isSearching: StateFlow<Boolean>

    suspend fun search(query: String): List<OnlineTrack>
    suspend fun prewarmMoodsDirectory() {}
    suspend fun getSearchSuggestions(query: String): OnlineSearchSuggestions = OnlineSearchSuggestions.EMPTY
    suspend fun searchCategorized(query: String): OnlineSearchResult
    suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult =
        searchCategorized(query)
    suspend fun searchCategorized(query: String, isCategory: Boolean, forceRefresh: Boolean): OnlineSearchResult =
        searchCategorized(query, isCategory)
    suspend fun queryCategorized(query: String): OnlineSearchResult
    suspend fun queryQuickCategorized(query: String): OnlineSearchResult = queryCategorized(query)
    suspend fun querySongs(query: String): List<OnlineTrack> = queryCategorized(query).tracks
    suspend fun recordRecentArtist(artist: RecentArtist)
    suspend fun removeRecentArtist(artist: RecentArtist) {}
    suspend fun browseArtist(browseId: String): OnlineArtistDetail
    suspend fun browseArtist(browseId: String, recordRecent: Boolean): OnlineArtistDetail =
        browseArtist(browseId)
    suspend fun browseArtistOverview(browseId: String): OnlineArtistDetail =
        browseArtist(browseId, recordRecent = false)
    suspend fun getTrackRadio(
        seedTrack: OnlineTrack,
        maxTracks: Int = 25,
        exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
    ): List<OnlineTrack> = emptyList()
    suspend fun browseAlbum(browseId: String): OnlineAlbumDetail
    suspend fun getHomeFeed(forceRefresh: Boolean = false): org.nov0caina.sounder.online.model.HomeFeedData
    suspend fun getHomeFeed(category: String?, forceRefresh: Boolean = false): org.nov0caina.sounder.online.model.HomeFeedData
    suspend fun resolveStreamInfo(trackId: String, quality: AudioQuality, title: String? = null, artist: String? = null): StreamInfo?
    suspend fun resolveStreamInfo(trackId: String, title: String? = null, artist: String? = null): StreamInfo?
    suspend fun resolveStreamUrl(trackId: String, quality: AudioQuality, title: String? = null, artist: String? = null): String?
    suspend fun resolveStreamUrl(trackId: String, title: String? = null, artist: String? = null): String?
    suspend fun resolveFreshStreamInfo(
        trackId: String,
        title: String? = null,
        artist: String? = null,
        failedUrl: String? = null,
        attempt: Int = 1,
    ): StreamInfo? = resolveStreamInfo(trackId, title, artist)
    fun evictStreamCache(trackId: String) {}
    fun getLastResolvedStreamUrl(trackId: String): String? = null
    fun reportStreamClientFailure(failedUrl: String?, httpCode: Int? = null) {}
    fun getCachedAlbum(browseId: String): OnlineAlbumDetail? = null
    fun getCachedArtist(browseId: String): OnlineArtistDetail? = null
    fun getCachedTrack(trackId: String): OnlineTrack?
    fun cacheTrack(track: OnlineTrack)
}

@Singleton
class OnlineMusicRepositoryImpl @Inject constructor(
    private val client: InnerTubeClient,
    private val recentArtistsDao: RecentArtistsDao? = null,
    private val settings: OnlineSettings? = null,
    private val streamingCacheManager: StreamingCacheManager? = null,
    private val categorySnapshotCache: CategoryResultsSnapshotCache? = null,
) : OnlineMusicRepository {

    private val _searchResults = MutableStateFlow<List<OnlineTrack>>(emptyList())
    override val searchResults: StateFlow<List<OnlineTrack>> = _searchResults.asStateFlow()

    private val _categorizedResults = MutableStateFlow(OnlineSearchResult())
    override val categorizedResults: StateFlow<OnlineSearchResult> = _categorizedResults.asStateFlow()

    override val recentArtists: Flow<List<RecentArtist>> =
        recentArtistsDao?.getRecentArtistsFlow()?.map { entities ->
            entities.map { it.toSummary() }
        } ?: emptyFlow()

    private val _isSearching = MutableStateFlow(false)
    override val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    internal var clockMs: () -> Long = System::currentTimeMillis

    private data class TtlEntry<V>(
        val value: V,
        val expiresAtMs: Long,
    )

    private inner class BoundedTtlCache<K : Any, V : Any>(
        private val maxEntries: Int,
        private val defaultTtlMs: Long,
    ) {
        private val lock = Any()
        private val map =
            object : LinkedHashMap<K, TtlEntry<V>>(minOf(maxEntries, 32), 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, TtlEntry<V>>?): Boolean =
                    size > maxEntries
            }

        fun get(key: K): V? =
            synchronized(lock) {
                val entry = map[key] ?: return null
                if (defaultTtlMs != NO_EXPIRY_TTL && clockMs() >= entry.expiresAtMs) {
                    map.remove(key)
                    return null
                }
                entry.value
            }

        fun getAllowStale(key: K): V? =
            synchronized(lock) { map[key]?.value }

        fun put(key: K, value: V, expiresAtMs: Long = computeExpiry()) {
            synchronized(lock) {
                map[key] = TtlEntry(value, expiresAtMs)
            }
        }

        fun compute(key: K, remapping: (V?) -> V) {
            synchronized(lock) {
                val existing = map[key]?.let { entry ->
                    if (defaultTtlMs != NO_EXPIRY_TTL && clockMs() >= entry.expiresAtMs) null else entry.value
                }
                map[key] = TtlEntry(remapping(existing), computeExpiry())
            }
        }

        fun remove(key: K) {
            synchronized(lock) { map.remove(key) }
        }

        fun removeIf(predicate: (K) -> Boolean) {
            synchronized(lock) {
                val it = map.entries.iterator()
                while (it.hasNext()) {
                    if (predicate(it.next().key)) {
                        it.remove()
                    }
                }
            }
        }

        fun clear() {
            synchronized(lock) { map.clear() }
        }

        private fun computeExpiry(): Long =
            if (defaultTtlMs == NO_EXPIRY_TTL) Long.MAX_VALUE else clockMs() + defaultTtlMs
    }

    private suspend fun <K : Any, V> coalesce(
        inFlight: ConcurrentHashMap<K, CompletableDeferred<V>>,
        key: K,
        block: suspend () -> V,
    ): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            val existing = inFlight[key]
            if (existing != null) {
                if (existing.isCancelled) {
                    inFlight.remove(key, existing)
                    continue
                }
                try {
                    return existing.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (existing.isCancelled) {
                        inFlight.remove(key, existing)
                    }
                    continue
                }
            }
            val created = CompletableDeferred<V>()
            val racer = inFlight.putIfAbsent(key, created)
            if (racer != null) {
                if (racer.isCancelled) {
                    inFlight.remove(key, racer)
                    continue
                }
                try {
                    return racer.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (racer.isCancelled) {
                        inFlight.remove(key, racer)
                    }
                    continue
                }
            }
            return try {
                val result = block()
                // Remove from inFlight BEFORE completing/cancelling so Dispatchers.Main.immediate
                // waiters resumed inline cannot re-observe the finished/cancelled deferred and spin.
                inFlight.remove(key, created)
                created.complete(result)
                result
            } catch (e: CancellationException) {
                inFlight.remove(key, created)
                created.cancel(e)
                throw e
            } catch (e: Throwable) {
                inFlight.remove(key, created)
                created.completeExceptionally(e)
                throw e
            } finally {
                inFlight.remove(key, created)
            }
        }
    }

    private val trackCache = BoundedTtlCache<String, OnlineTrack>(256, NO_EXPIRY_TTL)
    private val searchCache = BoundedTtlCache<String, OnlineSearchResult>(32, SEARCH_CACHE_TTL_MS)
    private val quickSearchCache = BoundedTtlCache<String, OnlineSearchResult>(32, QUICK_SEARCH_CACHE_TTL_MS)
    private val artistDetailCache = BoundedTtlCache<String, OnlineArtistDetail>(32, ARTIST_CACHE_TTL_MS)
    private val artistOverviewCache = BoundedTtlCache<String, OnlineArtistDetail>(48, ARTIST_CACHE_TTL_MS)
    private val albumDetailCache = BoundedTtlCache<String, OnlineAlbumDetail>(48, ALBUM_CACHE_TTL_MS)
    private val homeFeedCache = BoundedTtlCache<String, org.nov0caina.sounder.online.model.HomeFeedData>(16, HOME_FEED_CACHE_TTL_MS)
    private val querySongsCache = BoundedTtlCache<String, List<OnlineTrack>>(64, QUERY_SONGS_CACHE_TTL_MS)
    private val searchSuggestionsCache = BoundedTtlCache<String, OnlineSearchSuggestions>(64, SEARCH_SUGGESTIONS_CACHE_TTL_MS)
    private val streamInfoCache = BoundedTtlCache<String, StreamInfo>(128, DEFAULT_STREAM_TTL_MS)
    private val lastResolvedStreamUrls = BoundedTtlCache<String, String>(128, DEFAULT_STREAM_TTL_MS)
    private val radioCache = BoundedTtlCache<String, List<OnlineTrack>>(48, RADIO_CACHE_TTL_MS)
    private val localAtvBridgeCache = BoundedTtlCache<String, String>(128, NO_EXPIRY_TTL)

    private val inFlightCategorizedSearch = ConcurrentHashMap<String, CompletableDeferred<OnlineSearchResult>>()
    private val inFlightQuerySongs = ConcurrentHashMap<String, CompletableDeferred<List<OnlineTrack>>>()
    private val inFlightSearchSuggestions = ConcurrentHashMap<String, CompletableDeferred<OnlineSearchSuggestions>>()
    private val inFlightArtistBrowse = ConcurrentHashMap<String, CompletableDeferred<OnlineArtistDetail>>()
    private val inFlightArtistOverview = ConcurrentHashMap<String, CompletableDeferred<OnlineArtistDetail>>()
    private val inFlightAlbumBrowse = ConcurrentHashMap<String, CompletableDeferred<OnlineAlbumDetail>>()
    private val inFlightHomeFeed = ConcurrentHashMap<String, CompletableDeferred<org.nov0caina.sounder.online.model.HomeFeedData>>()
    private val inFlightStreamInfo = ConcurrentHashMap<String, CompletableDeferred<StreamInfo?>>()
    private val inFlightRadio = ConcurrentHashMap<String, CompletableDeferred<List<OnlineTrack>>>()
    private val activeSearchSeq = AtomicLong(0L)

    private fun buildSearchCacheKey(isCategory: Boolean, query: String): String {
        val deviceLang = java.util.Locale.getDefault().language.lowercase()
        return "${isCategory}|${deviceLang}|${query.trim().lowercase()}"
    }

    override suspend fun search(query: String): List<OnlineTrack> {
        return searchCategorized(query).tracks
    }

    override suspend fun prewarmMoodsDirectory() {
        client.prewarmMoodsDirectory()
    }

    override suspend fun getSearchSuggestions(query: String): OnlineSearchSuggestions {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return OnlineSearchSuggestions.EMPTY
        val cacheKey = "${java.util.Locale.getDefault().language.lowercase()}|${trimmed.lowercase()}"
        searchSuggestionsCache.get(cacheKey)?.let { return it }
        return coalesce(inFlightSearchSuggestions, cacheKey) {
            searchSuggestionsCache.get(cacheKey)?.let { return@coalesce it }
            try {
                val result = client.fetchSearchSuggestions(trimmed)
                result.entities
                    .filterIsInstance<OnlineSearchSuggestionEntity.Song>()
                    .forEach { cacheTrack(it.track) }
                if (!result.isEmpty) {
                    searchSuggestionsCache.put(cacheKey, result)
                }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.d(e, "Failed to fetch search suggestions for: %s", trimmed)
                OnlineSearchSuggestions.EMPTY
            }
        }
    }

    override suspend fun queryCategorized(query: String): OnlineSearchResult =
        queryCategorized(query, isCategory = false)

    private suspend fun queryCategorized(query: String, isCategory: Boolean): OnlineSearchResult {
        if (query.isBlank()) return OnlineSearchResult()
        val cacheKey = buildSearchCacheKey(isCategory, query)
        searchCache.get(cacheKey)?.let { return it }
        return coalesce(inFlightCategorizedSearch, cacheKey) {
            searchCache.get(cacheKey)?.let { return@coalesce it }
            try {
                val result = client.searchCategorized(query, isCategory = isCategory)
                result.tracks.forEach(::cacheTrack)
                if (result.tracks.isNotEmpty() || result.artists.isNotEmpty()) {
                    searchCache.put(cacheKey, result)
                }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to perform online query for: %s", query)
                OnlineSearchResult()
            }
        }
    }

    override suspend fun querySongs(query: String): List<OnlineTrack> {
        if (query.isBlank()) return emptyList()
        val cacheKey = query.trim().lowercase()
        querySongsCache.get(cacheKey)?.let { return it }
        return coalesce(inFlightQuerySongs, cacheKey) {
            querySongsCache.get(cacheKey)?.let { return@coalesce it }
            try {
                val tracks = client.searchSongsLightweight(query)
                tracks.forEach(::cacheTrack)
                if (tracks.isNotEmpty()) {
                    querySongsCache.put(cacheKey, tracks)
                }
                tracks
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to perform online song query for: %s", query)
                emptyList()
            }
        }
    }

    override suspend fun queryQuickCategorized(query: String): OnlineSearchResult {
        if (query.isBlank()) return OnlineSearchResult()
        val cacheKey = buildSearchCacheKey(isCategory = false, query = query)
        searchCache.get(cacheKey)?.let { return it }
        quickSearchCache.get(cacheKey)?.let { return it }
        return try {
            val result =
                client.searchCategorizedProgressive(query, isCategory = false)
                    .firstOrNull { it.tracks.isNotEmpty() || it.artists.isNotEmpty() }
                    ?: OnlineSearchResult()
            result.tracks.forEach(::cacheTrack)
            if (result.tracks.isNotEmpty() || result.artists.isNotEmpty()) {
                quickSearchCache.put(cacheKey, result)
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Failed to perform quick online query for: %s", query)
            OnlineSearchResult()
        }
    }

    override suspend fun searchCategorized(query: String): OnlineSearchResult =
        searchCategorized(query, isCategory = false, forceRefresh = false)

    override suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult =
        searchCategorized(query, isCategory = isCategory, forceRefresh = false)

    override suspend fun searchCategorized(
        query: String,
        isCategory: Boolean,
        forceRefresh: Boolean
    ): OnlineSearchResult {
        val requestId = activeSearchSeq.incrementAndGet()
        if (query.isBlank()) {
            _isSearching.value = false
            _searchResults.value = emptyList()
            _categorizedResults.value = OnlineSearchResult()
            return OnlineSearchResult()
        }

        val cacheKey = buildSearchCacheKey(isCategory, query)
        if (!forceRefresh) {
            searchCache.get(cacheKey)?.let { cached ->
                _searchResults.value = cached.tracks
                _categorizedResults.value = cached
                _isSearching.value = false
                return cached
            }
        } else {
            searchCache.remove(cacheKey)
        }

        _isSearching.value = true
        if (!forceRefresh) {
            _searchResults.value = emptyList()
            _categorizedResults.value = OnlineSearchResult()
        }
        return try {
            if (isCategory && !forceRefresh && categorySnapshotCache != null) {
                val diskCached = withContext(Dispatchers.IO) {
                    categorySnapshotCache.readFresh(cacheKey, clockMs())
                }
                if (diskCached != null) {
                    diskCached.tracks.forEach(::cacheTrack)
                    searchCache.put(cacheKey, diskCached)
                    if (activeSearchSeq.get() == requestId) {
                        _searchResults.value = diskCached.tracks
                        _categorizedResults.value = diskCached
                    }
                    return diskCached
                }
            } else if (isCategory && forceRefresh && categorySnapshotCache != null) {
                withContext(Dispatchers.IO) {
                    categorySnapshotCache.remove(cacheKey)
                }
            }

            val finalResult = client
                .searchCategorizedProgressive(query, isCategory = isCategory)
                .lastOrNull() ?: OnlineSearchResult()
            finalResult.tracks.forEach(::cacheTrack)
            val hasResults = finalResult.tracks.isNotEmpty() || finalResult.artists.isNotEmpty()
            if (hasResults) {
                searchCache.put(cacheKey, finalResult)
            }
            if (activeSearchSeq.get() == requestId) {
                _searchResults.value = finalResult.tracks
                _categorizedResults.value = finalResult
            }
            if (isCategory && hasResults && categorySnapshotCache != null) {
                withContext(Dispatchers.IO) {
                    categorySnapshotCache.write(cacheKey, finalResult, clockMs())
                }
            }
            finalResult
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Failed to perform online search for query: %s", query)
            OnlineSearchResult()
        } finally {
            if (activeSearchSeq.get() == requestId) {
                _isSearching.value = false
            }
        }
    }

    override suspend fun recordRecentArtist(artist: RecentArtist) {
        try {
            recentArtistsDao?.recordArtistVisit(RecentArtistEntity.fromSummary(artist))
        } catch (e: Exception) {
            L.w(e, "Failed to record recent artist: %s", artist.name)
        }
    }

    override suspend fun removeRecentArtist(artist: RecentArtist) {
        try {
            val trimmedId = artist.id.trim()
            if (trimmedId.isNotEmpty()) {
                recentArtistsDao?.deleteById(trimmedId)
            } else if (artist.name.isNotBlank()) {
                recentArtistsDao?.deleteByName(artist.name.trim())
            }
        } catch (e: Exception) {
            L.w(e, "Failed to remove recent artist: %s", artist.name)
        }
    }

    override suspend fun browseArtist(browseId: String): OnlineArtistDetail =
        browseArtist(browseId, recordRecent = true)

    override suspend fun browseArtist(browseId: String, recordRecent: Boolean): OnlineArtistDetail {
        if (browseId.isBlank()) return OnlineArtistDetail(browseId, "", null, null)
        val cached = artistDetailCache.get(browseId)
        val detail =
            cached
                ?: coalesce(inFlightArtistBrowse, browseId) {
                    artistDetailCache.get(browseId)?.let { return@coalesce it }
                    val fetched = client.browseArtist(browseId)
                    fetched.topSongs.forEach(::cacheTrack)
                    if (fetched.name.isNotBlank() && fetched.id.isNotBlank()) {
                        artistDetailCache.put(browseId, fetched)
                        artistOverviewCache.put(browseId, fetched)
                    }
                    fetched
                }
        if (recordRecent && detail.id.isNotBlank() && detail.name.isNotBlank()) {
            recordRecentArtist(
                RecentArtist(
                    id = detail.id,
                    name = detail.name,
                    avatarUrl = detail.avatarUrl,
                    subtitle = detail.description?.take(60)
                )
            )
        }
        return detail
    }

    override suspend fun browseArtistOverview(browseId: String): OnlineArtistDetail {
        if (browseId.isBlank()) return OnlineArtistDetail(browseId, "", null, null)
        artistDetailCache.get(browseId)?.let { return it }
        artistOverviewCache.get(browseId)?.let { return it }
        return coalesce(inFlightArtistOverview, browseId) {
            artistDetailCache.get(browseId)?.let { return@coalesce it }
            artistOverviewCache.get(browseId)?.let { return@coalesce it }
            val detail = client.browseArtistOverview(browseId)
            detail.topSongs.forEach(::cacheTrack)
            if (detail.name.isNotBlank() && detail.id.isNotBlank()) {
                artistOverviewCache.put(browseId, detail)
            }
            detail
        }
    }

    override suspend fun getTrackRadio(
        seedTrack: OnlineTrack,
        maxTracks: Int,
        exclusionFilter: RecommendationExclusionFilter,
    ): List<OnlineTrack> {
        if (maxTracks <= 0) return emptyList()
        val resolvedVideoId = when {
            OnDeviceAffinityEngine.isYoutubeVideoId(seedTrack.id) -> seedTrack.id.trim()
            seedTrack.title.isNotBlank() -> {
                val bridgeKey = OnDeviceAffinityEngine.trackAffinityKey(seedTrack.title, seedTrack.artist)
                localAtvBridgeCache.get(bridgeKey) ?: try {
                    client.findAtvCounterpart(seedTrack.title, seedTrack.artist)?.id
                        ?.takeIf { OnDeviceAffinityEngine.isYoutubeVideoId(it) }
                        ?.also { localAtvBridgeCache.put(bridgeKey, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Failed local-to-ATV radio bridge for %s", seedTrack.title)
                    null
                }
            }
            else -> null
        } ?: return emptyList()

        val rawTracks =
            radioCache.get(resolvedVideoId)
                ?: coalesce(inFlightRadio, resolvedVideoId) {
                    radioCache.get(resolvedVideoId)?.let { return@coalesce it }
                    try {
                        val fetched = client.fetchWatchNextRadio(
                            videoId = resolvedVideoId,
                            maxTracks = maxOf(maxTracks, 25),
                        )
                        fetched.forEach(::cacheTrack)
                        if (fetched.isNotEmpty()) {
                            radioCache.put(resolvedVideoId, fetched)
                        }
                        fetched
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        L.w(e, "Failed watch-next radio fetch for %s", resolvedVideoId)
                        emptyList()
                    }
                }

        val seedArtistNorm = SongMatcher.normalizeArtist(seedTrack.artist)
        val seedArtistTitleNorm = SongMatcher.normalizeTitle(seedTrack.artist)
        return exclusionFilter.filterTracks(rawTracks)
            .filterNot { candidate ->
                if (seedArtistTitleNorm.isEmpty()) return@filterNot false
                val candTitleNorm = SongMatcher.normalizeTitle(candidate.title)
                val candArtistNorm = SongMatcher.normalizeArtist(candidate.artist)
                val sameArtist = seedArtistNorm.isNotEmpty() && candArtistNorm.isNotEmpty() &&
                    (candArtistNorm == seedArtistNorm || candArtistNorm.contains(seedArtistNorm))
                candTitleNorm == seedArtistTitleNorm && !sameArtist
            }
            .take(maxTracks)
    }

    override suspend fun browseAlbum(browseId: String): OnlineAlbumDetail {
        if (browseId.isBlank()) return OnlineAlbumDetail(browseId, "", "", null, null)
        albumDetailCache.get(browseId)?.let { return it }
        return coalesce(inFlightAlbumBrowse, browseId) {
            albumDetailCache.get(browseId)?.let { return@coalesce it }
            val detail = client.browseAlbum(browseId)
            detail.tracks.forEach(::cacheTrack)
            if (detail.title.isNotBlank() || detail.tracks.isNotEmpty()) {
                albumDetailCache.put(browseId, detail)
            }
            detail
        }
    }

    override fun getCachedAlbum(browseId: String): OnlineAlbumDetail? {
        if (browseId.isBlank()) return null
        return albumDetailCache.getAllowStale(browseId)
    }

    override fun getCachedArtist(browseId: String): OnlineArtistDetail? {
        if (browseId.isBlank()) return null
        return artistDetailCache.getAllowStale(browseId)
            ?: artistOverviewCache.getAllowStale(browseId)
    }

    override suspend fun getHomeFeed(forceRefresh: Boolean): org.nov0caina.sounder.online.model.HomeFeedData =
        getHomeFeed(category = null, forceRefresh = forceRefresh)

    override suspend fun getHomeFeed(category: String?, forceRefresh: Boolean): org.nov0caina.sounder.online.model.HomeFeedData {
        val normCat = category?.trim()?.lowercase()
        val isMainFeed = normCat.isNullOrBlank() || normCat == "all" || normCat == "todo"
        val cacheKey = if (isMainFeed) "__HOME__" else "cat:$normCat"
        if (forceRefresh) {
            homeFeedCache.remove(cacheKey)
        } else {
            homeFeedCache.get(cacheKey)?.let { return it }
        }

        return coalesce(inFlightHomeFeed, cacheKey) {
            if (!forceRefresh) {
                homeFeedCache.get(cacheKey)?.let { return@coalesce it }
            }
            val feed = if (isMainFeed) client.browseHomeFeed() else client.browseHomeFeed(category = normCat)
            feed.trendingTracks.forEach(::cacheTrack)
            feed.quickPicks.forEach(::cacheTrack)
            val hasContent =
                if (isMainFeed) {
                    feed.trendingTracks.isNotEmpty() ||
                        feed.trendingAlbums.isNotEmpty() ||
                        feed.popularArtists.isNotEmpty()
                } else {
                    feed.trendingTracks.isNotEmpty()
                }
            if (hasContent) {
                homeFeedCache.put(cacheKey, feed)
            }
            feed
        }
    }

    override suspend fun resolveStreamInfo(
        trackId: String,
        quality: AudioQuality,
        title: String?,
        artist: String?
    ): StreamInfo? {
        val cacheKey = if (trackId.isNotBlank()) "${trackId}|${quality.name}" else null
        if (cacheKey != null) {
            streamInfoCache.get(cacheKey)?.let { return it }
            return coalesce(inFlightStreamInfo, cacheKey) {
                streamInfoCache.get(cacheKey)?.let { return@coalesce it }
                resolveAndCacheStreamInfo(trackId, quality, title, artist, cacheKey)
            }
        }
        return resolveAndCacheStreamInfo(trackId, quality, title, artist, null)
    }

    private suspend fun resolveAndCacheStreamInfo(
        trackId: String,
        quality: AudioQuality,
        title: String?,
        artist: String?,
        cacheKey: String?,
    ): StreamInfo? {
        val info = client.resolveStreamInfo(trackId, quality, title, artist) ?: return null
        if (info.resolvedVideoId != null && info.resolvedVideoId != trackId) {
            streamingCacheManager?.removeCachedTrack(trackId)
        }
        if (cacheKey != null && info.url.isNotBlank()) {
            streamInfoCache.put(cacheKey, info, expiresAtMs = computeExpiryMs(info.url, clockMs()))
        }
        if (trackId.isNotBlank() && info.url.isNotBlank()) {
            lastResolvedStreamUrls.put(trackId, info.url, expiresAtMs = computeExpiryMs(info.url, clockMs()))
        }
        trackCache.get(trackId)?.let { cached ->
            val updatedDuration = when {
                info.resolvedVideoId != null && info.resolvedVideoId != trackId && info.durationMs > 0L -> info.durationMs
                cached.durationMs > 0 -> cached.durationMs
                else -> info.durationMs
            }
            trackCache.put(trackId, cached.copy(streamUrl = info.url, durationMs = updatedDuration))
        }
        return info
    }

    override suspend fun resolveStreamInfo(trackId: String, title: String?, artist: String?): StreamInfo? {
        val quality = settings?.audioQuality ?: AudioQuality.HIGH_QUALITY
        return resolveStreamInfo(trackId, quality, title, artist)
    }

    override suspend fun resolveStreamUrl(
        trackId: String,
        quality: AudioQuality,
        title: String?,
        artist: String?
    ): String? {
        return resolveStreamInfo(trackId, quality, title, artist)?.url
    }

    override suspend fun resolveStreamUrl(trackId: String, title: String?, artist: String?): String? {
        val quality = settings?.audioQuality ?: AudioQuality.HIGH_QUALITY
        return resolveStreamUrl(trackId, quality, title, artist)
    }

    override fun evictStreamCache(trackId: String) {
        if (trackId.isBlank()) return
        val prefix = "${trackId}|"
        streamInfoCache.removeIf { it.startsWith(prefix) }
    }

    override fun getLastResolvedStreamUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        return lastResolvedStreamUrls.get(trackId)
    }

    override fun reportStreamClientFailure(failedUrl: String?, httpCode: Int?) {
        client.markStreamUrlTemporarilyDegraded(failedUrl, httpCode)
    }

    override suspend fun resolveFreshStreamInfo(
        trackId: String,
        title: String?,
        artist: String?,
        failedUrl: String?,
        attempt: Int,
    ): StreamInfo? {
        val quality = settings?.audioQuality ?: AudioQuality.HIGH_QUALITY
        evictStreamCache(trackId)
        val info = client.resolveFreshStreamInfo(trackId, quality, title, artist, failedUrl, attempt)
            ?: return null
        if (info.resolvedVideoId != null && info.resolvedVideoId != trackId) {
            streamingCacheManager?.removeCachedTrack(trackId)
        }
        val cacheKey = if (trackId.isNotBlank()) "${trackId}|${quality.name}" else null
        if (cacheKey != null && info.url.isNotBlank()) {
            streamInfoCache.put(cacheKey, info, expiresAtMs = computeExpiryMs(info.url, clockMs()))
        }
        if (trackId.isNotBlank() && info.url.isNotBlank()) {
            lastResolvedStreamUrls.put(trackId, info.url, expiresAtMs = computeExpiryMs(info.url, clockMs()))
        }
        trackCache.get(trackId)?.let { cached ->
            val updatedDuration = when {
                info.resolvedVideoId != null && info.resolvedVideoId != trackId && info.durationMs > 0L -> info.durationMs
                cached.durationMs > 0 -> cached.durationMs
                else -> info.durationMs
            }
            trackCache.put(trackId, cached.copy(streamUrl = info.url, durationMs = updatedDuration))
        }
        return info
    }

    override fun getCachedTrack(trackId: String): OnlineTrack? = trackCache.get(trackId)

    override fun cacheTrack(track: OnlineTrack) {
        if (track.id.isBlank()) return
        trackCache.compute(track.id) { existing ->
            if (existing != null) InnerTubeParser.mergeTrackMetadata(track, existing) else track
        }
    }

    private fun computeExpiryMs(url: String, nowMs: Long): Long {
        val expireSec = EXPIRE_PARAM_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return if (expireSec != null) {
            (expireSec - STREAM_EXPIRY_SAFETY_MARGIN_SEC) * 1000L
        } else {
            nowMs + DEFAULT_STREAM_TTL_MS
        }
    }

    private companion object {
        const val NO_EXPIRY_TTL = -1L
        const val SEARCH_CACHE_TTL_MS = 10L * 60L * 1000L
        const val QUICK_SEARCH_CACHE_TTL_MS = 5L * 60L * 1000L
        const val QUERY_SONGS_CACHE_TTL_MS = 5L * 60L * 1000L
        const val SEARCH_SUGGESTIONS_CACHE_TTL_MS = 5L * 60L * 1000L
        const val ARTIST_CACHE_TTL_MS = 10L * 60L * 1000L
        const val ALBUM_CACHE_TTL_MS = 15L * 60L * 1000L
        const val HOME_FEED_CACHE_TTL_MS = 15L * 60L * 1000L
        const val DEFAULT_STREAM_TTL_MS = 10L * 60L * 1000L
        const val RADIO_CACHE_TTL_MS = 30L * 60L * 1000L
        const val STREAM_EXPIRY_SAFETY_MARGIN_SEC = 60L
        val EXPIRE_PARAM_REGEX = Regex("""[?&]expire=(\d+)""")
    }
}
