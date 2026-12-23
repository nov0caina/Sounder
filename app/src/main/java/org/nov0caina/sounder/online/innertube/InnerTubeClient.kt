package org.nov0caina.sounder.online.innertube

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.lyrics.LyricsSanitizer
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.search.FuzzySearchMatcher
import org.nov0caina.sounder.util.SongMatcher
import timber.log.Timber as L

/**
 * Lightweight on-device affinity hints passed to [InnerTubeClient] to personalize manual
 * search re-ranking without coupling InnerTube to Room DAOs.
 */
data class SearchAffinityHints(
    val favoriteArtistNorms: Set<String> = emptySet(),
    val artistScoreByNormName: Map<String, Double> = emptyMap(),
    val trackScoreByKey: Map<String, Double> = emptyMap(),
) {
    companion object {
        val EMPTY = SearchAffinityHints()
    }
}

/**
 * Client for querying YouTube Music's InnerTube API endpoints.
 */
open class InnerTubeClient(
    private val onlineSettings: OnlineSettings? = null,
    baseHttpClient: OkHttpClient? = null,
) {

    private val httpClient: OkHttpClient = (baseHttpClient?.newBuilder()
        ?: OkHttpClient.Builder().dispatcher(
            Dispatcher().apply {
                maxRequests = 40
                maxRequestsPerHost = 16
            }
        ))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val pipedHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .callTimeout(5000, TimeUnit.MILLISECONDS)
            .build()
    }

    private val suggestionsHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    private val visitorDataMutex = Mutex()
    @Volatile private var cachedVisitorData: String? = null
    @Volatile private var cachedVisitorDataAtMs: Long = 0L
    internal var clockMs: () -> Long = System::currentTimeMillis
    private val degradedClientUntilMs = ConcurrentHashMap<StreamClient, Long>()

    fun markClientTemporarilyDegraded(
        client: StreamClient,
        cooldownMs: Long = CLIENT_COOLDOWN_MS,
    ) {
        if (cooldownMs <= 0L) return
        degradedClientUntilMs[client] = clockMs() + cooldownMs
        L.w("Temporarily demoting InnerTube stream client %s for %d ms", client.name, cooldownMs)
    }

    fun markStreamUrlTemporarilyDegraded(
        url: String?,
        httpCode: Int? = null,
        cooldownMs: Long = CLIENT_COOLDOWN_MS,
    ) {
        if (httpCode != null && httpCode != 403) return
        val client = detectStreamClient(url) ?: return
        markClientTemporarilyDegraded(client, cooldownMs)
    }

    internal fun isClientDegraded(client: StreamClient, nowMs: Long = clockMs()): Boolean {
        val until = degradedClientUntilMs[client] ?: return false
        if (nowMs < until) return true
        degradedClientUntilMs.remove(client, until)
        return false
    }

    internal fun orderClientsByHealth(
        baseOrder: List<StreamClient>,
        nowMs: Long = clockMs(),
    ): List<StreamClient> {
        if (degradedClientUntilMs.isEmpty()) return baseOrder
        val healthy = ArrayList<StreamClient>(baseOrder.size)
        val degraded = ArrayList<StreamClient>(baseOrder.size)
        for (client in baseOrder) {
            if (isClientDegraded(client, nowMs)) {
                degraded.add(client)
            } else {
                healthy.add(client)
            }
        }
        return if (degraded.isEmpty()) baseOrder else healthy + degraded
    }

    private fun hasSubclassOverride(methodName: String): Boolean {
        val cls: Class<*> = this::class.java
        if (cls == InnerTubeClient::class.java) return false
        return cls.declaredMethods.any { it.name == methodName || it.name.startsWith("$methodName\$") }
    }

    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!continuation.isCancelled) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isCancelled) {
                            response.close()
                        } else {
                            continuation.resume(response)
                        }
                    }
                }
            )
        }

    internal fun httpMaxRequestsPerHost(): Int = httpClient.dispatcher.maxRequestsPerHost

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    internal var deviceLanguageProvider: () -> String = {
        java.util.Locale.getDefault().language.lowercase()
    }

    internal var deviceCountryProvider: () -> String = {
        java.util.Locale.getDefault().country.uppercase().takeIf { it.length == 2 } ?: "US"
    }

    internal var randomProvider: () -> kotlin.random.Random = {
        kotlin.random.Random.Default
    }

    var affinityHintsProvider: () -> SearchAffinityHints = { SearchAffinityHints.EMPTY }

    /**
     * Executes a multi-category search returning both verified artists and expanded tracks.
     */
    open suspend fun searchCategorized(query: String): OnlineSearchResult =
        searchCategorized(query, isCategory = false)

    /**
     * Executes an enriched multi-category search returning verified music artists and expanded
     * tracks via concurrent general, dedicated artist, and dedicated song queries.
     */
    open suspend fun searchCategorized(query: String, isCategory: Boolean): OnlineSearchResult =
        searchCategorizedProgressive(query, isCategory = isCategory).lastOrNull() ?: OnlineSearchResult()

    /**
     * Two-phase progressive search flow:
     * - Phase 1 runs a single parallel burst (primary + artists page 1 + songs) with zero
     *   sequential continuations or browseArtist calls for fast ~0.5s first paint.
     * - Phase 2 enriches artists (continuations, category seeds, related artists graph) and
     *   additional category tracks in the background without disturbing Phase 1 ordering.
     */
    open fun searchCategorizedProgressive(
        query: String,
        isCategory: Boolean = false
    ): Flow<OnlineSearchResult> = flow {
        if (query.isBlank()) {
            emit(OnlineSearchResult())
            return@flow
        }

        val cleanQuery = query
            .replace(QUERY_STOP_WORDS_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .ifBlank { query.trim() }

        val isChristian = isCategory && isChristianCategory(cleanQuery)
        val deviceLang = deviceLanguageProvider()
        val rng = randomProvider()
        val categoryAnchors = if (isCategory && !isChristian) {
            categoryAnchorArtistQueries(cleanQuery, deviceLang, rng)
        } else {
            emptyList()
        }
        val phase1Anchor1 = categoryAnchors.getOrNull(0)
        val phase1Anchor2 = categoryAnchors.getOrNull(1)
        val primaryQuery = when {
            isChristian && deviceLang == "es" -> "musica cristiana alabanza y adoracion"
            isChristian && deviceLang == "pt" -> "musica gospel adoracao"
            isChristian && deviceLang == "fr" -> "musique chretienne louange"
            isCategory && !phase1Anchor1.isNullOrBlank() -> phase1Anchor1
            isCategory -> cleanQuery
            else -> query
        }
        val dedicatedArtistQuery = when {
            isChristian && deviceLang == "es" -> "artistas musica cristiana español"
            isChristian && deviceLang == "pt" -> "cantores gospel brasil"
            isChristian && deviceLang == "fr" -> "artistes musique chretienne"
            isCategory && !phase1Anchor2.isNullOrBlank() -> phase1Anchor2
            isCategory && !phase1Anchor1.isNullOrBlank() -> phase1Anchor1
            else -> cleanQuery
        }

        try {
            coroutineScope {
                val searchSemaphore = Semaphore(12)
                val localeSeeds = when {
                    isChristian -> categoryArtistSeeds(cleanQuery, deviceLang, rng)
                    isCategory -> categoryAnchors.drop(2).take(6)
                    else -> emptyList()
                }
                val globalChristianSeeds = if (isChristian && deviceLang != "en") {
                    listOf("Elevation Worship Hillsong", "Maverick City Bethel")
                } else {
                    emptyList()
                }
                val extraCategorySongQueries = if (isCategory) {
                    when {
                        isChristian && deviceLang == "es" -> listOf(
                            "alabanza y adoracion canciones",
                            "coros cristianos adoracion",
                        )
                        isChristian && deviceLang == "pt" -> listOf(
                            "musicas gospel mais tocadas",
                            "louvor gospel adoracao",
                        )
                        isChristian -> listOf("contemporary christian worship songs")
                        else -> listOfNotNull(
                            phase1Anchor2,
                            categoryAnchors.getOrNull(2),
                            cleanQuery.takeIf { it != phase1Anchor1 && it != phase1Anchor2 },
                        ).distinct().take(2)
                    }
                } else {
                    emptyList()
                }

                // Launch Phase 1 burst first so it acquires permits immediately, then overlap
                // independent category seed/song queries concurrently from t = 0.
                val primaryDeferred = if (isCategory && !isChristian) {
                    async(Dispatchers.IO) {
                        searchSemaphore.withPermit {
                            try {
                                fetchSearchPayload(primaryQuery, params = PARAMS_ARTISTS)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                L.w(e, "Category anchor query 1 failed for: %s", primaryQuery)
                                OnlineSearchResult()
                            }
                        }
                    }
                } else {
                    async(Dispatchers.IO) {
                        searchSemaphore.withPermit {
                            fetchSearchPayload(primaryQuery)
                        }
                    }
                }
                val artistsPage1Deferred = async(Dispatchers.IO) {
                    searchSemaphore.withPermit {
                        try {
                            fetchSearchPayload(dedicatedArtistQuery, params = PARAMS_ARTISTS)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            L.w(e, "Dedicated artist query failed for: %s", dedicatedArtistQuery)
                            null
                        }
                    }
                }
                val songsDeferred = async(Dispatchers.IO) {
                    searchSemaphore.withPermit {
                        try {
                            val resolvedSongQuery = when {
                                isChristian && deviceLang == "es" -> "musica cristiana alabanza exitos"
                                isChristian && deviceLang == "pt" -> "louvor e adoracao sucessos"
                                isCategory && !phase1Anchor1.isNullOrBlank() -> phase1Anchor1
                                isCategory -> cleanQuery
                                else -> query
                            }
                            fetchSearchPayload(resolvedSongQuery, params = PARAMS_SONGS)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            L.w(e, "Dedicated songs query failed for: %s", query)
                            null
                        }
                    }
                }
                // Native moods/genres browse runs concurrently from t = 0 without blocking Phase 1
                // or delaying Phase 2 continuations; its result is merged in Phase 2 under a bounded budget.
                val nativeCategoryDeferred = if (isCategory && !isChristian) {
                    async(Dispatchers.IO) {
                        try {
                            resolveNativeCategoryContent(cleanQuery)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            L.w(e, "Native moods/genres category browse failed for: %s", cleanQuery)
                            OnlineSearchResult()
                        }
                    }
                } else null

                val localeSeedDeferred = localeSeeds.map { seed ->
                    seed to async(Dispatchers.IO) {
                        searchSemaphore.withPermit {
                            try {
                                fetchSearchPayload(seed, params = PARAMS_ARTISTS)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                OnlineSearchResult()
                            }
                        }
                    }
                }
                val globalSeedDeferred = globalChristianSeeds.map { seed ->
                    seed to async(Dispatchers.IO) {
                        searchSemaphore.withPermit {
                            try {
                                fetchSearchPayload(seed, params = PARAMS_ARTISTS)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                OnlineSearchResult()
                            }
                        }
                    }
                }
                val extraCategorySongsDeferred = extraCategorySongQueries.map { extraSongQuery ->
                    async(Dispatchers.IO) {
                        searchSemaphore.withPermit {
                            try {
                                fetchSearchPayload(extraSongQuery, params = PARAMS_SONGS)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                L.w(e, "Extra category songs query failed for: %s", cleanQuery)
                                null
                            }
                        }
                    }
                }

                val (primaryResult, artistsPage1, songsResult) = Triple(
                    primaryDeferred.await(),
                    artistsPage1Deferred.await(),
                    songsDeferred.await(),
                )

            val seenArtistIds = mutableSetOf<String>()
            val seenArtistNames = mutableSetOf<String>()
            val globalArtistIds = mutableSetOf<String>()
            val affinityHints = if (!isCategory) affinityHintsProvider() else SearchAffinityHints.EMPTY
            val seedHitCounts = HashMap<String, Int>()
            val categoryTrackArtistIds = HashSet<String>()
            val categoryTrackArtistNorms = HashSet<String>()

            val normCleanQuery = FuzzySearchMatcher.normalize(cleanQuery)

            fun splitArtistTokens(artistField: String): List<String> =
                SEARCH_ARTIST_TOKEN_SPLIT_REGEX.split(artistField)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

            fun recordSeedPresence(artists: Iterable<OnlineArtistSummary>) {
                for (artist in artists) {
                    if (artist.id.isNotBlank()) {
                        seedHitCounts[artist.id] = (seedHitCounts[artist.id] ?: 0) + 1
                    }
                    val norm = FuzzySearchMatcher.normalize(artist.name)
                    if (norm.isNotEmpty()) {
                        seedHitCounts[norm] = (seedHitCounts[norm] ?: 0) + 1
                    }
                }
            }

            fun recordTrackArtists(tracks: Iterable<OnlineTrack>) {
                for (track in tracks) {
                    track.artistId?.takeIf { it.isNotBlank() }?.let { categoryTrackArtistIds.add(it) }
                    for (token in splitArtistTokens(track.artist)) {
                        val norm = FuzzySearchMatcher.normalize(token)
                        if (norm.isNotEmpty()) categoryTrackArtistNorms.add(norm)
                    }
                }
            }

            fun matchesDirectSearchQuery(artistName: String): Boolean {
                if (isCategory || normCleanQuery.isEmpty()) return false
                val normCandidate = FuzzySearchMatcher.normalize(artistName)
                if (normCandidate.isEmpty()) return false
                return normCandidate == normCleanQuery ||
                    normCandidate.contains(normCleanQuery) ||
                    FuzzySearchMatcher.scoreMatch(artistName, cleanQuery) >= 85
            }

            fun backfillArtistAvatar(
                artist: OnlineArtistSummary,
                tracks: List<OnlineTrack>
            ): OnlineArtistSummary {
                if (!artist.avatarUrl.isNullOrBlank()) return artist
                val normArtist = FuzzySearchMatcher.normalize(artist.name)
                val fallbackArt = tracks.firstOrNull { track ->
                    !track.artworkUrl.isNullOrBlank() && (
                        (!track.artistId.isNullOrBlank() && track.artistId == artist.id) ||
                            splitArtistTokens(track.artist).any {
                                FuzzySearchMatcher.normalize(it) == normArtist
                            }
                        )
                }?.artworkUrl
                return if (fallbackArt != null) artist.copy(avatarUrl = fallbackArt) else artist
            }

            fun isBlockedForCategory(artistName: String): Boolean {
                if (isChristian) return isChristianSecularArtistBlocked(artistName)
                if (isCategory) return isOffGenreCategoryArtist(artistName, cleanQuery, deviceLang)
                return false
            }

            fun addVerifiedInto(
                target: MutableList<OnlineArtistSummary>,
                artist: OnlineArtistSummary,
                isGlobalSecondary: Boolean = false
            ) {
                if (artist.avatarUrl.isNullOrBlank()) return
                if (isBlockedForCategory(artist.name)) return
                val normName = artist.name.trim().lowercase()
                val isDirectMatch = !isCategory && matchesDirectSearchQuery(artist.name)
                if (isCategory) {
                    val allowlist = if (isChristian) {
                        ES_CHRISTIAN_EMERGING_SEEDS.map { it.lowercase() }.toSet()
                    } else {
                        emptySet()
                    }
                    if (InnerTubeParser.isCategorySpamChannel(artist.name, artist.subtitle, cleanQuery, allowlist)) return
                } else {
                    if (!isDirectMatch && InnerTubeParser.isLowQualityUserChannel(artist.name, artist.subtitle)) return
                }
                if (seenArtistIds.add(artist.id) && seenArtistNames.add(normName)) {
                    if (isGlobalSecondary) {
                        globalArtistIds.add(artist.id)
                    }
                    target.add(artist)
                }
            }

            fun scoreArtist(artist: OnlineArtistSummary): Double {
                val hasAud = InnerTubeParser.hasMonthlyAudienceMetric(artist.subtitle)
                val count = InnerTubeParser.parseMetricCount(artist.subtitle) ?: 0.0
                return (if (hasAud) 1_000_000_000_000.0 else 0.0) + count
            }

            fun scoreCategoryCentrality(artist: OnlineArtistSummary): Double {
                val normName = FuzzySearchMatcher.normalize(artist.name)
                val seedHits = maxOf(
                    seedHitCounts[artist.id] ?: 0,
                    if (normName.isNotEmpty()) seedHitCounts[normName] ?: 0 else 0,
                )
                val inTracks = artist.id in categoryTrackArtistIds ||
                    (normName.isNotEmpty() && normName in categoryTrackArtistNorms)
                val hasAud = InnerTubeParser.hasMonthlyAudienceMetric(artist.subtitle)
                val rawCount = (InnerTubeParser.parseMetricCount(artist.subtitle) ?: 0.0).coerceAtLeast(0.0)
                val logPop = kotlin.math.min(35.0, kotlin.math.log10(rawCount + 1.0) * 4.0)
                return (seedHits.coerceAtMost(2) * 40.0) +
                    (if (inTracks) 25.0 else 0.0) +
                    (if (hasAud) 15.0 else 0.0) +
                    logPop
            }

            fun manualSearchArtistScore(artist: OnlineArtistSummary): Double =
                scoreManualSearchArtist(artist, cleanQuery, affinityHints)

            fun rankArtistGroup(list: List<OnlineArtistSummary>, preserveFirst: Boolean): List<OnlineArtistSummary> {
                if (list.size <= 1) return list
                if (!isCategory) {
                    return sortedByScoreDescending(list, ::manualSearchArtistScore)
                }
                val head = if (preserveFirst) listOf(list.first()) else emptyList()
                val tail = if (preserveFirst) list.drop(1) else list
                val sortedTail = if (isChristian) {
                    val (globalTail, localeTail) = tail.partition { it.id in globalArtistIds }
                    val sortedLocale = sortedByScoreDescending(localeTail, ::scoreArtist)
                    val cappedGlobal = sortedByScoreDescending(globalTail, ::scoreArtist)
                        .take(MAX_GLOBAL_ARTISTS_IN_LOCALE_CHRISTIAN)
                    sortedLocale + cappedGlobal
                } else {
                    sortedByScoreDescending(tail, ::scoreCategoryCentrality)
                }
                return head + sortedTail
            }

            val rawMergedPhase1Tracks = mergeUniqueTracks(
                primaryResult.tracks,
                songsResult?.tracks.orEmpty()
            )
            val rawPhase1Tracks = if (isCategory) {
                rawMergedPhase1Tracks.filterNot { isOffGenreCategoryTrack(it, cleanQuery, deviceLang) }
            } else {
                rawMergedPhase1Tracks
            }
            val primaryBackfilled = primaryResult.artists.map { backfillArtistAvatar(it, rawPhase1Tracks) }
            val page1Dedicated = artistsPage1?.artists.orEmpty().map { backfillArtistAvatar(it, rawPhase1Tracks) }
            if (isCategory) {
                recordSeedPresence(primaryBackfilled)
                recordSeedPresence(page1Dedicated)
                recordTrackArtists(rawPhase1Tracks)
            }

            val phase1Artists = mutableListOf<OnlineArtistSummary>()
            if (!isCategory) {
                for (artist in primaryBackfilled.filter { matchesDirectSearchQuery(it.name) }) {
                    addVerifiedInto(phase1Artists, artist)
                }
                for (artist in page1Dedicated.filter { matchesDirectSearchQuery(it.name) }) {
                    addVerifiedInto(phase1Artists, artist)
                }
            }
            for (artist in primaryBackfilled) {
                addVerifiedInto(phase1Artists, artist)
            }
            for (artist in page1Dedicated.filter { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) }) {
                addVerifiedInto(phase1Artists, artist)
            }
            for (artist in page1Dedicated.filterNot { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) }) {
                addVerifiedInto(phase1Artists, artist)
            }
            if (!isCategory && phase1Artists.none { matchesDirectSearchQuery(it.name) }) {
                val trackMatch = rawPhase1Tracks.firstOrNull { track ->
                    val artistId = track.artistId
                    !artistId.isNullOrBlank() &&
                        artistId.startsWith("UC") &&
                        !track.artworkUrl.isNullOrBlank() &&
                        (matchesDirectSearchQuery(track.artist) || splitArtistTokens(track.artist).any(::matchesDirectSearchQuery))
                }
                val matchedId = trackMatch?.artistId
                if (trackMatch != null && !matchedId.isNullOrBlank()) {
                    val matchedName = splitArtistTokens(trackMatch.artist)
                        .firstOrNull(::matchesDirectSearchQuery)
                        ?: trackMatch.artist.trim()
                    val normName = matchedName.lowercase()
                    if (seenArtistIds.add(matchedId) && seenArtistNames.add(normName)) {
                        phase1Artists.add(
                            0,
                            OnlineArtistSummary(
                                id = matchedId,
                                name = matchedName,
                                avatarUrl = trackMatch.artworkUrl,
                                subtitle = null
                            )
                        )
                    }
                }
            }

            val rankedPhase1Artists = rankArtistGroup(
                phase1Artists,
                preserveFirst = !isCategory || isChristian
            )
            val phase1Tracks = if (!isCategory) {
                rankManualSearchTracks(cleanQuery, rawPhase1Tracks, rankedPhase1Artists, affinityHints)
            } else {
                rawPhase1Tracks
            }
            val phase1Result = OnlineSearchResult(
                artists = rankedPhase1Artists,
                tracks = phase1Tracks
            )

            val emittedPhase1 = phase1Result.artists.isNotEmpty() || phase1Result.tracks.isNotEmpty()
            if (emittedPhase1) {
                emit(phase1Result)
            }

            val songQueryUsed = when {
                isChristian && deviceLang == "es" -> "musica cristiana alabanza exitos"
                isChristian && deviceLang == "pt" -> "louvor e adoracao sucessos"
                isCategory && !phase1Anchor1.isNullOrBlank() -> phase1Anchor1
                isCategory -> cleanQuery
                else -> query
            }

            // Phase 2: await already-launched independent category queries and run dependent
            // continuations / artist graph enrichment under the shared Semaphore(8).
            val enrichedResult = withContext(Dispatchers.IO) {
                coroutineScope {
                    val songContinuationToken1 = latestSearchContinuationToken.remove(songQueryUsed to PARAMS_SONGS)
                    val songContinuationDeferred = if (!songContinuationToken1.isNullOrBlank()) {
                        async {
                            searchSemaphore.withPermit {
                                try {
                                    val collected = mutableListOf<OnlineTrack>()
                                    val (songCont1, songContToken2) = fetchSearchContinuation(songContinuationToken1)
                                    collected.addAll(songCont1.tracks)
                                    if (!songContToken2.isNullOrBlank()) {
                                        val (songCont2, _) = fetchSearchContinuation(songContToken2)
                                        collected.addAll(songCont2.tracks)
                                    }
                                    collected
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        }
                    } else null

                    val continuationToken = latestSearchContinuationToken.remove(dedicatedArtistQuery to PARAMS_ARTISTS)
                    val continuationPageDeferred = if (!continuationToken.isNullOrBlank() && rankedPhase1Artists.size < MIN_TARGET_ARTISTS) {
                        async {
                            searchSemaphore.withPermit {
                                try {
                                    fetchSearchContinuation(continuationToken)
                                } catch (_: Exception) {
                                    OnlineSearchResult() to null
                                }
                            }
                        }
                    } else null

                    val localeSeedResults = localeSeedDeferred.map { (seed, deferred) -> seed to deferred.await() }
                    val globalSeedResults = globalSeedDeferred.map { (_, deferred) -> deferred.await() }
                    val extraCategorySongsResults = extraCategorySongsDeferred.awaitAll().filterNotNull()
                    val songContinuationTracks = songContinuationDeferred?.await().orEmpty()
                    val (contPage1, contToken2) = continuationPageDeferred?.await() ?: (OnlineSearchResult() to null)
                    val nativeCategoryResult = nativeCategoryDeferred?.let { deferred ->
                        withTimeoutOrNull(NATIVE_CATEGORY_TIMEOUT_MS) { deferred.await() }
                    } ?: OnlineSearchResult()

                    val phase2TrackSources = mutableListOf<List<OnlineTrack>>(
                        nativeCategoryResult.tracks,
                        rawPhase1Tracks,
                        songContinuationTracks,
                    )
                    extraCategorySongsResults.forEach { phase2TrackSources.add(it.tracks) }
                    val initialPhase2Tracks = mergeUniqueTracks(*phase2TrackSources.toTypedArray()).let { merged ->
                        if (isCategory) merged.filterNot { isOffGenreCategoryTrack(it, cleanQuery, deviceLang) } else merged
                    }

                    val nativeBackfilled = nativeCategoryResult.artists.map { backfillArtistAvatar(it, initialPhase2Tracks) }
                    val phase2Extras = mutableListOf<OnlineArtistSummary>()
                    val allLocaleExtras = buildList {
                        addAll(nativeBackfilled)
                        addAll(contPage1.artists)
                        for ((seed, res) in localeSeedResults) {
                            if (ES_CHRISTIAN_EMERGING_SEEDS.any { it.equals(seed, ignoreCase = true) }) {
                                // Only take the matching emerging artist entry, avoiding unrelated namesakes
                                val match = res.artists.firstOrNull {
                                    it.name.trim().equals(seed, ignoreCase = true) && !it.avatarUrl.isNullOrBlank()
                                } ?: res.artists.firstOrNull {
                                    it.name.contains(seed, ignoreCase = true) && !it.avatarUrl.isNullOrBlank()
                                }
                                if (match != null) add(match)
                            } else {
                                addAll(res.artists)
                            }
                        }
                    }
                    if (isCategory) {
                        recordSeedPresence(nativeBackfilled)
                        recordSeedPresence(contPage1.artists)
                        for ((_, res) in localeSeedResults) {
                            recordSeedPresence(res.artists)
                        }
                        recordTrackArtists(initialPhase2Tracks)
                    }
                    for (artist in allLocaleExtras.filter { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) }) {
                        addVerifiedInto(phase2Extras, artist, isGlobalSecondary = false)
                    }
                    for (artist in allLocaleExtras.filterNot { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) }) {
                        addVerifiedInto(phase2Extras, artist, isGlobalSecondary = false)
                    }

                    for (res in globalSeedResults) {
                        for (artist in res.artists.filter { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) }) {
                            addVerifiedInto(phase2Extras, artist, isGlobalSecondary = true)
                        }
                    }

                    // Fetch a second continuation page only if still below target
                    if (!contToken2.isNullOrBlank() && (rankedPhase1Artists.size + phase2Extras.size) < MIN_TARGET_ARTISTS) {
                        try {
                            val (contPage2, _) = fetchSearchContinuation(contToken2)
                            if (isCategory) recordSeedPresence(contPage2.artists)
                            for (artist in contPage2.artists) {
                                addVerifiedInto(phase2Extras, artist, isGlobalSecondary = false)
                            }
                        } catch (_: Exception) {
                        }
                    }

                    // Resolve direct-query track artists in non-category searches even if >= MIN_TARGET_ARTISTS
                    // related artists were already returned, so the searched artist appears as #1 ("Top Result").
                    val directTrackMatches = if (!isCategory) {
                        initialPhase2Tracks.filter { track ->
                            val artistId = track.artistId
                            !artistId.isNullOrBlank() &&
                                artistId.startsWith("UC") &&
                                (matchesDirectSearchQuery(track.artist) || splitArtistTokens(track.artist).any(::matchesDirectSearchQuery))
                        }
                    } else {
                        emptyList()
                    }
                    val directTrackArtistIds = directTrackMatches.mapNotNull { it.artistId }.distinct().take(4)
                    val directDetails = if (directTrackArtistIds.isNotEmpty()) {
                        directTrackArtistIds.map { artistId ->
                            async {
                                searchSemaphore.withPermit {
                                    try {
                                        if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
                                            browseArtistCore(artistId, fetchFullDiscography = false)
                                        } else {
                                            browseArtist(artistId)
                                        }
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            }
                        }.mapNotNull { it.await() }
                    } else {
                        emptyList()
                    }

                    val harvestedArtistTopSongs = mutableListOf<OnlineTrack>()
                    for (detail in directDetails) {
                        for (related in detail.relatedArtists) {
                            addVerifiedInto(phase2Extras, related)
                        }
                        detail.topSongs.filterTo(harvestedArtistTopSongs) { track ->
                            track.isStudioTrack && !isBlockedForCategory(track.artist) &&
                                !(isCategory && isOffGenreCategoryTrack(track, cleanQuery, deviceLang))
                        }
                    }

                    // Expand via single-hop browseArtist + relatedArtists graph only when needed.
                    // Never run unconstrained 2nd-hop graph expansion during category browsing to prevent
                    // cross-genre leakage (e.g., Christian -> Kanye West -> Drake / J. Cole).
                    val skipGraphExpansionForChristian = isChristian && (rankedPhase1Artists.size + phase2Extras.size) >= 18
                    if (!skipGraphExpansionForChristian && (rankedPhase1Artists.size + phase2Extras.size) < MIN_TARGET_ARTISTS) {
                        val combinedSoFar = rankedPhase1Artists + phase2Extras
                        val trackArtistIds = if (isChristian) {
                            emptyList()
                        } else {
                            initialPhase2Tracks
                                .mapNotNull { it.artistId?.takeIf { id -> id.startsWith("UC") && id !in directTrackArtistIds } }
                                .distinct()
                        }
                        val maxSeedBrowses = if (isCategory) CATEGORY_SINGLE_WAVE_BROWSE_CAP else 18
                        val seedBrowseIds = (combinedSoFar.take(8).map { it.id } + trackArtistIds)
                            .filterNot { it in directTrackArtistIds }
                            .distinct()
                            .take(maxSeedBrowses)

                        val artistDetails = seedBrowseIds.map { artistId ->
                            async {
                                searchSemaphore.withPermit {
                                    withTimeoutOrNull(ARTIST_BROWSE_HOP_TIMEOUT_MS) {
                                        try {
                                            if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
                                                browseArtistCore(artistId, fetchFullDiscography = false)
                                            } else {
                                                browseArtist(artistId)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            null
                                        }
                                    }
                                }
                            }
                        }.mapNotNull { it.await() }

                        for (detail in artistDetails) {
                            val avatar = detail.avatarUrl
                            val name = detail.name.takeIf { it.isNotBlank() && it != "Unknown Artist" }
                            if (!avatar.isNullOrBlank() && name != null) {
                                addVerifiedInto(
                                    phase2Extras,
                                    OnlineArtistSummary(
                                        id = detail.id,
                                        name = name,
                                        avatarUrl = avatar,
                                        subtitle = detail.subscribers,
                                    )
                                )
                            }
                            for (related in detail.relatedArtists) {
                                addVerifiedInto(phase2Extras, related)
                            }
                            detail.topSongs
                                .asSequence()
                                .filter {
                                    it.isStudioTrack &&
                                        !isBlockedForCategory(it.artist) &&
                                        !(isCategory && isOffGenreCategoryTrack(it, cleanQuery, deviceLang))
                                }
                                .take(6)
                                .forEach { harvestedArtistTopSongs.add(it) }
                        }

                        if (!isCategory && (rankedPhase1Artists.size + phase2Extras.size) < MIN_TARGET_ARTISTS && seedBrowseIds.isNotEmpty()) {
                            val alreadyChecked = (seedBrowseIds + directTrackArtistIds).toSet()
                            val secondHopIds = (rankedPhase1Artists + phase2Extras)
                                .map { it.id }
                                .filter { it.startsWith("UC") && it !in alreadyChecked }
                                .take(10)

                            val hopDetails = secondHopIds.map { artistId ->
                                async {
                                    searchSemaphore.withPermit {
                                        try {
                                            if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
                                                browseArtistCore(artistId, fetchFullDiscography = false)
                                            } else {
                                                browseArtist(artistId)
                                            }
                                        } catch (_: Exception) {
                                            null
                                        }
                                    }
                                }
                            }.mapNotNull { it.await() }

                            for (detail in hopDetails) {
                                for (related in detail.relatedArtists) {
                                    addVerifiedInto(phase2Extras, related)
                                }
                            }
                        }
                    }

                    val rawPhase2Tracks = mergeUniqueTracks(
                        initialPhase2Tracks,
                        harvestedArtistTopSongs,
                    )

                    val rankedPhase2Extras = rankArtistGroup(phase2Extras, preserveFirst = false)
                    val combinedArtists = (rankedPhase1Artists + rankedPhase2Extras).toMutableList()
                    for (detail in directDetails) {
                        val fallbackTrack = directTrackMatches.firstOrNull { it.artistId == detail.id }
                        val resolvedAvatar = detail.avatarUrl?.takeIf { it.isNotBlank() }
                            ?: fallbackTrack?.artworkUrl
                            ?: continue
                        val fallbackTrackName = fallbackTrack?.let { tr ->
                            splitArtistTokens(tr.artist).firstOrNull(::matchesDirectSearchQuery) ?: tr.artist.trim()
                        }
                        val resolvedName = detail.name.takeIf {
                            it.isNotBlank() && it != "Unknown Artist" && !it.startsWith("Resolved ")
                        } ?: fallbackTrackName ?: detail.name
                        val updatedSummary = OnlineArtistSummary(
                            id = detail.id,
                            name = resolvedName,
                            avatarUrl = resolvedAvatar,
                            subtitle = detail.subscribers
                        )
                        val existingIdx = combinedArtists.indexOfFirst { it.id == detail.id }
                        if (existingIdx >= 0) {
                            combinedArtists[existingIdx] = updatedSummary
                        } else if (!isBlockedForCategory(resolvedName)) {
                            seenArtistIds.add(detail.id)
                            seenArtistNames.add(resolvedName.lowercase())
                            combinedArtists.add(0, updatedSummary)
                        }
                    }
                    val finalArtists = when {
                        !isCategory -> sortedByScoreDescending(combinedArtists, ::manualSearchArtistScore).toMutableList()
                        !isChristian -> rankArtistGroup(combinedArtists, preserveFirst = false).toMutableList()
                        else -> combinedArtists
                    }
                    if (isChristian && deviceLang == "es" && finalArtists.size > 3) {
                        val emergingNormSet = ES_CHRISTIAN_EMERGING_SEEDS.map { it.lowercase() }.toSet()
                        val extractedEmerging = mutableListOf<OnlineArtistSummary>()
                        val iter = finalArtists.listIterator(3)
                        while (iter.hasNext()) {
                            val candidate = iter.next()
                            if (candidate.name.trim().lowercase() in emergingNormSet) {
                                extractedEmerging.add(candidate)
                                iter.remove()
                            }
                        }
                        if (finalArtists.size > 4) {
                            val shuffleEnd = minOf(finalArtists.size, 20)
                            val midTier = finalArtists.subList(3, shuffleEnd).toMutableList()
                            val reordered = midTier.chunked(5).flatMap { it.shuffled(rng) }
                            for (i in reordered.indices) {
                                finalArtists[3 + i] = reordered[i]
                            }
                        }
                        for (emerging in extractedEmerging) {
                            val minIdx = minOf(3, finalArtists.size)
                            val maxInclusive = minOf(20, finalArtists.size)
                            val targetIdx = if (maxInclusive > minIdx) {
                                rng.nextInt(minIdx, maxInclusive + 1)
                            } else {
                                finalArtists.size
                            }
                            finalArtists.add(targetIdx, emerging)
                        }
                    }
                    val finalTracks = when {
                        !isCategory -> rankManualSearchTracks(cleanQuery, rawPhase2Tracks, finalArtists, affinityHints)
                        !isChristian -> rankCategoryTracks(cleanQuery, rawPhase2Tracks, finalArtists)
                        else -> rawPhase2Tracks
                    }
                    OnlineSearchResult(
                        artists = finalArtists,
                        tracks = finalTracks
                    )
                }
            }

            val changedAfterPhase1 = enrichedResult.artists != phase1Result.artists ||
                enrichedResult.tracks != phase1Result.tracks
            if (!emittedPhase1 || changedAfterPhase1) {
                emit(enrichedResult)
            }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error executing enriched search for query: %s", query)
            emit(withContext(Dispatchers.IO) { fetchSearchPayload(query) })
        }
    }

    private fun mergeUniqueTracks(vararg sources: List<OnlineTrack>): List<OnlineTrack> {
        val merged = mutableListOf<OnlineTrack>()
        val idToIndex = mutableMapOf<String, Int>()
        val signatureToIndex = mutableMapOf<String, Int>()

        fun baseTitleKey(rawTitle: String): String {
            val stripped = InnerTubeParser.STRIP_EDITION_TAGS_REGEX.replace(rawTitle, " ").trim()
            return SongMatcher.normalizeTitle(stripped).ifBlank { rawTitle.trim().lowercase() }
        }

        fun explicitScore(track: OnlineTrack): Int {
            var score = 0
            if (track.isExplicit) score += 10
            if (track.isStudioTrack) score += 4
            if (InnerTubeParser.CLEAN_TITLE_REGEX.containsMatchIn(track.title)) score -= 10
            return score
        }

        fun shouldPreferNew(candidate: OnlineTrack, existing: OnlineTrack): Boolean {
            val candidateScore = explicitScore(candidate)
            val existingScore = explicitScore(existing)
            if (candidateScore != existingScore) return candidateScore > existingScore
            return InnerTubeParser.trackMetadataCompletenessScore(candidate) >
                InnerTubeParser.trackMetadataCompletenessScore(existing)
        }

        for (source in sources) {
            for (track in source) {
                val existingByIdIdx = idToIndex[track.id]
                if (existingByIdIdx != null) {
                    val existing = merged[existingByIdIdx]
                    merged[existingByIdIdx] = if (shouldPreferNew(track, existing)) {
                        InnerTubeParser.mergeTrackMetadata(track, existing)
                    } else {
                        InnerTubeParser.mergeTrackMetadata(existing, track)
                    }
                    continue
                }

                val primaryArtist = track.artist.split(",", "&", "feat.", "ft.")
                    .firstOrNull()?.trim()?.lowercase().orEmpty()
                val dedupSignature = "${baseTitleKey(track.title)}|$primaryArtist"
                val existingIdx = signatureToIndex[dedupSignature]
                if (existingIdx == null) {
                    val newIdx = merged.size
                    signatureToIndex[dedupSignature] = newIdx
                    idToIndex[track.id] = newIdx
                    merged.add(track)
                } else {
                    val existing = merged[existingIdx]
                    merged[existingIdx] = if (shouldPreferNew(track, existing)) {
                        InnerTubeParser.mergeTrackMetadata(track, existing)
                    } else {
                        InnerTubeParser.mergeTrackMetadata(existing, track)
                    }
                    idToIndex[track.id] = existingIdx
                }
            }
        }
        return merged
    }

    internal fun scoreManualSearchArtist(
        artist: OnlineArtistSummary,
        cleanQuery: String,
        affinityHints: SearchAffinityHints = SearchAffinityHints.EMPTY,
    ): Double {
        val lexScore = FuzzySearchMatcher.scoreMatch(artist.name, cleanQuery)
        val normArtist = SongMatcher.normalizeArtist(artist.name)
        val artistAff = affinityHints.artistScoreByNormName[normArtist] ?: 0.0
        val isFav = normArtist.isNotEmpty() && normArtist in affinityHints.favoriteArtistNorms
        if (lexScore <= 0 && artistAff <= 0.0 && !isFav) {
            return Double.NEGATIVE_INFINITY
        }
        val hasAud = InnerTubeParser.hasMonthlyAudienceMetric(artist.subtitle)
        val rawCount = (InnerTubeParser.parseMetricCount(artist.subtitle) ?: 0.0).coerceAtLeast(0.0)
        val popBonus = (if (hasAud) 8.0 else 0.0) + kotlin.math.min(20.0, kotlin.math.log10(rawCount + 1.0) * 2.5)
        val personalBonus = (if (isFav) 12.0 else 0.0) + kotlin.math.min(18.0, kotlin.math.ln(1.0 + artistAff) * 6.0)
        return (lexScore * 100.0) + popBonus + personalBonus
    }

    internal fun rankManualSearchTracks(
        cleanQuery: String,
        tracks: List<OnlineTrack>,
        rankedArtists: List<OnlineArtistSummary>,
        affinityHints: SearchAffinityHints = SearchAffinityHints.EMPTY,
    ): List<OnlineTrack> {
        if (tracks.size <= 1 || cleanQuery.isBlank()) return tracks
        val tokenSplit = MANUAL_TRACK_TOKEN_SPLIT_REGEX
        val topMatchedArtist = rankedArtists.firstOrNull { FuzzySearchMatcher.scoreMatch(it.name, cleanQuery) >= 88 }

        val scored =
            tracks.mapIndexed { index, track ->
                val titleMatch = FuzzySearchMatcher.scoreMatch(track.title, cleanQuery)
                val tokens = tokenSplit.split(track.artist).map { it.trim() }.filter { it.isNotEmpty() }
                val artistMatch = maxOf(
                    FuzzySearchMatcher.scoreMatch(track.artist, cleanQuery),
                    tokens.maxOfOrNull { FuzzySearchMatcher.scoreMatch(it, cleanQuery) } ?: 0,
                )
                val combinedMatch = FuzzySearchMatcher.scoreMatch("${track.title} ${track.artist}", cleanQuery)
                val baseMatch = maxOf(titleMatch, artistMatch, combinedMatch).toDouble()

                val qualityBonus = (if (track.isStudioTrack) 8.0 else 0.0) +
                    (if (track.isExplicit) 2.0 else 0.0) +
                    (if (!track.album.isNullOrBlank()) 3.0 else 0.0)

                val trackKey = org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
                    .trackAffinityKey(track.title, track.artist)
                val primaryNorm = SongMatcher.normalizeArtist(tokens.firstOrNull() ?: track.artist)
                val trackAff = affinityHints.trackScoreByKey[trackKey] ?: 0.0
                val artistAff = affinityHints.artistScoreByNormName[primaryNorm] ?: 0.0
                val isFavArtist = primaryNorm.isNotEmpty() && primaryNorm in affinityHints.favoriteArtistNorms
                val personalBonus = (if (isFavArtist) 10.0 else 0.0) +
                    kotlin.math.min(15.0, kotlin.math.ln(1.0 + trackAff) * 6.0) +
                    kotlin.math.min(10.0, kotlin.math.ln(1.0 + artistAff) * 4.0)

                val artistIntentAdjust = when {
                    topMatchedArtist != null && artistMatch >= 88 -> 18.0
                    topMatchedArtist != null && titleMatch >= 90 && artistMatch < 70 -> -45.0
                    else -> 0.0
                }
                val positionPrior = -index * 0.35
                ScoredItem(track, baseMatch + qualityBonus + personalBonus + artistIntentAdjust + positionPrior, index)
            }
        return scored.sortedWith(compareByDescending<ScoredItem<OnlineTrack>> { it.score }.thenBy { it.index })
            .map { it.item }
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    private data class CachedMoodsDirectory(
        val entries: List<InnerTubeParser.MoodGenreEntry>,
        val fetchedAtMs: Long,
    )

    @Volatile
    private var cachedMoodsDirectory: CachedMoodsDirectory? = null
    private val moodsDirectoryMutex = Mutex()

    private suspend fun getOrFetchMoodsDirectory(): List<InnerTubeParser.MoodGenreEntry> {
        val nowMs = System.currentTimeMillis()
        cachedMoodsDirectory?.takeIf { nowMs - it.fetchedAtMs < MOODS_DIRECTORY_TTL_MS }?.let {
            return it.entries
        }
        return moodsDirectoryMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            cachedMoodsDirectory?.takeIf { lockedNow - it.fetchedAtMs < MOODS_DIRECTORY_TTL_MS }?.let {
                return@withLock it.entries
            }
            val rawDir = fetchMoodsAndGenresDirectoryJson()
            val parsed = if (!rawDir.isNullOrBlank()) InnerTubeParser.parseMoodsAndGenresDirectory(rawDir) else emptyList()
            if (parsed.isNotEmpty()) {
                cachedMoodsDirectory = CachedMoodsDirectory(parsed, lockedNow)
            }
            parsed
        }
    }

    /** Silently prewarms the `FEmusic_moods_and_genres` directory in memory for faster category opens. */
    open suspend fun prewarmMoodsDirectory() {
        try {
            getOrFetchMoodsDirectory()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    open internal suspend fun fetchMoodsAndGenresDirectoryJson(): String? = withContext(Dispatchers.IO) {
        if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
            fetchBrowseJson("FEmusic_moods_and_genres", hl = "en")
        } else {
            null
        }
    }

    open internal suspend fun fetchCategoryBrowseJson(browseId: String, params: String?): String? = withContext(Dispatchers.IO) {
        if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
            fetchBrowseJson(browseId = browseId, params = params, hl = "en")
        } else {
            null
        }
    }

    open internal suspend fun fetchPlaylistBrowseJson(playlistBrowseId: String): String? = withContext(Dispatchers.IO) {
        if (this@InnerTubeClient::class.java == InnerTubeClient::class.java) {
            fetchBrowseJson(browseId = playlistBrowseId, hl = "en")
        } else {
            null
        }
    }

    open internal suspend fun resolveNativeCategoryContent(cleanQuery: String): OnlineSearchResult {
        val directoryEntries = getOrFetchMoodsDirectory()
        val matched = matchMoodGenreEntry(directoryEntries, cleanQuery) ?: return OnlineSearchResult()
        val catJson = fetchCategoryBrowseJson(matched.browseId, matched.params) ?: return OnlineSearchResult()
        val catPayload = InnerTubeParser.parseCategoryBrowsePayload(catJson)
        val playlistIdsToFetch = if (catPayload.playlists.isNotEmpty()) {
            selectCategoryPlaylists(catPayload.playlists, cleanQuery, deviceLanguageProvider()).take(5)
        } else {
            catPayload.playlistBrowseIds.take(5)
        }
        val playlistSemaphore = Semaphore(5)
        val playlistTracks = if (playlistIdsToFetch.isNotEmpty()) {
            coroutineScope {
                playlistIdsToFetch.map { plId ->
                    async {
                        playlistSemaphore.withPermit {
                            withTimeoutOrNull(NATIVE_PLAYLIST_TIMEOUT_MS) {
                                try {
                                    fetchPlaylistBrowseJson(plId)?.let(InnerTubeParser::parsePlaylistBrowseTracks).orEmpty()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }.orEmpty()
                        }
                    }
                }.awaitAll()
            }
        } else {
            emptyList()
        }
        val deviceLang = deviceLanguageProvider()
        val mergedTracks = mergeUniqueTracks(catPayload.tracks, *playlistTracks.toTypedArray())
            .filterNot { isOffGenreCategoryTrack(it, cleanQuery, deviceLang) }
        val filteredArtists = catPayload.artists.filterNot { isOffGenreCategoryArtist(it.name, cleanQuery, deviceLang) }
        return OnlineSearchResult(
            artists = filteredArtists,
            tracks = mergedTracks,
        )
    }

    internal fun selectCategoryPlaylists(
        playlists: List<InnerTubeParser.CategoryPlaylistRef>,
        cleanQuery: String,
        deviceLang: String = deviceLanguageProvider(),
    ): List<String> {
        if (playlists.isEmpty()) return emptyList()
        val lower = cleanQuery.lowercase()
        val lang = deviceLang.lowercase()
        val allowEastAsian = isKPopCategory(cleanQuery) || lang in setOf("ja", "ko", "zh")
        val isLatinCat = lower.contains("latin") || lower.contains("reggaeton")
        val isPopCat = lower.contains("pop") && !isKPopCategory(cleanQuery)
        val isRockCat = lower.contains("rock") && !lower.contains("indie")
        val isMetalCat = lower.contains("metal")
        val isHipHopCat = lower.contains("hip hop") || lower.contains("hip-hop") || lower.contains("rap")
        val isElectronicCat = lower.contains("electronic") || lower.contains("edm") || lower.contains("dance")

        val commonBlocked = listOf(
            "j-pop", "jpop", "j-rock", "jrock", "k-pop", "kpop", "c-pop", "cpop", "t-pop", "tpop",
            "cantopop", "mandopop", "anime", "vocaloid", "bollywood", "desi", "punjabi", "hindi",
            "tamil", "telugu", "kids", "children", "lullaby", "christmas", "navidad"
        )
        val latinBlocked = listOf(
            "rock", "indie", "alternativ", "pop en español", "pop en espanol", "latin pop",
            "pop latino", "balada", "romántic", "romantic", "bolero", "trova", "regional",
            "mariachi", "ranchera", "banda", "norteñ", "norten", "corrido", "cantautor",
            "acústic", "acoustic", "folk", "flamenco", "cristian"
        )
        val latinPreferred = listOf(
            "reggaeton", "reggaetón", "urbano", "perreo", "dembow", "salsa",
            "bachata", "cumbia", "merengue", "tropical", "fiesta", "latin hits", "éxitos urbanos"
        )
        val popBlocked = listOf(
            "latin pop", "pop en español", "pop en espanol", "french pop", "arabic",
            "turkish", "russian", "german", "italian", "rock", "metal", "hip-hop",
            "hip hop", "rap", "country", "classical", "soundtrack", "gaming", "afropop"
        )
        val popPreferred = listOf("pop", "hits", "today", "top", "biggest", "fresh")

        return playlists.mapNotNull { pl ->
            val titleLower = pl.title.lowercase()
            val headerLower = pl.shelfHeader.orEmpty().lowercase()
            val combined = "$titleLower $headerLower"

            if (!allowEastAsian) {
                if (containsEastAsianScript(pl.title) || containsEastAsianScript(pl.shelfHeader.orEmpty())) {
                    return@mapNotNull null
                }
                if (commonBlocked.any { kw -> combined.contains(kw) }) {
                    return@mapNotNull null
                }
            }
            when {
                isLatinCat -> if (latinBlocked.any { combined.contains(it) }) return@mapNotNull null
                isPopCat -> if (popBlocked.any { combined.contains(it) }) return@mapNotNull null
                isRockCat -> if (listOf("indie", "latin pop", "reggaeton", "hip-hop", "hip hop", "rap", "k-pop", "country", "classical", "balada").any { combined.contains(it) }) return@mapNotNull null
                isMetalCat -> if (listOf("pop", "reggaeton", "latin", "hip-hop", "rap", "k-pop", "country", "classical").any { combined.contains(it) }) return@mapNotNull null
                isHipHopCat -> if (listOf("reggaeton", "country", "classical", "k-pop", "metal", "balada").any { combined.contains(it) }) return@mapNotNull null
                isElectronicCat -> if (listOf("reggaeton", "country", "classical", "metal", "balada").any { combined.contains(it) }) return@mapNotNull null
            }

            val score = when {
                isLatinCat -> latinPreferred.count { combined.contains(it) } * 10
                isPopCat -> popPreferred.count { combined.contains(it) } * 10
                else -> 0
            }
            pl to score
        }.sortedByDescending { it.second }
            .map { it.first.browseId }
            .distinct()
    }

    internal fun matchMoodGenreEntry(
        entries: List<InnerTubeParser.MoodGenreEntry>,
        cleanQuery: String,
    ): InnerTubeParser.MoodGenreEntry? {
        if (entries.isEmpty() || cleanQuery.isBlank()) return null
        val lower = cleanQuery.lowercase()
        val preferredTokens: List<String> = when {
            lower.contains("k-pop") || lower.contains("kpop") -> listOf("k-pop", "kpop")
            lower.contains("indie") -> listOf("indie & alternative", "indie", "alternative")
            lower.contains("electronic") || lower.contains("edm") || lower.contains("dance") ->
                listOf("dance & electronic", "electronic", "dance", "electronica")
            lower.contains("hip hop") || lower.contains("hip-hop") || lower.contains("rap") ->
                listOf("hip-hop", "hip hop", "rap")
            lower.contains("metal") -> listOf("metal", "hard rock & metal", "heavy metal")
            lower.contains("rock") -> listOf("rock", "classic rock")
            lower.contains("jazz") || lower.contains("blues") -> listOf("jazz & blues", "jazz", "blues")
            lower.contains("latin") || lower.contains("reggaeton") ->
                listOf("reggaeton", "reggaetón", "urbano latino", "reggaeton & latin urban", "latin urban", "salsa", "latin", "latina")
            lower.contains("classical") -> listOf("classical", "clasica")
            lower.contains("r&b") || lower.contains("rnb") || lower.contains("soul") -> listOf("r&b & soul", "r&b", "soul")
            isChristianCategory(cleanQuery) -> listOf("christian & gospel", "christian", "gospel", "worship")
            lower.contains("pop") -> listOf("pop")
            lower == "workout" -> listOf("workout", "entrenamiento", "fitness")
            lower == "focus" -> listOf("focus", "concentracion", "study")
            lower == "party" -> listOf("party", "fiesta")
            lower == "chill" -> listOf("chill", "feel good", "relax")
            else -> listOf(lower)
        }

        // Pass 1: exact normalized title match across ALL entries before substring fallback
        for (token in preferredTokens) {
            val exact = entries.firstOrNull { it.title.trim().lowercase() == token }
            if (exact != null) return exact
        }

        // Pass 2: guarded substring match excluding regional/language variants
        val generalRegionalExclusions = listOf(
            "j-pop", "jpop", "k-pop", "kpop", "c-pop", "cpop", "t-pop", "tpop",
            "cantopop", "mandopop", "j-rock", "jrock", "k-rock", "arabic", "indian",
            "desi", "hindi", "punjabi", "tamil", "telugu", "turkish", "russian",
            "french", "german", "italian", "anime", "vocaloid", "bollywood",
            "afropop", "kids", "children"
        )
        val allowKPop = isKPopCategory(cleanQuery)
        val isLatinQuery = lower.contains("latin") || lower.contains("reggaeton")

        for (token in preferredTokens) {
            val match = entries.firstOrNull { entry ->
                val titleLower = entry.title.trim().lowercase()
                if (!allowKPop && generalRegionalExclusions.any { excl -> !token.contains(excl) && titleLower.contains(excl) }) {
                    return@firstOrNull false
                }
                when {
                    token == "pop" -> titleLower.contains("pop") &&
                        !listOf("latin", "rock", "indie", "metal", "christian", "jazz", "hip").any { titleLower.contains(it) }
                    token == "rock" || token == "classic rock" -> titleLower.contains(token) &&
                        !listOf("indie", "christian", "argentine", "brazilian", "español", "espanol", "pop").any { titleLower.contains(it) }
                    isLatinQuery -> titleLower.contains(token) &&
                        !listOf("pop", "rock", "indie", "balada", "romantic", "regional", "christian").any { titleLower.contains(it) }
                    else -> titleLower.contains(token)
                }
            }
            if (match != null) return match
        }
        return null
    }

    internal fun categoryArtistSeeds(
        cleanQuery: String,
        deviceLang: String,
        rng: kotlin.random.Random = kotlin.random.Random.Default,
    ): List<String> = categoryAnchorArtistQueries(cleanQuery, deviceLang, rng)

    internal fun categoryAnchorArtistQueries(
        cleanQuery: String,
        deviceLang: String,
        rng: kotlin.random.Random = kotlin.random.Random.Default,
    ): List<String> {
        val lower = cleanQuery.lowercase()
        val lang = deviceLang.lowercase()
        if (isChristianCategory(cleanQuery)) {
            return when (lang) {
                "es" -> listOf(
                    "alabanza y adoracion artistas",
                    "musica cristiana en español artistas",
                    "Marcos Witt Miel San Marcos Jesus Adrian Romero",
                    "Barak Redimi2 Christine D'Clario",
                    "Generacion 12 Un Corazon Averly Morillo",
                ) + ES_CHRISTIAN_EMERGING_SEEDS.shuffled(rng).take(3)
                "pt" -> listOf(
                    "musica gospel adoracao artistas",
                    "Aline Barros Fernandinho Gabriela Rocha",
                    "Morada Preto no Branco Thalles Roberto",
                )
                "fr" -> listOf(
                    "musique chretienne louange artistes",
                    "Dan Luiten Impact Exo",
                )
                else -> listOf(
                    "contemporary christian artists",
                    "modern worship bands",
                    "gospel worship artists",
                )
            }
        }

        val anchorClusters: List<String> = when {
            lower == "focus" -> when (lang) {
                "es", "pt", "fr" -> listOf(
                    "Ludovico Einaudi Max Richter",
                    "Olafur Arnalds Nils Frahm",
                    "Claude Debussy Frederic Chopin",
                    "Yiruma Yann Tiersen",
                    "Brian Eno Tycho",
                    "Jon Hopkins Bonobo",
                    "Bill Evans Ryuichi Sakamoto",
                    "Nujabes Kiasmos",
                )
                else -> listOf(
                    "Ludovico Einaudi Max Richter",
                    "Olafur Arnalds Nils Frahm",
                    "Brian Eno Explosions in the Sky",
                    "Tycho Jon Hopkins",
                    "Claude Debussy Frederic Chopin",
                    "Yiruma Bonobo",
                    "Nujabes Bill Evans",
                    "Ryuichi Sakamoto Kiasmos",
                )
            }
            lower == "chill" -> when (lang) {
                "es" -> listOf(
                    "Frank Ocean Cigarettes After Sex",
                    "Daniel Caesar Lana Del Rey",
                    "Tame Impala Mac DeMarco",
                    "Khruangbin Billie Eilish",
                    "Jesse Baez Leon Larregui",
                    "Rels B Men I Trust",
                    "Nujabes Norah Jones",
                    "Tom Misch Joji",
                )
                "pt" -> listOf(
                    "Frank Ocean Cigarettes After Sex",
                    "Daniel Caesar Seu Jorge",
                    "Tame Impala Mac DeMarco",
                    "Marisa Monte Billie Eilish",
                    "Tim Bernardes Gilsons",
                    "Tom Misch Khruangbin",
                    "Nujabes Norah Jones",
                    "Lana Del Rey Joji",
                )
                else -> listOf(
                    "Frank Ocean Cigarettes After Sex",
                    "Lana Del Rey Daniel Caesar",
                    "Tame Impala Mac DeMarco",
                    "Khruangbin Billie Eilish",
                    "Men I Trust Norah Jones",
                    "SZA Tom Misch",
                    "Nujabes Bon Iver",
                    "Kali Uchis Joji",
                )
            }
            lower == "workout" -> when (lang) {
                "es" -> listOf(
                    "Eminem Linkin Park",
                    "Metallica Calvin Harris",
                    "David Guetta Daddy Yankee",
                    "Bad Bunny Skrillex",
                    "Tiesto Martin Garrix",
                    "Myke Towers Eladio Carrion",
                    "Feid Dua Lipa",
                    "AC/DC Rammstein",
                )
                "pt" -> listOf(
                    "Eminem Linkin Park",
                    "Metallica Calvin Harris",
                    "Alok David Guetta",
                    "Tiesto Martin Garrix",
                    "Skrillex Dua Lipa",
                    "Matue Kevin o Chris",
                    "Rammstein AC/DC",
                    "Travis Scott Kendrick Lamar",
                )
                else -> listOf(
                    "Eminem Linkin Park",
                    "Metallica Calvin Harris",
                    "David Guetta Tiesto",
                    "Martin Garrix Skrillex",
                    "Drake Travis Scott",
                    "AC/DC Rammstein",
                    "Dua Lipa Bad Bunny",
                    "Kendrick Lamar Imagine Dragons",
                )
            }
            lower == "party" -> when (lang) {
                "es" -> listOf(
                    "Bad Bunny Daddy Yankee",
                    "Karol G Feid",
                    "Rauw Alejandro Calvin Harris",
                    "David Guetta Tiesto",
                    "Martin Garrix Dua Lipa",
                    "J Balvin Ozuna",
                    "Quevedo Bizarrap",
                    "Pitbull Rihanna",
                )
                "pt" -> listOf(
                    "Anitta Ludmilla",
                    "Alok Vintage Culture",
                    "Pedro Sampaio Calvin Harris",
                    "David Guetta Tiesto",
                    "Dua Lipa Bad Bunny",
                    "Daddy Yankee Pitbull",
                    "Rihanna Martin Garrix",
                    "Fred again.. Disclosure",
                )
                else -> listOf(
                    "Calvin Harris David Guetta",
                    "Dua Lipa Bad Bunny",
                    "Pitbull Daddy Yankee",
                    "Tiesto Martin Garrix",
                    "Rihanna Usher",
                    "Fred again.. Disclosure",
                    "Black Eyed Peas Lady Gaga",
                    "Karol G Bruno Mars",
                )
            }
            lower.contains("k-pop") || lower.contains("kpop") -> listOf(
                "BTS BLACKPINK",
                "Stray Kids TWICE",
                "NewJeans SEVENTEEN",
                "aespa EXO",
                "ENHYPEN LE SSERAFIM",
                "TXT IVE",
                "ATEEZ IU",
                "Red Velvet (G)I-DLE",
            )
            lower.contains("indie") -> when (lang) {
                "es" -> listOf(
                    "Arctic Monkeys Tame Impala",
                    "Radiohead The Strokes",
                    "Zoe Enjambre",
                    "Siddhartha Leon Larregui",
                    "Vetusta Morla Gorillaz",
                    "Florence + The Machine Vampire Weekend",
                    "Lana Del Rey Interpol",
                    "Mitski Mac DeMarco",
                )
                else -> listOf(
                    "Arctic Monkeys Tame Impala",
                    "Radiohead The Strokes",
                    "Florence + The Machine Vampire Weekend",
                    "Gorillaz Arcade Fire",
                    "Cigarettes After Sex Lana Del Rey",
                    "Interpol Phoenix",
                    "Mitski Mac DeMarco",
                    "The Smiths MGMT",
                )
            }
            lower.contains("metal") -> when (lang) {
                "es" -> listOf(
                    "Metallica Iron Maiden",
                    "Black Sabbath Slipknot",
                    "Megadeth System of a Down",
                    "Gojira Judas Priest",
                    "Slayer Nightwish",
                    "Rata Blanca Mago de Oz",
                    "Rammstein Pantera",
                    "Tool Avenged Sevenfold",
                )
                else -> listOf(
                    "Metallica Iron Maiden",
                    "Black Sabbath Slipknot",
                    "Megadeth System of a Down",
                    "Gojira Judas Priest",
                    "Slayer Nightwish",
                    "Pantera Tool",
                    "Rammstein Avenged Sevenfold",
                    "Opeth Mastodon",
                )
            }
            lower.contains("rock") -> when (lang) {
                "es" -> listOf(
                    "Queen The Rolling Stones",
                    "Led Zeppelin Foo Fighters",
                    "Soda Stereo Heroes del Silencio",
                    "Cafe Tacvba Enanitos Verdes",
                    "Pink Floyd Linkin Park",
                    "Red Hot Chili Peppers AC/DC",
                    "Green Day Pearl Jam",
                    "Muse Radiohead",
                )
                "pt" -> listOf(
                    "Queen The Rolling Stones",
                    "Led Zeppelin Foo Fighters",
                    "Legiao Urbana Charlie Brown Jr.",
                    "Skank Os Paralamas do Sucesso",
                    "Pink Floyd Linkin Park",
                    "Red Hot Chili Peppers AC/DC",
                    "Green Day Pearl Jam",
                    "Muse Radiohead",
                )
                "fr" -> listOf(
                    "Queen The Rolling Stones",
                    "Led Zeppelin Foo Fighters",
                    "Indochine Telephone",
                    "Noir Desir Phoenix",
                    "Pink Floyd Linkin Park",
                    "Red Hot Chili Peppers AC/DC",
                    "Green Day Pearl Jam",
                    "Muse Radiohead",
                )
                else -> listOf(
                    "Queen The Rolling Stones",
                    "Led Zeppelin Foo Fighters",
                    "Nirvana Pink Floyd",
                    "Linkin Park Red Hot Chili Peppers",
                    "AC/DC Green Day",
                    "The Beatles Pearl Jam",
                    "Muse Radiohead",
                    "Guns N' Roses Fleetwood Mac",
                )
            }
            lower.contains("hip hop") || lower.contains("hip-hop") || lower.contains("rap") -> when (lang) {
                "es" -> listOf(
                    "Kendrick Lamar 2Pac",
                    "Eminem Drake",
                    "Residente Canserbero",
                    "Trueno Duki",
                    "Travis Scott J. Cole",
                    "Future Nas",
                    "Snoop Dogg Metro Boomin",
                    "50 Cent Dr. Dre",
                )
                "pt" -> listOf(
                    "Kendrick Lamar 2Pac",
                    "Eminem Drake",
                    "Racionais MC's Matue",
                    "Djonga Filipe Ret",
                    "Travis Scott J. Cole",
                    "Future Nas",
                    "Snoop Dogg Metro Boomin",
                    "50 Cent Dr. Dre",
                )
                "fr" -> listOf(
                    "Kendrick Lamar 2Pac",
                    "Eminem Drake",
                    "Ninho Damso",
                    "Booba Nekfeu",
                    "Travis Scott J. Cole",
                    "Future Nas",
                    "Snoop Dogg Metro Boomin",
                    "50 Cent Dr. Dre",
                )
                else -> listOf(
                    "Kendrick Lamar 2Pac",
                    "Eminem Drake",
                    "Travis Scott J. Cole",
                    "Future Nas",
                    "Snoop Dogg Metro Boomin",
                    "The Notorious B.I.G. 50 Cent",
                    "OutKast A\$AP Rocky",
                    "Dr. Dre Ice Cube",
                )
            }
            lower.contains("electronic") || lower.contains("edm") || lower.contains("dance") -> when (lang) {
                "fr" -> listOf(
                    "Daft Punk Justice",
                    "David Guetta DJ Snake",
                    "Calvin Harris Tiesto",
                    "Avicii Martin Garrix",
                    "Skrillex Fred again..",
                    "Deadmau5 Kygo",
                    "Disclosure Zedd",
                    "Armin van Buuren Charlotte de Witte",
                )
                "es" -> listOf(
                    "Daft Punk Calvin Harris",
                    "David Guetta Tiesto",
                    "Avicii Martin Garrix",
                    "Skrillex Fred again..",
                    "Deadmau5 Kygo",
                    "Disclosure Zedd",
                    "Armin van Buuren Bizarrap",
                    "Alok Peggy Gou",
                )
                else -> listOf(
                    "Daft Punk Calvin Harris",
                    "David Guetta Tiesto",
                    "Avicii Martin Garrix",
                    "Skrillex Fred again..",
                    "Deadmau5 Kygo",
                    "Disclosure Zedd",
                    "Armin van Buuren RUFUS DU SOL",
                    "Justice Eric Prydz",
                )
            }
            lower.contains("jazz") || lower.contains("blues") -> listOf(
                "Miles Davis John Coltrane",
                "Frank Sinatra Ella Fitzgerald",
                "B.B. King Louis Armstrong",
                "Nina Simone Chet Baker",
                "Bill Evans Stevie Ray Vaughan",
                "Herbie Hancock Norah Jones",
                "Robert Glasper Buddy Guy",
                "Kamasi Washington Laufey",
            )
            lower.contains("latin") || lower.contains("reggaeton") || lower.contains("salsa") -> when (lang) {
                "pt" -> listOf(
                    "Bad Bunny Daddy Yankee",
                    "Karol G Anitta",
                    "Feid Rauw Alejandro",
                    "J Balvin Ozuna",
                    "Maluma Don Omar",
                    "Wisin & Yandel Romeo Santos",
                    "Marc Anthony Myke Towers",
                    "Quevedo Shakira",
                )
                else -> listOf(
                    "Bad Bunny Daddy Yankee",
                    "Karol G Feid",
                    "Rauw Alejandro J Balvin",
                    "Ozuna Maluma",
                    "Don Omar Wisin & Yandel",
                    "Romeo Santos Marc Anthony",
                    "Myke Towers Quevedo",
                    "Nicky Jam Juan Luis Guerra",
                )
            }
            lower.contains("classical") -> listOf(
                "Ludwig van Beethoven Wolfgang Amadeus Mozart",
                "Johann Sebastian Bach Frederic Chopin",
                "Pyotr Ilyich Tchaikovsky Antonio Vivaldi",
                "Claude Debussy Ludovico Einaudi",
                "Max Richter Hans Zimmer",
                "Yo-Yo Ma Lang Lang",
                "Sergei Rachmaninoff Franz Schubert",
                "Johannes Brahms Gustavo Dudamel",
            )
            lower.contains("r&b") || lower.contains("rnb") || lower.contains("soul") -> listOf(
                "The Weeknd SZA",
                "Frank Ocean Alicia Keys",
                "Usher Stevie Wonder",
                "Aretha Franklin Marvin Gaye",
                "Bruno Mars Daniel Caesar",
                "Beyonce H.E.R.",
                "Brent Faiyaz Bryson Tiller",
                "Khalid Anderson .Paak",
            )
            lower.contains("pop") -> when (lang) {
                "es" -> listOf(
                    "Taylor Swift Dua Lipa",
                    "The Weeknd Bruno Mars",
                    "Shakira Karol G",
                    "Aitana Sebastian Yatra",
                    "Morat Ariana Grande",
                    "Billie Eilish Ed Sheeran",
                    "Harry Styles Lady Gaga",
                    "Olivia Rodrigo Sabrina Carpenter",
                )
                "pt" -> listOf(
                    "Taylor Swift Dua Lipa",
                    "The Weeknd Bruno Mars",
                    "Anitta Luisa Sonza",
                    "IZA Jao",
                    "Ariana Grande Billie Eilish",
                    "Ed Sheeran Harry Styles",
                    "Lady Gaga Olivia Rodrigo",
                    "Sabrina Carpenter Justin Bieber",
                )
                "fr" -> listOf(
                    "Taylor Swift Dua Lipa",
                    "The Weeknd Bruno Mars",
                    "Stromae Aya Nakamura",
                    "Angele Louane",
                    "Clara Luciani Ariana Grande",
                    "Billie Eilish Ed Sheeran",
                    "Harry Styles Lady Gaga",
                    "Olivia Rodrigo Sabrina Carpenter",
                )
                else -> listOf(
                    "Taylor Swift Dua Lipa",
                    "The Weeknd Bruno Mars",
                    "Ariana Grande Billie Eilish",
                    "Ed Sheeran Harry Styles",
                    "Lady Gaga Olivia Rodrigo",
                    "Sabrina Carpenter Justin Bieber",
                    "Rihanna Adele",
                    "Coldplay Chappell Roan",
                )
            }
            else -> return listOf("top $cleanQuery", "$cleanQuery essentials", "$cleanQuery classics")
        }

        // Keep anchorClusters[0..1] in lead positions and shuffle tail clusters slightly between sessions
        val head = anchorClusters.take(2)
        val tail = anchorClusters.drop(2).shuffled(rng)
        return head + tail
    }

    private val latestSearchContinuationToken = java.util.concurrent.ConcurrentHashMap<Pair<String, String?>, String>()

    internal fun seedSearchContinuationTokenForTest(query: String, params: String?, token: String) {
        latestSearchContinuationToken[query to params] = token
    }

    open internal suspend fun fetchSearchContinuation(continuation: String): Pair<OnlineSearchResult, String?> =
        withContext(Dispatchers.IO) {
            if (continuation.isBlank()) return@withContext OnlineSearchResult() to null
            try {
                val requestBodyJson = JSONObject().apply {
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", "WEB_REMIX")
                            put("clientVersion", "1.20240101.01.00")
                            put("hl", "en")
                            put("gl", deviceCountryProvider())
                        })
                    })
                    put("continuation", continuation)
                }
                val request = Request.Builder()
                    .url("https://music.youtube.com/youtubei/v1/search")
                    .post(requestBodyJson.toString().toRequestBody(jsonMediaType))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Referer", "https://music.youtube.com/")
                    .build()

                httpClient.newCall(request).awaitResponse().use { response ->
                    if (!response.isSuccessful) return@withContext OnlineSearchResult() to null
                    val body = response.body?.string() ?: return@withContext OnlineSearchResult() to null
                    return@withContext InnerTubeParser.parseSearchContinuation(body)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Error fetching search continuation")
                return@withContext OnlineSearchResult() to null
            }
        }

    companion object {
        const val PARAMS_ARTISTS = "EgWKAQIgAWoKEAkQChAFEAMQBA=="
        const val PARAMS_SONGS = "EgWKAQIIAWoKEAkQChAFEAMQBA=="
        const val MIN_TARGET_ARTISTS = 90
        private const val MAX_GLOBAL_ARTISTS_IN_LOCALE_CHRISTIAN = 6
        private const val MOODS_DIRECTORY_TTL_MS = 24L * 60L * 60L * 1000L
        private const val NATIVE_CATEGORY_TIMEOUT_MS = 2500L
        private const val NATIVE_PLAYLIST_TIMEOUT_MS = 1500L
        private const val ARTIST_BROWSE_HOP_TIMEOUT_MS = 1500L
        private const val CATEGORY_SINGLE_WAVE_BROWSE_CAP = 12

        const val VISIONOS_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        const val IOS_PRODUCER_USER_AGENT =
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        const val ANDROID_USER_AGENT =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"
        const val IOS_USER_AGENT =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        const val TV_USER_AGENT =
            "Mozilla/5.0 (PlayStation 4 5.05) AppleWebKit/605.1.15 (KHTML, like Gecko)"
        private const val VISITOR_DATA_TTL_MS = 30L * 60L * 1000L
        internal const val CLIENT_COOLDOWN_MS = 15L * 60L * 1000L
        private val DEFAULT_STREAM_CLIENT_ORDER = listOf(
            StreamClient.IOS_PRODUCER,
            StreamClient.VISIONOS,
            StreamClient.IOS,
            StreamClient.ANDROID,
        )
        private val ALT_TRACK_CLIENT_ORDER = listOf(
            StreamClient.IOS_PRODUCER,
            StreamClient.VISIONOS,
        )

        private val STREAM_CLIENT_REGEX = Regex("""[?&]c=([^&]+)""", RegexOption.IGNORE_CASE)
        private val QUERY_STOP_WORDS_REGEX =
            Regex("(?i)\\b(artists|artistas|composers|canciones|songs|music|musica)\\b")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val SEARCH_ARTIST_TOKEN_SPLIT_REGEX =
            Regex("""\s*(?:,|&|\bfeat\.|\bft\.?)\s*""", RegexOption.IGNORE_CASE)
        private val MANUAL_TRACK_TOKEN_SPLIT_REGEX =
            Regex("""\s*(?:,|&|\bfeat\.|\bfeat\b|\bft\.|\bft\b)\s*""", RegexOption.IGNORE_CASE)
        private val DIACRITIC_MARKS_REGEX = Regex("\\p{M}+")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
        private val EAST_ASIAN_LANGS = setOf("ja", "ko", "zh")
        private val PIPED_FALLBACK_INSTANCES = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.private.coffee",
            "https://pipedapi.leptons.xyz",
            "https://pipedapi.drgns.space",
        )

        private data class ScoredItem<T>(
            val item: T,
            val score: Double,
            val index: Int,
        )

        private inline fun <T> sortedByScoreDescending(
            list: List<T>,
            scorer: (T) -> Double,
        ): List<T> {
            if (list.size <= 1) return list
            return list
                .mapIndexed { index, item -> ScoredItem(item, scorer(item), index) }
                .sortedWith(compareByDescending<ScoredItem<T>> { it.score }.thenBy { it.index })
                .map { it.item }
        }

        enum class StreamClient {
            VISIONOS,
            IOS_PRODUCER,
            ANDROID,
            IOS,
            TV,
        }

        fun detectStreamClient(url: String?): StreamClient? {
            if (url.isNullOrBlank()) return null
            val client = STREAM_CLIENT_REGEX.find(url)?.groupValues?.getOrNull(1)?.uppercase()
                ?: return null
            return when {
                client == "VISIONOS" -> StreamClient.VISIONOS
                client == "IOS_PRODUCER" -> StreamClient.IOS_PRODUCER
                client == "IOS" -> StreamClient.IOS
                client.startsWith("TVHTML5") -> StreamClient.TV
                client == "ANDROID" -> StreamClient.ANDROID
                else -> null
            }
        }

        fun userAgentForStreamUri(url: String?): String =
            when (detectStreamClient(url)) {
                StreamClient.VISIONOS -> VISIONOS_USER_AGENT
                StreamClient.IOS_PRODUCER -> IOS_PRODUCER_USER_AGENT
                StreamClient.IOS -> IOS_USER_AGENT
                StreamClient.TV -> TV_USER_AGENT
                StreamClient.ANDROID, null -> ANDROID_USER_AGENT
            }

        internal fun isChristianCategory(cleanQuery: String): Boolean {
            val lower = cleanQuery.lowercase()
            return lower.contains("christian") ||
                lower.contains("worship") ||
                lower.contains("cristian") ||
                lower.contains("alabanza") ||
                lower.contains("gospel")
        }

        internal fun isKPopCategory(cleanQuery: String): Boolean {
            val lower = cleanQuery.lowercase()
            return lower.contains("k-pop") || lower.contains("kpop")
        }

        internal fun containsEastAsianScript(text: String): Boolean {
            for (ch in text) {
                when (ch) {
                    in '\u3040'..'\u309F', // Hiragana
                    in '\u30A0'..'\u30FF', // Katakana
                    in '\uAC00'..'\uD7AF', // Hangul Syllables
                    in '\u1100'..'\u11FF', // Hangul Jamo
                    in '\u3130'..'\u318F', // Hangul Compatibility Jamo
                    in '\u4E00'..'\u9FFF', // CJK Unified Ideographs
                    -> return true
                }
            }
            return false
        }

        private val CATEGORY_TRACK_ARTIST_SPLIT_REGEX =
            Regex("""\s*(?:,|&|\bfeat\.|\bfeat\b|\bft\.|\bft\b|\bx\b)\s*""", RegexOption.IGNORE_CASE)

        private fun normalizeCategoryBlockKey(raw: String): String {
            val normalized = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
                .replace(DIACRITIC_MARKS_REGEX, "")
                .lowercase()
            return normalized.replace(NON_ALNUM_REGEX, "")
        }

        private val LATIN_OFF_GENRE_ARTISTS = listOf(
            "zoe", "belanova", "moenia", "andrea bocelli", "josean log", "mon laferte",
            "julieta venegas", "enjambre", "cafe tacvba", "soda stereo", "heroes del silencio",
            "leon larregui", "siddhartha", "carla morrison", "natalia lafourcade", "mana",
            "luis miguel", "jesse & joy", "jesse joy", "sin bandera", "camila", "reik",
            "kevin kaarl", "ed maverick", "aitana", "morat", "marta sanchez",
            "thiago navarro", "thiago navarro music", "camilo sesto", "jose jose", "juan gabriel",
            "caifanes", "babasonicos", "los bunkers", "vetusta morla", "love of lesbian",
            "porter", "dld", "division minuscula", "fobia", "molotov", "pxndx", "kinky",
            "plastilina mosh", "miranda", "belinda", "ha ash", "yuridia",
            "christian nodal", "peso pluma", "grupo frontera", "fuerza regida", "junior h",
            "natanael cano", "carin leon", "julion alvarez",
        ).map(::normalizeCategoryBlockKey).toSet()

        private val POP_EAST_ASIAN_AND_BLEED_ARTISTS = listOf(
            "yoasobi", "ado", "fujii kaze", "kenshi yonezu", "tatsuya kitani", "ikimonogakari",
            "vk blanka", "vickeblanka", "halcali", "aina the end", "yoeko kurahashi", "9lana",
            "one or eight", "bbpanzu", "lisa", "radwimps", "official hige dandism",
            "mrs green apple", "king gnu", "vaundy", "creepy nuts", "imase", "eve", "aimer",
            "reol", "zutomayo", "yorushika", "bts", "blackpink", "stray kids", "twice",
            "newjeans", "seventeen", "aespa", "exo", "enhypen", "le sserafim", "ive",
            "txt", "tomorrow x together", "ateez", "itzy", "gi dle", "g idle", "nct 127",
            "nct dream", "red velvet", "jung kook", "jimin", "suga", "illit", "babymonster",
        ).map(::normalizeCategoryBlockKey).toSet()

        internal fun isOffGenreCategoryArtist(
            artistName: String,
            cleanQuery: String,
            deviceLang: String = "en",
        ): Boolean {
            if (artistName.isBlank() || cleanQuery.isBlank()) return false
            if (isChristianCategory(cleanQuery)) {
                return isChristianSecularArtistBlocked(artistName)
            }
            val lang = deviceLang.lowercase()
            val isKPop = isKPopCategory(cleanQuery)
            val allowEastAsian = isKPop || lang in EAST_ASIAN_LANGS
            if (!allowEastAsian && containsEastAsianScript(artistName)) {
                return true
            }
            val norm = normalizeCategoryBlockKey(artistName)
            if (norm.isEmpty()) return false
            val lower = cleanQuery.lowercase()
            return when {
                lower.contains("latin") || lower.contains("reggaeton") -> norm in LATIN_OFF_GENRE_ARTISTS
                lower.contains("pop") && !isKPop ->
                    lang !in EAST_ASIAN_LANGS && norm in POP_EAST_ASIAN_AND_BLEED_ARTISTS
                else -> false
            }
        }

        internal fun isOffGenreCategoryTrack(
            track: OnlineTrack,
            cleanQuery: String,
            deviceLang: String = "en",
        ): Boolean {
            if (cleanQuery.isBlank()) return false
            if (isChristianCategory(cleanQuery)) {
                return isChristianSecularArtistBlocked(track.artist)
            }
            val lang = deviceLang.lowercase()
            val allowEastAsian = isKPopCategory(cleanQuery) || lang in EAST_ASIAN_LANGS
            if (!allowEastAsian && (containsEastAsianScript(track.title) || containsEastAsianScript(track.artist))) {
                return true
            }
            if (isOffGenreCategoryArtist(track.artist, cleanQuery, lang)) return true
            val tokens = CATEGORY_TRACK_ARTIST_SPLIT_REGEX.split(track.artist)
            return tokens.any { token ->
                val trimmed = token.trim()
                trimmed.isNotEmpty() && isOffGenreCategoryArtist(trimmed, cleanQuery, lang)
            }
        }

        internal fun rankCategoryTracks(
            cleanQuery: String,
            tracks: List<OnlineTrack>,
            finalArtists: List<OnlineArtistSummary>,
        ): List<OnlineTrack> {
            if (tracks.size <= 1) return tracks
            val anchors = categoryCanonicalAnchorNames(cleanQuery)
            val top20Ids = finalArtists.take(20).map { it.id }.filter { it.isNotBlank() }.toHashSet()
            val top20Norms = finalArtists.take(20).map { SongMatcher.normalizeArtist(it.name) }.filter { it.isNotEmpty() }.toHashSet()
            val allArtistIds = finalArtists.map { it.id }.filter { it.isNotBlank() }.toHashSet()
            val allArtistNorms = finalArtists.map { SongMatcher.normalizeArtist(it.name) }.filter { it.isNotEmpty() }.toHashSet()
            val isElectronic = cleanQuery.lowercase().let { it.contains("electronic") || it.contains("edm") || it.contains("dance") }

            fun primaryArtistNorm(artistField: String): String {
                val primary = CATEGORY_TRACK_ARTIST_SPLIT_REGEX.split(artistField).firstOrNull()?.trim().orEmpty()
                return SongMatcher.normalizeArtist(primary).ifBlank { SongMatcher.normalizeArtist(artistField) }
            }

            fun scoreTrack(track: OnlineTrack): Double {
                val tokens = CATEGORY_TRACK_ARTIST_SPLIT_REGEX.split(track.artist).map { it.trim() }.filter { it.isNotEmpty() }
                val normTokens = tokens.map { SongMatcher.normalizeArtist(it) }.filter { it.isNotEmpty() }
                val artistId = track.artistId.orEmpty()

                val isAnchor = normTokens.any { it in anchors }
                val inTop20 = (artistId.isNotBlank() && artistId in top20Ids) || normTokens.any { it in top20Norms }
                val inVerified = (artistId.isNotBlank() && artistId in allArtistIds) || normTokens.any { it in allArtistNorms }
                val hasMeta = !track.album.isNullOrBlank() && !track.artworkUrl.isNullOrBlank()
                val hasRemixOrLivePenalty = InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(track.title) ||
                    (!isElectronic && InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(track.title))

                var score = 0.0
                if (isAnchor) score += 60.0
                if (inTop20) score += 40.0
                else if (inVerified) score += 20.0
                if (hasMeta) score += 10.0
                if (hasRemixOrLivePenalty) score -= 15.0
                return score
            }

            val scored =
                tracks.mapIndexed { index, track ->
                    ScoredItem(track, scoreTrack(track), index)
                }.sortedWith(
                    compareByDescending<ScoredItem<OnlineTrack>> { it.score }.thenBy { it.index }
                ).map { it.item }

            // Enforce artist diversity in top showcase slots while retaining every track
            val ordered = ArrayList<OnlineTrack>(scored.size)
            val deferredTop6 = mutableListOf<OnlineTrack>()
            val deferredTop20 = mutableListOf<OnlineTrack>()
            val counts = HashMap<String, Int>()

            for (track in scored) {
                val key = primaryArtistNorm(track.artist)
                val used = if (key.isEmpty()) 0 else (counts[key] ?: 0)
                when {
                    ordered.size < 6 -> {
                        if (used >= 1) {
                            deferredTop6.add(track)
                        } else {
                            ordered.add(track)
                            if (key.isNotEmpty()) counts[key] = used + 1
                        }
                    }
                    ordered.size < 20 -> {
                        if (used >= 2) {
                            deferredTop20.add(track)
                        } else {
                            ordered.add(track)
                            if (key.isNotEmpty()) counts[key] = used + 1
                        }
                    }
                    else -> ordered.add(track)
                }
            }

            val top6Head = ordered.take(6).toMutableList()
            val middle = ordered.drop(6).take(14).toMutableList()
            val tail = ordered.drop(20)
            val result = ArrayList<OnlineTrack>(scored.size)
            result.addAll(top6Head)
            result.addAll(middle)
            result.addAll(deferredTop6)
            result.addAll(deferredTop20)
            result.addAll(tail)
            return result
        }

        private val CATEGORY_ANCHOR_NAMES: Map<String, Set<String>> = mapOf(
            "electronic" to listOf(
                "Daft Punk", "Calvin Harris", "David Guetta", "Tiesto", "Avicii",
                "Martin Garrix", "Skrillex", "Fred again..", "Deadmau5", "Kygo",
                "Disclosure", "Zedd", "Armin van Buuren", "Justice", "Eric Prydz",
                "Bicep", "Peggy Gou", "Bizarrap", "Alok", "Madeon", "The Chainsmokers",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "hiphop" to listOf(
                "Kendrick Lamar", "2Pac", "Eminem", "Drake", "Travis Scott",
                "J. Cole", "Future", "Nas", "Snoop Dogg", "Metro Boomin",
                "The Notorious B.I.G.", "50 Cent", "OutKast", "A\$AP Rocky", "Dr. Dre",
                "Tyler, The Creator", "Ice Cube", "Lil Wayne", "Playboi Carti", "MF DOOM",
                "Residente", "Canserbero", "Trueno", "Duki", "Eladio Carrion",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "rock" to listOf(
                "Queen", "The Rolling Stones", "Led Zeppelin", "Foo Fighters", "Nirvana",
                "Pink Floyd", "Linkin Park", "Red Hot Chili Peppers", "AC/DC", "Green Day",
                "The Beatles", "Pearl Jam", "Muse", "Radiohead", "Guns N' Roses",
                "Soda Stereo", "Heroes del Silencio", "Cafe Tacvba", "Enanitos Verdes",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "metal" to listOf(
                "Metallica", "Iron Maiden", "Black Sabbath", "Slipknot", "Megadeth",
                "System of a Down", "Gojira", "Judas Priest", "Slayer", "Nightwish",
                "Pantera", "Tool", "Rammstein", "Avenged Sevenfold", "Opeth",
                "Mastodon", "Dream Theater", "Bring Me The Horizon", "Lamb of God", "Korn",
                "Rata Blanca", "Mago de Oz",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "pop" to listOf(
                "Taylor Swift", "Dua Lipa", "The Weeknd", "Bruno Mars", "Ariana Grande",
                "Billie Eilish", "Ed Sheeran", "Harry Styles", "Lady Gaga", "Olivia Rodrigo",
                "Sabrina Carpenter", "Justin Bieber", "Rihanna", "Katy Perry", "Coldplay",
                "Shakira", "Karol G", "Aitana", "Morat", "Stromae",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "jazz" to listOf(
                "Miles Davis", "John Coltrane", "Frank Sinatra", "Ella Fitzgerald", "B.B. King",
                "Louis Armstrong", "Nina Simone", "Chet Baker", "Bill Evans", "Stevie Ray Vaughan",
                "Herbie Hancock", "Norah Jones", "Robert Glasper", "Buddy Guy", "Etta James",
                "Kamasi Washington", "Laufey", "Muddy Waters", "Duke Ellington", "Dave Brubeck",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "latin" to listOf(
                "Bad Bunny", "Daddy Yankee", "Shakira", "Karol G", "Feid",
                "J Balvin", "Rauw Alejandro", "Romeo Santos", "Marc Anthony", "Ozuna",
                "Maluma", "Don Omar", "Wisin & Yandel", "Juan Luis Guerra", "Myke Towers",
                "Quevedo", "Young Miko", "Anitta", "Nicky Jam", "Anuel AA",
                "Arcangel", "Aventura", "Prince Royce", "Tego Calderon", "Celia Cruz",
                "Hector Lavoe", "Grupo Niche",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "classical" to listOf(
                "Ludwig van Beethoven", "Wolfgang Amadeus Mozart", "Johann Sebastian Bach",
                "Frederic Chopin", "Pyotr Ilyich Tchaikovsky", "Antonio Vivaldi", "Claude Debussy",
                "Ludovico Einaudi", "Max Richter", "Hans Zimmer", "Yo-Yo Ma", "Lang Lang",
                "Sergei Rachmaninoff", "Franz Schubert", "Johannes Brahms", "Gustavo Dudamel",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "indie" to listOf(
                "Arctic Monkeys", "Tame Impala", "Radiohead", "The Strokes", "Florence + The Machine",
                "Vampire Weekend", "Gorillaz", "Arcade Fire", "Cigarettes After Sex", "Lana Del Rey",
                "Interpol", "Phoenix", "Mitski", "Mac DeMarco", "The Smiths", "MGMT",
                "Zoe", "Enjambre", "Siddhartha", "Leon Larregui",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "rnb" to listOf(
                "The Weeknd", "SZA", "Frank Ocean", "Alicia Keys", "Usher",
                "Stevie Wonder", "Aretha Franklin", "Marvin Gaye", "Bruno Mars", "Daniel Caesar",
                "Beyonce", "H.E.R.", "Brent Faiyaz", "Bryson Tiller", "Khalid",
                "Anderson .Paak", "Lauryn Hill", "Erykah Badu", "Victoria Monet", "Chris Brown",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
            "kpop" to listOf(
                "BTS", "BLACKPINK", "Stray Kids", "TWICE", "NewJeans",
                "SEVENTEEN", "aespa", "EXO", "ENHYPEN", "LE SSERAFIM",
                "TXT", "IVE", "ATEEZ", "IU", "Red Velvet", "(G)I-DLE", "NCT 127", "ITZY", "Jung Kook",
            ).map { SongMatcher.normalizeArtist(it) }.toSet(),
        )

        internal fun categoryCanonicalAnchorNames(cleanQuery: String): Set<String> {
            val lower = cleanQuery.lowercase()
            return when {
                lower.contains("k-pop") || lower.contains("kpop") -> CATEGORY_ANCHOR_NAMES["kpop"].orEmpty()
                lower.contains("indie") -> CATEGORY_ANCHOR_NAMES["indie"].orEmpty()
                lower.contains("electronic") || lower.contains("edm") || lower.contains("dance") ->
                    CATEGORY_ANCHOR_NAMES["electronic"].orEmpty()
                lower.contains("hip hop") || lower.contains("hip-hop") || lower.contains("rap") ->
                    CATEGORY_ANCHOR_NAMES["hiphop"].orEmpty()
                lower.contains("metal") -> CATEGORY_ANCHOR_NAMES["metal"].orEmpty()
                lower.contains("rock") -> CATEGORY_ANCHOR_NAMES["rock"].orEmpty()
                lower.contains("jazz") || lower.contains("blues") -> CATEGORY_ANCHOR_NAMES["jazz"].orEmpty()
                lower.contains("latin") || lower.contains("reggaeton") -> CATEGORY_ANCHOR_NAMES["latin"].orEmpty()
                lower.contains("classical") -> CATEGORY_ANCHOR_NAMES["classical"].orEmpty()
                lower.contains("r&b") || lower.contains("rnb") || lower.contains("soul") ->
                    CATEGORY_ANCHOR_NAMES["rnb"].orEmpty()
                lower.contains("pop") -> CATEGORY_ANCHOR_NAMES["pop"].orEmpty()
                else -> emptySet()
            }
        }

        private val ES_CHRISTIAN_EMERGING_SEEDS = listOf(
            "Abel Meza",
            "Montesanto",
            "Kike Pavon",
            "Living Worship",
            "Oasis Ministry",
        )

        private val CHRISTIAN_SECULAR_BLOCKLIST = setOf(
            "kanye west", "ye", "drake", "j. cole", "j cole", "kendrick lamar",
            "travis scott", "dj khaled", "lil baby", "future", "nicki minaj",
            "eminem", "jay-z", "jay z", "21 savage", "lil wayne", "post malone",
            "the weeknd", "bad bunny", "justin bieber", "snoop dogg", "chris brown",
            "playboi carti", "young thug", "gunna", "metro boomin", "tyler, the creator",
            "cardi b", "megan thee stallion", "doja cat", "sza", "beyonce", "beyoncé",
            "rihanna", "taylor swift", "ariana grande", "billie eilish", "dr. dre",
            "50 cent", "wiz khalifa", "kid cudi", "a\$ap rocky", "asap rocky"
        )

        internal fun isChristianSecularArtistBlocked(artistName: String): Boolean {
            val norm = artistName.trim().lowercase()
            if (norm.isEmpty()) return false
            return CHRISTIAN_SECULAR_BLOCKLIST.any { blocked ->
                norm == blocked || norm.contains(blocked)
            }
        }
    }

    open internal suspend fun fetchSearchPayload(query: String, params: String? = null): OnlineSearchResult = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext OnlineSearchResult()

        try {
            val requestBodyJson = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", "en")
                        put("gl", deviceCountryProvider())
                    })
                })
                put("query", query)
                if (!params.isNullOrBlank()) {
                    put("params", params)
                }
            }

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search")
                .post(requestBodyJson.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Referer", "https://music.youtube.com/")
                .build()

            httpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) {
                    L.w("Search failed with HTTP code: %d", response.code)
                    return@withContext OnlineSearchResult()
                }

                val responseBody = response.body?.string() ?: return@withContext OnlineSearchResult()
                val root = JSONObject(responseBody)
                val nextToken = InnerTubeParser.extractSearchContinuationToken(root)
                if (!nextToken.isNullOrBlank()) {
                    latestSearchContinuationToken[query to params] = nextToken
                }
                return@withContext InnerTubeParser.parseMultiCategorySearch(
                    root,
                    isSongsOnlyContext = params == PARAMS_SONGS
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error executing search for query: %s", query)
            return@withContext OnlineSearchResult()
        }
    }

    /**
     * Fetches predictive search suggestions and direct music entity shortcuts from YouTube Music's
     * `/youtubei/v1/music/get_search_suggestions` endpoint. Degrades silently to
     * [OnlineSearchSuggestions.EMPTY] on network/HTTP/parse errors while respecting cancellation.
     */
    open suspend fun fetchSearchSuggestions(input: String): OnlineSearchSuggestions = withContext(Dispatchers.IO) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return@withContext OnlineSearchSuggestions.EMPTY

        try {
            val lang = deviceLanguageProvider().ifBlank { "en" }
            val requestBodyJson = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", lang)
                        put("gl", deviceCountryProvider())
                    })
                })
                put("input", trimmed)
            }

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/music/get_search_suggestions")
                .post(requestBodyJson.toString().toRequestBody(jsonMediaType))
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                )
                .header("Referer", "https://music.youtube.com/")
                .build()

            suggestionsHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) {
                    L.d("Search suggestions failed with HTTP code: %d", response.code)
                    return@withContext OnlineSearchSuggestions.EMPTY
                }
                val body = response.body?.string() ?: return@withContext OnlineSearchSuggestions.EMPTY
                return@withContext InnerTubeParser.parseSearchSuggestions(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.d(e, "Search suggestions request failed silently for input: %s", trimmed)
            return@withContext OnlineSearchSuggestions.EMPTY
        }
    }

    /**
     * Executes an online music search on YouTube Music returning songs.
     */
    open suspend fun search(query: String): List<OnlineTrack> = withContext(Dispatchers.IO) {
        searchCategorized(query).tracks
    }

    /**
     * Browses home feed, optionally filtered by a specific music category or mood.
     */
    open suspend fun browseHomeFeed(category: String? = null): org.nov0caina.sounder.online.model.HomeFeedData = withContext(Dispatchers.IO) {
        val normCat = category?.trim()?.lowercase()
        if (normCat.isNullOrBlank() || normCat == "all" || normCat == "todo") {
            return@withContext coroutineScope {
                val homeDeferred = async { fetchBrowseJson("FEmusic_home") }
                val exploreDeferred = async { fetchBrowseJson("FEmusic_explore") }
                val chartsDeferred = async { fetchBrowseJson("FEmusic_charts") }

                val homeJson = homeDeferred.await()
                val exploreJson = exploreDeferred.await()
                val chartsJson = chartsDeferred.await()

                var feed = InnerTubeParser.parseHomeFeed(homeJson, exploreJson, chartsJson)

                if (feed.trendingTracks.isEmpty()) {
                    val searchFallback = searchCategorized("Tendencias musica")
                    feed = feed.copy(
                        trendingTracks = searchFallback.tracks,
                        popularArtists = if (feed.popularArtists.isEmpty()) searchFallback.artists else feed.popularArtists
                    )
                }

                if (feed.trendingTracks.size < 20) {
                    val seenIds = feed.trendingTracks.map { it.id }.toMutableSet()
                    val additional = mutableListOf<OnlineTrack>()
                    for (qp in feed.quickPicks) {
                        if (seenIds.add(qp.id)) {
                            additional.add(qp)
                            if (feed.trendingTracks.size + additional.size >= 20) break
                        }
                    }
                    if (feed.trendingTracks.size + additional.size < 20) {
                        try {
                            val moreFallback = searchCategorized("Top 50 musica mundial").tracks
                            for (t in moreFallback) {
                                if (seenIds.add(t.id)) {
                                    additional.add(t)
                                    if (feed.trendingTracks.size + additional.size >= 20) break
                                }
                            }
                        } catch (e: Exception) {
                            L.w(e, "Error fetching additional trending tracks for home feed")
                        }
                    }
                    if (additional.isNotEmpty()) {
                        feed = feed.copy(trendingTracks = feed.trendingTracks + additional)
                    }
                }

                feed
            }
        }

        coroutineScope {
            val deviceLang = deviceLanguageProvider().lowercase()
            val rng = randomProvider()
            val anchorQueries = categoryAnchorArtistQueries(normCat, deviceLang, rng)
            val primaryAnchor = anchorQueries.getOrNull(0) ?: category
            val secondaryAnchor = anchorQueries.getOrNull(1) ?: primaryAnchor

            val nativeDeferred = async {
                try {
                    resolveNativeCategoryContent(normCat)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    OnlineSearchResult()
                }
            }
            val tracksDeferred = async { searchCategorized(primaryAnchor) }
            val moreTracksDeferred = async {
                try {
                    fetchSearchPayload(secondaryAnchor, params = PARAMS_SONGS)
                } catch (_: Exception) {
                    OnlineSearchResult()
                }
            }
            val directArtistsDeferred = async {
                fetchSearchPayload(primaryAnchor, params = PARAMS_ARTISTS)
            }
            val extraArtistsDeferred = async {
                fetchSearchPayload(secondaryAnchor, params = PARAMS_ARTISTS)
            }

            val nativeResult = nativeDeferred.await()
            val tracksResult = tracksDeferred.await()
            val moreTracksResult = moreTracksDeferred.await()
            val directArtistsResult = directArtistsDeferred.await()
            val extraArtistsResult = extraArtistsDeferred.await()

            val combinedTracks = mergeUniqueTracks(
                nativeResult.tracks,
                tracksResult.tracks,
                moreTracksResult.tracks,
            )

            val quickPicks = if (combinedTracks.size > 24) combinedTracks.take(24) else combinedTracks

            fun isValidArtist(a: OnlineArtistSummary): Boolean =
                !a.name.contains("Various Artists", ignoreCase = true) &&
                !a.name.contains("Varios Artistas", ignoreCase = true) &&
                !a.id.startsWith("MPREb_") &&
                !a.id.startsWith("VL") &&
                !a.id.startsWith("PL")

            // Extract artists directly from mood tracks so top artists of the mood are guaranteed
            val trackArtists = mutableListOf<OnlineArtistSummary>()
            val seenTrackArtistNames = mutableSetOf<String>()
            for (track in combinedTracks) {
                val primaryArtist = track.artist.split(",", "&", "feat.", "ft.", "with", "/").firstOrNull()?.trim() ?: track.artist.trim()
                if (primaryArtist.isNotBlank() &&
                    !primaryArtist.equals("Various Artists", ignoreCase = true) &&
                    !primaryArtist.equals("Varios Artistas", ignoreCase = true) &&
                    seenTrackArtistNames.add(primaryArtist.lowercase())
                ) {
                    val aId = track.artistId ?: ("art_${primaryArtist.hashCode()}")
                    trackArtists.add(
                        OnlineArtistSummary(
                            id = aId,
                            name = primaryArtist,
                            avatarUrl = track.artworkUrl,
                            subtitle = null
                        )
                    )
                }
            }

            val mergedArtists = mutableListOf<OnlineArtistSummary>()
            val seenArtistNames = mutableSetOf<String>()

            fun addArtist(a: OnlineArtistSummary) {
                val normName = a.name.trim().lowercase()
                if (isValidArtist(a) &&
                    !InnerTubeParser.isCategorySpamChannel(a.name, a.subtitle, category) &&
                    seenArtistNames.add(normName)
                ) {
                    mergedArtists.add(a)
                }
            }

            // 1. Add native browse artists and dedicated anchor artists
            for (a in nativeResult.artists) {
                if (!a.avatarUrl.isNullOrBlank()) addArtist(a)
            }
            for (a in directArtistsResult.artists) {
                if (!a.avatarUrl.isNullOrBlank()) addArtist(a)
            }
            for (a in extraArtistsResult.artists) {
                if (!a.avatarUrl.isNullOrBlank()) addArtist(a)
            }

            // 2. Add top artists from mood tracks
            for (a in trackArtists) {
                addArtist(a)
            }

            // 3. Add any remaining artists from direct results
            for (a in directArtistsResult.artists) addArtist(a)
            for (a in extraArtistsResult.artists) addArtist(a)

            val finalArtists = mergedArtists.take(15)

            org.nov0caina.sounder.online.model.HomeFeedData(
                trendingTracks = combinedTracks,
                trendingAlbums = emptyList(),
                popularArtists = finalArtists,
                quickPicks = quickPicks
            )
        }
    }

    private suspend fun fetchBrowseJson(
        browseId: String,
        params: String? = null,
        continuation: String? = null,
        hl: String = deviceLanguageProvider().ifBlank { "es" }
    ): String? {
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", hl)
                        put("gl", deviceCountryProvider())
                    })
                })
                if (!continuation.isNullOrBlank()) {
                    put("continuation", continuation)
                } else {
                    put("browseId", browseId)
                    if (!params.isNullOrBlank()) {
                        put("params", params)
                    }
                }
            }
            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Referer", "https://music.youtube.com/")
                .build()

            httpClient.newCall(request).awaitResponse().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error fetching browse endpoint for %s", browseId)
            null
        }
    }

    /**
     * Fetches raw JSON from InnerTube `/youtubei/v1/next` for track-seeded Automix (`RDAMVM`) radio.
     */
    open internal fun fetchWatchNextJson(
        videoId: String?,
        playlistId: String?,
        continuation: String? = null,
    ): String? = runBlocking {
        fetchWatchNextJsonAsync(videoId, playlistId, continuation)
    }

    private suspend fun fetchWatchNextJsonAsync(
        videoId: String?,
        playlistId: String?,
        continuation: String? = null,
    ): String? {
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20240101.01.00")
                        put("hl", "en")
                        put("gl", deviceCountryProvider())
                    })
                })
                put("isAudioOnly", true)
                put("enablePersistentPlaylistPanel", true)
                if (!continuation.isNullOrBlank()) {
                    put("continuation", continuation)
                } else {
                    if (!videoId.isNullOrBlank()) put("videoId", videoId)
                    if (!playlistId.isNullOrBlank()) put("playlistId", playlistId)
                }
            }
            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Referer", "https://music.youtube.com/")
                .build()

            httpClient.newCall(request).awaitResponse().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error fetching watch-next radio for videoId=%s playlistId=%s", videoId, playlistId)
            null
        }
    }

    private suspend fun callFetchWatchNextJson(
        videoId: String?,
        playlistId: String?,
        continuation: String? = null,
    ): String? =
        if (hasSubclassOverride("fetchWatchNextJson")) {
            fetchWatchNextJson(videoId, playlistId, continuation)
        } else {
            fetchWatchNextJsonAsync(videoId, playlistId, continuation)
        }

    /**
     * Fetches official `ATV` track recommendations from YouTube Music's native Automix (`RDAMVM`)
     * radio endpoint for [videoId], optionally paging once if the initial panel is sparse.
     */
    open suspend fun fetchWatchNextRadio(
        videoId: String,
        playlistId: String = "RDAMVM$videoId",
        maxTracks: Int = 25,
    ): List<OnlineTrack> = withContext(Dispatchers.IO) {
        if (videoId.isBlank() || maxTracks <= 0) return@withContext emptyList()
        val firstJson = callFetchWatchNextJson(videoId = videoId, playlistId = playlistId)
            ?: return@withContext emptyList()
        val (page1, nextToken) = InnerTubeParser.parseWatchNextRadio(
            jsonString = firstJson,
            excludeSeedVideoId = videoId,
        )
        var combined = page1
        if (combined.size < minOf(15, maxTracks) && !nextToken.isNullOrBlank()) {
            val contJson = callFetchWatchNextJson(videoId = null, playlistId = null, continuation = nextToken)
            if (!contJson.isNullOrBlank()) {
                val (page2, _) = InnerTubeParser.parseWatchNextRadio(
                    jsonString = contJson,
                    excludeSeedVideoId = videoId,
                )
                combined = mergeUniqueTracks(combined, page2)
            }
        }
        combined.take(maxTracks)
    }

    /**
     * Executes a lightweight single-request artist search without category expansion or continuations.
     */
    open suspend fun searchArtistsLightweight(query: String): List<OnlineArtistSummary> =
        fetchSearchPayload(query, params = PARAMS_ARTISTS).artists

    /**
     * Executes a lightweight single-request song search without category expansion or continuations.
     */
    open suspend fun searchSongsLightweight(query: String): List<OnlineTrack> =
        fetchSearchPayload(query, params = PARAMS_SONGS).tracks

    /**
     * Browses artist overview (name, avatar/header URL, top songs, initial releases) without
     * fetching full discography continuations.
     */
    open suspend fun browseArtistOverview(browseId: String): OnlineArtistDetail =
        browseArtistCore(browseId, fetchFullDiscography = false)

    /**
     * Browses artist catalog (avatar, bio, top songs, complete discography, related artists).
     */
    open suspend fun browseArtist(browseId: String): OnlineArtistDetail =
        browseArtistCore(browseId, fetchFullDiscography = true)

    private suspend fun browseArtistCore(
        browseId: String,
        fetchFullDiscography: Boolean
    ): OnlineArtistDetail = withContext(Dispatchers.IO) {
        if (browseId.isBlank()) return@withContext OnlineArtistDetail(browseId, "", null, null)

        try {
            val responseBody = fetchBrowseJson(browseId, hl = "en")
                ?: return@withContext OnlineArtistDetail(browseId, "", null, null)
            val baseDetail = InnerTubeParser.parseArtistDetail(browseId, responseBody)
            if (!fetchFullDiscography) {
                return@withContext baseDetail
            }
            return@withContext enrichFullArtistDiscography(baseDetail)
        } catch (e: Exception) {
            L.w(e, "Error browsing artist for %s", browseId)
            return@withContext OnlineArtistDetail(browseId, "", null, null)
        }
    }

    private suspend fun enrichFullArtistDiscography(detail: OnlineArtistDetail): OnlineArtistDetail = coroutineScope {
        val albumsDeferred = detail.albumsBrowseId?.takeIf { it.isNotBlank() }?.let { bId ->
            async { fetchFullReleaseList(bId, detail.albumsBrowseParams) }
        }
        val singlesDeferred = detail.singlesBrowseId?.takeIf { it.isNotBlank() }?.let { bId ->
            async { fetchFullReleaseList(bId, detail.singlesBrowseParams) }
        }

        val expandedAlbums = albumsDeferred?.await().orEmpty()
        val expandedSingles = singlesDeferred?.await().orEmpty()

        val mergedAlbums = mergeReleaseLists(detail.albums, expandedAlbums)
        val mergedSingles = mergeReleaseLists(detail.singles, expandedSingles)

        detail.copy(
            albums = mergedAlbums,
            singles = mergedSingles
        )
    }

    private suspend fun fetchFullReleaseList(browseId: String, params: String?): List<OnlineAlbumSummary> {
        val collected = mutableListOf<OnlineAlbumSummary>()
        val firstJson = fetchBrowseJson(browseId = browseId, params = params, hl = "en") ?: return collected
        var (pageItems, token) = InnerTubeParser.parseArtistDiscographyBrowseWithContinuation(firstJson)
        collected.addAll(pageItems)

        var pageCount = 0
        while (!token.isNullOrBlank() && pageCount < 2) {
            val contJson = fetchBrowseJson(browseId = browseId, continuation = token, hl = "en") ?: break
            val (moreItems, nextToken) = InnerTubeParser.parseArtistDiscographyBrowseWithContinuation(contJson)
            if (moreItems.isEmpty()) break
            collected.addAll(moreItems)
            token = nextToken
            pageCount++
        }
        return collected
    }

    private fun mergeReleaseLists(
        initial: List<OnlineAlbumSummary>,
        expanded: List<OnlineAlbumSummary>
    ): List<OnlineAlbumSummary> {
        if (expanded.isEmpty()) return initial
        val merged = mutableListOf<OnlineAlbumSummary>()
        val seenIds = mutableSetOf<String>()
        // Prefer full discography ordering when available, appending any missing items from overview
        for (item in expanded + initial) {
            if (item.id.isNotBlank() && seenIds.add(item.id)) {
                merged.add(item)
            }
        }
        return merged
    }

    open internal fun fetchAlbumBrowseJson(browseId: String): String? = runBlocking {
        fetchBrowseJson(browseId = browseId, hl = "en")
    }

    private suspend fun callFetchAlbumBrowseJson(browseId: String): String? =
        if (hasSubclassOverride("fetchAlbumBrowseJson")) {
            fetchAlbumBrowseJson(browseId)
        } else {
            fetchBrowseJson(browseId = browseId, hl = "en")
        }

    /**
     * Browses album details (cover, year, tracklist with studio ATV videoIds).
     */
    open suspend fun browseAlbum(browseId: String): OnlineAlbumDetail = withContext(Dispatchers.IO) {
        if (browseId.isBlank()) return@withContext OnlineAlbumDetail(browseId, "", "", null, null)

        try {
            val responseBody = callFetchAlbumBrowseJson(browseId)
                ?: return@withContext OnlineAlbumDetail(browseId, "", "", null, null)
            val parsed = InnerTubeParser.parseAlbumDetail(browseId, responseBody)
            if (parsed.tracks.isEmpty() || parsed.tracks.all { it.isStudioTrack }) {
                return@withContext parsed
            }
            return@withContext healAlbumTracksToAtv(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error browsing album for %s", browseId)
            return@withContext OnlineAlbumDetail(browseId, "", "", null, null)
        }
    }

    private suspend fun healAlbumTracksToAtv(albumDetail: OnlineAlbumDetail): OnlineAlbumDetail {
        val rawArtist = albumDetail.artist.trim()
        val cleanArtist = rawArtist.takeUnless {
            it.equals("Unknown Artist", ignoreCase = true) ||
                it.equals("Various Artists", ignoreCase = true) ||
                it.equals("Varios Artistas", ignoreCase = true)
        }?.let { LyricsSanitizer.cleanArtist(it) } ?: ""

        val batchCandidates = if (
            albumDetail.title.isNotBlank() &&
            !albumDetail.title.equals("Unknown Album", ignoreCase = true)
        ) {
            val albumQuery = if (cleanArtist.isNotBlank()) {
                "$cleanArtist ${albumDetail.title}"
            } else {
                albumDetail.title
            }
            try {
                fetchSearchPayload(albumQuery, params = PARAMS_SONGS).tracks
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }

        val healedMatches = HashMap<Int, OnlineTrack?>()
        val missedIndices = mutableListOf<Int>()

        albumDetail.tracks.forEachIndexed { index, track ->
            if (!track.isStudioTrack) {
                val batchMatch = selectBestAlbumAtvCandidate(
                    candidates = batchCandidates,
                    track = track,
                    albumDetail = albumDetail,
                    requireAlbumMatch = true,
                )
                if (batchMatch != null) {
                    healedMatches[index] = batchMatch
                } else {
                    missedIndices.add(index)
                }
            }
        }

        if (missedIndices.isNotEmpty()) {
            val semaphore = Semaphore(4)
            coroutineScope {
                missedIndices.map { index ->
                    async {
                        semaphore.withPermit {
                            val track = albumDetail.tracks[index]
                            val cleanTitle = LyricsSanitizer.cleanTitle(track.title, cleanArtist)
                            val trackQuery = if (cleanArtist.isNotBlank()) "$cleanTitle $cleanArtist" else cleanTitle
                            val candidates = if (trackQuery.isNotBlank()) {
                                try {
                                    fetchSearchPayload(trackQuery, params = PARAMS_SONGS).tracks
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            } else {
                                emptyList()
                            }
                            index to selectBestAlbumAtvCandidate(candidates, track, albumDetail)
                        }
                    }
                }.awaitAll().forEach { (index, match) ->
                    healedMatches[index] = match
                }
            }
        }

        val healedTracks = albumDetail.tracks.mapIndexedNotNull { index, track ->
            if (track.isStudioTrack) {
                track
            } else {
                val atvMatch = healedMatches[index] ?: return@mapIndexedNotNull null
                track.copy(
                    id = atvMatch.id,
                    durationMs = if (atvMatch.durationMs > 0L) atvMatch.durationMs else track.durationMs,
                    isStudioTrack = true,
                    isExplicit = track.isExplicit || atvMatch.isExplicit,
                    albumId = albumDetail.id.takeIf { it.isNotBlank() } ?: track.albumId ?: atvMatch.albumId,
                    artistId = albumDetail.artistId?.takeIf { it.isNotBlank() } ?: track.artistId ?: atvMatch.artistId,
                )
            }
        }

        val renumberedTracks = if (healedTracks.size < albumDetail.tracks.size) {
            healedTracks.mapIndexed { idx, t -> t.copy(trackNumber = idx + 1) }
        } else {
            healedTracks
        }
        return albumDetail.copy(tracks = renumberedTracks)
    }

    data class PlayerVideoMetadata(
        val videoId: String,
        val title: String? = null,
        val author: String? = null,
        val musicVideoType: String? = null,
        val durationMs: Long = 0L,
        val isNonAtvVideo: Boolean = false,
    )

    data class PlayerResolutionResult(
        val streamInfo: StreamInfo?,
        val detectedTitle: String? = null,
        val detectedAuthor: String? = null,
        val musicVideoType: String? = null,
        val isNonAtvVideo: Boolean = false,
    )

    internal fun parsePlayerVideoMetadata(videoId: String, playerJson: String): PlayerVideoMetadata? {
        return try {
            parsePlayerVideoMetadata(videoId, JSONObject(playerJson))
        } catch (_: Exception) {
            null
        }
    }

    internal fun parsePlayerVideoMetadata(videoId: String, root: JSONObject): PlayerVideoMetadata? {
        return try {
            val vd = root.optJSONObject("videoDetails") ?: return null
            val title = vd.optString("title").takeIf { it.isNotBlank() }
            val author = vd.optString("author").takeIf { it.isNotBlank() }
            val musicVideoType = vd.optString("musicVideoType").takeIf { it.isNotBlank() }
            val lengthSec = vd.optString("lengthSeconds").toLongOrNull() ?: 0L
            val durationMs = lengthSec * 1000L
            val isLiveContent = vd.optBoolean("isLiveContent", false)
            val thumbnails = vd.optJSONObject("thumbnail")?.optJSONArray("thumbnails")

            val isNonAtvVideo = when {
                musicVideoType != null -> musicVideoType != InnerTubeParser.MUSIC_VIDEO_TYPE_ATV
                isLiveContent -> true
                !title.isNullOrBlank() &&
                    InnerTubeParser.isVideoTitle(title) &&
                    InnerTubeParser.isVideoThumbnail(thumbnails) -> true
                else -> false
            }

            PlayerVideoMetadata(
                videoId = videoId,
                title = title,
                author = author,
                musicVideoType = musicVideoType,
                durationMs = durationMs,
                isNonAtvVideo = isNonAtvVideo,
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun isLiveRelease(title: String?, album: String?): Boolean =
        (!title.isNullOrBlank() && InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(title)) ||
            (!album.isNullOrBlank() && InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(album))

    internal fun isRemixRelease(title: String?, album: String?): Boolean =
        (!title.isNullOrBlank() && InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(title)) ||
            (!album.isNullOrBlank() && InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(album))

    internal fun selectMatchingAtvCandidates(
        candidates: List<OnlineTrack>,
        cleanTitle: String,
        cleanArtist: String,
        excludeVideoId: String?,
    ): List<OnlineTrack> {
        val normTargetTitle = SongMatcher.normalizeTitle(cleanTitle)
        val targetIsLive = InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(cleanTitle)
        val targetIsRemix = InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(cleanTitle)
        return candidates
            .asSequence()
            .filter { cand ->
                cand.id.isNotBlank() &&
                    cand.id != excludeVideoId &&
                    if (cleanArtist.isNotBlank()) {
                        SongMatcher.matches(cand.title, cand.artist, cleanTitle, cleanArtist)
                    } else {
                        normTargetTitle.isNotEmpty() && SongMatcher.normalizeTitle(cand.title) == normTargetTitle
                    }
            }
            .mapIndexed { index, cand ->
                var score = 0.0
                if (cand.isExplicit) score += 10.0
                if (InnerTubeParser.CLEAN_TITLE_REGEX.containsMatchIn(cand.title)) score -= 10.0
                if (!targetIsLive && isLiveRelease(cand.title, cand.album)) score -= 40.0
                if (!targetIsRemix && isRemixRelease(cand.title, cand.album)) score -= 40.0
                ScoredItem(cand, score, index)
            }
            .sortedWith(compareByDescending<ScoredItem<OnlineTrack>> { it.score }.thenBy { it.index })
            .map { it.item }
            .toList()
    }

    internal fun selectBestAlbumAtvCandidate(
        candidates: List<OnlineTrack>,
        track: OnlineTrack,
        albumDetail: OnlineAlbumDetail,
        requireAlbumMatch: Boolean = false,
    ): OnlineTrack? {
        val cleanArtist = albumDetail.artist.trim().takeUnless {
            it.equals("Unknown Artist", ignoreCase = true) ||
                it.equals("Various Artists", ignoreCase = true) ||
                it.equals("Varios Artistas", ignoreCase = true)
        }?.let { LyricsSanitizer.cleanArtist(it) } ?: ""
        val normTrackTitle = SongMatcher.normalizeTitle(track.title)
        val normAlbumTitle = SongMatcher.normalizeTitle(albumDetail.title)
        val targetIsLive = isLiveRelease(track.title, albumDetail.title)
        val targetIsRemix = isRemixRelease(track.title, albumDetail.title)

        return candidates
            .filter { cand ->
                if (cand.id.isBlank() || cand.id == track.id || !cand.isStudioTrack) return@filter false
                if (!targetIsLive && isLiveRelease(cand.title, cand.album)) return@filter false
                if (!targetIsRemix && isRemixRelease(cand.title, cand.album)) return@filter false

                val matchesAlbum = (albumDetail.id.isNotBlank() && cand.albumId == albumDetail.id) ||
                    (normAlbumTitle.isNotEmpty() && SongMatcher.normalizeTitle(cand.album) == normAlbumTitle)
                if (requireAlbumMatch && !matchesAlbum) return@filter false

                if (cleanArtist.isNotBlank()) {
                    SongMatcher.matches(cand.title, cand.artist, track.title, cleanArtist)
                } else {
                    normTrackTitle.isNotEmpty() &&
                        SongMatcher.normalizeTitle(cand.title) == normTrackTitle &&
                        matchesAlbum
                }
            }
            .maxByOrNull { cand ->
                var score = 0
                if (albumDetail.id.isNotBlank() && cand.albumId == albumDetail.id) {
                    score += 50
                } else if (normAlbumTitle.isNotEmpty() && SongMatcher.normalizeTitle(cand.album) == normAlbumTitle) {
                    score += 30
                }
                if (track.durationMs > 0L && cand.durationMs > 0L) {
                    val diffMs = kotlin.math.abs(cand.durationMs - track.durationMs)
                    when {
                        diffMs <= 5_000L -> score += 20
                        diffMs <= 15_000L -> score += 10
                        diffMs > 30_000L -> score -= 15
                    }
                }
                if (cand.isExplicit) score += 10
                if (InnerTubeParser.CLEAN_TITLE_REGEX.containsMatchIn(cand.title)) score -= 10
                score
            }
    }

    /**
     * Performs a metadata-only `/player` inspection for [videoId] without downloading audio bytes.
     */
    open suspend fun inspectTrackVideoType(videoId: String): PlayerVideoMetadata? = withContext(Dispatchers.IO) {
        if (videoId.isBlank()) return@withContext null
        val candidateBodies = listOf<suspend () -> String?>(
            { fetchVisionOsPlayerBody(videoId) },
            { fetchIosProducerPlayerBody(videoId) },
            { fetchAndroidPlayerBody(videoId) },
            { fetchIosPlayerBody(videoId) },
        )
        for (fetcher in candidateBodies) {
            val body = fetcher() ?: continue
            val meta = parsePlayerVideoMetadata(videoId, body)
            if (meta != null) return@withContext meta
        }
        null
    }

    /**
     * Queries YouTube Music's songs-only (`PARAMS_SONGS`) endpoint for an official `ATV`
     * counterpart matching [title] and [artist].
     */
    open suspend fun findAtvCounterpart(
        title: String,
        artist: String?,
        excludeVideoId: String? = null,
    ): OnlineTrack? = withContext(Dispatchers.IO) {
        val cleanTitle = LyricsSanitizer.cleanTitle(title, artist ?: "")
        val cleanArtist = artist?.removeSuffix(" - Topic")?.let { LyricsSanitizer.cleanArtist(it) } ?: ""
        if (cleanTitle.isBlank()) return@withContext null
        val query = if (cleanArtist.isNotBlank()) "$cleanArtist $cleanTitle" else cleanTitle
        val candidates = fetchSearchPayload(query, params = PARAMS_SONGS).tracks
        selectMatchingAtvCandidates(candidates, cleanTitle, cleanArtist, excludeVideoId).firstOrNull()
    }

    /**
     * Resolves playable official ATV audio stream info (URL and duration) for a given video ID,
     * transparently healing legacy persisted OMV/UGC IDs to their ATV counterpart without video fallbacks.
     */
    private suspend fun resolveForClient(
        client: StreamClient,
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult = when (client) {
        StreamClient.IOS_PRODUCER -> callTryResolveIosProducerPlayerInfo(videoId, quality)
        StreamClient.VISIONOS -> callTryResolveVisionOsPlayerInfo(videoId, quality)
        StreamClient.ANDROID -> callTryResolveAndroidPlayerInfo(videoId, quality)
        StreamClient.IOS -> callTryResolveIosPlayerInfo(videoId, quality)
        StreamClient.TV -> callTryResolveTvPlayerInfo(videoId, quality)
    }

    open suspend fun resolveStreamInfo(
        videoId: String,
        quality: AudioQuality,
        title: String? = null,
        artist: String? = null
    ): StreamInfo? = withContext(Dispatchers.IO) {
        var detectedNonAtvVideo = false
        var detectedTitle: String? = null
        var detectedAuthor: String? = null

        for (client in orderClientsByHealth(DEFAULT_STREAM_CLIENT_ORDER)) {
            val res = resolveForClient(client, videoId, quality)
            if (detectedTitle.isNullOrBlank()) detectedTitle = res.detectedTitle
            if (detectedAuthor.isNullOrBlank()) detectedAuthor = res.detectedAuthor
            if (res.isNonAtvVideo) {
                detectedNonAtvVideo = true
                break
            }
            if (res.streamInfo != null && res.streamInfo.url.isNotBlank()) {
                L.d("Resolved direct stream info via %s InnerTube client for %s (duration=%d ms)", client.name, videoId, res.streamInfo.durationMs)
                return@withContext res.streamInfo
            }
        }

        val resolvedTitle = title ?: detectedTitle
        val resolvedArtist = artist ?: detectedAuthor
        if (!resolvedTitle.isNullOrBlank()) {
            val altInfo = callTryResolveAlternativeTrack(resolvedTitle, resolvedArtist, quality, excludeVideoId = videoId)
            if (altInfo != null && altInfo.url.isNotBlank()) {
                L.d("Resolved alternative ATV stream info for %s (%s - %s -> %s)", videoId, resolvedArtist, resolvedTitle, altInfo.resolvedVideoId)
                return@withContext altInfo
            }
        }

        if (!detectedNonAtvVideo) {
            val fallbackUrl = callTryResolveFallbackStream(videoId, quality)
            if (!fallbackUrl.isNullOrBlank()) {
                L.d("Resolved fallback stream URL for %s", videoId)
                return@withContext StreamInfo(url = fallbackUrl, resolvedVideoId = videoId)
            }
        } else {
            L.w("Refusing non-ATV video stream fallback for %s (no ATV counterpart found)", videoId)
        }

        L.w("Could not resolve playable ATV stream info for %s", videoId)
        return@withContext null
    }

    /**
     * Resolves a fresh stream URL for [videoId], rotating InnerTube clients away from [failedUrl]'s
     * client first and prioritizing alternative official `ATV` uploads on subsequent retry attempts.
     */
    open suspend fun resolveFreshStreamInfo(
        videoId: String,
        quality: AudioQuality,
        title: String? = null,
        artist: String? = null,
        failedUrl: String? = null,
        attempt: Int = 1,
    ): StreamInfo? = withContext(Dispatchers.IO) {
        var triedAlternative = false
        if (attempt >= 2 && !title.isNullOrBlank()) {
            triedAlternative = true
            val altInfo = callTryResolveAlternativeTrack(title, artist, quality, excludeVideoId = videoId)
            if (altInfo != null && altInfo.url.isNotBlank()) {
                L.d("Resolved alternative ATV stream on retry #%d for %s -> %s", attempt, videoId, altInfo.resolvedVideoId)
                return@withContext altInfo
            }
        }

        val baseOrder = when (detectStreamClient(failedUrl)) {
            StreamClient.IOS_PRODUCER -> listOf(StreamClient.VISIONOS, StreamClient.IOS, StreamClient.ANDROID, StreamClient.IOS_PRODUCER)
            StreamClient.VISIONOS -> listOf(StreamClient.IOS_PRODUCER, StreamClient.IOS, StreamClient.ANDROID, StreamClient.VISIONOS)
            StreamClient.IOS -> listOf(StreamClient.IOS_PRODUCER, StreamClient.VISIONOS, StreamClient.ANDROID, StreamClient.IOS)
            StreamClient.TV, StreamClient.ANDROID, null -> DEFAULT_STREAM_CLIENT_ORDER
        }
        val clientOrder = orderClientsByHealth(baseOrder)

        var detectedNonAtvVideo = false
        var detectedTitle: String? = null
        var detectedAuthor: String? = null

        for (client in clientOrder) {
            val res = resolveForClient(client, videoId, quality)
            if (detectedTitle.isNullOrBlank()) detectedTitle = res.detectedTitle
            if (detectedAuthor.isNullOrBlank()) detectedAuthor = res.detectedAuthor
            if (res.isNonAtvVideo) {
                detectedNonAtvVideo = true
                break
            }
            if (res.streamInfo != null && res.streamInfo.url.isNotBlank()) {
                L.d("Resolved fresh stream info via %s client for %s (attempt=%d)", client.name, videoId, attempt)
                return@withContext res.streamInfo
            }
        }

        val resolvedTitle = title ?: detectedTitle
        val resolvedArtist = artist ?: detectedAuthor
        if (!triedAlternative && !resolvedTitle.isNullOrBlank()) {
            val altInfo = callTryResolveAlternativeTrack(resolvedTitle, resolvedArtist, quality, excludeVideoId = videoId)
            if (altInfo != null && altInfo.url.isNotBlank()) {
                L.d("Resolved alternative ATV stream info for %s (%s - %s -> %s)", videoId, resolvedArtist, resolvedTitle, altInfo.resolvedVideoId)
                return@withContext altInfo
            }
        }

        if (!detectedNonAtvVideo) {
            val fallbackUrl = callTryResolveFallbackStream(videoId, quality)
            if (!fallbackUrl.isNullOrBlank()) {
                L.d("Resolved fallback stream URL on retry #%d for %s", attempt, videoId)
                return@withContext StreamInfo(url = fallbackUrl, resolvedVideoId = videoId)
            }
        } else {
            L.w("Refusing non-ATV video stream fallback for %s (no ATV counterpart found)", videoId)
        }

        L.w("Could not resolve fresh ATV stream info for %s (attempt=%d)", videoId, attempt)
        return@withContext null
    }

    /**
     * Resolves the playable direct audio stream URL for a given video ID.
     */
    open suspend fun resolveStreamUrl(
        videoId: String,
        quality: AudioQuality,
        title: String? = null,
        artist: String? = null
    ): String? = withContext(Dispatchers.IO) {
        resolveStreamInfo(videoId, quality, title, artist)?.url
    }

    private fun evaluatePlayerResponse(
        videoId: String,
        body: String,
        quality: AudioQuality
    ): PlayerResolutionResult {
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            return PlayerResolutionResult(null)
        }
        val meta = parsePlayerVideoMetadata(videoId, root)
        if (meta?.isNonAtvVideo == true) {
            return PlayerResolutionResult(
                streamInfo = null,
                detectedTitle = meta.title,
                detectedAuthor = meta.author,
                musicVideoType = meta.musicVideoType,
                isNonAtvVideo = true
            )
        }
        val streamInfo = InnerTubeParser.parseStreamInfo(root, quality)?.copy(
            resolvedVideoId = videoId,
            musicVideoType = meta?.musicVideoType
        )
        if (streamInfo != null && streamInfo.url.isNotBlank()) {
            return PlayerResolutionResult(
                streamInfo = streamInfo,
                detectedTitle = meta?.title,
                detectedAuthor = meta?.author,
                musicVideoType = meta?.musicVideoType,
                isNonAtvVideo = false
            )
        }
        return PlayerResolutionResult(
            streamInfo = null,
            detectedTitle = meta?.title,
            detectedAuthor = meta?.author,
            musicVideoType = meta?.musicVideoType,
            isNonAtvVideo = false
        )
    }

    private suspend fun getOrFetchVisitorData(forceRefresh: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = cachedVisitorData
            if (!cached.isNullOrBlank() && (now - cachedVisitorDataAtMs) < VISITOR_DATA_TTL_MS) {
                return cached
            }
        }
        return visitorDataMutex.withLock {
            val recheckNow = System.currentTimeMillis()
            if (!forceRefresh) {
                val cached = cachedVisitorData
                if (!cached.isNullOrBlank() && (recheckNow - cachedVisitorDataAtMs) < VISITOR_DATA_TTL_MS) {
                    return@withLock cached
                }
            }
            try {
                val payload = JSONObject().apply {
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", "WEB")
                            put("clientVersion", "2.20260708.00.00")
                            put("hl", "en")
                            put("gl", "US")
                        })
                    })
                }
                val request = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/visitor_id")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
                httpClient.newCall(request).awaitResponse().use { response ->
                    if (!response.isSuccessful) {
                        L.w("visitor_id request failed with HTTP %d", response.code)
                        return@withLock null
                    }
                    val body = response.body?.string() ?: return@withLock null
                    val visitorData = JSONObject(body)
                        .optJSONObject("responseContext")
                        ?.optString("visitorData")
                        ?.takeIf { it.isNotBlank() }
                    if (visitorData != null) {
                        cachedVisitorData = visitorData
                        cachedVisitorDataAtMs = System.currentTimeMillis()
                    }
                    visitorData
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to fetch visitorData")
                null
            }
        }
    }

    private suspend fun postPlayerRequest(
        clientLabel: String,
        videoId: String,
        clientJson: JSONObject,
        headers: Map<String, String>,
    ): String? {
        return try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", clientJson)
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val reqBuilder = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player")
                .post(payload.toString().toRequestBody(jsonMediaType))
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }

            httpClient.newCall(reqBuilder.build()).awaitResponse().use { response ->
                if (response.isSuccessful) {
                    response.body?.string()
                } else {
                    L.w("%s player request failed with HTTP %d for %s", clientLabel, response.code, videoId)
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "%s player request failed for %s", clientLabel, videoId)
            null
        }
    }

    private suspend fun fetchVisionOsPlayerBody(videoId: String): String? {
        suspend fun queryWithVisitorData(visitorData: String): String? {
            val clientJson = JSONObject().apply {
                put("clientName", "VISIONOS")
                put("clientVersion", "1.02")
                put("deviceMake", "Apple")
                put("deviceModel", "RealityDevice17,1")
                put("osName", "visionOS")
                put("osVersion", "26.5.23O471")
                put("hl", "en")
                put("gl", "US")
                put("visitorData", visitorData)
            }
            val headers = mapOf(
                "User-Agent" to VISIONOS_USER_AGENT,
                "X-YouTube-Client-Name" to "101",
                "X-YouTube-Client-Version" to "1.02",
                "X-Goog-Visitor-Id" to visitorData,
            )
            return postPlayerRequest("VISIONOS", videoId, clientJson, headers)
        }

        val initialVd = getOrFetchVisitorData() ?: return null
        val firstBody = queryWithVisitorData(initialVd) ?: return null
        val status = try {
            JSONObject(firstBody).optJSONObject("playabilityStatus")?.optString("status")
        } catch (_: Exception) {
            null
        }
        if (status == "LOGIN_REQUIRED") {
            val freshVd = getOrFetchVisitorData(forceRefresh = true) ?: return firstBody
            if (freshVd != initialVd) {
                return queryWithVisitorData(freshVd) ?: firstBody
            }
        }
        return firstBody
    }

    private suspend fun fetchIosProducerPlayerBody(videoId: String): String? {
        suspend fun queryWithVisitorData(visitorData: String?): String? {
            val clientJson = JSONObject().apply {
                put("clientName", "IOS_PRODUCER")
                put("clientVersion", "0.147.945")
                put("deviceMake", "Apple")
                put("deviceModel", "iPhone16,2")
                put("osName", "iPhone")
                put("osVersion", "18.3.2.22D82")
                put("hl", "en")
                put("gl", "US")
                if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
            }
            val headers = buildMap {
                put("User-Agent", IOS_PRODUCER_USER_AGENT)
                put("X-YouTube-Client-Name", "92")
                put("X-YouTube-Client-Version", "0.147.945")
                if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
            }
            return postPlayerRequest("IOS_PRODUCER", videoId, clientJson, headers)
        }

        val initialVd = getOrFetchVisitorData()
        val firstBody = queryWithVisitorData(initialVd) ?: return null
        val status = try {
            JSONObject(firstBody).optJSONObject("playabilityStatus")?.optString("status")
        } catch (_: Exception) {
            null
        }
        if (status == "LOGIN_REQUIRED") {
            val freshVd = getOrFetchVisitorData(forceRefresh = true) ?: return firstBody
            if (freshVd != initialVd) {
                return queryWithVisitorData(freshVd) ?: firstBody
            }
        }
        return firstBody
    }

    private suspend fun fetchAndroidPlayerBody(videoId: String): String? {
        val visitorData = getOrFetchVisitorData()
        val clientJson = JSONObject().apply {
            put("clientName", "ANDROID")
            put("clientVersion", "20.10.38")
            put("androidSdkVersion", 34)
            put("osName", "Android")
            put("osVersion", "14")
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
        val headers = buildMap {
            put("User-Agent", ANDROID_USER_AGENT)
            put("X-YouTube-Client-Name", "3")
            put("X-YouTube-Client-Version", "20.10.38")
            if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
        }
        return postPlayerRequest("Android", videoId, clientJson, headers)
    }

    private suspend fun fetchIosPlayerBody(videoId: String): String? {
        val visitorData = getOrFetchVisitorData()
        val clientJson = JSONObject().apply {
            put("clientName", "IOS")
            put("clientVersion", "20.10.4")
            put("deviceMake", "Apple")
            put("deviceModel", "iPhone16,2")
            put("osName", "iPhone")
            put("osVersion", "18.3.2.22D82")
            put("hl", "en")
            put("gl", "US")
            if (!visitorData.isNullOrBlank()) put("visitorData", visitorData)
        }
        val headers = buildMap {
            put("User-Agent", IOS_USER_AGENT)
            put("X-YouTube-Client-Name", "5")
            put("X-YouTube-Client-Version", "20.10.4")
            if (!visitorData.isNullOrBlank()) put("X-Goog-Visitor-Id", visitorData)
        }
        return postPlayerRequest("iOS", videoId, clientJson, headers)
    }

    private suspend fun callTryResolveVisionOsPlayerInfo(
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult =
        if (hasSubclassOverride("tryResolveVisionOsPlayerInfo")) {
            tryResolveVisionOsPlayerInfo(videoId, quality)
        } else {
            val body = fetchVisionOsPlayerBody(videoId) ?: return PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    private suspend fun callTryResolveIosProducerPlayerInfo(
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult =
        if (hasSubclassOverride("tryResolveIosProducerPlayerInfo")) {
            tryResolveIosProducerPlayerInfo(videoId, quality)
        } else {
            val body = fetchIosProducerPlayerBody(videoId) ?: return PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    private suspend fun callTryResolveAndroidPlayerInfo(
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult =
        if (hasSubclassOverride("tryResolveAndroidPlayerInfo")) {
            tryResolveAndroidPlayerInfo(videoId, quality)
        } else {
            val body = fetchAndroidPlayerBody(videoId) ?: return PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    private suspend fun callTryResolveIosPlayerInfo(
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult =
        if (hasSubclassOverride("tryResolveIosPlayerInfo")) {
            tryResolveIosPlayerInfo(videoId, quality)
        } else {
            val body = fetchIosPlayerBody(videoId) ?: return PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    private suspend fun callTryResolveTvPlayerInfo(
        videoId: String,
        quality: AudioQuality,
    ): PlayerResolutionResult =
        if (hasSubclassOverride("tryResolveTvPlayerInfo")) {
            tryResolveTvPlayerInfo(videoId, quality)
        } else {
            tryResolveTvPlayerInfoAsync(videoId, quality)
        }

    private suspend fun callTryResolveAlternativeTrack(
        title: String,
        artist: String?,
        quality: AudioQuality,
        excludeVideoId: String,
    ): StreamInfo? =
        if (hasSubclassOverride("tryResolveAlternativeTrack")) {
            tryResolveAlternativeTrack(title, artist, quality, excludeVideoId)
        } else {
            tryResolveAlternativeTrackAsync(title, artist, quality, excludeVideoId)
        }

    private suspend fun callTryResolveFallbackStream(
        videoId: String,
        quality: AudioQuality,
    ): String? =
        if (hasSubclassOverride("tryResolveFallbackStream")) {
            tryResolveFallbackStream(videoId, quality)
        } else {
            tryResolveFallbackStreamAsync(videoId, quality)
        }

    internal open fun tryResolveVisionOsPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult =
        runBlocking {
            val body = fetchVisionOsPlayerBody(videoId) ?: return@runBlocking PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    internal open fun tryResolveIosProducerPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult =
        runBlocking {
            val body = fetchIosProducerPlayerBody(videoId) ?: return@runBlocking PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    internal open fun tryResolveAndroidPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult =
        runBlocking {
            val body = fetchAndroidPlayerBody(videoId) ?: return@runBlocking PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    internal open fun tryResolveIosPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult =
        runBlocking {
            val body = fetchIosPlayerBody(videoId) ?: return@runBlocking PlayerResolutionResult(null)
            evaluatePlayerResponse(videoId, body, quality)
        }

    internal open fun tryResolveTvPlayerInfo(videoId: String, quality: AudioQuality): PlayerResolutionResult =
        runBlocking { tryResolveTvPlayerInfoAsync(videoId, quality) }

    private suspend fun tryResolveTvPlayerInfoAsync(videoId: String, quality: AudioQuality): PlayerResolutionResult {
        try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                        put("clientVersion", "2.0")
                        put("hl", "en")
                        put("gl", "US")
                    })
                    put("thirdParty", JSONObject().apply {
                        put("embedUrl", "https://www.youtube.com/embed/$videoId")
                    })
                })
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }

            val request = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", TV_USER_AGENT)
                .header("Referer", "https://www.youtube.com/embed/$videoId")
                .build()

            httpClient.newCall(request).awaitResponse().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string()
                    if (body != null) {
                        return evaluatePlayerResponse(videoId, body, quality)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "TV player resolution failed for %s", videoId)
        }
        return PlayerResolutionResult(null)
    }

    internal open fun tryResolveAlternativeTrack(
        title: String,
        artist: String?,
        quality: AudioQuality,
        excludeVideoId: String
    ): StreamInfo? = runBlocking {
        tryResolveAlternativeTrackAsync(title, artist, quality, excludeVideoId)
    }

    private suspend fun tryResolveAlternativeTrackAsync(
        title: String,
        artist: String?,
        quality: AudioQuality,
        excludeVideoId: String
    ): StreamInfo? {
        try {
            val cleanTitle = LyricsSanitizer.cleanTitle(title, artist ?: "")
            val cleanArtist = artist?.removeSuffix(" - Topic")?.let { LyricsSanitizer.cleanArtist(it) } ?: ""
            val query = if (cleanArtist.isNotBlank()) "$cleanArtist $cleanTitle" else cleanTitle
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20231211.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
                put("query", query)
                put("params", PARAMS_SONGS)
            }

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()

            httpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                val searchResults = InnerTubeParser.parseSearchResults(body, isSongsOnlyContext = true)
                val sortedCandidates = selectMatchingAtvCandidates(searchResults, cleanTitle, cleanArtist, excludeVideoId)

                val altClients = orderClientsByHealth(ALT_TRACK_CLIENT_ORDER)
                for (cand in sortedCandidates.take(4)) {
                    var stream: StreamInfo? = null
                    for (client in altClients) {
                        val res = resolveForClient(client, cand.id, quality)
                        if (res.isNonAtvVideo) {
                            stream = null
                            break
                        }
                        if (res.streamInfo != null && res.streamInfo.url.isNotBlank()) {
                            stream = res.streamInfo
                            break
                        }
                    }
                    if (stream != null && stream.url.isNotBlank()) {
                        return stream.copy(resolvedVideoId = cand.id)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Error finding alternative track for %s - %s", artist, title)
        }
        return null
    }

    private fun tryResolveAndroidPlayer(videoId: String, quality: AudioQuality): String? {
        return tryResolveAndroidPlayerInfo(videoId, quality).streamInfo?.url
    }

    internal open fun tryResolveFallbackStream(videoId: String, quality: AudioQuality): String? =
        runBlocking { tryResolveFallbackStreamAsync(videoId, quality) }

    private suspend fun tryResolveFallbackStreamAsync(videoId: String, quality: AudioQuality): String? {
        for (instance in PIPED_FALLBACK_INSTANCES) {
            try {
                val request = Request.Builder()
                    .url("$instance/streams/$videoId")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()

                pipedHttpClient.newCall(request).awaitResponse().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string()
                        if (body != null) {
                            val root = JSONObject(body)
                            val audioStreams = root.optJSONArray("audioStreams")
                            if (audioStreams != null) {
                                var bestUrl: String? = null
                                var bestBitrate = 0

                                for (i in 0 until audioStreams.length()) {
                                    val stream = audioStreams.getJSONObject(i)
                                    val url = stream.optString("url")
                                    val bitrate = stream.optInt("bitrate", 0)
                                    if (url.isBlank()) continue

                                    if (quality == AudioQuality.DATA_SAVER) {
                                        if (bestUrl == null || bitrate in 45000..128000) {
                                            bestUrl = url
                                            bestBitrate = bitrate
                                        }
                                    } else {
                                        if (bitrate > bestBitrate) {
                                            bestUrl = url
                                            bestBitrate = bitrate
                                        }
                                    }
                                }

                                if (!bestUrl.isNullOrBlank()) {
                                    return bestUrl
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Try next fallback instance
            }
        }
        return null
    }
}
