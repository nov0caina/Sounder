package org.nov0caina.sounder.online.artist

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.search.FuzzySearchMatcher
import timber.log.Timber as L

data class ArtistOfficialPhoto(
    val url: String,
    val sourceLabel: String,
    val ytmArtistId: String? = null,
)

/**
 * Aggregates up to 3 distinct official portrait candidates for a local artist across:
 * 1. YouTube Music profile avatar (`PARAMS_ARTISTS`)
 * 2. YouTube Music artist header/hero image (`browseArtistOverview`)
 * 3. Deezer Public Artist API (`picture_xl` / `picture_big`)
 * 4. TheAudioDB fallback (`strArtistThumb` / `strArtistFanart*`)
 */
@Singleton
class ArtistOfficialPhotoFetcher
@Inject
constructor(
    private val innerTubeClient: InnerTubeClient,
    private val artistCoverResolver: ArtistCoverResolver,
    baseHttpClient: OkHttpClient? = null,
) {
    internal constructor(
        innerTubeClient: InnerTubeClient,
        artistCoverResolver: ArtistCoverResolver,
    ) : this(innerTubeClient, artistCoverResolver, null)

    internal var customHttpGet: (suspend (String) -> String?)? = null

    private val httpClient =
        (baseHttpClient?.newBuilder() ?: OkHttpClient.Builder())
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()

    suspend fun fetchOfficialPhotos(
        artistName: String,
        localSongTitles: List<String> = emptyList(),
        knownYtmArtistId: String? = null,
        maxPhotos: Int = DEFAULT_MAX_PHOTOS,
    ): List<ArtistOfficialPhoto> =
        withContext(Dispatchers.IO) {
            if (ArtistCoverManager.isPlaceholderArtistName(artistName) || maxPhotos <= 0) {
                return@withContext emptyList()
            }

            // 1. Resolve canonical YTM artist identity (handles aliases like Tupac -> 2Pac)
            val resolvedPair =
                if (!knownYtmArtistId.isNullOrBlank()) {
                    knownYtmArtistId to null
                } else {
                    withTimeoutOrNull(4000L) {
                        runCatching {
                            artistCoverResolver.resolveVerifiedYtmArtistId(artistName, localSongTitles)
                        }.getOrNull()
                    }
                }

            val resolvedArtistId = resolvedPair?.first
            var ytmSearchAvatar = resolvedPair?.second

            val overview =
                if (!resolvedArtistId.isNullOrBlank()) {
                    withTimeoutOrNull(4000L) {
                        runCatching { innerTubeClient.browseArtistOverview(resolvedArtistId) }.getOrNull()
                    }
                } else {
                    null
                }

            val canonicalName =
                overview?.name?.takeIf { it.isNotBlank() } ?: artistName

            // 2. Fetch remaining primary sources in parallel (YTM avatar + Deezer)
            val (ytmAvatarUrl, deezerPhotos) =
                coroutineScope {
                    val ytmAvatarDeferred = async {
                        if (!ytmSearchAvatar.isNullOrBlank()) {
                            ytmSearchAvatar
                        } else {
                            withTimeoutOrNull(4000L) {
                                runCatching {
                                    val results = innerTubeClient.searchArtistsLightweight(canonicalName)
                                    val byId =
                                        resolvedArtistId?.let { id ->
                                            results.firstOrNull {
                                                it.id == id && !it.avatarUrl.isNullOrBlank()
                                            }
                                        }
                                    byId?.avatarUrl
                                        ?: ArtistCoverResolver.selectBestStrongArtistCandidate(
                                            results,
                                            canonicalName,
                                        )?.avatarUrl
                                }.getOrNull()
                            }
                        }
                    }

                    val deezerDeferred = async {
                        withTimeoutOrNull(4000L) {
                            fetchDeezerPhotos(canonicalName, artistName)
                        }.orEmpty()
                    }

                    ytmAvatarDeferred.await() to deezerDeferred.await()
                }

            val collected = mutableListOf<ArtistOfficialPhoto>()
            val seenKeys = mutableSetOf<String>()

            fun addCandidate(photo: ArtistOfficialPhoto?) {
                if (photo == null || photo.url.isBlank() || collected.size >= maxPhotos) return
                val canonicalKey = InnerTubeParser.canonicalImageKey(photo.url)
                if (canonicalKey.isBlank()) return
                if (seenKeys.add(canonicalKey)) {
                    collected.add(photo)
                }
            }

            if (!ytmAvatarUrl.isNullOrBlank()) {
                addCandidate(
                    ArtistOfficialPhoto(
                        url = InnerTubeParser.upgradeArtworkResolution(ytmAvatarUrl),
                        sourceLabel = SOURCE_YTM_AVATAR,
                        ytmArtistId = resolvedArtistId,
                    )
                )
            }

            val headerUrl = overview?.avatarUrl?.takeIf { it.isNotBlank() }
            if (headerUrl != null) {
                addCandidate(
                    ArtistOfficialPhoto(
                        url = InnerTubeParser.upgradeArtworkResolution(headerUrl),
                        sourceLabel = SOURCE_YTM_HEADER,
                        ytmArtistId = resolvedArtistId,
                    )
                )
            }

            for (photo in deezerPhotos) {
                addCandidate(photo.copy(ytmArtistId = resolvedArtistId))
            }

            // 3. Backfill from TheAudioDB if fewer than maxPhotos distinct candidates were collected
            if (collected.size < maxPhotos) {
                val audioDbPhotos =
                    withTimeoutOrNull(3500L) {
                        fetchTheAudioDbPhotos(canonicalName, artistName)
                    }.orEmpty()
                for (photo in audioDbPhotos) {
                    addCandidate(photo.copy(ytmArtistId = resolvedArtistId))
                    if (collected.size >= maxPhotos) break
                }
            }

            collected.take(maxPhotos)
        }

    private suspend fun fetchDeezerPhotos(
        canonicalName: String,
        originalName: String,
    ): List<ArtistOfficialPhoto> {
        val encoded = URLEncoder.encode(canonicalName, "UTF-8")
        val body = httpGet("https://api.deezer.com/search/artist?q=$encoded&limit=5") ?: return emptyList()
        return parseDeezerArtistPhotos(body, canonicalName, originalName)
    }

    private suspend fun fetchTheAudioDbPhotos(
        canonicalName: String,
        originalName: String,
    ): List<ArtistOfficialPhoto> {
        val encoded = URLEncoder.encode(canonicalName, "UTF-8")
        val body =
            httpGet("https://www.theaudiodb.com/api/v1/json/2/search.php?s=$encoded")
                ?: return emptyList()
        return parseTheAudioDbPhotos(body, canonicalName, originalName)
    }

    private suspend fun httpGet(url: String): String? {
        customHttpGet?.let { provider ->
            return try {
                provider(url)
            } catch (_: Exception) {
                null
            }
        }
        return try {
            val request =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", "Sounder-Music-Player")
                    .build()
            httpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (e: Exception) {
            L.w(e, "HTTP GET failed for %s", url)
            null
        }
    }

    companion object {
        const val DEFAULT_MAX_PHOTOS = 3
        const val SOURCE_YTM_AVATAR = "ytm_avatar"
        const val SOURCE_YTM_HEADER = "ytm_header"
        const val SOURCE_DEEZER = "deezer"
        const val SOURCE_THEAUDIODB = "theaudiodb"
        private const val MIN_EXTERNAL_MATCH_SCORE = 80

        internal fun parseDeezerArtistPhotos(
            jsonString: String,
            canonicalName: String,
            originalName: String = canonicalName,
        ): List<ArtistOfficialPhoto> {
            return try {
                val root = JSONObject(jsonString)
                val data = root.optJSONArray("data") ?: return emptyList()
                var bestNameScore = 0
                var bestFans = -1
                var bestUrl: String? = null

                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isEmpty()) continue
                    val score =
                        maxOf(
                            FuzzySearchMatcher.scoreMatch(name, canonicalName),
                            FuzzySearchMatcher.scoreMatch(name, originalName),
                        )
                    if (score < MIN_EXTERNAL_MATCH_SCORE) continue

                    val candidateUrl =
                        item.optString("picture_xl").takeIf { isValidRemoteImageUrl(it) }
                            ?: item.optString("picture_big").takeIf { isValidRemoteImageUrl(it) }
                            ?: continue
                    // Deezer returns a placeholder path containing "/artist//" when an artist lacks a photo
                    if (candidateUrl.contains("/images/artist//")) continue

                    val fans = item.optInt("nb_fan", 0)
                    if (score > bestNameScore || (score == bestNameScore && fans > bestFans)) {
                        bestNameScore = score
                        bestFans = fans
                        bestUrl = candidateUrl
                    }
                }

                if (bestUrl != null) {
                    listOf(ArtistOfficialPhoto(url = bestUrl, sourceLabel = SOURCE_DEEZER))
                } else {
                    emptyList()
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        internal fun parseTheAudioDbPhotos(
            jsonString: String,
            canonicalName: String,
            originalName: String = canonicalName,
        ): List<ArtistOfficialPhoto> {
            return try {
                val root = JSONObject(jsonString)
                val artists = root.optJSONArray("artists") ?: return emptyList()
                var bestItem: JSONObject? = null
                var bestScore = 0

                for (i in 0 until artists.length()) {
                    val item = artists.optJSONObject(i) ?: continue
                    val name = item.optString("strArtist").trim()
                    if (name.isEmpty()) continue
                    val score =
                        maxOf(
                            FuzzySearchMatcher.scoreMatch(name, canonicalName),
                            FuzzySearchMatcher.scoreMatch(name, originalName),
                        )
                    if (score >= MIN_EXTERNAL_MATCH_SCORE && score > bestScore) {
                        bestScore = score
                        bestItem = item
                    }
                }

                if (bestItem == null) return emptyList()
                val fields = listOf("strArtistThumb", "strArtistFanart", "strArtistFanart2", "strArtistFanart3")
                fields.mapNotNull { field ->
                    val raw = bestItem.optString(field).trim()
                    val normalized =
                        if (raw.startsWith("http://", ignoreCase = true)) {
                            "https://" + raw.removePrefix("http://")
                        } else {
                            raw
                        }
                    if (isValidRemoteImageUrl(normalized)) {
                        ArtistOfficialPhoto(url = normalized, sourceLabel = SOURCE_THEAUDIODB)
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun isValidRemoteImageUrl(url: String?): Boolean =
            !url.isNullOrBlank() &&
                (url.startsWith("https://", ignoreCase = true) ||
                    url.startsWith("http://", ignoreCase = true))
    }
}
