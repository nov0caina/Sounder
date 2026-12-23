package org.nov0caina.sounder.online.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.online.repository.SavedAlbumRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** Presentation and scroll snapshot preserved across back navigation for an online album. */
data class OnlineAlbumUiState(
    val scrollY: Int = 0,
    val isAppBarCollapsed: Boolean = false,
)

/** Pure state holder for [OnlineAlbumViewModel] scroll & header collapse restoration. */
internal class OnlineAlbumUiStateHolder {
    private var currentAlbumKey: String? = null
    private val _uiState = MutableStateFlow(OnlineAlbumUiState())
    val uiState: StateFlow<OnlineAlbumUiState> = _uiState.asStateFlow()

    fun onAlbumLoadStarted(albumKey: String) {
        val normalized = albumKey.trim()
        if (normalized.isEmpty()) return
        if (currentAlbumKey != null && currentAlbumKey != normalized) {
            _uiState.value = OnlineAlbumUiState()
        }
        currentAlbumKey = normalized
    }

    fun saveScrollState(scrollY: Int, isAppBarCollapsed: Boolean) {
        _uiState.value =
            OnlineAlbumUiState(
                scrollY = scrollY.coerceAtLeast(0),
                isAppBarCollapsed = isAppBarCollapsed,
            )
    }
}

/** Coordinates mutually-safe loading states for album-level and track-level playback actions. */
internal class OnlineAlbumPlayLoadingController {
    private val _isAlbumPlayLoading = MutableStateFlow(false)
    val isAlbumPlayLoading: StateFlow<Boolean> = _isAlbumPlayLoading.asStateFlow()

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    suspend fun runAlbumPlay(trackId: String, block: suspend () -> Unit): Boolean {
        if (_isAlbumPlayLoading.value) return false
        _isAlbumPlayLoading.value = true
        return try {
            runTrackPlay(trackId, block)
            true
        } finally {
            _isAlbumPlayLoading.value = false
        }
    }

    suspend fun runTrackPlay(trackId: String, block: suspend () -> Unit) {
        _loadingTrackId.value = trackId
        try {
            block()
        } finally {
            if (_loadingTrackId.value == trackId) {
                _loadingTrackId.value = null
            }
        }
    }
}

@HiltViewModel
class OnlineAlbumViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    private val savedAlbumRepository: SavedAlbumRepository,
) : ViewModel() {

    private val uiStateHolder = OnlineAlbumUiStateHolder()
    val uiState: StateFlow<OnlineAlbumUiState> = uiStateHolder.uiState

    private val playLoadingController = OnlineAlbumPlayLoadingController()
    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()

    private val _albumDetail = MutableStateFlow<OnlineAlbumDetail?>(null)
    val albumDetail: StateFlow<OnlineAlbumDetail?> = _albumDetail.asStateFlow()

    private val _moreAlbums = MutableStateFlow<List<OnlineAlbumSummary>>(emptyList())
    val moreAlbums: StateFlow<List<OnlineAlbumSummary>> = _moreAlbums.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    val isAlbumPlayLoading: StateFlow<Boolean> = playLoadingController.isAlbumPlayLoading

    val loadingTrackId: StateFlow<String?> = playLoadingController.loadingTrackId

    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads
    val downloadStatuses: StateFlow<Map<String, DownloadStatus>> = downloadManager.downloadStatuses

    @OptIn(ExperimentalCoroutinesApi::class)
    val isSavedInLibrary: StateFlow<Boolean> = _albumDetail
        .flatMapLatest { detail ->
            val id = detail?.id?.takeIf { it.isNotBlank() }
            if (id == null) flowOf(false) else savedAlbumRepository.observeIsSaved(id)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun toggleSaveToLibrary(onResult: (Boolean) -> Unit = {}) {
        val detail = _albumDetail.value ?: return
        if (detail.id.isBlank()) return
        viewModelScope.launch {
            val isNowSaved = if (savedAlbumRepository.isSaved(detail.id)) {
                savedAlbumRepository.removeSavedAlbum(detail.id)
                false
            } else {
                savedAlbumRepository.saveAlbum(detail)
                true
            }
            withContext(Dispatchers.Main) {
                onResult(isNowSaved)
            }
        }
    }

    fun saveScrollState(scrollY: Int, isAppBarCollapsed: Boolean) =
        uiStateHolder.saveScrollState(scrollY, isAppBarCollapsed)

    fun loadAlbum(
        browseId: String,
        albumTitle: String? = null,
        artistName: String? = null,
        artistId: String? = null,
        fallbackTrackTitle: String? = null,
    ) {
        val albumKey = browseId.ifBlank { "${albumTitle.orEmpty().trim()}|${artistName.orEmpty().trim()}" }
        uiStateHolder.onAlbumLoadStarted(albumKey)
        if (browseId.isNotBlank() && _albumDetail.value?.id == browseId) return

        val fallbackArtistId = artistId?.takeIf { it.isNotBlank() }
        if (!NetworkUtil.isConnected(context)) {
            viewModelScope.launch {
                _isLoading.value = true
                try {
                    val offlineDetail =
                        resolveOfflineAlbumDetail(browseId, savedAlbumRepository, repository)
                            ?: if (browseId.isNotBlank()) savedAlbumRepository.findSavedAlbumDetail(browseId) else null
                    if (offlineDetail != null) {
                        _albumDetail.value =
                            if (offlineDetail.artistId.isNullOrBlank() && fallbackArtistId != null) {
                                offlineDetail.copy(artistId = fallbackArtistId)
                            } else {
                                offlineDetail
                            }
                    }
                } catch (e: Exception) {
                    L.w(e, "Failed offline album lookup for %s", browseId)
                } finally {
                    _isLoading.value = false
                }
            }
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val resolvedDetail = resolveOnlineAlbumDetail(
                    repository = repository,
                    browseId = browseId,
                    albumTitle = albumTitle,
                    artistName = artistName,
                    fallbackTrackTitle = fallbackTrackTitle,
                )
                if (resolvedDetail != null) {
                    val hydratedDetail =
                        if (resolvedDetail.artistId.isNullOrBlank() && fallbackArtistId != null) {
                            resolvedDetail.copy(artistId = fallbackArtistId)
                        } else {
                            resolvedDetail
                        }
                    _albumDetail.value = hydratedDetail
                    viewModelScope.launch {
                        savedAlbumRepository.refreshIfSaved(hydratedDetail)
                    }
                    fetchMoreAlbums(hydratedDetail)
                }
            } catch (e: Exception) {
                L.e(e, "Failed to load album detail for %s", browseId)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun fetchMoreAlbums(detail: OnlineAlbumDetail) {
        val directArtistId = detail.artistId?.takeIf { it.isNotBlank() }
        val artist = detail.artist.trim()
        if (directArtistId == null && (artist.isBlank() || artist.equals("Unknown Artist", ignoreCase = true))) {
            return
        }
        viewModelScope.launch {
            try {
                val artistId = directArtistId
                    ?: repository.queryCategorized(artist).artists.firstOrNull()?.id
                if (!artistId.isNullOrBlank()) {
                    val artistDetail = repository.browseArtistOverview(artistId)
                    val filtered = (artistDetail.albums + artistDetail.singles)
                        .filter {
                            it.id != detail.id && !it.title.equals(detail.title, ignoreCase = true)
                        }
                        .map { album ->
                            album.copy(
                                artistName = album.artistName?.takeIf { it.isNotBlank() } ?: artistDetail.name.takeIf { it.isNotBlank() },
                                artistId = album.artistId?.takeIf { it.isNotBlank() } ?: artistDetail.id.takeIf { it.isNotBlank() },
                            )
                        }
                    _moreAlbums.value = filtered
                }
            } catch (e: Exception) {
                L.w(e, "Could not load more albums for %s", artist)
            }
        }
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

    fun playTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            playLoadingController.runTrackPlay(track.id) {
                resolveAndPlayTrack(track, playbackModel)
            }
        }
    }

    private suspend fun resolveAndPlayTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        playbackJobCoordinator.cancelBackgroundWork()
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
                        val resolvedDuration = resolvePlayableTrackDurationMs(track, streamInfo)
                        OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
                    } else {
                        toSong(track)
                    }
                }
            }

            val allTracks = _albumDetail.value?.tracks ?: listOf(track)
            val queue = allTracks.map { t ->
                if (t.id == track.id) targetSong else toSong(t)
            }
            val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) queue else listOf(targetSong) + queue
            playbackModel.play(targetSong, finalQueue)

            playbackJobCoordinator.scheduleTrackPrefetch(
                scope = viewModelScope,
                tracks = allTracks,
                currentTrackId = track.id,
                downloadManager = downloadManager,
                streamingCacheManager = streamingCacheManager,
                repository = repository,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.e(e, "Failed to play track %s", track.title)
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
                    val resolvedDuration = resolvePlayableTrackDurationMs(track, streamInfo)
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
     * Plays the entire album starting with Track 1 immediately, enqueuing all tracks.
     */
    fun playAlbum(playbackModel: PlaybackViewModel) {
        if (playLoadingController.isAlbumPlayLoading.value) return
        val firstTrack = _albumDetail.value?.tracks?.firstOrNull() ?: return
        viewModelScope.launch {
            playLoadingController.runAlbumPlay(firstTrack.id) {
                resolveAndPlayTrack(firstTrack, playbackModel)
            }
        }
    }

    fun downloadAlbum(allowMeteredNetwork: Boolean = false) {
        val detail = _albumDetail.value ?: return
        downloadManager.enqueueAlbum(detail, allowMeteredNetwork)
    }

    fun downloadTrack(track: OnlineTrack) {
        downloadManager.enqueue(track)
    }

    fun isDownloaded(track: OnlineTrack): Boolean = downloadManager.isDownloaded(track)

    fun isDownloaded(trackId: String): Boolean = downloadManager.isDownloaded(trackId)

    fun isEnqueuedOrDownloading(track: OnlineTrack): Boolean = downloadManager.isEnqueuedOrDownloading(track)

    fun isEnqueuedOrDownloading(trackId: String): Boolean = downloadManager.isEnqueuedOrDownloading(trackId)

    fun getAlbumDownloadStatus(): AlbumDownloadStatus {
        val detail = _albumDetail.value ?: return AlbumDownloadStatus.AVAILABLE
        val tracks = detail.tracks
        if (tracks.isEmpty()) return AlbumDownloadStatus.AVAILABLE

        val allDownloaded = tracks.all { isDownloaded(it) }
        if (allDownloaded) return AlbumDownloadStatus.COMPLETED

        val anyDownloading = tracks.any { isEnqueuedOrDownloading(it) }
        if (anyDownloading) return AlbumDownloadStatus.DOWNLOADING

        return AlbumDownloadStatus.AVAILABLE
    }

    fun getUndownloadedTracksCount(): Int {
        val detail = _albumDetail.value ?: return 0
        return detail.tracks.count { !isDownloaded(it) }
    }
}

enum class AlbumDownloadStatus {
    AVAILABLE,
    DOWNLOADING,
    COMPLETED
}

private val TITLE_SEPARATORS = setOf("&", ",", "+", "feat.", "feat", "ft.", "ft", "with", "vs.")

/** Chooses playable duration, preferring healed ATV [StreamInfo] duration when video ID changed. */
internal fun resolvePlayableTrackDurationMs(track: OnlineTrack, streamInfo: StreamInfo): Long =
    when {
        streamInfo.resolvedVideoId != null &&
            streamInfo.resolvedVideoId != track.id &&
            streamInfo.durationMs > 0L -> streamInfo.durationMs
        track.durationMs > 0L -> track.durationMs
        else -> streamInfo.durationMs
    }

/** Selects the canonical studio album track for a song title to avoid homonymous remix singles. */
internal fun findBestCanonicalAlbumTrack(
    tracks: List<OnlineTrack>,
    cleanTrackTitle: String,
    cleanArtistName: String?,
): OnlineTrack? {
    val normTrackTitle = SongMatcher.normalizeTitle(cleanTrackTitle)
    val cleanArtist = cleanArtistName?.trim().orEmpty()
    val targetIsLive = InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(cleanTrackTitle)
    val targetIsRemix = InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(cleanTrackTitle)

    return tracks
        .filter { cand ->
            !cand.albumId.isNullOrBlank() &&
                if (cleanArtist.isNotBlank()) {
                    SongMatcher.matches(cand.title, cand.artist, cleanTrackTitle, cleanArtist)
                } else {
                    normTrackTitle.isNotEmpty() && SongMatcher.normalizeTitle(cand.title) == normTrackTitle
                }
        }
        .maxByOrNull { cand ->
            var score = 0
            if (!cand.album.isNullOrBlank() && SongMatcher.normalizeTitle(cand.album) != normTrackTitle) {
                score += 15
            }
            val candIsLive = InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(cand.title) ||
                (!cand.album.isNullOrBlank() && InnerTubeParser.LIVE_TITLE_REGEX.containsMatchIn(cand.album))
            val candIsRemix = InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(cand.title) ||
                (!cand.album.isNullOrBlank() && InnerTubeParser.REMIX_TITLE_REGEX.containsMatchIn(cand.album))
            if (!targetIsLive && candIsLive) score -= 40
            if (!targetIsRemix && candIsRemix) score -= 40
            if (cand.isExplicit) score += 10
            if (InnerTubeParser.CLEAN_TITLE_REGEX.containsMatchIn(cand.title)) score -= 10
            score
        }
}

/** Selects the best matching release from an artist's catalog, preferring exact studio album matches. */
internal fun findBestAlbumMatch(
    albums: List<OnlineAlbumSummary>,
    singles: List<OnlineAlbumSummary>,
    cleanAlbumTitle: String
): OnlineAlbumSummary? {
    return albums.firstOrNull { it.title.equals(cleanAlbumTitle, ignoreCase = true) }
        ?: singles.firstOrNull { it.title.equals(cleanAlbumTitle, ignoreCase = true) }
        ?: albums.firstOrNull {
            it.title.contains(cleanAlbumTitle, ignoreCase = true) ||
                cleanAlbumTitle.contains(it.title, ignoreCase = true)
        }
        ?: singles.firstOrNull {
            it.title.contains(cleanAlbumTitle, ignoreCase = true) ||
                cleanAlbumTitle.contains(it.title, ignoreCase = true)
        }
}

/** Selects the best search fallback track, prioritizing tracks with a matching album and browseable albumId. */
internal fun findBestFallbackTrack(
    tracks: List<OnlineTrack>,
    cleanAlbumTitle: String
): OnlineTrack? {
    return tracks.firstOrNull {
        !it.albumId.isNullOrBlank() && it.album?.equals(cleanAlbumTitle, ignoreCase = true) == true
    } ?: tracks.firstOrNull { track ->
        !track.albumId.isNullOrBlank() && track.album != null &&
            (track.album.contains(cleanAlbumTitle, ignoreCase = true) ||
                cleanAlbumTitle.contains(track.album, ignoreCase = true))
    } ?: tracks.firstOrNull {
        !it.albumId.isNullOrBlank() &&
            (it.title.equals(cleanAlbumTitle, ignoreCase = true) ||
                it.title.contains(cleanAlbumTitle, ignoreCase = true))
    } ?: tracks.firstOrNull {
        it.album?.equals(cleanAlbumTitle, ignoreCase = true) == true
    } ?: tracks.firstOrNull { track ->
        track.title.contains(cleanAlbumTitle, ignoreCase = true) ||
            cleanAlbumTitle.contains(track.title, ignoreCase = true) ||
            (track.album != null && (track.album.contains(cleanAlbumTitle, ignoreCase = true) ||
                cleanAlbumTitle.contains(track.album, ignoreCase = true)))
    } ?: tracks.firstOrNull()
}

/** Resolves a cached or saved [OnlineAlbumDetail] instantaneously when the device is offline. */
internal fun resolveOfflineAlbumDetail(
    browseId: String,
    savedAlbumRepository: SavedAlbumRepository,
    repository: OnlineMusicRepository,
): OnlineAlbumDetail? {
    if (browseId.isBlank()) return null
    return savedAlbumRepository.getSavedAlbumDetail(browseId)
        ?: repository.getCachedAlbum(browseId)
}

/** Resolves an [OnlineAlbumDetail] by browseId, canonical song lookup, or artist/title fallback. */
internal suspend fun resolveOnlineAlbumDetail(
    repository: OnlineMusicRepository,
    browseId: String,
    albumTitle: String? = null,
    artistName: String? = null,
    fallbackTrackTitle: String? = null,
): OnlineAlbumDetail? {
    var resolvedDetail: OnlineAlbumDetail? = null

    if (browseId.isNotBlank()) {
        try {
            resolvedDetail = repository.browseAlbum(browseId)
        } catch (e: Exception) {
            L.w(e, "Could not load album directly with browseId: %s", browseId)
        }
    }

    val cleanAlbumTitle = albumTitle?.trim()?.takeIf {
        it.isNotBlank() && it !in TITLE_SEPARATORS && it.lowercase() !in TITLE_SEPARATORS
    }
    val cleanArtistName = artistName?.trim()?.takeIf { it.isNotBlank() }
    val cleanFallbackTrackTitle = fallbackTrackTitle?.trim()?.takeIf {
        it.isNotBlank() && it !in TITLE_SEPARATORS && it.lowercase() !in TITLE_SEPARATORS
    }

    if (resolvedDetail == null && !cleanFallbackTrackTitle.isNullOrBlank()) {
        val trackQuery = if (!cleanArtistName.isNullOrBlank()) {
            "$cleanFallbackTrackTitle $cleanArtistName"
        } else {
            cleanFallbackTrackTitle
        }
        try {
            val songTracks = repository.querySongs(trackQuery)
            val canonicalTrack = findBestCanonicalAlbumTrack(songTracks, cleanFallbackTrackTitle, cleanArtistName)
            val canonicalAlbumId = canonicalTrack?.albumId
            if (!canonicalAlbumId.isNullOrBlank()) {
                resolvedDetail = repository.browseAlbum(canonicalAlbumId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.w(e, "Could not resolve canonical album via song search for %s", cleanFallbackTrackTitle)
        }
    }

    if (resolvedDetail == null && !cleanAlbumTitle.isNullOrBlank()) {
        var foundBrowseId = ""
        if (!cleanArtistName.isNullOrBlank()) {
            try {
                val artistSearch = repository.queryCategorized(cleanArtistName)
                val artistId = (artistSearch.artists.firstOrNull {
                    it.name.equals(cleanArtistName, ignoreCase = true)
                } ?: artistSearch.artists.firstOrNull())?.id
                if (!artistId.isNullOrBlank()) {
                    val artistDetail = repository.browseArtistOverview(artistId)
                    foundBrowseId = findBestAlbumMatch(
                        artistDetail.albums,
                        artistDetail.singles,
                        cleanAlbumTitle
                    )?.id ?: ""
                }
            } catch (e: Exception) {
                L.w(e, "Could not resolve album browseId via artist catalog")
            }
        }

        if (foundBrowseId.isNotBlank()) {
            try {
                resolvedDetail = repository.browseAlbum(foundBrowseId)
            } catch (e: Exception) {
                L.w(e, "Could not load resolved album: %s", foundBrowseId)
            }
        }
    }

    if (resolvedDetail == null && !cleanAlbumTitle.isNullOrBlank()) {
        val query = if (!cleanArtistName.isNullOrBlank()) "$cleanAlbumTitle $cleanArtistName" else cleanAlbumTitle
        try {
            val searchResult = repository.queryCategorized(query)
            val matchingTrack = findBestFallbackTrack(searchResult.tracks, cleanAlbumTitle)

            if (matchingTrack != null) {
                if (!matchingTrack.albumId.isNullOrBlank()) {
                    try {
                        resolvedDetail = repository.browseAlbum(matchingTrack.albumId)
                    } catch (e: Exception) {
                        L.w(e, "Could not load track albumId %s", matchingTrack.albumId)
                    }
                }

                if (resolvedDetail == null) {
                    val synthesizedTitle = matchingTrack.album?.takeIf {
                        it.isNotBlank() && it !in TITLE_SEPARATORS && it.lowercase() !in TITLE_SEPARATORS
                    } ?: matchingTrack.title
                    resolvedDetail = OnlineAlbumDetail(
                        id = matchingTrack.albumId ?: matchingTrack.id,
                        title = synthesizedTitle,
                        artist = matchingTrack.artist.ifBlank { cleanArtistName ?: "Unknown Artist" },
                        year = matchingTrack.year?.toString(),
                        coverUrl = matchingTrack.artworkUrl,
                        tracks = listOf(matchingTrack)
                    )
                }
            }
        } catch (e: Exception) {
            L.w(e, "Could not search fallback for album %s", cleanAlbumTitle)
        }
    }

    return resolvedDetail
}
