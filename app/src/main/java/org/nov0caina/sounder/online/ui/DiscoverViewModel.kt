package org.nov0caina.sounder.online.ui

import android.net.Uri
import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.nov0caina.sounder.R
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.online.model.HomeMoodItem
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.oxycblt.musikr.Song
import timber.log.Timber as L

enum class DiscoverResultFilter {
    ALL,
    ARTISTS,
    SONGS,
}

data class DiscoverPresentationState(
    val activeFilter: DiscoverResultFilter = DiscoverResultFilter.ALL,
    val isAllTracksExpanded: Boolean = false,
    val isArtistsExpanded: Boolean = false,
    val isSongsExpanded: Boolean = false,
    val hasRevealedResultsForActiveQuery: Boolean = false,
    val homeScrollY: Int = 0,
    val allResultsScrollY: Int = 0,
)

sealed interface DiscoverQueryState {
    data object Idle : DiscoverQueryState
    data class Search(val query: String) : DiscoverQueryState
    data class Category(val title: String, val apiQuery: String) : DiscoverQueryState
}

internal class DiscoverQueryCoordinator(
    private val repository: OnlineMusicRepository,
    private val onResultsStateReset: (() -> Unit)? = null,
) {
    private val _activeQueryState = MutableStateFlow<DiscoverQueryState>(DiscoverQueryState.Idle)
    val activeQueryState: StateFlow<DiscoverQueryState> = _activeQueryState.asStateFlow()

    private val _presentationState = MutableStateFlow(DiscoverPresentationState())
    val presentationState: StateFlow<DiscoverPresentationState> = _presentationState.asStateFlow()

    private var searchJob: Job? = null

    fun setFilter(filter: DiscoverResultFilter) {
        _presentationState.value = _presentationState.value.copy(activeFilter = filter)
    }

    fun toggleAllTracksExpanded() {
        _presentationState.value = _presentationState.value.let {
            it.copy(isAllTracksExpanded = !it.isAllTracksExpanded)
        }
    }

    fun toggleArtistsExpanded() {
        _presentationState.value = _presentationState.value.let {
            it.copy(isArtistsExpanded = !it.isArtistsExpanded)
        }
    }

    fun toggleSongsExpanded() {
        _presentationState.value = _presentationState.value.let {
            it.copy(isSongsExpanded = !it.isSongsExpanded)
        }
    }

    fun markResultsRevealed() {
        _presentationState.value =
            _presentationState.value.copy(hasRevealedResultsForActiveQuery = true)
    }

    fun saveHomeScrollY(scrollY: Int) {
        _presentationState.value =
            _presentationState.value.copy(homeScrollY = scrollY.coerceAtLeast(0))
    }

    fun saveAllResultsScrollY(scrollY: Int) {
        _presentationState.value =
            _presentationState.value.copy(allResultsScrollY = scrollY.coerceAtLeast(0))
    }

    private fun resetResultsPresentation() {
        _presentationState.value =
            _presentationState.value.copy(
                activeFilter = DiscoverResultFilter.ALL,
                isAllTracksExpanded = false,
                isArtistsExpanded = false,
                isSongsExpanded = false,
                hasRevealedResultsForActiveQuery = false,
                allResultsScrollY = 0,
            )
        onResultsStateReset?.invoke()
    }

    fun search(scope: CoroutineScope, query: String, forceRefresh: Boolean = false) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            clearSearch(scope)
            return
        }
        resetResultsPresentation()
        launchSearch(scope, trimmed, forceRefresh = forceRefresh)
    }

    private fun launchSearch(scope: CoroutineScope, trimmed: String, forceRefresh: Boolean) {
        _activeQueryState.value = DiscoverQueryState.Search(trimmed)
        searchJob?.cancel()
        searchJob = scope.launch {
            repository.searchCategorized(trimmed, isCategory = false, forceRefresh = forceRefresh)
        }
    }

    fun selectCategory(
        scope: CoroutineScope,
        title: String,
        apiQuery: String,
        forceRefresh: Boolean = false
    ) {
        val trimmedQuery = apiQuery.trim()
        if (trimmedQuery.isEmpty()) {
            clearSearch(scope)
            return
        }
        resetResultsPresentation()
        launchCategory(scope, title.trim(), trimmedQuery, forceRefresh = forceRefresh)
    }

    private fun launchCategory(
        scope: CoroutineScope,
        title: String,
        trimmedQuery: String,
        forceRefresh: Boolean,
    ) {
        _activeQueryState.value = DiscoverQueryState.Category(
            title = title,
            apiQuery = trimmedQuery
        )
        searchJob?.cancel()
        searchJob = scope.launch {
            repository.searchCategorized(trimmedQuery, isCategory = true, forceRefresh = forceRefresh)
        }
    }

    fun retryActiveQuery(scope: CoroutineScope, forceRefresh: Boolean = false) {
        when (val current = _activeQueryState.value) {
            is DiscoverQueryState.Search -> launchSearch(scope, current.query, forceRefresh = forceRefresh)
            is DiscoverQueryState.Category -> launchCategory(scope, current.title, current.apiQuery, forceRefresh = forceRefresh)
            DiscoverQueryState.Idle -> Unit
        }
    }

    fun clearSearch(scope: CoroutineScope) {
        resetResultsPresentation()
        _activeQueryState.value = DiscoverQueryState.Idle
        searchJob?.cancel()
        searchJob = scope.launch {
            repository.searchCategorized("")
        }
    }
}

@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    val exclusionManager: RecommendationExclusionManager,
) : ViewModel() {

    var artistsRecyclerState: Parcelable? = null
    var songsRecyclerState: Parcelable? = null

    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()

    private val queryCoordinator = DiscoverQueryCoordinator(
        repository = repository,
        onResultsStateReset = {
            artistsRecyclerState = null
            songsRecyclerState = null
        },
    )

    val presentationState: StateFlow<DiscoverPresentationState> = queryCoordinator.presentationState

    fun setFilter(filter: DiscoverResultFilter) = queryCoordinator.setFilter(filter)

    fun toggleAllTracksExpanded() = queryCoordinator.toggleAllTracksExpanded()

    fun toggleArtistsExpanded() = queryCoordinator.toggleArtistsExpanded()

    fun toggleSongsExpanded() = queryCoordinator.toggleSongsExpanded()

    fun markResultsRevealed() = queryCoordinator.markResultsRevealed()

    fun saveHomeScrollY(scrollY: Int) = queryCoordinator.saveHomeScrollY(scrollY)

    fun saveAllResultsScrollY(scrollY: Int) = queryCoordinator.saveAllResultsScrollY(scrollY)

    val activeQueryState: StateFlow<DiscoverQueryState> = queryCoordinator.activeQueryState

    val searchResults: StateFlow<List<OnlineTrack>> = repository.searchResults
    val categorizedResults: StateFlow<OnlineSearchResult> =
        combine(
            repository.categorizedResults,
            activeQueryState,
            exclusionManager.filter,
        ) { result, queryState, filter ->
            applyDiscoverExclusions(result, queryState, filter)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, OnlineSearchResult())
    val recentArtists: StateFlow<List<RecentArtist>> = repository.recentArtists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val isSearching: StateFlow<Boolean> = repository.isSearching

    val activeDownloadsCount: StateFlow<Int> = downloadManager.activeCount
    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    private val _rawNationalTrendingTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    val nationalTrendingTracks: StateFlow<List<OnlineTrack>> =
        combine(_rawNationalTrendingTracks, exclusionManager.filter) { tracks, filter ->
            filter.filterTracks(tracks)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isTrendingExpanded = MutableStateFlow(false)
    val isTrendingExpanded: StateFlow<Boolean> = _isTrendingExpanded.asStateFlow()

    init {
        loadNationalTrends()
    }

    fun loadNationalTrends(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            try {
                val feed = repository.getHomeFeed(forceRefresh = forceRefresh)
                _rawNationalTrendingTracks.value = feed.trendingTracks
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to load national trending charts in Discover")
            }
        }
    }

    fun toggleTrendingExpanded() {
        _isTrendingExpanded.value = !_isTrendingExpanded.value
    }

    fun playTrendingTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        val tracks = nationalTrendingTracks.value
        val ordered = HomeFeedViewModel.buildOrderedSectionQueue(track, tracks)
        playAllTracks(ordered, playbackModel, shuffle = false)
    }

    fun search(query: String) = queryCoordinator.search(viewModelScope, query)

    fun selectCategory(title: String, apiQuery: String) =
        queryCoordinator.selectCategory(viewModelScope, title, apiQuery)

    fun selectGenre(genre: GenreItem) {
        selectCategory(title = genre.name, apiQuery = genre.query)
    }

    fun retryActiveQuery() = queryCoordinator.retryActiveQuery(viewModelScope, forceRefresh = false)

    fun refreshActiveQuery() = queryCoordinator.retryActiveQuery(viewModelScope, forceRefresh = true)

    fun clearSearch() = queryCoordinator.clearSearch(viewModelScope)

    fun recordRecentArtist(artist: RecentArtist) {
        viewModelScope.launch {
            repository.recordRecentArtist(artist)
        }
    }

    fun removeRecentArtist(artist: RecentArtist) {
        viewModelScope.launch {
            repository.removeRecentArtist(artist)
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

    private suspend fun resolveToPlayableSong(track: OnlineTrack): Song {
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
        val streamInfo = repository.resolveStreamInfo(track.id, title = track.title, artist = track.artist)
        if (streamInfo != null && streamInfo.url.isNotBlank()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
        }
        return toSong(track)
    }

    fun playTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        if (_loadingTrackId.value == track.id) return
        playbackJobCoordinator.cancelBackgroundWork()
        viewModelScope.launch {
            _loadingTrackId.value = track.id
            L.d("playTrack: Resolving stream for %s (%s)", track.title, track.id)
            try {
                val targetSong = resolveToPlayableSong(track)
                val searchTracks = categorizedResults.value.tracks
                val queueTracks = if (searchTracks.isNotEmpty()) searchTracks else listOf(track)
                val queue = queueTracks.map { t ->
                    if (t.id == track.id) targetSong else toSong(t)
                }
                val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) {
                    queue
                } else {
                    listOf(targetSong) + queue
                }
                playbackModel.play(targetSong, finalQueue)

                playbackJobCoordinator.scheduleTrackPrefetch(
                    scope = viewModelScope,
                    tracks = queueTracks,
                    currentTrackId = track.id,
                    downloadManager = downloadManager,
                    streamingCacheManager = streamingCacheManager,
                    repository = repository,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.e(e, "Failed to resolve stream and play online track %s", track.title)
            } finally {
                if (_loadingTrackId.value == track.id) {
                    _loadingTrackId.value = null
                }
            }
        }
    }

    fun playAllTracks(
        tracks: List<OnlineTrack>,
        playbackModel: PlaybackViewModel,
        shuffle: Boolean = false,
    ) {
        if (tracks.isEmpty()) return
        val starter = if (shuffle) tracks.random() else tracks.first()
        if (_loadingTrackId.value == starter.id) return
        playbackJobCoordinator.cancelBackgroundWork()
        viewModelScope.launch {
            _loadingTrackId.value = starter.id
            try {
                val targetSong = resolveToPlayableSong(starter)
                val queue = tracks.map { t ->
                    if (t.id == starter.id) targetSong else toSong(t)
                }
                val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) {
                    queue
                } else {
                    listOf(targetSong) + queue
                }
                playbackModel.play(
                    targetSong,
                    finalQueue,
                    if (shuffle) ShuffleMode.ON else ShuffleMode.OFF,
                )

                playbackJobCoordinator.scheduleTrackPrefetch(
                    scope = viewModelScope,
                    tracks = tracks,
                    currentTrackId = starter.id,
                    downloadManager = downloadManager,
                    streamingCacheManager = streamingCacheManager,
                    repository = repository,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.e(e, "Failed to start playback for track collection")
            } finally {
                if (_loadingTrackId.value == starter.id) {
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

    fun downloadTrack(track: OnlineTrack) {
        L.d("downloadTrack: Enqueueing %s (%s)", track.title, track.id)
        downloadManager.enqueue(track)
    }

    fun isDownloaded(track: OnlineTrack): Boolean = downloadManager.isDownloaded(track)

    fun isDownloaded(trackId: String): Boolean = downloadManager.isDownloaded(trackId)

    fun isEnqueuedOrDownloading(track: OnlineTrack): Boolean = downloadManager.isEnqueuedOrDownloading(track)

    fun isEnqueuedOrDownloading(trackId: String): Boolean = downloadManager.isEnqueuedOrDownloading(trackId)

    companion object {
        /**
         * Deduplicated activity and vibe moods for Discover quick filtering.
         * Musical genres (e.g. Rock, Latin) are omitted here as they live in the genre card grid.
         */
        val ACTIVITY_MOODS: List<HomeMoodItem> = listOf(
            HomeMoodItem("all", R.string.home_mood_all, "all"),
            HomeMoodItem("workout", R.string.home_mood_workout, "workout"),
            HomeMoodItem("focus", R.string.home_mood_focus, "focus"),
            HomeMoodItem("party", R.string.home_mood_party, "party"),
            HomeMoodItem("chill", R.string.home_mood_chill, "chill"),
        )

        /**
         * Filters category and mood exploration results against [filter] while leaving manual text
         * search results visible so users can locate, play, exclude, or restore items directly.
         */
        internal fun applyDiscoverExclusions(
            result: OnlineSearchResult,
            queryState: DiscoverQueryState,
            filter: RecommendationExclusionFilter,
        ): OnlineSearchResult {
            if (filter.isEmpty || queryState !is DiscoverQueryState.Category) return result
            return OnlineSearchResult(
                artists = filter.filterArtists(result.artists),
                tracks = filter.filterTracks(result.tracks),
            )
        }
    }
}
