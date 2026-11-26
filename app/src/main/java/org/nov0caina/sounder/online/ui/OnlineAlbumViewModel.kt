package org.nov0caina.sounder.online.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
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

@HiltViewModel
class OnlineAlbumViewModel @Inject constructor(
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager
) : ViewModel() {

    private val uiStateHolder = OnlineAlbumUiStateHolder()
    val uiState: StateFlow<OnlineAlbumUiState> = uiStateHolder.uiState

    private val _albumDetail = MutableStateFlow<OnlineAlbumDetail?>(null)
    val albumDetail: StateFlow<OnlineAlbumDetail?> = _albumDetail.asStateFlow()

    private val _moreAlbums = MutableStateFlow<List<OnlineAlbumSummary>>(emptyList())
    val moreAlbums: StateFlow<List<OnlineAlbumSummary>> = _moreAlbums.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads

    fun saveScrollState(scrollY: Int, isAppBarCollapsed: Boolean) =
        uiStateHolder.saveScrollState(scrollY, isAppBarCollapsed)

    fun loadAlbum(
        browseId: String,
        albumTitle: String? = null,
        artistName: String? = null,
        artistId: String? = null,
    ) {
        val albumKey = browseId.ifBlank { "${albumTitle.orEmpty().trim()}|${artistName.orEmpty().trim()}" }
        uiStateHolder.onAlbumLoadStarted(albumKey)
        if (browseId.isNotBlank() && _albumDetail.value?.id == browseId) return

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val resolvedDetail = resolveOnlineAlbumDetail(repository, browseId, albumTitle, artistName)
                if (resolvedDetail != null) {
                    val fallbackArtistId = artistId?.takeIf { it.isNotBlank() }
                    val hydratedDetail =
                        if (resolvedDetail.artistId.isNullOrBlank() && fallbackArtistId != null) {
                            resolvedDetail.copy(artistId = fallbackArtistId)
                        } else {
                            resolvedDetail
                        }
                    _albumDetail.value = hydratedDetail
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
                    val artistDetail = repository.browseArtist(artistId)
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

                val allTracks = _albumDetail.value?.tracks ?: listOf(track)
                val queue = allTracks.map { t ->
                    if (t.id == track.id) targetSong else toSong(t)
                }
                val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) queue else listOf(targetSong) + queue
                playbackModel.play(targetSong, finalQueue)

                // Silent background prefetching for the other album tracks so ExoPlayer plays them instantly
                launch(Dispatchers.IO) {
                    allTracks.filter { it.id != track.id }.forEach { t ->
                        try {
                            if (downloadManager.getDownloadedFile(t)?.exists() != true && downloadManager.findSongInLibrary(t) == null) {
                                repository.resolveStreamInfo(t.id, title = t.title, artist = t.artist)
                            }
                        } catch (e: Exception) {
                            L.w(e, "Prefetch failed for album track %s", t.title)
                        }
                    }
                }
            } catch (e: Exception) {
                L.e(e, "Failed to play track %s", track.title)
            } finally {
                _loadingTrackId.value = null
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
     * Plays the entire album starting with Track 1 immediately, enqueuing all tracks.
     */
    fun playAlbum(playbackModel: PlaybackViewModel) {
        val tracks = _albumDetail.value?.tracks ?: return
        if (tracks.isEmpty()) return
        playTrack(tracks.first(), playbackModel)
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

/** Resolves an [OnlineAlbumDetail] by browseId or falls back to artist catalog and track search. */
internal suspend fun resolveOnlineAlbumDetail(
    repository: OnlineMusicRepository,
    browseId: String,
    albumTitle: String? = null,
    artistName: String? = null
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

    if (resolvedDetail == null && !cleanAlbumTitle.isNullOrBlank()) {
        var foundBrowseId = ""
        if (!cleanArtistName.isNullOrBlank()) {
            try {
                val artistSearch = repository.queryCategorized(cleanArtistName)
                val artistId = (artistSearch.artists.firstOrNull {
                    it.name.equals(cleanArtistName, ignoreCase = true)
                } ?: artistSearch.artists.firstOrNull())?.id
                if (!artistId.isNullOrBlank()) {
                    val artistDetail = repository.browseArtist(artistId)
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
