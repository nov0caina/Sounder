package org.nov0caina.sounder.online.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.online.artist.ArtistCoverResolver
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.SongMatcher
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** Presentation and scroll snapshot preserved across navigation & view recreation for an artist. */
data class OnlineArtistUiState(
    val isTopSongsExpanded: Boolean = false,
    val isAlbumsGridMode: Boolean = false,
    val isAlbumsGridExpanded: Boolean = false,
    val isSinglesGridMode: Boolean = false,
    val isSinglesGridExpanded: Boolean = false,
    val isDescriptionExpanded: Boolean = false,
    val scrollY: Int = 0,
    val isAppBarCollapsed: Boolean = false,
)

/** Pure state holder for [OnlineArtistViewModel] presentation flags and scroll restoration. */
internal class OnlineArtistUiStateHolder {
    private var currentArtistKey: String? = null
    private val _uiState = MutableStateFlow(OnlineArtistUiState())
    val uiState: StateFlow<OnlineArtistUiState> = _uiState.asStateFlow()

    fun onArtistLoadStarted(artistKey: String) {
        val normalized = artistKey.trim()
        if (normalized.isEmpty()) return
        if (currentArtistKey != null && currentArtistKey != normalized) {
            _uiState.value = OnlineArtistUiState()
        }
        currentArtistKey = normalized
    }

    fun toggleTopSongsExpanded() {
        _uiState.value = _uiState.value.let { it.copy(isTopSongsExpanded = !it.isTopSongsExpanded) }
    }

    fun toggleAlbumsGridMode() {
        _uiState.value = _uiState.value.let {
            val nextGrid = !it.isAlbumsGridMode
            it.copy(
                isAlbumsGridMode = nextGrid,
                isAlbumsGridExpanded = if (nextGrid) it.isAlbumsGridExpanded else false,
            )
        }
    }

    fun toggleAlbumsGridExpanded() {
        _uiState.value =
            _uiState.value.let { it.copy(isAlbumsGridExpanded = !it.isAlbumsGridExpanded) }
    }

    fun toggleSinglesGridMode() {
        _uiState.value = _uiState.value.let {
            val nextGrid = !it.isSinglesGridMode
            it.copy(
                isSinglesGridMode = nextGrid,
                isSinglesGridExpanded = if (nextGrid) it.isSinglesGridExpanded else false,
            )
        }
    }

    fun toggleSinglesGridExpanded() {
        _uiState.value =
            _uiState.value.let { it.copy(isSinglesGridExpanded = !it.isSinglesGridExpanded) }
    }

    fun toggleDescriptionExpanded() {
        _uiState.value =
            _uiState.value.let { it.copy(isDescriptionExpanded = !it.isDescriptionExpanded) }
    }

    fun saveScrollState(scrollY: Int, isAppBarCollapsed: Boolean) {
        _uiState.value =
            _uiState.value.copy(
                scrollY = scrollY.coerceAtLeast(0),
                isAppBarCollapsed = isAppBarCollapsed,
            )
    }
}

@HiltViewModel
class OnlineArtistViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val artistCoverResolver: ArtistCoverResolver,
) : ViewModel() {

    private val uiStateHolder = OnlineArtistUiStateHolder()
    val uiState: StateFlow<OnlineArtistUiState> = uiStateHolder.uiState

    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()
    private val inFlightEnrichments = ConcurrentHashMap<String, CompletableDeferred<List<OnlineTrack>>>()

    private val _artistDetail = MutableStateFlow<OnlineArtistDetail?>(null)
    val artistDetail: StateFlow<OnlineArtistDetail?> = _artistDetail.asStateFlow()

    private val _currentArtistId = MutableStateFlow<String>("")

    @OptIn(ExperimentalCoroutinesApi::class)
    val isFavorite: StateFlow<Boolean> = _currentArtistId
        .flatMapLatest { id ->
            if (id.isBlank()) flowOf(false) else favoriteArtistDao.observeIsFavorite(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads
    val downloadStatuses: StateFlow<Map<String, DownloadStatus>> = downloadManager.downloadStatuses

    fun toggleTopSongsExpanded() = uiStateHolder.toggleTopSongsExpanded()

    fun toggleAlbumsGridMode() = uiStateHolder.toggleAlbumsGridMode()

    fun toggleAlbumsGridExpanded() = uiStateHolder.toggleAlbumsGridExpanded()

    fun toggleSinglesGridMode() = uiStateHolder.toggleSinglesGridMode()

    fun toggleSinglesGridExpanded() = uiStateHolder.toggleSinglesGridExpanded()

    fun toggleDescriptionExpanded() = uiStateHolder.toggleDescriptionExpanded()

    fun saveScrollState(scrollY: Int, isAppBarCollapsed: Boolean) =
        uiStateHolder.saveScrollState(scrollY, isAppBarCollapsed)

    fun loadArtist(browseId: String, artistName: String? = null) {
        uiStateHolder.onArtistLoadStarted(browseId.ifBlank { artistName.orEmpty() })
        if (browseId.isNotBlank()) {
            _currentArtistId.value = browseId
        }
        if (browseId.isNotBlank() && _artistDetail.value?.id == browseId) return

        if (!NetworkUtil.isConnected(context)) {
            val cached = if (browseId.isNotBlank()) repository.getCachedArtist(browseId) else null
            if (cached != null) {
                _artistDetail.value = cached
            }
            _isLoading.value = false
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val resolvedId = if (browseId.isBlank() && !artistName.isNullOrBlank()) {
                    val results = repository.queryCategorized(artistName)
                    val id = results.artists.firstOrNull()?.id ?: ""
                    if (id.isBlank()) {
                        withContext(Dispatchers.Main) {
                            context.showToast(R.string.err_artist_not_found_online)
                        }
                    }
                    id
                } else {
                    browseId
                }
                if (resolvedId.isNotBlank()) {
                    _currentArtistId.value = resolvedId
                    val overview = repository.browseArtistOverview(resolvedId)
                    if (_currentArtistId.value != resolvedId) return@launch
                    _artistDetail.value = overview
                    _isLoading.value = false

                    launch(Dispatchers.IO) {
                        try {
                            cacheOnlineArtistAvatar(overview, artistCoverResolver)
                        } catch (e: Exception) {
                            L.w(e, "Opportunistic artist cover cache failed for %s", overview.name)
                        }
                    }

                    // Phase 2: Merge full artist catalog & enrich top songs in the background
                    launch(Dispatchers.IO) {
                        try {
                            val full = repository.browseArtist(resolvedId, recordRecent = true)
                            val merged = withContext(Dispatchers.Main) {
                                if (_currentArtistId.value != resolvedId) return@withContext null
                                val current = _artistDetail.value?.takeIf { it.id == resolvedId } ?: overview
                                mergeArtistOverviewWithFull(current, full).also {
                                    _artistDetail.value = it
                                }
                            } ?: return@launch

                            try {
                                cacheOnlineArtistAvatar(merged, artistCoverResolver)
                            } catch (e: Exception) {
                                L.w(e, "Artist cover cache failed for %s", merged.name)
                            }

                            if (merged.topSongs.size < 20) {
                                val enriched = getEnrichedSongs(merged.topSongs, merged.name)
                                if (enriched.size > merged.topSongs.size) {
                                    withContext(Dispatchers.Main) {
                                        if (_currentArtistId.value == resolvedId) {
                                            val latest = _artistDetail.value ?: merged
                                            _artistDetail.value = latest.copy(topSongs = enriched)
                                        }
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            L.w(e, "Background full artist browse failed for %s", resolvedId)
                        }
                    }
                }
            } catch (e: Exception) {
                L.e(e, "Failed to load artist detail for %s", browseId)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun toggleFavorite(onResult: ((Boolean) -> Unit)? = null) {
        val detail = _artistDetail.value ?: return
        if (detail.id.isBlank()) return
        viewModelScope.launch {
            val isNowFav = performToggleFavorite(detail, favoriteArtistDao)
            withContext(Dispatchers.Main) { onResult?.invoke(isNowFav) }
        }
    }

    companion object {
        fun isArtistMatch(trackArtist: String, profileArtist: String): Boolean {
            val normTrack = SongMatcher.normalizeArtist(trackArtist)
            val normProfile = SongMatcher.normalizeArtist(profileArtist)
            if (normTrack.isEmpty() || normProfile.isEmpty()) return false
            return normTrack == normProfile ||
                normTrack.startsWith(normProfile) ||
                normTrack.contains(normProfile)
        }

        fun isDuplicateTrack(combined: List<OnlineTrack>, candidate: OnlineTrack): Boolean {
            if (combined.any { it.id == candidate.id }) return true
            val candidateTitle = SongMatcher.normalizeTitle(candidate.title)
            if (candidateTitle.isEmpty()) return false
            return combined.any { SongMatcher.normalizeTitle(it.title) == candidateTitle }
        }

        suspend fun cacheOnlineArtistAvatar(
            detail: OnlineArtistDetail,
            resolver: ArtistCoverResolver,
        ) {
            if (detail.name.isBlank() || detail.avatarUrl.isNullOrBlank()) return
            resolver.cacheFromKnownArtist(
                artistName = detail.name,
                artistId = detail.id,
                avatarUrl = detail.avatarUrl,
            )
        }

        suspend fun performToggleFavorite(
            detail: OnlineArtistDetail,
            favoriteArtistDao: FavoriteArtistDao,
            timestamp: Long = System.currentTimeMillis()
        ): Boolean {
            if (detail.id.isBlank()) return false
            val currentlyFav = favoriteArtistDao.isFavorite(detail.id)
            return if (currentlyFav) {
                favoriteArtistDao.deleteById(detail.id)
                false
            } else {
                val entity = FavoriteArtistEntity(
                    id = detail.id,
                    name = detail.name,
                    avatarUrl = detail.avatarUrl,
                    subtitle = detail.subscribers ?: detail.description?.take(80),
                    addedAt = timestamp
                )
                favoriteArtistDao.insertOrUpdate(entity)
                true
            }
        }

        internal fun resolveShuffleMode(shuffle: Boolean): ShuffleMode =
            if (shuffle) ShuffleMode.ON else ShuffleMode.OFF

        internal fun resolvePlayTopSongsPlan(
            tracks: List<OnlineTrack>,
            shuffle: Boolean,
            random: kotlin.random.Random = kotlin.random.Random.Default,
        ): Pair<OnlineTrack, ShuffleMode>? {
            if (tracks.isEmpty()) return null
            val starter = if (shuffle) tracks.random(random) else tracks.first()
            return starter to resolveShuffleMode(shuffle)
        }

        internal fun mergeArtistOverviewWithFull(
            overview: OnlineArtistDetail,
            full: OnlineArtistDetail,
        ): OnlineArtistDetail =
            OnlineArtistDetail(
                id = full.id.ifBlank { overview.id },
                name = full.name.ifBlank { overview.name },
                avatarUrl = full.avatarUrl ?: overview.avatarUrl,
                description = full.description?.takeIf { it.isNotBlank() } ?: overview.description,
                subscribers = full.subscribers?.takeIf { it.isNotBlank() } ?: overview.subscribers,
                topSongs = if (overview.topSongs.size > full.topSongs.size) overview.topSongs else full.topSongs,
                albums = if (full.albums.isNotEmpty()) full.albums else overview.albums,
                singles = if (full.singles.isNotEmpty()) full.singles else overview.singles,
                relatedArtists = if (full.relatedArtists.isNotEmpty()) full.relatedArtists else overview.relatedArtists,
            )
    }

    private fun toSong(track: OnlineTrack, streamUrl: String? = null): Song {
        val localFile = downloadManager.getDownloadedFile(track)
        if (localFile != null && localFile.exists()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.fromFile(localFile))
        }
        val localSong = downloadManager.findSongInLibrary(track)
        if (localSong != null) {
            return localSong
        }
        if (streamingCacheManager.isTrackFullyCached(track.id)) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse("sounder://stream/${track.id}"))
        }
        val targetUri = when {
            !streamUrl.isNullOrBlank() -> Uri.parse(streamUrl)
            !track.streamUrl.isNullOrBlank() -> Uri.parse(track.streamUrl)
            else -> Uri.parse("https://music.youtube.com/watch?v=${track.id}")
        }
        val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
        return OnlineSong(track.copy(durationMs = resolvedDuration), targetUri)
    }

    internal suspend fun getEnrichedSongs(baseTracks: List<OnlineTrack>, artistName: String): List<OnlineTrack> {
        if (baseTracks.size >= 20) return baseTracks
        val key = artistName.trim().lowercase()
        while (true) {
            currentCoroutineContext().ensureActive()
            inFlightEnrichments[key]?.let { existing ->
                if (existing.isCancelled) {
                    inFlightEnrichments.remove(key, existing)
                } else {
                    try {
                        return existing.await()
                    } catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (existing.isCancelled) {
                            inFlightEnrichments.remove(key, existing)
                        }
                    }
                }
                continue
            }
            val created = CompletableDeferred<List<OnlineTrack>>()
            val racer = inFlightEnrichments.putIfAbsent(key, created)
            if (racer != null) {
                if (racer.isCancelled) {
                    inFlightEnrichments.remove(key, racer)
                    continue
                }
                try {
                    return racer.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (racer.isCancelled) {
                        inFlightEnrichments.remove(key, racer)
                    }
                    continue
                }
            }
            return try {
                val computed = computeEnrichedSongs(baseTracks, artistName)
                inFlightEnrichments.remove(key, created)
                created.complete(computed)
                computed
            } catch (e: CancellationException) {
                inFlightEnrichments.remove(key, created)
                created.cancel(e)
                throw e
            } catch (e: Throwable) {
                inFlightEnrichments.remove(key, created)
                created.completeExceptionally(e)
                throw e
            } finally {
                inFlightEnrichments.remove(key, created)
            }
        }
    }

    private suspend fun computeEnrichedSongs(
        baseTracks: List<OnlineTrack>,
        artistName: String,
    ): List<OnlineTrack> {
        return withContext(Dispatchers.IO) {
            val combined = baseTracks.toMutableList()

            // 1. Discography-first priority: official albums and singles
            val detail = _artistDetail.value
            val albumList = (detail?.albums.orEmpty() + detail?.singles.orEmpty())
            for (alb in albumList) {
                if (combined.size >= 20) break
                try {
                    val albumDetail = repository.browseAlbum(alb.id)
                    for (t in albumDetail.tracks) {
                        val resolvedArtist = t.artist.ifBlank { artistName }
                        if (isArtistMatch(resolvedArtist, artistName) && !isDuplicateTrack(combined, t)) {
                            combined.add(t)
                            if (combined.size >= 25) break
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Could not fetch tracks from album ${alb.id}")
                }
            }

            // 2. Song-only search fallback ("$artistName songs")
            if (combined.size < 20) {
                try {
                    val tracks = repository.querySongs("$artistName songs")
                    for (t in tracks) {
                        if (isArtistMatch(t.artist, artistName) && !isDuplicateTrack(combined, t)) {
                            combined.add(t)
                            if (combined.size >= 25) break
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Search for $artistName songs failed")
                }
            }

            // 3. Direct song-only search fallback ("$artistName")
            if (combined.size < 20) {
                try {
                    val tracks = repository.querySongs(artistName)
                    for (t in tracks) {
                        if (isArtistMatch(t.artist, artistName) && !isDuplicateTrack(combined, t)) {
                            combined.add(t)
                            if (combined.size >= 25) break
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Direct search for $artistName failed")
                }
            }

            combined
        }
    }

    fun playTrack(
        track: OnlineTrack,
        playbackModel: PlaybackViewModel,
        shuffle: Boolean = false,
    ) {
        if (_loadingTrackId.value == track.id) return
        playbackJobCoordinator.cancelBackgroundWork()
        viewModelScope.launch {
            _loadingTrackId.value = track.id
            try {
                val localFile = downloadManager.getDownloadedFile(track)
                val targetSong: Song = if (localFile != null && localFile.exists()) {
                    val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
                    OnlineSong(track.copy(durationMs = resolvedDuration), Uri.fromFile(localFile))
                } else {
                    val localSong = downloadManager.findSongInLibrary(track)
                    if (localSong != null) {
                        localSong
                    } else if (streamingCacheManager.isTrackFullyCached(track.id)) {
                        val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
                        OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse("sounder://stream/${track.id}"))
                    } else {
                        val streamInfo = repository.resolveStreamInfo(track.id, title = track.title, artist = track.artist)
                        if (streamInfo != null && streamInfo.url.isNotBlank()) {
                            val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
                            OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
                        } else {
                            toSong(track)
                        }
                    }
                }

                val currentTracks = _artistDetail.value?.topSongs ?: listOf(track)
                val artistName = _artistDetail.value?.name ?: track.artist
                val queue = currentTracks.map { t ->
                    if (t.id == track.id) targetSong else toSong(t)
                }
                val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) queue else listOf(targetSong) + queue
                playbackModel.play(targetSong, finalQueue, resolveShuffleMode(shuffle))
                val targetUid = targetSong.uid.toString()

                playbackJobCoordinator.scheduleTrackPrefetch(
                    scope = viewModelScope,
                    tracks = currentTracks,
                    currentTrackId = track.id,
                    downloadManager = downloadManager,
                    streamingCacheManager = streamingCacheManager,
                    repository = repository,
                )

                if (currentTracks.size < 20) {
                    val existingIds = currentTracks.map { it.id }.toHashSet().apply { add(track.id) }
                    playbackJobCoordinator.launchQueueEnrichment(viewModelScope) {
                        val enriched = getEnrichedSongs(currentTracks, artistName)
                        _artistDetail.value?.let { d ->
                            _artistDetail.value = d.copy(topSongs = enriched)
                        }
                        val extraTracks = enriched.filter { it.id !in existingIds }
                        if (extraTracks.isEmpty()) return@launchQueueEnrichment
                        if (isSameActiveTrack(playbackModel.song.value, track.id, targetUid)) {
                            playbackModel.addToQueue(extraTracks.map { toSong(it) })
                            if (selectUpcomingTracksForPrefetch(currentTracks, track.id).isEmpty()) {
                                playbackJobCoordinator.scheduleTrackPrefetch(
                                    scope = viewModelScope,
                                    tracks = extraTracks,
                                    currentTrackId = null,
                                    downloadManager = downloadManager,
                                    streamingCacheManager = streamingCacheManager,
                                    repository = repository,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.e(e, "Failed to play track %s", track.title)
            } finally {
                if (_loadingTrackId.value == track.id) {
                    _loadingTrackId.value = null
                }
            }
        }
    }

    fun enqueueTrack(
        track: OnlineTrack,
        playbackModel: PlaybackViewModel,
        onEnqueued: (() -> Unit)? = null,
    ) {
        viewModelScope.launch {
            try {
                val localFile = downloadManager.getDownloadedFile(track)
                if (localFile != null && localFile.exists()) {
                    val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
                    val onlineSong = OnlineSong(track.copy(durationMs = resolvedDuration), Uri.fromFile(localFile))
                    playbackModel.addToQueue(onlineSong)
                    onEnqueued?.invoke()
                    return@launch
                }
                val localSong = downloadManager.findSongInLibrary(track)
                if (localSong != null) {
                    playbackModel.addToQueue(localSong)
                    onEnqueued?.invoke()
                    return@launch
                }
                val streamInfo = repository.resolveStreamInfo(track.id, title = track.title, artist = track.artist)
                if (streamInfo != null && streamInfo.url.isNotBlank()) {
                    val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
                    val onlineSong = OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
                    playbackModel.addToQueue(onlineSong)
                    onEnqueued?.invoke()
                } else {
                    L.w("Failed to resolve stream for track %s", track.id)
                }
            } catch (e: Exception) {
                L.e(e, "Error queueing online track %s", track.title)
            }
        }
    }

    /**
     * Plays artist popular songs immediately (ordered from Track 1, or shuffled when requested),
     * enqueuing at least 20 songs and applying the corresponding [ShuffleMode].
     */
    fun playTopSongs(playbackModel: PlaybackViewModel, shuffle: Boolean = false) {
        val tracks = _artistDetail.value?.topSongs ?: return
        val (starter, _) = resolvePlayTopSongsPlan(tracks, shuffle) ?: return
        playTrack(starter, playbackModel, shuffle = shuffle)
    }

    fun downloadTrack(track: OnlineTrack) {
        downloadManager.enqueue(track)
    }

    fun isDownloaded(track: OnlineTrack): Boolean = downloadManager.isDownloaded(track)

    fun isDownloaded(trackId: String): Boolean = downloadManager.isDownloaded(trackId)

    fun isEnqueuedOrDownloading(track: OnlineTrack): Boolean = downloadManager.isEnqueuedOrDownloading(track)

    fun isEnqueuedOrDownloading(trackId: String): Boolean = downloadManager.isEnqueuedOrDownloading(trackId)
}
