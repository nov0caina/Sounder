package org.nov0caina.sounder.online.lyrics

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.online.model.LyricsResult
import timber.log.Timber as L

/**
 * HTTP client for fetching and validating synchronized and plain lyrics from LrcLib (https://lrclib.net).
 */
@Singleton
open class LrcLibClient @Inject constructor() {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val userAgent = "Sounder-Music-Player (https://github.com/nov0caina/Sounder)"

    /**
     * Retrieves validated lyrics for a track using a progressive multi-tier strategy:
     * 1. Exact lookup (`/api/get`) with sanitized title and artist, validated client-side.
     * 2. Album-qualified exact lookup when a distinct meaningful album is provided.
     * 3. Structured search (`/api/search?track_name=...&artist_name=...`) with candidate ranking.
     * 4. Free-text search fallback (`/api/search?q=...`) strictly filtered by [LyricsMatcher].
     *
     * Returns an empty [LyricsResult] if no candidate passes validation.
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

        var bestValid: MatchEvaluation? = null

        // Tier 1a: Clean exact lookup (track_name + artist_name only)
        val tier1Candidate = fetchExactCandidate(cleanTitle, cleanArtist, albumName = null, durationSeconds = null)
        if (tier1Candidate != null) {
            val eval = LyricsMatcher.evaluate(
                candidate = tier1Candidate,
                requestedTitle = cleanTitle,
                requestedArtist = cleanArtist,
                requestedAlbum = meaningfulAlbum,
                requestedDurationSec = durationSeconds
            )
            if (eval.isValid) {
                if (!eval.hasSyncAnomaly) {
                    return@withContext eval.sanitizedResult
                }
                bestValid = eval
            }
        }

        // Tier 1b: Album-qualified exact lookup when Tier 1a missed or returned no valid non-anomalous hit
        if (bestValid == null && meaningfulAlbum != null) {
            val tier1bCandidate = fetchExactCandidate(
                cleanTitle,
                cleanArtist,
                albumName = meaningfulAlbum,
                durationSeconds = null
            )
            if (tier1bCandidate != null) {
                val eval = LyricsMatcher.evaluate(
                    candidate = tier1bCandidate,
                    requestedTitle = cleanTitle,
                    requestedArtist = cleanArtist,
                    requestedAlbum = meaningfulAlbum,
                    requestedDurationSec = durationSeconds
                )
                if (eval.isValid) {
                    if (!eval.hasSyncAnomaly) {
                        return@withContext eval.sanitizedResult
                    }
                    bestValid = eval
                }
            }
        }

        // Tier 2: Structured search with candidate validation and scoring
        val structuredCandidates = fetchStructuredSearchCandidates(cleanTitle, cleanArtist)
        bestValid = pickBestEvaluation(
            candidates = structuredCandidates,
            initialBest = bestValid,
            requestedTitle = cleanTitle,
            requestedArtist = cleanArtist,
            requestedAlbum = meaningfulAlbum,
            requestedDurationSec = durationSeconds
        )
        if (bestValid != null && !bestValid.hasSyncAnomaly) {
            return@withContext bestValid.sanitizedResult
        }

        // Tier 3: Free-text search fallback only when no valid candidate was found yet
        if (bestValid == null) {
            val freeCandidates = fetchFreeSearchCandidates(cleanTitle, cleanArtist)
            bestValid = pickBestEvaluation(
                candidates = freeCandidates,
                initialBest = null,
                requestedTitle = cleanTitle,
                requestedArtist = cleanArtist,
                requestedAlbum = meaningfulAlbum,
                requestedDurationSec = durationSeconds
            )
        }

        bestValid?.sanitizedResult ?: LyricsResult()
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
        val urlBuilder = StringBuilder("https://lrclib.net/api/get?")
        urlBuilder.append("track_name=").append(URLEncoder.encode(trackName, "UTF-8"))
        urlBuilder.append("&artist_name=").append(URLEncoder.encode(artistName, "UTF-8"))
        if (!albumName.isNullOrBlank()) {
            urlBuilder.append("&album_name=").append(URLEncoder.encode(albumName, "UTF-8"))
        }
        if (durationSeconds != null && durationSeconds > 0) {
            urlBuilder.append("&duration=").append(durationSeconds)
        }

        val request = Request.Builder()
            .url(urlBuilder.toString())
            .header("User-Agent", userAgent)
            .get()
            .build()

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
}
