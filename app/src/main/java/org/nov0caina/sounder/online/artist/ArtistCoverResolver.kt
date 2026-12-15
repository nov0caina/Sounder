package org.nov0caina.sounder.online.artist

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.image.ArtistCoverNetworkPolicy
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.lyrics.LyricsSanitizer
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.search.FuzzySearchMatcher
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * Resolves and caches official profile photos for local library artists using a bounded,
 * deduplicated background pipeline:
 *
 * Tier 0: Placeholder guardrails (`Unknown Artist`, `Various Artists`, blank).
 * Tier 1: Zero-network local cache and Room (`favorite_artists` / `recent_artists`).
 * Tier 2: YouTube Music artist search (`PARAMS_ARTISTS`) with strong fuzzy name match.
 * Tier 3: Generic local-song cross-verification (`PARAMS_SONGS`) for stage-name / alias mismatches
 *         (e.g., local `"Tupac"` -> official YTM `"2Pac"`).
 */
@Singleton
class ArtistCoverResolver private constructor(
    private val innerTubeClient: InnerTubeClient,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val recentArtistsDao: RecentArtistsDao,
    private val baseFilesDirProvider: () -> File,
    private val canFetchProvider: () -> Boolean,
    private val nowProvider: () -> Long,
    private val customImageDownloader: (suspend (String) -> ByteArray?)?,
    private val baseHttpClient: OkHttpClient? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        innerTubeClient: InnerTubeClient,
        favoriteArtistDao: FavoriteArtistDao,
        recentArtistsDao: RecentArtistsDao,
        networkPolicy: ArtistCoverNetworkPolicy,
        baseHttpClient: OkHttpClient,
    ) : this(
        innerTubeClient = innerTubeClient,
        favoriteArtistDao = favoriteArtistDao,
        recentArtistsDao = recentArtistsDao,
        baseFilesDirProvider = { context.filesDir },
        canFetchProvider = { networkPolicy.canFetchRemoteArtistCovers(context) },
        nowProvider = { System.currentTimeMillis() },
        customImageDownloader = null,
        baseHttpClient = baseHttpClient,
    )

    internal constructor(
        baseFilesDir: File,
        innerTubeClient: InnerTubeClient,
        favoriteArtistDao: FavoriteArtistDao,
        recentArtistsDao: RecentArtistsDao,
        canFetchProvider: () -> Boolean,
        imageDownloader: suspend (String) -> ByteArray?,
        nowProvider: () -> Long = { System.currentTimeMillis() },
    ) : this(
        innerTubeClient = innerTubeClient,
        favoriteArtistDao = favoriteArtistDao,
        recentArtistsDao = recentArtistsDao,
        baseFilesDirProvider = { baseFilesDir },
        canFetchProvider = canFetchProvider,
        nowProvider = nowProvider,
        customImageDownloader = imageDownloader,
        baseHttpClient = null,
    )

    private val httpClient: OkHttpClient by lazy {
        (baseHttpClient?.newBuilder() ?: OkHttpClient.Builder())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrencySemaphore = Semaphore(MAX_CONCURRENT_RESOLVES)
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val roomAvatarMutex = Mutex()
    @Volatile private var roomAvatarCache: Map<String, Pair<String, String>> = emptyMap()
    @Volatile private var roomAvatarCacheLoadedAtMs: Long = Long.MIN_VALUE

    private sealed class ImageDownloadOutcome {
        data class Success(val bytes: ByteArray) : ImageDownloadOutcome()
        data object NotFound : ImageDownloadOutcome()
        data object TransientError : ImageDownloadOutcome()
    }

    fun scheduleResolveAll(artists: Collection<Artist>) {
        if (artists.isEmpty()) return
        val candidates =
            artists.mapNotNull { artist ->
                val artistName = (artist.name as? Name.Known)?.raw ?: return@mapNotNull null
                artistName to artist
            }
        if (candidates.isEmpty()) return

        scope.launch {
            if (!canFetchProvider()) return@launch
            for ((artistName, artist) in candidates) {
                if (!shouldAttemptSchedule(artistName, checkNetwork = false)) continue
                val key = ArtistCoverManager.normalizeKey(artistName)
                if (!inFlightKeys.add(key)) continue
                val songTitles = artist.songs.map { it.name.raw }.distinct().take(6)
                launchResolveArtist(artistName, key, songTitles)
            }
        }
    }

    fun scheduleResolve(artist: Artist) {
        val artistName = (artist.name as? Name.Known)?.raw ?: return
        scope.launch {
            if (!shouldAttemptSchedule(artistName, checkNetwork = true)) return@launch
            val key = ArtistCoverManager.normalizeKey(artistName)
            if (!inFlightKeys.add(key)) return@launch
            val songTitles = artist.songs.map { it.name.raw }.distinct().take(6)
            launchResolveArtist(artistName, key, songTitles)
        }
    }

    private fun launchResolveArtist(
        artistName: String,
        key: String,
        songTitles: List<String>,
    ) {
        scope.launch {
            try {
                concurrencySemaphore.withPermit {
                    resolveArtist(artistName = artistName, localSongTitles = songTitles)
                }
            } catch (e: Exception) {
                L.w(e, "Background artist cover resolve failed for %s", artistName)
            } finally {
                inFlightKeys.remove(key)
            }
        }
    }

    internal fun shouldAttemptSchedule(
        artistName: String,
        checkNetwork: Boolean = true,
    ): Boolean {
        if (ArtistCoverManager.isPlaceholderArtistName(artistName)) return false
        val baseDir = baseFilesDirProvider()
        if (ArtistCoverManager.getCoverFile(baseDir, artistName) != null) return false
        if (!ArtistCoverManager.canAutoUpdate(baseDir, artistName)) return false
        if (ArtistCoverManager.isNegativeCacheActive(baseDir, artistName, nowProvider())) return false
        if (checkNetwork && !canFetchProvider()) return false
        return true
    }

    suspend fun resolveArtist(
        artistName: String,
        localSongTitles: List<String> = emptyList(),
        knownArtistId: String? = null,
    ): File? =
        withContext(Dispatchers.IO) {
            // Tier 0: Placeholder guardrails
            if (ArtistCoverManager.isPlaceholderArtistName(artistName)) {
                return@withContext null
            }

            val baseDir = baseFilesDirProvider()
            val now = nowProvider()

            // Respect MANUAL / LOCAL_FALLBACK user intent
            if (!ArtistCoverManager.canAutoUpdate(baseDir, artistName)) {
                return@withContext ArtistCoverManager.getCoverFile(baseDir, artistName)
            }

            // Tier 1a: Already cached on disk
            ArtistCoverManager.getCoverFile(baseDir, artistName)?.let { return@withContext it }

            // Respect negative cache TTL when no explicit artistId was given
            if (knownArtistId.isNullOrBlank() &&
                ArtistCoverManager.isNegativeCacheActive(baseDir, artistName, now)
            ) {
                return@withContext null
            }

            // Network gate check (without poisoning negative cache if offline)
            if (!canFetchProvider()) {
                return@withContext null
            }

            val normalizedKey = ArtistCoverManager.normalizeKey(artistName)
            var hadTransientError = false

            // Tier 1b: Local Room tables (favorite_artists / recent_artists)
            val roomMatch = findRoomAvatarMatch(normalizedKey)
            if (roomMatch != null) {
                when (val download = downloadImageBytesWithOutcome(roomMatch.second)) {
                    is ImageDownloadOutcome.Success -> {
                        val saved =
                            ArtistCoverManager.saveAutoCoverBytes(
                                baseFilesDir = baseDir,
                                artistName = artistName,
                                bytes = download.bytes,
                                ytmArtistId = roomMatch.first,
                                nowMs = now,
                            )
                        if (saved != null) return@withContext saved
                    }
                    is ImageDownloadOutcome.TransientError -> hadTransientError = true
                    is ImageDownloadOutcome.NotFound -> Unit
                }
            }

            // Known official artistId shortcut (e.g., from DownloadWorker)
            if (!knownArtistId.isNullOrBlank()) {
                val (fromKnownId, knownTransient) =
                    resolveByKnownArtistIdWithOutcome(baseDir, artistName, knownArtistId, now)
                if (knownTransient) hadTransientError = true
                if (fromKnownId != null) return@withContext fromKnownId
            }

            // Tier 2: YouTube Music artist search with strong fuzzy match
            val candidates =
                try {
                    innerTubeClient.searchArtistsLightweight(artistName).filter {
                        !it.avatarUrl.isNullOrBlank()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    hadTransientError = true
                    L.w(e, "Tier 2 artist search failed for %s", artistName)
                    emptyList()
                }

            val bestDirectCandidate = selectBestStrongArtistCandidate(candidates, artistName)
            if (bestDirectCandidate != null && !bestDirectCandidate.avatarUrl.isNullOrBlank()) {
                when (val download = downloadImageBytesWithOutcome(bestDirectCandidate.avatarUrl)) {
                    is ImageDownloadOutcome.Success -> {
                        val saved =
                            ArtistCoverManager.saveAutoCoverBytes(
                                baseFilesDir = baseDir,
                                artistName = artistName,
                                bytes = download.bytes,
                                ytmArtistId = bestDirectCandidate.id,
                                nowMs = now,
                            )
                        if (saved != null) return@withContext saved
                    }
                    is ImageDownloadOutcome.TransientError -> hadTransientError = true
                    is ImageDownloadOutcome.NotFound -> Unit
                }
            }

            // Tier 3: Generic alias / stage-name cross-verification using local tracks
            val (verifiedTrackArtist, trackTransient) =
                verifyArtistViaLocalTracksWithOutcome(artistName, localSongTitles)
            if (trackTransient) hadTransientError = true
            if (verifiedTrackArtist != null) {
                val candidateAvatar =
                    candidates.firstOrNull { it.id == verifiedTrackArtist.artistId }?.avatarUrl
                        ?: fetchAvatarForVerifiedArtistId(verifiedTrackArtist.artistId).also {
                            if (it.second) hadTransientError = true
                        }.first
                if (!candidateAvatar.isNullOrBlank()) {
                    when (val download = downloadImageBytesWithOutcome(candidateAvatar)) {
                        is ImageDownloadOutcome.Success -> {
                            val saved =
                                ArtistCoverManager.saveAutoCoverBytes(
                                    baseFilesDir = baseDir,
                                    artistName = artistName,
                                    bytes = download.bytes,
                                    ytmArtistId = verifiedTrackArtist.artistId,
                                    nowMs = now,
                                )
                            if (saved != null) return@withContext saved
                        }
                        is ImageDownloadOutcome.TransientError -> hadTransientError = true
                        is ImageDownloadOutcome.NotFound -> Unit
                    }
                }
            }

            // Neither Tier 2 nor Tier 3 matched cleanly -> record negative cache TTL only when
            // no transient network/5xx failure occurred.
            if (!hadTransientError) {
                ArtistCoverManager.recordNotFound(baseDir, artistName, now)
            }
            null
        }

    suspend fun cacheFromKnownArtist(
        artistName: String,
        artistId: String?,
        avatarUrl: String?,
    ): File? =
        withContext(Dispatchers.IO) {
            if (ArtistCoverManager.isPlaceholderArtistName(artistName)) return@withContext null
            val baseDir = baseFilesDirProvider()
            if (!ArtistCoverManager.canAutoUpdate(baseDir, artistName)) {
                return@withContext ArtistCoverManager.getCoverFile(baseDir, artistName)
            }
            ArtistCoverManager.getCoverFile(baseDir, artistName)?.let { return@withContext it }
            if (!canFetchProvider()) return@withContext null

            val now = nowProvider()
            if (!avatarUrl.isNullOrBlank()) {
                val bytes = downloadImageBytes(avatarUrl)
                if (bytes != null) {
                    return@withContext ArtistCoverManager.saveAutoCoverBytes(
                        baseFilesDir = baseDir,
                        artistName = artistName,
                        bytes = bytes,
                        ytmArtistId = artistId,
                        nowMs = now,
                    )
                }
            }

            if (!artistId.isNullOrBlank()) {
                val resolved = resolveByKnownArtistId(baseDir, artistName, artistId, now)
                if (resolved != null) return@withContext resolved
            }

            resolveArtist(artistName = artistName, knownArtistId = artistId)
        }

    suspend fun downloadImageBytes(url: String): ByteArray? =
        (downloadImageBytesWithOutcome(url) as? ImageDownloadOutcome.Success)?.bytes

    private suspend fun downloadImageBytesWithOutcome(url: String): ImageDownloadOutcome =
        withContext(Dispatchers.IO) {
            if (url.isBlank()) return@withContext ImageDownloadOutcome.NotFound
            customImageDownloader?.let { downloader ->
                return@withContext try {
                    val bytes = downloader(url)?.takeIf { it.isNotEmpty() }
                    if (bytes != null) ImageDownloadOutcome.Success(bytes)
                    else ImageDownloadOutcome.NotFound
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ImageDownloadOutcome.TransientError
                }
            }
            try {
                val request =
                    Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    if (!response.isSuccessful) {
                        return@withContext if (code >= 500 || code == 429) {
                            ImageDownloadOutcome.TransientError
                        } else {
                            ImageDownloadOutcome.NotFound
                        }
                    }
                    val bytes = response.body?.bytes()
                    if (bytes != null && bytes.size >= MIN_IMAGE_BYTES) {
                        ImageDownloadOutcome.Success(bytes)
                    } else {
                        ImageDownloadOutcome.NotFound
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                L.w(e, "Transient IO failure downloading artist image from %s", url)
                ImageDownloadOutcome.TransientError
            } catch (e: Exception) {
                L.w(e, "Failed to download artist image from %s", url)
                ImageDownloadOutcome.TransientError
            }
        }

    internal suspend fun resolveVerifiedYtmArtistId(
        artistName: String,
        localSongTitles: List<String>,
    ): Pair<String, String?>? {
        if (ArtistCoverManager.isPlaceholderArtistName(artistName)) return null
        val candidates =
            try {
                innerTubeClient.searchArtistsLightweight(artistName).filter {
                    !it.avatarUrl.isNullOrBlank()
                }
            } catch (_: Exception) {
                emptyList()
            }
        selectBestStrongArtistCandidate(candidates, artistName)?.let { best ->
            return best.id to best.avatarUrl
        }
        val verified = verifyArtistViaLocalTracksWithOutcome(artistName, localSongTitles).first ?: return null
        val matchedCandidate = candidates.firstOrNull { it.id == verified.artistId }
        return verified.artistId to matchedCandidate?.avatarUrl
    }

    private suspend fun findRoomAvatarMatch(normalizedKey: String): Pair<String, String>? {
        val now = nowProvider()
        val cached = roomAvatarCache
        if (roomAvatarCacheLoadedAtMs != Long.MIN_VALUE && (now - roomAvatarCacheLoadedAtMs) in 0 until ROOM_AVATAR_INDEX_TTL_MS) {
            return cached[normalizedKey]
        }
        return roomAvatarMutex.withLock {
            val recheckNow = nowProvider()
            if (roomAvatarCacheLoadedAtMs != Long.MIN_VALUE && (recheckNow - roomAvatarCacheLoadedAtMs) in 0 until ROOM_AVATAR_INDEX_TTL_MS) {
                return@withLock roomAvatarCache[normalizedKey]
            }
            val built = HashMap<String, Pair<String, String>>()
            val recents =
                try {
                    recentArtistsDao.getRecentArtists()
                } catch (_: Exception) {
                    emptyList()
                }
            for (recent in recents) {
                val url = recent.avatarUrl?.takeIf { it.isNotBlank() } ?: continue
                built[ArtistCoverManager.normalizeKey(recent.name)] = recent.id to url
            }
            val favorites =
                try {
                    favoriteArtistDao.getAll()
                } catch (_: Exception) {
                    emptyList()
                }
            for (fav in favorites) {
                val url = fav.avatarUrl?.takeIf { it.isNotBlank() } ?: continue
                built[ArtistCoverManager.normalizeKey(fav.name)] = fav.id to url
            }
            roomAvatarCache = built
            roomAvatarCacheLoadedAtMs = recheckNow
            built[normalizedKey]
        }
    }

    private suspend fun resolveByKnownArtistId(
        baseDir: File,
        artistName: String,
        artistId: String,
        nowMs: Long,
    ): File? = resolveByKnownArtistIdWithOutcome(baseDir, artistName, artistId, nowMs).first

    private suspend fun resolveByKnownArtistIdWithOutcome(
        baseDir: File,
        artistName: String,
        artistId: String,
        nowMs: Long,
    ): Pair<File?, Boolean> {
        var transient = false
        val searchMatchAvatar =
            try {
                innerTubeClient.searchArtistsLightweight(artistName).firstOrNull {
                    it.id == artistId && !it.avatarUrl.isNullOrBlank()
                }?.avatarUrl
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transient = true
                null
            }
        val (overviewAvatar, overviewTransient) =
            if (searchMatchAvatar != null) searchMatchAvatar to false
            else fetchAvatarForVerifiedArtistId(artistId)
        if (overviewTransient) transient = true
        val avatarUrl = overviewAvatar ?: return null to transient
        return when (val download = downloadImageBytesWithOutcome(avatarUrl)) {
            is ImageDownloadOutcome.Success ->
                ArtistCoverManager.saveAutoCoverBytes(
                    baseFilesDir = baseDir,
                    artistName = artistName,
                    bytes = download.bytes,
                    ytmArtistId = artistId,
                    nowMs = nowMs,
                ) to transient
            is ImageDownloadOutcome.TransientError -> null to true
            is ImageDownloadOutcome.NotFound -> null to transient
        }
    }

    private suspend fun fetchAvatarForVerifiedArtistId(artistId: String): Pair<String?, Boolean> {
        var transient = false
        val detail =
            try {
                innerTubeClient.browseArtistOverview(artistId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transient = true
                null
            } ?: return null to transient

        val canonicalName = detail.name.takeIf { it.isNotBlank() }
        if (canonicalName != null) {
            val squareAvatar =
                try {
                    innerTubeClient.searchArtistsLightweight(canonicalName).firstOrNull {
                        it.id == artistId && !it.avatarUrl.isNullOrBlank()
                    }?.avatarUrl
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    transient = true
                    null
                }
            if (!squareAvatar.isNullOrBlank()) {
                return squareAvatar to transient
            }
        }
        return detail.avatarUrl?.takeIf { it.isNotBlank() } to transient
    }

    private data class VerifiedTrackArtist(val artistId: String, val trackArtistName: String)

    private suspend fun verifyArtistViaLocalTracksWithOutcome(
        artistName: String,
        localSongTitles: List<String>,
    ): Pair<VerifiedTrackArtist?, Boolean> {
        val candidateTitles =
            localSongTitles
                .asSequence()
                .map { LyricsSanitizer.cleanTitle(it, artistName).trim() }
                .filter { it.isNotBlank() }
                .distinctBy { SongMatcher.normalizeTitle(it) }
                .sortedByDescending { SongMatcher.normalizeTitle(it).length >= 3 }
                .take(MAX_VERIFICATION_TRACKS)
                .toList()

        var hadTransientError = false
        for (cleanedTitle in candidateTitles) {
            val normLocal = SongMatcher.normalizeTitle(cleanedTitle)
            if (normLocal.isEmpty()) continue
            val tracks =
                try {
                    innerTubeClient.searchSongsLightweight("$artistName $cleanedTitle")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    hadTransientError = true
                    emptyList()
                }
            val matched =
                tracks.firstOrNull { track ->
                    val tid = track.artistId
                    val normRemote = SongMatcher.normalizeTitle(track.title)
                    val titleMatches =
                        normRemote.isNotEmpty() &&
                            (normRemote == normLocal ||
                                (normLocal.length >= 4 &&
                                    normRemote.length >= 4 &&
                                    (normRemote.contains(normLocal) ||
                                        normLocal.contains(normRemote))))
                    titleMatches && !tid.isNullOrBlank() && tid.startsWith("UC")
                }
            if (matched != null && !matched.artistId.isNullOrBlank()) {
                return VerifiedTrackArtist(
                    artistId = matched.artistId,
                    trackArtistName = matched.artist,
                ) to hadTransientError
            }
        }
        return null to hadTransientError
    }

    companion object {
        private const val MAX_CONCURRENT_RESOLVES = 3
        private const val STRONG_ARTIST_SCORE_THRESHOLD = 85
        private const val MAX_VERIFICATION_TRACKS = 2
        private const val MIN_IMAGE_BYTES = 512
        private const val ROOM_AVATAR_INDEX_TTL_MS = 30_000L

        internal fun isStrongArtistNameMatch(
            candidateName: String,
            localArtistName: String,
        ): Boolean {
            if (ArtistCoverManager.normalizeKey(candidateName) ==
                ArtistCoverManager.normalizeKey(localArtistName)
            ) {
                return true
            }
            return FuzzySearchMatcher.scoreMatch(candidateName, localArtistName) >=
                STRONG_ARTIST_SCORE_THRESHOLD
        }

        internal fun selectBestStrongArtistCandidate(
            candidates: List<OnlineArtistSummary>,
            localArtistName: String,
        ): OnlineArtistSummary? {
            return candidates
                .filter {
                    !it.avatarUrl.isNullOrBlank() &&
                        isStrongArtistNameMatch(it.name, localArtistName)
                }
                .maxWithOrNull(
                    compareBy<OnlineArtistSummary>(
                        { FuzzySearchMatcher.scoreMatch(it.name, localArtistName) },
                        { InnerTubeParser.hasMonthlyAudienceMetric(it.subtitle) },
                        { InnerTubeParser.parseMetricCount(it.subtitle) ?: 0.0 },
                    )
                )
        }
    }
}
