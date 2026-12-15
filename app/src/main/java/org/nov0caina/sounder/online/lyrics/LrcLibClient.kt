package org.nov0caina.sounder.online.lyrics

import java.io.IOException
import java.net.URLEncoder
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.online.model.LyricsResult
import timber.log.Timber as L

/**
 * HTTP client for fetching and validating synchronized and plain lyrics from LrcLib (https://lrclib.net).
 */
@Singleton
open class LrcLibClient internal constructor(
    private val clockMs: () -> Long,
    private val baseHttpClient: OkHttpClient? = null,
) {
    constructor() : this(System::currentTimeMillis, null)

    @Inject
    constructor(baseHttpClient: OkHttpClient) : this(System::currentTimeMillis, baseHttpClient)

    private val httpClient: OkHttpClient by lazy {
        (baseHttpClient?.newBuilder() ?: OkHttpClient.Builder())
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val userAgent = "Sounder-Music-Player (https://github.com/nov0caina/Sounder)"

    private data class CacheEntry(
        val result: LyricsResult,
        val expiresAtMs: Long?,
    )

    private sealed class FetchResult<out T> {
        data class Ok<T>(val value: T) : FetchResult<T>()
        data object TransientError : FetchResult<Nothing>()
    }

    private val cacheLock = Any()
    private val responseCache: MutableMap<String, CacheEntry> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CacheEntry>?
                ): Boolean = size > MAX_CACHE_ENTRIES
            }
        )
    private val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<LyricsResult>>()

    /**
     * Retrieves validated lyrics for a track using a progressive multi-tier strategy with
     * bounded caching, in-flight request deduplication, and cooperative cancellation.
     */
    suspend fun getLyrics(
        trackName: String,
        artistName: String,
        albumName: String? = null,
        durationSeconds: Int? = null
    ): LyricsResult = withContext(Dispatchers.IO) {
        val cleanTitle = LyricsSanitizer.cleanTitle(trackName, artistName)
        val cleanArtist = LyricsSanitizer.cleanArtist(artistName)

        if (cleanTitle.isBlank() || cleanArtist.isBlank()) {
            return@withContext LyricsResult()
        }

        val meaningfulAlbum = albumName?.takeIf { album ->
            album.isNotBlank() &&
                !album.equals(trackName, ignoreCase = true) &&
                !album.equals(cleanTitle, ignoreCase = true) &&
                !album.equals("Single", ignoreCase = true)
        }

        val cacheKey = buildCacheKey(cleanTitle, cleanArtist, meaningfulAlbum, durationSeconds)

        while (true) {
            currentCoroutineContext().ensureActive()
            getCached(cacheKey)?.let { return@withContext it }

            val myDeferred = CompletableDeferred<LyricsResult>()
            val existing = inFlightRequests.putIfAbsent(cacheKey, myDeferred)
            if (existing != null) {
                if (existing.isCancelled) {
                    inFlightRequests.remove(cacheKey, existing)
                    continue
                }
                try {
                    return@withContext existing.await()
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    if (existing.isCancelled) {
                        inFlightRequests.remove(cacheKey, existing)
                    }
                    continue
                }
            }

            try {
                val (result, hadTransientError) =
                    executeTieredLookup(cleanTitle, cleanArtist, meaningfulAlbum, durationSeconds)
                if (!result.isEmpty || !hadTransientError) {
                    val expiresAt = if (result.isEmpty) clockMs() + MISS_TTL_MS else null
                    putCached(cacheKey, CacheEntry(result, expiresAt))
                }
                inFlightRequests.remove(cacheKey, myDeferred)
                myDeferred.complete(result)
                return@withContext result
            } catch (e: CancellationException) {
                inFlightRequests.remove(cacheKey, myDeferred)
                myDeferred.cancel(e)
                throw e
            } catch (t: Throwable) {
                inFlightRequests.remove(cacheKey, myDeferred)
                myDeferred.completeExceptionally(t)
                throw t
            } finally {
                inFlightRequests.remove(cacheKey, myDeferred)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        LyricsResult()
    }

    private suspend fun executeTieredLookup(
        cleanTitle: String,
        cleanArtist: String,
        meaningfulAlbum: String?,
        durationSeconds: Int?,
    ): Pair<LyricsResult, Boolean> {
        var hadTransientError = false
        var bestValid: MatchEvaluation? = null

        // Tier 1a: Clean exact lookup (track_name + artist_name only)
        when (val tier1Res = fetchExactTier(cleanTitle, cleanArtist, albumName = null, durationSeconds = null)) {
            is FetchResult.TransientError -> hadTransientError = true
            is FetchResult.Ok -> {
                val tier1Candidate = tier1Res.value
                if (tier1Candidate != null) {
                    val eval = LyricsMatcher.evaluate(
                        candidate = tier1Candidate,
                        requestedTitle = cleanTitle,
                        requestedArtist = cleanArtist,
                        requestedAlbum = meaningfulAlbum,
                        requestedDurationSec = durationSeconds,
                    )
                    if (eval.isValid) {
                        if (!eval.hasSyncAnomaly) {
                            return eval.sanitizedResult to false
                        }
                        bestValid = eval
                    }
                }
            }
        }

        // Tier 1b: Album-qualified exact lookup when Tier 1a missed or returned no valid non-anomalous hit
        if (bestValid == null && meaningfulAlbum != null) {
            when (
                val tier1bRes =
                    fetchExactTier(
                        cleanTitle,
                        cleanArtist,
                        albumName = meaningfulAlbum,
                        durationSeconds = null,
                    )
            ) {
                is FetchResult.TransientError -> hadTransientError = true
                is FetchResult.Ok -> {
                    val tier1bCandidate = tier1bRes.value
                    if (tier1bCandidate != null) {
                        val eval = LyricsMatcher.evaluate(
                            candidate = tier1bCandidate,
                            requestedTitle = cleanTitle,
                            requestedArtist = cleanArtist,
                            requestedAlbum = meaningfulAlbum,
                            requestedDurationSec = durationSeconds,
                        )
                        if (eval.isValid) {
                            if (!eval.hasSyncAnomaly) {
                                return eval.sanitizedResult to false
                            }
                            bestValid = eval
                        }
                    }
                }
            }
        }

        // Tier 2: Structured search with candidate validation and scoring
        when (val structuredRes = fetchStructuredSearchTier(cleanTitle, cleanArtist)) {
            is FetchResult.TransientError -> hadTransientError = true
            is FetchResult.Ok -> {
                bestValid = pickBestEvaluation(
                    candidates = structuredRes.value,
                    initialBest = bestValid,
                    requestedTitle = cleanTitle,
                    requestedArtist = cleanArtist,
                    requestedAlbum = meaningfulAlbum,
                    requestedDurationSec = durationSeconds,
                )
                if (bestValid != null && !bestValid.hasSyncAnomaly) {
                    return bestValid.sanitizedResult to false
                }
            }
        }

        // Tier 3: Free-text search fallback only when no valid candidate was found yet
        if (bestValid == null) {
            when (val freeRes = fetchFreeSearchTier(cleanTitle, cleanArtist)) {
                is FetchResult.TransientError -> hadTransientError = true
                is FetchResult.Ok -> {
                    bestValid = pickBestEvaluation(
                        candidates = freeRes.value,
                        initialBest = null,
                        requestedTitle = cleanTitle,
                        requestedArtist = cleanArtist,
                        requestedAlbum = meaningfulAlbum,
                        requestedDurationSec = durationSeconds,
                    )
                }
            }
        }

        val finalResult = bestValid?.sanitizedResult ?: LyricsResult()
        return finalResult to (bestValid == null && hadTransientError)
    }

    private fun buildCacheKey(
        cleanTitle: String,
        cleanArtist: String,
        meaningfulAlbum: String?,
        durationSeconds: Int?,
    ): String =
        "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}|${meaningfulAlbum.orEmpty().lowercase()}|${durationSeconds ?: -1}"

    private fun getCached(key: String): LyricsResult? =
        synchronized(cacheLock) {
            val entry = responseCache[key] ?: return null
            val expiresAt = entry.expiresAtMs
            if (expiresAt != null && clockMs() >= expiresAt) {
                responseCache.remove(key)
                return null
            }
            entry.result
        }

    private fun putCached(key: String, entry: CacheEntry) {
        synchronized(cacheLock) {
            responseCache[key] = entry
        }
    }

    private suspend fun fetchExactTier(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSeconds: Int?,
    ): FetchResult<LyricsCandidate?> {
        currentCoroutineContext().ensureActive()
        if (this::class.java != LrcLibClient::class.java) {
            return try {
                FetchResult.Ok(fetchExactCandidate(trackName, artistName, albumName, durationSeconds))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                FetchResult.TransientError
            }
        }
        val request = buildExactRequest(trackName, artistName, albumName, durationSeconds)
        return executeCancellableCall(request) { response ->
            val code = response.code
            if (code == 404) return@executeCancellableCall FetchResult.Ok(null)
            if (code >= 500 || code == 429) {
                if (code == 503) {
                    L.w("LRCLIB /api/get returned 503 ServerOverloaded for %s - %s", artistName, trackName)
                }
                return@executeCancellableCall FetchResult.TransientError
            }
            if (!response.isSuccessful) return@executeCancellableCall FetchResult.Ok(null)
            val body = response.body?.string() ?: return@executeCancellableCall FetchResult.Ok(null)
            FetchResult.Ok(parseCandidate(JSONObject(body)))
        }
    }

    private suspend fun fetchStructuredSearchTier(
        trackName: String,
        artistName: String,
    ): FetchResult<List<LyricsCandidate>> {
        currentCoroutineContext().ensureActive()
        if (this::class.java != LrcLibClient::class.java) {
            return try {
                FetchResult.Ok(fetchStructuredSearchCandidates(trackName, artistName))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                FetchResult.TransientError
            }
        }
        val url = "https://lrclib.net/api/search?" +
            "track_name=${URLEncoder.encode(trackName, "UTF-8")}" +
            "&artist_name=${URLEncoder.encode(artistName, "UTF-8")}"
        return executeSearchRequestAsync(url, "$artistName - $trackName")
    }

    private suspend fun fetchFreeSearchTier(
        trackName: String,
        artistName: String,
    ): FetchResult<List<LyricsCandidate>> {
        currentCoroutineContext().ensureActive()
        if (this::class.java != LrcLibClient::class.java) {
            return try {
                FetchResult.Ok(fetchFreeSearchCandidates(trackName, artistName))
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                FetchResult.TransientError
            }
        }
        val query = "$artistName $trackName"
        val url = "https://lrclib.net/api/search?q=${URLEncoder.encode(query, "UTF-8")}"
        return executeSearchRequestAsync(url, query)
    }

    private suspend fun executeSearchRequestAsync(
        url: String,
        logLabel: String,
    ): FetchResult<List<LyricsCandidate>> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .get()
            .build()
        return executeCancellableCall(request) { response ->
            val code = response.code
            if (code >= 500 || code == 429) {
                if (code == 503) {
                    L.w("LRCLIB /api/search returned 503 ServerOverloaded for %s", logLabel)
                }
                return@executeCancellableCall FetchResult.TransientError
            }
            if (!response.isSuccessful) return@executeCancellableCall FetchResult.Ok(emptyList())
            val body = response.body?.string() ?: return@executeCancellableCall FetchResult.Ok(emptyList())
            val jsonArray = JSONArray(body)
            if (jsonArray.length() == 0) return@executeCancellableCall FetchResult.Ok(emptyList())

            val candidates = ArrayList<LyricsCandidate>(jsonArray.length())
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                candidates.add(parseCandidate(obj))
            }
            FetchResult.Ok(candidates)
        }
    }

    private suspend fun <T> executeCancellableCall(
        request: Request,
        parser: (Response) -> FetchResult<T>,
    ): FetchResult<T> = suspendCancellableCoroutine { cont ->
        val call = httpClient.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isCancelled) return
                    L.w(e, "Network error requesting %s", request.url)
                    cont.resume(FetchResult.TransientError)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        if (cont.isCancelled) return
                        try {
                            cont.resume(parser(res))
                        } catch (e: Exception) {
                            L.w(e, "Failed parsing response for %s", request.url)
                            cont.resume(FetchResult.TransientError)
                        }
                    }
                }
            }
        )
    }

    private fun buildExactRequest(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSeconds: Int?,
    ): Request {
        val urlBuilder = StringBuilder("https://lrclib.net/api/get?")
        urlBuilder.append("track_name=").append(URLEncoder.encode(trackName, "UTF-8"))
        urlBuilder.append("&artist_name=").append(URLEncoder.encode(artistName, "UTF-8"))
        if (!albumName.isNullOrBlank()) {
            urlBuilder.append("&album_name=").append(URLEncoder.encode(albumName, "UTF-8"))
        }
        if (durationSeconds != null && durationSeconds > 0) {
            urlBuilder.append("&duration=").append(durationSeconds)
        }
        return Request.Builder()
            .url(urlBuilder.toString())
            .header("User-Agent", userAgent)
            .get()
            .build()
    }

    private fun pickBestEvaluation(
        candidates: List<LyricsCandidate>,
        initialBest: MatchEvaluation?,
        requestedTitle: String,
        requestedArtist: String,
        requestedAlbum: String?,
        requestedDurationSec: Int?
    ): MatchEvaluation? {
        var best = initialBest
        for (candidate in candidates) {
            val eval = LyricsMatcher.evaluate(
                candidate = candidate,
                requestedTitle = requestedTitle,
                requestedArtist = requestedArtist,
                requestedAlbum = requestedAlbum,
                requestedDurationSec = requestedDurationSec
            )
            if (eval.isValid && (best == null || eval.score > best.score)) {
                best = eval
            }
        }
        return best
    }

    open internal fun fetchExactCandidate(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSeconds: Int?
    ): LyricsCandidate? {
        val request = buildExactRequest(trackName, artistName, albumName, durationSeconds)
        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    if (response.code == 503) {
                        L.w("LRCLIB /api/get returned 503 ServerOverloaded for %s - %s", artistName, trackName)
                    }
                    return null
                }
                val body = response.body?.string() ?: return null
                parseCandidate(JSONObject(body))
            }
        } catch (e: Exception) {
            L.w(e, "Error fetching exact lyrics for %s - %s", artistName, trackName)
            null
        }
    }

    open internal fun fetchStructuredSearchCandidates(
        trackName: String,
        artistName: String
    ): List<LyricsCandidate> {
        val url = "https://lrclib.net/api/search?" +
            "track_name=${URLEncoder.encode(trackName, "UTF-8")}" +
            "&artist_name=${URLEncoder.encode(artistName, "UTF-8")}"
        return executeSearchRequest(url, "$artistName - $trackName")
    }

    open internal fun fetchFreeSearchCandidates(
        trackName: String,
        artistName: String
    ): List<LyricsCandidate> {
        val query = "$artistName $trackName"
        val url = "https://lrclib.net/api/search?q=${URLEncoder.encode(query, "UTF-8")}"
        return executeSearchRequest(url, query)
    }

    private fun executeSearchRequest(url: String, logLabel: String): List<LyricsCandidate> {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .get()
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    if (response.code == 503) {
                        L.w("LRCLIB /api/search returned 503 ServerOverloaded for %s", logLabel)
                    }
                    return emptyList()
                }
                val body = response.body?.string() ?: return emptyList()
                val jsonArray = JSONArray(body)
                if (jsonArray.length() == 0) return emptyList()

                val candidates = ArrayList<LyricsCandidate>(jsonArray.length())
                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.optJSONObject(i) ?: continue
                    candidates.add(parseCandidate(obj))
                }
                candidates
            }
        } catch (e: Exception) {
            L.w(e, "Error searching lyrics for %s", logLabel)
            emptyList()
        }
    }

    internal fun parseCandidate(json: JSONObject): LyricsCandidate {
        val isInstrumental = json.optBoolean("instrumental", false)
        val lyricsFileRaw = json.optString("lyricsfile").takeIf { it.isNotBlank() }
        val lyricsFileLines = LyricsFileParser.parse(lyricsFileRaw)

        val usedLyricsFile = lyricsFileLines.isNotEmpty()
        val syncedLines = if (usedLyricsFile) {
            lyricsFileLines
        } else {
            val syncedLyricsStr = json.optString("syncedLyrics").takeIf { it.isNotBlank() }
            if (syncedLyricsStr != null) LrcParser.parse(syncedLyricsStr) else emptyList()
        }

        val plainLyrics = if (usedLyricsFile) {
            lyricsFileLines.joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
        } else {
            json.optString("plainLyrics").takeIf { it.isNotBlank() }
        }

        val duration = json.optDouble("duration", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
        val trackName = json.optString("trackName").ifBlank { json.optString("name") }
        val artistName = json.optString("artistName")
        val albumName = json.optString("albumName").takeIf { it.isNotBlank() }

        return LyricsCandidate(
            trackName = trackName,
            artistName = artistName,
            albumName = albumName,
            durationSeconds = duration,
            result = LyricsResult(
                plainLyrics = plainLyrics,
                syncedLyrics = syncedLines,
                isInstrumental = isInstrumental
            ),
            usedLyricsFile = usedLyricsFile
        )
    }

    internal fun parseLyricsJson(json: JSONObject): LyricsResult =
        parseCandidate(json).result

    companion object {
        internal const val MAX_CACHE_ENTRIES = 64
        internal const val MISS_TTL_MS = 120_000L
    }
}
