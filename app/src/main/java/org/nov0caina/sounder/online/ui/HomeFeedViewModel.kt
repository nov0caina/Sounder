package org.nov0caina.sounder.online.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.nov0caina.sounder.image.CoverProvider
import org.nov0caina.sounder.image.CoverUriValidator
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.cache.HomeFeedSnapshot
import org.nov0caina.sounder.online.cache.HomeFeedSnapshotCache
import org.nov0caina.sounder.online.cache.OfflineBackupFilter
import org.nov0caina.sounder.online.cache.OfflineBackupFilterMode
import org.nov0caina.sounder.online.cache.OfflineBackupFilterState
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.db.CachedTrackEntity
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.db.PlaybackRecordDao
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.db.SavedAlbumDao
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.HomeMoodItem
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.QuickAccessItem
import org.nov0caina.sounder.online.recommendation.AffinitySnapshot
import org.nov0caina.sounder.online.recommendation.ArtistAffinity
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.util.MediaDeletionUtil
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

data class HeroSpotlightState(
    val track: OnlineTrack,
    val isPersonalized: Boolean,
    val badgeResId: Int,
)

/** Persistent UI presentation and scroll state for [HomeFeedFragment]. */
data class HomeFeedUiState(
    val isFavoriteArtistsGridMode: Boolean = false,
    val isFavoriteArtistsGridExpanded: Boolean = false,
    val savedScrollY: Int = 0,
)

/** Pure state holder for [HomeFeedViewModel] UI layout flags and scroll position. */
internal class HomeFeedUiStateHolder {
    private val _uiState = MutableStateFlow(HomeFeedUiState())
    val uiState: StateFlow<HomeFeedUiState> = _uiState.asStateFlow()

    fun toggleFavoriteArtistsGridMode() {
        _uiState.value = _uiState.value.let {
            val nextGrid = !it.isFavoriteArtistsGridMode
            it.copy(
                isFavoriteArtistsGridMode = nextGrid,
                isFavoriteArtistsGridExpanded =
                    if (nextGrid) it.isFavoriteArtistsGridExpanded else false,
            )
        }
    }

    fun toggleFavoriteArtistsGridExpanded() {
        _uiState.value = _uiState.value.let {
            it.copy(isFavoriteArtistsGridExpanded = !it.isFavoriteArtistsGridExpanded)
        }
    }

    fun saveScrollY(scrollY: Int) {
        _uiState.value = _uiState.value.copy(savedScrollY = scrollY.coerceAtLeast(0))
    }
}

/** Tracks in-flight and completed background artwork lookups, releasing failed/offline attempts for retry. */
internal class ArtworkLookupAttemptTracker {
    private val trackedKeys = ConcurrentHashMap.newKeySet<String>()

    fun tryBegin(key: String): Boolean = trackedKeys.add(key)

    fun onCompleted(key: String, resolved: Boolean, isConnected: Boolean) {
        if (!resolved && !isConnected) {
            trackedKeys.remove(key)
        }
    }

    fun onFailed(key: String) {
        trackedKeys.remove(key)
    }

    fun isTracked(key: String): Boolean = trackedKeys.contains(key)
}

internal data class HomePersonalizationPayload(
    val seedKey: String,
    val becauseYouListenArtist: String?,
    val becauseYouListenTracks: List<OnlineTrack>,
    val multiSeedDiscoveryTracks: List<OnlineTrack>,
    val favoriteArtistTracks: List<OnlineTrack>,
    val heroTimeRadioTracks: List<OnlineTrack>,
    val artistRecommendedAlbums: List<OnlineAlbumSummary>,
    val recommendedPopularArtists: List<OnlineArtistSummary>,
)

internal enum class HomeConnectivityAction {
    NO_OP,
    LOAD_SOFT,
    RELOAD_ON_RECONNECT,
}

internal object HomeConnectivityReloadPolicy {
    fun decideAction(
        isFirstEmission: Boolean,
        connected: Boolean,
        wasOffline: Boolean,
        hasExistingData: Boolean,
        isLoadFeedActive: Boolean,
    ): HomeConnectivityAction {
        if (!connected) return HomeConnectivityAction.NO_OP
        if (wasOffline) return HomeConnectivityAction.RELOAD_ON_RECONNECT
        if (isFirstEmission && isLoadFeedActive) return HomeConnectivityAction.NO_OP
        if (!hasExistingData && !isLoadFeedActive) return HomeConnectivityAction.LOAD_SOFT
        return HomeConnectivityAction.NO_OP
    }
}

/**
 * Coordinates atomic cold/warm startup loading for `Inicio` so users with local listening
 * signals never see a generic country-catalog flash before personalized shelves resolve.
 */
internal class HomeStartupGateCoordinator(
    internal val timeoutMs: Long = DEFAULT_PERSONALIZATION_TIMEOUT_MS,
    private val softRefreshAgeMs: Long = HomeFeedSnapshotCache.SOFT_REFRESH_AGE_MS,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val localeProvider: () -> String = { HomeFeedSnapshotCache.currentLocaleKey() },
) {
    suspend fun executeStartupLoad(
        hasExistingData: Boolean,
        force: Boolean,
        insightsEnabled: Boolean,
        hasLocalSignals: Boolean,
        readFreshSnapshot: suspend () -> HomeFeedSnapshot?,
        fetchCatalogFeed: suspend () -> HomeFeedData,
        fetchPersonalization: suspend () -> HomePersonalizationPayload?,
        writeSnapshot: suspend (HomeFeedSnapshot) -> Unit,
        onAwaitingPersonalizationChanged: (Boolean) -> Unit,
        onHydratedFromSnapshot: (HomeFeedSnapshot) -> Unit,
        onResolvedAtomic: (HomeFeedData, HomePersonalizationPayload?) -> Unit,
        onStaleWhileRevalidateRefresh: (() -> Unit)? = null,
    ) {
        if (!insightsEnabled || !hasLocalSignals) {
            onAwaitingPersonalizationChanged(false)
            val feed = fetchCatalogFeed()
            onResolvedAtomic(feed, null)
            return
        }

        if (!force && !hasExistingData) {
            val cached = readFreshSnapshot()
            if (cached != null) {
                onHydratedFromSnapshot(cached)
                onAwaitingPersonalizationChanged(false)
                if (
                    HomeFeedSnapshotCache.isSoftStale(
                        snapshot = cached,
                        nowMs = nowProvider(),
                        softRefreshAgeMs = softRefreshAgeMs,
                    )
                ) {
                    onStaleWhileRevalidateRefresh?.invoke()
                }
                return
            }
        }

        onAwaitingPersonalizationChanged(!hasExistingData)
        try {
            coroutineScope {
                val feedDeferred = async { fetchCatalogFeed() }
                val personalDeferred = async {
                    withTimeoutOrNull(timeoutMs) {
                        try {
                            fetchPersonalization()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            L.w(e, "Home initial personalization pass failed")
                            null
                        }
                    }
                }
                val feed = feedDeferred.await()
                val personal = personalDeferred.await()
                onResolvedAtomic(feed, personal)
                if (personal != null) {
                    val snapshot = HomeFeedSnapshot(
                        savedAtMs = nowProvider(),
                        locale = localeProvider(),
                        becauseYouListenArtist = personal.becauseYouListenArtist,
                        becauseYouListenTracks = personal.becauseYouListenTracks,
                        multiSeedDiscoveryTracks = personal.multiSeedDiscoveryTracks,
                        favoriteArtistTracks = personal.favoriteArtistTracks,
                        heroTimeRadioTracks = personal.heroTimeRadioTracks,
                        artistRecommendedAlbums = personal.artistRecommendedAlbums,
                        recommendedPopularArtists = personal.recommendedPopularArtists,
                        feedData = feed,
                    )
                    if (snapshot.hasPersonalizedContent()) {
                        writeSnapshot(snapshot)
                    }
                }
            }
        } finally {
            onAwaitingPersonalizationChanged(false)
        }
    }

    companion object {
        const val DEFAULT_PERSONALIZATION_TIMEOUT_MS = 1500L
    }
}

@HiltViewModel
class HomeFeedViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    private val playbackRecordDao: PlaybackRecordDao,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val recentArtistsDao: RecentArtistsDao,
    private val onlinePlaylistTrackDao: OnlinePlaylistTrackDao,
    private val savedAlbumDao: SavedAlbumDao,
    private val musicRepositoryProvider: Provider<MusicRepository>,
    private val onlineSettings: OnlineSettings,
    val exclusionManager: RecommendationExclusionManager,
) : ViewModel() {

    private val uiStateHolder = HomeFeedUiStateHolder()
    val uiState: StateFlow<HomeFeedUiState> = uiStateHolder.uiState

    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()

    fun toggleFavoriteArtistsGridMode() = uiStateHolder.toggleFavoriteArtistsGridMode()

    fun toggleFavoriteArtistsGridExpanded() = uiStateHolder.toggleFavoriteArtistsGridExpanded()

    fun saveScrollY(scrollY: Int) = uiStateHolder.saveScrollY(scrollY)

    private val _feedData = MutableStateFlow(HomeFeedData())
    val feedData: StateFlow<HomeFeedData> = _feedData.asStateFlow()

    val favoriteArtists: StateFlow<List<OnlineArtistSummary>> =
        favoriteArtistDao.observeFavoriteArtists()
            .map { entities -> entities.map { it.toSummary() } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _recommendedPopularArtists = MutableStateFlow<List<OnlineArtistSummary>>(emptyList())

    val popularArtists: StateFlow<List<OnlineArtistSummary>> =
        combine(_feedData, _recommendedPopularArtists, favoriteArtists, exclusionManager.filter) {
            feed, recommended, favs, filter ->
            blendPopularAndRecommendedArtists(
                recommendedArtists = recommended,
                catalogPopularArtists = feed.popularArtists,
                favoriteArtists = favs,
                insightsEnabled = onlineSettings.enableLocalListeningInsights,
                exclusionFilter = filter,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredTrendingTracks: StateFlow<List<OnlineTrack>> =
        combine(_feedData, exclusionManager.filter) { feed, filter ->
            filter.filterTracks(feed.trendingTracks)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _quickAccessItems = MutableStateFlow<List<QuickAccessItem>>(emptyList())
    val quickAccessItems: StateFlow<List<QuickAccessItem>> = _quickAccessItems.asStateFlow()

    private val _recentRecords = MutableStateFlow<List<PlaybackRecord>>(emptyList())
    private val _onlineFavoritedTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    private val _downloadedTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())

    private val _becauseYouListenArtist = MutableStateFlow<String?>(null)
    val becauseYouListenArtist: StateFlow<String?> = _becauseYouListenArtist.asStateFlow()

    private val _becauseYouListenTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    val becauseYouListenTracks: StateFlow<List<OnlineTrack>> = _becauseYouListenTracks.asStateFlow()

    private val _personalizedTrendingAlbums = MutableStateFlow<List<OnlineAlbumSummary>>(emptyList())
    val personalizedTrendingAlbums: StateFlow<List<OnlineAlbumSummary>> = _personalizedTrendingAlbums.asStateFlow()

    private val _personalizedQuickPicks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    val personalizedQuickPicks: StateFlow<List<OnlineTrack>> = _personalizedQuickPicks.asStateFlow()

    private val _userTopTrends = MutableStateFlow<List<OnlineTrack>>(emptyList())
    val userTopTrends: StateFlow<List<OnlineTrack>> = _userTopTrends.asStateFlow()

    private val _isShowingPersonalTrends = MutableStateFlow(false)
    val isShowingPersonalTrends: StateFlow<Boolean> = _isShowingPersonalTrends.asStateFlow()

    private val _heroSpotlight = MutableStateFlow<HeroSpotlightState?>(null)
    val heroSpotlight: StateFlow<HeroSpotlightState?> = _heroSpotlight.asStateFlow()

    private val _artistRecommendedAlbums = MutableStateFlow<List<OnlineAlbumSummary>>(emptyList())
    private val _favoriteArtistTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    private val _heroTimeRadioTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    private val _multiSeedDiscoveryTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    private var sessionRotationCursor: Int = onlineSettings.seedRotationCursor
    private var hasAdvancedRotationThisSession: Boolean = false
    private var lastLoadedSeedKey: String? = null
    private var lastPersonalizationInsightsEnabled: Boolean? = null
    private var lastPersonalizationTimeBucket: Pair<Int, Int>? = null
    private var becauseYouListenJob: Job? = null
    private var quickAccessRebuildJob: Job? = null
    private var personalizedSectionsRebuildJob: Job? = null
    private val artworkLookupSemaphore = Semaphore(3)
    private val resolvedArtworkCache = ConcurrentHashMap<String, String>()
    private val artworkLookupAttempts = ArtworkLookupAttemptTracker()
    private val persistedArtworkKeys = ConcurrentHashMap.newKeySet<String>()

    private val _isTopChartsExpanded = MutableStateFlow(false)
    val isTopChartsExpanded: StateFlow<Boolean> = _isTopChartsExpanded.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isAwaitingInitialPersonalization = MutableStateFlow(false)
    val isAwaitingInitialPersonalization: StateFlow<Boolean> = _isAwaitingInitialPersonalization.asStateFlow()

    private val snapshotCache: HomeFeedSnapshotCache = HomeFeedSnapshotCache.forContext(context)
    private val startupGateCoordinator = HomeStartupGateCoordinator(timeoutMs = INITIAL_PERSONALIZATION_TIMEOUT_MS)

    private val _isOffline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    val activeDownloadsCount: StateFlow<Int> = downloadManager.activeCount
    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads
    val downloadStatuses: StateFlow<Map<String, DownloadStatus>> = downloadManager.downloadStatuses

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    val offlineBackupTracks: StateFlow<List<OnlineTrack>> =
        streamingCacheManager.observePlayableCachedTracks()
            .map { entities -> entities.map { it.toOnlineTrack() } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _offlineBackupFilter = MutableStateFlow(OfflineBackupFilterState())
    val offlineBackupFilter: StateFlow<OfflineBackupFilterState> = _offlineBackupFilter.asStateFlow()

    val filteredOfflineBackupTracks: StateFlow<List<OnlineTrack>> =
        combine(offlineBackupTracks, offlineBackupFilter) { tracks, filter ->
            OfflineBackupFilter.filterTracks(tracks, filter)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val cacheSizeBytes: StateFlow<Long> = streamingCacheManager.cacheSizeBytes

    init {
        loadFeed()
        observeNetworkChanges()
        observePlaybackRecords()
        observeFavoriteArtists()
        observeSavedAlbums()
        observeOnlinePlaylistTracks()
        observeDownloadedTracks()
        observeExclusions()
    }

    private fun observeOnlinePlaylistTracks() {
        viewModelScope.launch {
            onlinePlaylistTrackDao.observeAll().collect { entities ->
                _onlineFavoritedTracks.value = entities
                    .filter { MusicViewModel.isFavoritesPlaylistName(context, it.playlistName) }
                    .ifEmpty { entities }
                    .distinctBy { it.trackId.ifBlank { it.songUid } }
                    .map { entity ->
                        OnlineTrack(
                            id = entity.trackId,
                            title = entity.title,
                            artist = entity.artist,
                            album = entity.album,
                            durationMs = entity.durationMs,
                            artworkUrl = entity.artworkUrl,
                            isStudioTrack = OnDeviceAffinityEngine.isYoutubeVideoId(entity.trackId),
                        )
                    }
                rebuildQuickAccess(_feedData.value, _recentRecords.value, debounceMs = REACTIVE_REBUILD_DEBOUNCE_MS)
                refreshBecauseYouListen(_recentRecords.value)
            }
        }
    }

    private fun observeDownloadedTracks() {
        viewModelScope.launch {
            downloadManager.downloads
                .map { items -> completedTracksFromDownloads(items) }
                .distinctUntilChanged()
                .collect { completed ->
                    val changedFromPrevious = _downloadedTracks.value != completed
                    _downloadedTracks.value = completed
                    if (changedFromPrevious || completed.isNotEmpty()) {
                        rebuildQuickAccess(
                            _feedData.value,
                            _recentRecords.value,
                            debounceMs = REACTIVE_REBUILD_DEBOUNCE_MS,
                        )
                        refreshBecauseYouListen(_recentRecords.value)
                    }
                }
        }
    }

    private fun completedTracksFromDownloads(items: List<DownloadItem>): List<OnlineTrack> =
        items.asSequence()
            .filter { it.status == DownloadStatus.COMPLETED && it.trackId.isNotBlank() }
            .map { item ->
                OnlineTrack(
                    id = item.trackId,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationMs = item.durationMs,
                    artworkUrl = item.artworkUrl,
                    isStudioTrack = OnDeviceAffinityEngine.isYoutubeVideoId(item.trackId),
                )
            }
            .toList()

    private fun collectAllFavoritedTracks(): List<OnlineTrack> {
        val onlineFavs = _onlineFavoritedTracks.value
        val localFavs = try {
            val lib = musicRepositoryProvider.get().library ?: return onlineFavs
            lib.playlists
                .filter { MusicViewModel.isFavoritesPlaylistName(context, it.name.resolve(context)) }
                .flatMap { it.songs }
                .map { song ->
                    if (song is OnlineSong) {
                        song.onlineTrack
                    } else {
                        OnlineTrack(
                            id = song.uid.toString(),
                            title = song.name.resolve(context),
                            artist = song.artists.resolveNames(context),
                            album = song.album.name.takeIf { it is Name.Known }?.resolve(context),
                            durationMs = song.durationMs,
                            artworkUrl = null,
                        )
                    }
                }
        } catch (_: Exception) {
            emptyList()
        }
        return (onlineFavs + localFavs).distinctBy {
            OnDeviceAffinityEngine.trackAffinityKey(it.title, it.artist)
        }
    }

    private fun observeExclusions() {
        viewModelScope.launch {
            exclusionManager.filter.drop(1).collect {
                lastLoadedSeedKey = null
                rebuildQuickAccess(_feedData.value, _recentRecords.value, debounceMs = REACTIVE_REBUILD_DEBOUNCE_MS)
                refreshBecauseYouListen(_recentRecords.value)
            }
        }
    }

    private fun observeFavoriteArtists() {
        viewModelScope.launch {
            favoriteArtistDao.observeFavoriteArtists().collect {
                refreshBecauseYouListen(_recentRecords.value)
            }
        }
    }

    private fun observeSavedAlbums() {
        viewModelScope.launch {
            savedAlbumDao.observeAllAlbums().drop(1).collect {
                refreshBecauseYouListen(_recentRecords.value)
            }
        }
    }

    private fun observePlaybackRecords() {
        viewModelScope.launch {
            playbackRecordDao.observeRecentRecords(500).collect { records ->
                _recentRecords.value = records
                rebuildQuickAccess(_feedData.value, records, debounceMs = REACTIVE_REBUILD_DEBOUNCE_MS)
                refreshBecauseYouListen(records)
            }
        }
    }

    /** Re-evaluates privacy-aware personalization widgets (e.g. after returning from Settings). */
    fun refreshPersonalizationState() {
        val nowMs = System.currentTimeMillis()
        lastPersonalizationInsightsEnabled = onlineSettings.enableLocalListeningInsights
        lastPersonalizationTimeBucket = PlaybackRecord.currentContext(nowMs)
        if (!onlineSettings.enableLocalListeningInsights) {
            viewModelScope.launch(Dispatchers.IO) { snapshotCache.clear() }
        }
        val records = _recentRecords.value
        rebuildQuickAccess(_feedData.value, records)
        refreshBecauseYouListen(records)
    }

    /**
     * Skips unconditional [onResume] personalization rebuilds unless the privacy setting
     * or current time-of-day / day-of-week bucket actually changed since the last render.
     */
    fun refreshPersonalizationStateIfNeeded() {
        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        val bucket = PlaybackRecord.currentContext(System.currentTimeMillis())
        if (
            insightsEnabled != lastPersonalizationInsightsEnabled ||
                bucket != lastPersonalizationTimeBucket
        ) {
            refreshPersonalizationState()
        }
    }

    private fun refreshBecauseYouListen(records: List<PlaybackRecord>) {
        if (loadFeedJob?.isActive == true && _isAwaitingInitialPersonalization.value) {
            return
        }
        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        val nowMs = System.currentTimeMillis()
        val exclusionFilter = exclusionManager.filter.value
        val (currentTimeOfDay, currentDayOfWeek) = PlaybackRecord.currentContext(nowMs)

        becauseYouListenJob?.cancel()
        becauseYouListenJob = viewModelScope.launch {
            val favTracks = withContext(Dispatchers.Default) { collectAllFavoritedTracks() }
            val signals = loadLocalSignalInputs(records, favTracks, _downloadedTracks.value)
            val resolvedSeeds = withContext(Dispatchers.Default) {
                resolveSeedPlan(signals, insightsEnabled, nowMs, exclusionFilter, currentTimeOfDay, currentDayOfWeek)
            }

            if (resolvedSeeds.topArtist == null) {
                _becauseYouListenArtist.value = null
                _becauseYouListenTracks.value = emptyList()
            } else {
                _becauseYouListenArtist.value = resolvedSeeds.topArtist
            }

            if (resolvedSeeds.seedArtists.isEmpty()) {
                lastLoadedSeedKey = null
                _artistRecommendedAlbums.value = emptyList()
                _favoriteArtistTracks.value = emptyList()
                _heroTimeRadioTracks.value = emptyList()
                _multiSeedDiscoveryTracks.value = emptyList()
                _recommendedPopularArtists.value = emptyList()
                rebuildPersonalizedFeedSections(_feedData.value, records)
                return@launch
            }

            if (resolvedSeeds.seedKey == lastLoadedSeedKey &&
                (_becauseYouListenTracks.value.isNotEmpty() || resolvedSeeds.topArtist == null) &&
                _artistRecommendedAlbums.value.isNotEmpty()
            ) {
                rebuildPersonalizedFeedSections(_feedData.value, records)
                return@launch
            }
            if (!NetworkUtil.isConnected(context)) return@launch

            try {
                val payload = withContext(Dispatchers.Default) {
                    executePersonalizationPass(resolvedSeeds, signals, exclusionFilter)
                } ?: return@launch
                applyPersonalizationPayload(payload)
                rebuildPersonalizedFeedSections(_feedData.value, _recentRecords.value)
                if (onlineSettings.enableLocalListeningInsights && currentLoadedCategory == null) {
                    val feedSnapshot = _feedData.value
                    if (feedSnapshot.trendingTracks.isNotEmpty() || feedSnapshot.trendingAlbums.isNotEmpty()) {
                        val snap = HomeFeedSnapshot(
                            savedAtMs = System.currentTimeMillis(),
                            locale = HomeFeedSnapshotCache.currentLocaleKey(),
                            becauseYouListenArtist = payload.becauseYouListenArtist,
                            becauseYouListenTracks = payload.becauseYouListenTracks,
                            multiSeedDiscoveryTracks = payload.multiSeedDiscoveryTracks,
                            favoriteArtistTracks = payload.favoriteArtistTracks,
                            heroTimeRadioTracks = payload.heroTimeRadioTracks,
                            artistRecommendedAlbums = payload.artistRecommendedAlbums,
                            recommendedPopularArtists = payload.recommendedPopularArtists,
                            feedData = feedSnapshot,
                        )
                        withContext(Dispatchers.IO) { snapshotCache.write(snap) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to load contextual recommendations for %s", resolvedSeeds.topArtist ?: resolvedSeeds.seedArtists.firstOrNull())
            }
        }
    }

    private data class LocalSignalInputs(
        val records: List<PlaybackRecord>,
        val favs: List<OnlineArtistSummary>,
        val cached: List<CachedTrackEntity>,
        val recents: List<OnlineArtistSummary>,
        val favTracks: List<OnlineTrack>,
        val dlTracks: List<OnlineTrack>,
        val savedAlbums: List<OnlineAlbumSummary> = emptyList(),
    ) {
        val hasAnySignals: Boolean
            get() = records.isNotEmpty() ||
                favs.isNotEmpty() ||
                cached.isNotEmpty() ||
                recents.isNotEmpty() ||
                favTracks.isNotEmpty() ||
                dlTracks.isNotEmpty() ||
                savedAlbums.isNotEmpty()
    }

    private data class ResolvedSeedPlan(
        val eligibleSeeds: List<ArtistAffinity>,
        val featuredSeed: ArtistAffinity?,
        val topArtist: String?,
        val seedArtists: List<String>,
        val timeSeedTrack: OnlineTrack?,
        val seedKey: String,
    )

    private suspend fun loadLocalSignalInputs(
        records: List<PlaybackRecord>,
        favTracks: List<OnlineTrack>,
        dlTracks: List<OnlineTrack>,
    ): LocalSignalInputs = withContext(Dispatchers.IO) {
        val favs = favoriteArtistDao.getAll().map { it.toSummary() }
        val cached = streamingCacheManager.getPlayableCachedTracks()
        val recents = recentArtistsDao.getRecentArtists().map { it.toSummary() }
        val savedAlbums = savedAlbumDao.getAllAlbums().map { it.toSummary() }
        LocalSignalInputs(
            records = records,
            favs = favs,
            cached = cached,
            recents = recents,
            favTracks = favTracks,
            dlTracks = dlTracks,
            savedAlbums = savedAlbums,
        )
    }

    private fun resolveSeedPlan(
        signals: LocalSignalInputs,
        insightsEnabled: Boolean,
        nowMs: Long,
        exclusionFilter: RecommendationExclusionFilter,
        currentTimeOfDay: Int,
        currentDayOfWeek: Int,
        allowAdvanceRotation: Boolean = true,
    ): ResolvedSeedPlan {
        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = signals.records,
            favoriteArtists = signals.favs,
            favoritedTracks = signals.favTracks,
            downloadedTracks = signals.dlTracks,
            cachedTracks = signals.cached,
            recentArtists = signals.recents,
            savedAlbums = signals.savedAlbums,
            nowMs = nowMs,
            sinceTimestampMs = nowMs - THIRTY_DAYS_MS,
            currentTimeOfDay = currentTimeOfDay,
            currentDayOfWeek = currentDayOfWeek,
            insightsEnabled = insightsEnabled,
            exclusionFilter = exclusionFilter,
        )
        val eligibleSeeds = OnDeviceAffinityEngine.selectSeedArtists(
            snapshot = snapshot,
            minPlays = 2,
            maxArtists = 4,
        )
        val eligibleTopSeeds = eligibleSeeds.filter {
            it.isFavoriteArtist || it.hasNonRecordSignal || it.qualifyingPlayCount >= 3
        }
        val featuredSeed = OnDeviceAffinityEngine.selectFeaturedSeedArtist(
            eligibleSeeds = eligibleTopSeeds,
            rotationCursor = sessionRotationCursor,
            recentRotatedNorms = onlineSettings.recentRotatedSeedArtists,
        )
        if (allowAdvanceRotation && featuredSeed != null && !hasAdvancedRotationThisSession && eligibleTopSeeds.size > 1) {
            hasAdvancedRotationThisSession = true
            onlineSettings.recordRotatedSeedArtist(featuredSeed.displayName)
            onlineSettings.advanceSeedRotationCursor(minOf(5, eligibleTopSeeds.size))
        }
        val topArtist = featuredSeed?.displayName
        val seedArtists = eligibleSeeds.map { it.displayName }
        val timeSeedTrack = OnDeviceAffinityEngine.selectTopTimeBucketSeedTrack(snapshot, currentTimeOfDay)
        val seedKey = "${topArtist.orEmpty()}|${seedArtists.joinToString(",")}|${timeSeedTrack?.id.orEmpty()}|$currentTimeOfDay"
        return ResolvedSeedPlan(
            eligibleSeeds = eligibleSeeds,
            featuredSeed = featuredSeed,
            topArtist = topArtist,
            seedArtists = seedArtists,
            timeSeedTrack = timeSeedTrack,
            seedKey = seedKey,
        )
    }

    private suspend fun executePersonalizationPass(
        resolvedSeeds: ResolvedSeedPlan,
        signals: LocalSignalInputs,
        exclusionFilter: RecommendationExclusionFilter,
    ): HomePersonalizationPayload? {
        if (!onlineSettings.enableLocalListeningInsights || resolvedSeeds.seedArtists.isEmpty()) {
            return null
        }
        return coroutineScope {
            val primarySeed = resolvedSeeds.featuredSeed ?: resolvedSeeds.eligibleSeeds.first()
            val primaryArtist = primarySeed.displayName
            val normPrimary = SongMatcher.normalizeArtist(primaryArtist)
            fun isSeedArtistTrack(track: OnlineTrack): Boolean {
                val norm = SongMatcher.normalizeArtist(track.artist)
                return norm.isNotEmpty() && normPrimary.isNotEmpty() &&
                    (norm == normPrimary || norm.contains(normPrimary) || norm.startsWith(normPrimary))
            }
            fun findKnownArtistId(artistName: String, affinity: ArtistAffinity? = null): String? =
                affinity?.artistId?.takeIf { it.isNotBlank() }
                    ?: (signals.favs + signals.recents)
                        .firstOrNull { it.name.equals(artistName, ignoreCase = true) && it.id.isNotBlank() }
                        ?.id

            val semaphore = Semaphore(6)
            val secondarySeeds = resolvedSeeds.eligibleSeeds
                .filterNot { it.displayName.equals(primaryArtist, ignoreCase = true) }
                .take(3)
            val primarySearchDeferred = async {
                semaphore.withPermit { repository.queryQuickCategorized(primaryArtist) }
            }
            val primaryKnownId = findKnownArtistId(primaryArtist, primarySeed)
            val primaryDetailDeferred = primaryKnownId?.let { id ->
                async {
                    semaphore.withPermit {
                        try {
                            repository.browseArtistOverview(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }
            val preKnownPrimarySeed = primarySeed.topSeedTracks.firstOrNull {
                OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
            } ?: primarySeed.topSeedTracks.firstOrNull()
            val timeSeedTrack = resolvedSeeds.timeSeedTrack
            val shouldLaunchTimeRadio = timeSeedTrack != null &&
                timeSeedTrack.id != preKnownPrimarySeed?.id &&
                !SongMatcher.matches(
                    timeSeedTrack.title,
                    timeSeedTrack.artist,
                    preKnownPrimarySeed?.title.orEmpty(),
                    preKnownPrimarySeed?.artist.orEmpty(),
                )
            val timeRadioDeferred = if (shouldLaunchTimeRadio && timeSeedTrack != null) {
                async {
                    semaphore.withPermit {
                        repository.getTrackRadio(timeSeedTrack, maxTracks = 15, exclusionFilter = exclusionFilter)
                    }
                }
            } else {
                null
            }
            val extraSeedDeferred = secondarySeeds.map { extra ->
                async {
                    semaphore.withPermit {
                        try {
                            val knownId = findKnownArtistId(extra.displayName, extra)
                            val searchFallback = if (knownId.isNullOrBlank()) {
                                repository.queryQuickCategorized(extra.displayName)
                            } else null
                            val artistId = knownId ?: searchFallback?.artists?.firstOrNull()?.id
                            val detail = if (!artistId.isNullOrBlank()) {
                                repository.browseArtistOverview(artistId)
                            } else null
                            val seedTrack = extra.topSeedTracks.firstOrNull {
                                OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
                            } ?: detail?.topSongs?.firstOrNull()
                                ?: extra.topSeedTracks.firstOrNull()
                            val radio = if (seedTrack != null) {
                                repository.getTrackRadio(seedTrack, maxTracks = 12, exclusionFilter = exclusionFilter)
                            } else emptyList()
                            Triple(detail, radio, searchFallback?.tracks.orEmpty())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Triple(null, emptyList(), emptyList())
                        }
                    }
                }
            }

            val primarySearch = primarySearchDeferred.await()
            val resolvedPrimaryId = primaryKnownId ?: primarySearch.artists.firstOrNull()?.id
            val primaryDetail = primaryDetailDeferred?.await()
                ?: resolvedPrimaryId?.takeIf { it.isNotBlank() }?.let { id ->
                    try {
                        semaphore.withPermit { repository.browseArtistOverview(id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        L.w(e, "Failed to browse seed artist overview for %s", primaryArtist)
                        null
                    }
                }

            val primarySeedTracks = (primaryDetail?.topSongs.orEmpty() +
                primarySearch.tracks.filter(::isSeedArtistTrack) +
                primarySeed.topSeedTracks.filter(::isSeedArtistTrack))
                .distinctBy { it.id }

            val primaryRadioSeed = primarySeedTracks.firstOrNull {
                OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
            } ?: primarySeed.topSeedTracks.firstOrNull()
                ?: primarySeedTracks.firstOrNull()

            val relatedPeers = exclusionFilter.filterArtists(primaryDetail?.relatedArtists.orEmpty()).take(4)

            val primaryRadioDeferred = async {
                primaryRadioSeed?.let { seed ->
                    semaphore.withPermit {
                        repository.getTrackRadio(seed, maxTracks = 25, exclusionFilter = exclusionFilter)
                    }
                }.orEmpty()
            }
            val timeRadioDiffersFromPrimary = timeSeedTrack != null &&
                timeSeedTrack.id != primaryRadioSeed?.id &&
                !SongMatcher.matches(
                    timeSeedTrack.title,
                    timeSeedTrack.artist,
                    primaryRadioSeed?.title.orEmpty(),
                    primaryRadioSeed?.artist.orEmpty(),
                )
            if (!timeRadioDiffersFromPrimary) {
                timeRadioDeferred?.cancel()
            }

            val relatedPeerResultsDeferred = relatedPeers.take(3).mapIndexed { index, related ->
                async {
                    semaphore.withPermit {
                        try {
                            val detail = related.id.takeIf { it.isNotBlank() }?.let { relId ->
                                repository.browseArtistOverview(relId)
                            }
                            val peerTracks = detail?.topSongs?.takeIf { it.isNotEmpty() }?.take(4)
                                ?: run {
                                    val normRelated = SongMatcher.normalizeArtist(related.name)
                                    repository.queryQuickCategorized(related.name).tracks.filter { t ->
                                        val norm = SongMatcher.normalizeArtist(t.artist)
                                        norm.isNotEmpty() && normRelated.isNotEmpty() &&
                                            (norm == normRelated || norm.contains(normRelated) || norm.startsWith(normRelated))
                                    }.take(4)
                                }
                            val peerAlbums = if (index < 2 && detail != null) {
                                detail.albums.take(2).ifEmpty { detail.singles.take(2) }.map { album ->
                                    album.copy(
                                        artistName = album.artistName?.takeIf { it.isNotBlank() } ?: detail.name.takeIf { it.isNotBlank() },
                                        artistId = album.artistId?.takeIf { it.isNotBlank() } ?: detail.id.takeIf { it.isNotBlank() },
                                    )
                                }
                            } else {
                                emptyList()
                            }
                            peerTracks to peerAlbums
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList<OnlineTrack>() to emptyList<OnlineAlbumSummary>()
                        }
                    }
                }
            }

            val primaryRadio = primaryRadioDeferred.await()
            val heroTimeRadio = if (timeRadioDiffersFromPrimary) {
                timeRadioDeferred?.await() ?: timeSeedTrack?.let { seed ->
                    semaphore.withPermit {
                        repository.getTrackRadio(seed, maxTracks = 15, exclusionFilter = exclusionFilter)
                    }
                } ?: primaryRadio
            } else {
                primaryRadio
            }
            val extraSeedResults = extraSeedDeferred.awaitAll()
            val relatedPeerResults = relatedPeerResultsDeferred.awaitAll()
            val relatedPeerTracks = relatedPeerResults.flatMap { it.first }
            val relatedPeerAlbumBuckets = relatedPeerResults.map { it.second }.filter { it.isNotEmpty() }

            val albumBuckets = mutableListOf<List<OnlineAlbumSummary>>()
            if (primaryDetail != null) {
                val primaryAlbums = primaryDetail.albums.take(6)
                    .ifEmpty { primaryDetail.singles.take(4) }
                    .map { album ->
                        album.copy(
                            artistName = album.artistName?.takeIf { it.isNotBlank() } ?: primaryDetail.name.takeIf { it.isNotBlank() },
                            artistId = album.artistId?.takeIf { it.isNotBlank() } ?: primaryDetail.id.takeIf { it.isNotBlank() },
                        )
                    }
                if (primaryAlbums.isNotEmpty()) albumBuckets.add(primaryAlbums)
            }

            val secondaryArtistTracks = mutableListOf<OnlineTrack>()
            val secondaryRadioTracks = mutableListOf<OnlineTrack>()
            val collectedRelatedArtists = mutableListOf<OnlineArtistSummary>()
            collectedRelatedArtists.addAll(primaryDetail?.relatedArtists.orEmpty())

            for ((detail, radio, searchTracks) in extraSeedResults) {
                if (detail != null) {
                    val extraAlbums = detail.albums.take(4)
                        .ifEmpty { detail.singles.take(3) }
                        .map { album ->
                            album.copy(
                                artistName = album.artistName?.takeIf { it.isNotBlank() } ?: detail.name.takeIf { it.isNotBlank() },
                                artistId = album.artistId?.takeIf { it.isNotBlank() } ?: detail.id.takeIf { it.isNotBlank() },
                            )
                        }
                    if (extraAlbums.isNotEmpty()) albumBuckets.add(extraAlbums)
                    secondaryArtistTracks.addAll(detail.topSongs.take(4))
                    collectedRelatedArtists.addAll(detail.relatedArtists.take(4))
                }
                secondaryArtistTracks.addAll(searchTracks.take(3))
                secondaryRadioTracks.addAll(radio)
            }

            for (relAlbums in relatedPeerAlbumBuckets) {
                if (relAlbums.isNotEmpty()) albumBuckets.add(relAlbums)
            }

            val blendedTracks = blendSimilarArtistTracks(
                seedArtist = primaryArtist,
                seedTracks = primarySeedTracks,
                similarTracks = primaryRadio + relatedPeerTracks,
                maxTracks = 18,
                exclusionFilter = exclusionFilter,
            )

            val discoveryPool = (primaryRadio + secondaryRadioTracks + relatedPeerTracks)
                .filter(::isValidMusicTrack)
                .filterNot(exclusionFilter::isTrackExcluded)
                .distinctBy { it.id }

            if (!onlineSettings.enableLocalListeningInsights) {
                return@coroutineScope null
            }

            val activeFilter = exclusionManager.filter.value
            val interleavedAlbums = interleaveRoundRobinAlbums(
                albumBuckets = albumBuckets,
                exclusionFilter = activeFilter,
            )
            val filteredBlended = activeFilter.filterTracks(blendedTracks)
            val filteredHeroRadio = activeFilter.filterTracks(heroTimeRadio)
            val filteredDiscovery = activeFilter.filterTracks(discoveryPool)
            val filteredSecondaryStudio = activeFilter.filterTracks(secondaryArtistTracks.distinctBy { it.id })

            HomePersonalizationPayload(
                seedKey = resolvedSeeds.seedKey,
                becauseYouListenArtist = resolvedSeeds.topArtist,
                becauseYouListenTracks = filteredBlended,
                multiSeedDiscoveryTracks = filteredDiscovery,
                favoriteArtistTracks = filteredSecondaryStudio.ifEmpty { filteredBlended },
                heroTimeRadioTracks = filteredHeroRadio,
                artistRecommendedAlbums = interleavedAlbums,
                recommendedPopularArtists = collectedRelatedArtists,
            )
        }
    }

    private fun applyPersonalizationPayload(payload: HomePersonalizationPayload) {
        lastLoadedSeedKey = payload.seedKey
        _becauseYouListenArtist.value = payload.becauseYouListenArtist
        _artistRecommendedAlbums.value = payload.artistRecommendedAlbums
        _heroTimeRadioTracks.value = payload.heroTimeRadioTracks
        _multiSeedDiscoveryTracks.value = payload.multiSeedDiscoveryTracks
        _favoriteArtistTracks.value = payload.favoriteArtistTracks
        _recommendedPopularArtists.value = payload.recommendedPopularArtists
        if (payload.becauseYouListenArtist != null) {
            _becauseYouListenTracks.value = payload.becauseYouListenTracks
        } else {
            _becauseYouListenTracks.value = emptyList()
        }
    }

    private fun observeNetworkChanges() {
        viewModelScope.launch {
            var isFirstEmission = true
            NetworkUtil.observeConnectivity(context).collect { connected ->
                val wasFirst = isFirstEmission
                isFirstEmission = false
                if (!connected) {
                    _isOffline.value = true
                    _isLoading.value = false
                } else {
                    val wasOffline = _isOffline.value
                    _isOffline.value = false
                    val hasExistingData = _feedData.value.trendingTracks.isNotEmpty() ||
                        _feedData.value.trendingAlbums.isNotEmpty() ||
                        _feedData.value.popularArtists.isNotEmpty()
                    when (
                        HomeConnectivityReloadPolicy.decideAction(
                            isFirstEmission = wasFirst,
                            connected = true,
                            wasOffline = wasOffline,
                            hasExistingData = hasExistingData,
                            isLoadFeedActive = loadFeedJob?.isActive == true,
                        )
                    ) {
                        HomeConnectivityAction.NO_OP -> Unit
                        HomeConnectivityAction.RELOAD_ON_RECONNECT -> {
                            loadFeed(force = true, category = null)
                            refreshPersonalizationState()
                        }
                        HomeConnectivityAction.LOAD_SOFT -> {
                            loadFeed(force = false, category = null)
                        }
                    }
                }
            }
        }
    }

    fun selectBackupFilterMode(mode: OfflineBackupFilterMode) {
        _offlineBackupFilter.value = OfflineBackupFilterState(mode = mode, selectedValue = null)
    }

    fun selectBackupFilterValue(value: String?) {
        val current = _offlineBackupFilter.value
        val nextValue = if (current.selectedValue.equals(value, ignoreCase = true)) null else value
        _offlineBackupFilter.value = current.copy(selectedValue = nextValue)
    }

    fun playOfflineBackup(
        startTrack: OnlineTrack? = null,
        shuffle: Boolean = false,
        playbackModel: PlaybackViewModel,
    ) {
        val visibleTracks = filteredOfflineBackupTracks.value.ifEmpty { offlineBackupTracks.value }
        if (visibleTracks.isEmpty()) return

        val queue = visibleTracks.map { track ->
            val localFile = downloadManager.getDownloadedFile(track)
            if (localFile != null && localFile.exists()) {
                OnlineSong(track, Uri.fromFile(localFile))
            } else {
                OnlineSong(track, Uri.parse("sounder://stream/${track.id}"))
            }
        }
        val targetSong = if (startTrack != null) {
            queue.firstOrNull { (it as? OnlineSong)?.onlineTrack?.id == startTrack.id } ?: queue.first()
        } else if (shuffle) {
            queue.random()
        } else {
            queue.first()
        }
        playbackModel.play(targetSong, queue, if (shuffle) ShuffleMode.ON else ShuffleMode.OFF)
    }

    private var loadFeedJob: Job? = null
    private var swrRefreshJob: Job? = null
    private var currentLoadedCategory: String? = null

    fun toggleTopChartsExpanded() {
        _isTopChartsExpanded.value = !_isTopChartsExpanded.value
    }

    fun loadFeed(force: Boolean = false, category: String? = null) {
        val hasExistingData = _feedData.value.trendingTracks.isNotEmpty() ||
            _feedData.value.trendingAlbums.isNotEmpty() ||
            _feedData.value.popularArtists.isNotEmpty()

        if (!force && currentLoadedCategory == category && hasExistingData) {
            _isLoading.value = false
            _isOffline.value = false
            return
        }

        if (force) {
            hasAdvancedRotationThisSession = false
            sessionRotationCursor = onlineSettings.seedRotationCursor
            lastLoadedSeedKey = null
        }

        // Fast offline check: if device has no connection and no cached data, avoid 30s timeouts
        if (!NetworkUtil.isConnected(context)) {
            if (!hasExistingData) {
                _isOffline.value = true
                _isLoading.value = false
                _isAwaitingInitialPersonalization.value = false
                _error.value = null
                return
            }
        }

        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        if (category == null && insightsEnabled && !hasExistingData) {
            _isAwaitingInitialPersonalization.value = true
        }

        loadFeedJob?.cancel()
        loadFeedJob = viewModelScope.launch {
            _isLoading.value = true
            _isOffline.value = false
            _error.value = null
            try {
                if (!insightsEnabled) {
                    withContext(Dispatchers.IO) { snapshotCache.clear() }
                }

                if (category != null) {
                    _isAwaitingInitialPersonalization.value = false
                    val feed = repository.getHomeFeed(category = category, forceRefresh = force)
                    currentLoadedCategory = category
                    _feedData.value = feed
                    rebuildQuickAccess(feed)
                    refreshBecauseYouListen(_recentRecords.value)
                    if (feed.trendingTracks.isEmpty() && feed.trendingAlbums.isEmpty() && feed.popularArtists.isEmpty()) {
                        if (!NetworkUtil.isConnected(context)) {
                            _isOffline.value = true
                        } else {
                            _error.value = "No se pudieron cargar las tendencias"
                        }
                    }
                    return@launch
                }

                val initialRecords = _recentRecords.value.ifEmpty {
                    withContext(Dispatchers.IO) { playbackRecordDao.getRecentRecords(500) }
                        .also { loaded ->
                            if (_recentRecords.value.isEmpty() && loaded.isNotEmpty()) {
                                _recentRecords.value = loaded
                            }
                        }
                }
                val initialOnlineFavs = _onlineFavoritedTracks.value.ifEmpty {
                    withContext(Dispatchers.IO) {
                        val entities = onlinePlaylistTrackDao.getAll()
                        entities
                            .filter { MusicViewModel.isFavoritesPlaylistName(context, it.playlistName) }
                            .ifEmpty { entities }
                            .distinctBy { it.trackId.ifBlank { it.songUid } }
                            .map { entity ->
                                OnlineTrack(
                                    id = entity.trackId,
                                    title = entity.title,
                                    artist = entity.artist,
                                    album = entity.album,
                                    durationMs = entity.durationMs,
                                    artworkUrl = entity.artworkUrl,
                                    isStudioTrack = OnDeviceAffinityEngine.isYoutubeVideoId(entity.trackId),
                                )
                            }
                    }.also { loaded ->
                        if (_onlineFavoritedTracks.value.isEmpty() && loaded.isNotEmpty()) {
                            _onlineFavoritedTracks.value = loaded
                        }
                    }
                }
                val favTracks = withContext(Dispatchers.Default) {
                    collectAllFavoritedTracks().ifEmpty { initialOnlineFavs }
                }
                val signals = loadLocalSignalInputs(initialRecords, favTracks, _downloadedTracks.value)
                val nowMs = System.currentTimeMillis()
                val exclusionFilter = exclusionManager.filter.value
                val (currentTimeOfDay, currentDayOfWeek) = PlaybackRecord.currentContext(nowMs)

                startupGateCoordinator.executeStartupLoad(
                    hasExistingData = hasExistingData,
                    force = force,
                    insightsEnabled = insightsEnabled,
                    hasLocalSignals = signals.hasAnySignals,
                    readFreshSnapshot = {
                        withContext(Dispatchers.IO) { snapshotCache.readFresh() }
                    },
                    fetchCatalogFeed = {
                        repository.getHomeFeed(category = null, forceRefresh = force)
                    },
                    fetchPersonalization = {
                        val seedPlan = resolveSeedPlan(
                            signals = signals,
                            insightsEnabled = insightsEnabled,
                            nowMs = nowMs,
                            exclusionFilter = exclusionFilter,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            allowAdvanceRotation = true,
                        )
                        executePersonalizationPass(seedPlan, signals, exclusionFilter)
                    },
                    writeSnapshot = { snap ->
                        withContext(Dispatchers.IO) { snapshotCache.write(snap) }
                    },
                    onAwaitingPersonalizationChanged = { awaiting ->
                        _isAwaitingInitialPersonalization.value = awaiting
                    },
                    onHydratedFromSnapshot = { snapshot ->
                        val activeFilter = exclusionManager.filter.value
                        val liveSeedPlan = resolveSeedPlan(
                            signals = signals,
                            insightsEnabled = insightsEnabled,
                            nowMs = nowMs,
                            exclusionFilter = activeFilter,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            allowAdvanceRotation = false,
                        )
                        val hydratedPayload = HomePersonalizationPayload(
                            seedKey = liveSeedPlan.seedKey,
                            becauseYouListenArtist = snapshot.becauseYouListenArtist,
                            becauseYouListenTracks = activeFilter.filterTracks(snapshot.becauseYouListenTracks),
                            multiSeedDiscoveryTracks = activeFilter.filterTracks(snapshot.multiSeedDiscoveryTracks),
                            favoriteArtistTracks = activeFilter.filterTracks(snapshot.favoriteArtistTracks),
                            heroTimeRadioTracks = activeFilter.filterTracks(snapshot.heroTimeRadioTracks),
                            artistRecommendedAlbums = activeFilter.filterAlbums(snapshot.artistRecommendedAlbums),
                            recommendedPopularArtists = activeFilter.filterArtists(snapshot.recommendedPopularArtists),
                        )
                        applyPersonalizationPayload(hydratedPayload)
                        currentLoadedCategory = null
                        _feedData.value = snapshot.feedData
                        rebuildQuickAccess(snapshot.feedData, signals.records)
                    },
                    onResolvedAtomic = { feed, personal ->
                        if (personal != null) {
                            applyPersonalizationPayload(personal)
                        }
                        currentLoadedCategory = null
                        _feedData.value = feed
                        rebuildQuickAccess(feed, signals.records)
                        if (personal == null && !signals.hasAnySignals) {
                            refreshBecauseYouListen(signals.records)
                        }
                    },
                    onStaleWhileRevalidateRefresh = {
                        launchSilentSnapshotRefresh(
                            signals = signals,
                            insightsEnabled = insightsEnabled,
                            exclusionFilter = exclusionFilter,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                        )
                    },
                )

                val currentFeed = _feedData.value
                if (currentFeed.trendingTracks.isEmpty() && currentFeed.trendingAlbums.isEmpty() && currentFeed.popularArtists.isEmpty() && _heroSpotlight.value == null) {
                    if (!NetworkUtil.isConnected(context)) {
                        _isOffline.value = true
                    } else {
                        _error.value = "No se pudieron cargar las tendencias"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Error loading home feed")
                if (!NetworkUtil.isConnected(context)) {
                    _isOffline.value = true
                } else {
                    _error.value = e.message ?: "Error al cargar tendencias"
                }
            } finally {
                _isAwaitingInitialPersonalization.value = false
                _isLoading.value = false
            }
        }
    }

    private fun launchSilentSnapshotRefresh(
        signals: LocalSignalInputs,
        insightsEnabled: Boolean,
        exclusionFilter: RecommendationExclusionFilter,
        currentTimeOfDay: Int,
        currentDayOfWeek: Int,
    ) {
        if (!insightsEnabled || !NetworkUtil.isConnected(context)) return
        swrRefreshJob?.cancel()
        swrRefreshJob = viewModelScope.launch {
            try {
                val nowMs = System.currentTimeMillis()
                coroutineScope {
                    val feedDeferred = async {
                        repository.getHomeFeed(category = null, forceRefresh = true)
                    }
                    val personalDeferred = async {
                        withTimeoutOrNull(HomeStartupGateCoordinator.DEFAULT_PERSONALIZATION_TIMEOUT_MS) {
                            val seedPlan = resolveSeedPlan(
                                signals = signals,
                                insightsEnabled = true,
                                nowMs = nowMs,
                                exclusionFilter = exclusionFilter,
                                currentTimeOfDay = currentTimeOfDay,
                                currentDayOfWeek = currentDayOfWeek,
                                allowAdvanceRotation = false,
                            )
                            executePersonalizationPass(seedPlan, signals, exclusionFilter)
                        }
                    }
                    val feed = feedDeferred.await()
                    val personal = personalDeferred.await()
                    if (currentLoadedCategory != null) return@coroutineScope
                    if (personal != null) {
                        applyPersonalizationPayload(personal)
                        val snapshot = HomeFeedSnapshot(
                            savedAtMs = nowMs,
                            locale = HomeFeedSnapshotCache.currentLocaleKey(),
                            becauseYouListenArtist = personal.becauseYouListenArtist,
                            becauseYouListenTracks = personal.becauseYouListenTracks,
                            multiSeedDiscoveryTracks = personal.multiSeedDiscoveryTracks,
                            favoriteArtistTracks = personal.favoriteArtistTracks,
                            heroTimeRadioTracks = personal.heroTimeRadioTracks,
                            artistRecommendedAlbums = personal.artistRecommendedAlbums,
                            recommendedPopularArtists = personal.recommendedPopularArtists,
                            feedData = feed,
                        )
                        if (snapshot.hasPersonalizedContent()) {
                            withContext(Dispatchers.IO) { snapshotCache.write(snapshot) }
                        }
                    }
                    if (feed.trendingTracks.isNotEmpty() || feed.trendingAlbums.isNotEmpty() || feed.popularArtists.isNotEmpty()) {
                        _feedData.value = feed
                        rebuildQuickAccess(feed, _recentRecords.value.ifEmpty { signals.records })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Silent SWR snapshot refresh failed")
            }
        }
    }

    private data class PersonalizedSectionsResult(
        val trendingAlbums: List<OnlineAlbumSummary>,
        val heroSpotlight: HeroSpotlightState?,
        val quickPicks: List<OnlineTrack>,
        val personalTrends: List<OnlineTrack>,
        val insightsEnabled: Boolean,
        val missingArtwork: List<OnlineTrack>,
    )

    private fun rebuildQuickAccess(
        feed: HomeFeedData,
        records: List<PlaybackRecord> = _recentRecords.value,
        debounceMs: Long = 0L,
    ) {
        val favoritesHeaderTitle = context.getString(org.nov0caina.sounder.R.string.home_quick_favorites)
        val favoritesHeaderSubtitle = context.getString(org.nov0caina.sounder.R.string.lbl_favorites_playlist)
        val favTracks = collectAllFavoritedTracks()
        val downloadedTracks = _downloadedTracks.value
        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        val exclusionFilter = exclusionManager.filter.value
        val becauseYouListenTracks = _becauseYouListenTracks.value
        val favoriteArtistTracks = _favoriteArtistTracks.value
        val artistRecommendedAlbums = _artistRecommendedAlbums.value
        val heroTimeRadioTracks = _heroTimeRadioTracks.value
        val multiSeedDiscoveryTracks = _multiSeedDiscoveryTracks.value

        quickAccessRebuildJob?.cancel()
        personalizedSectionsRebuildJob?.cancel()
        quickAccessRebuildJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val nowMs = System.currentTimeMillis()
            val (currentTimeOfDay, currentDayOfWeek) = PlaybackRecord.currentContext(nowMs)
            lastPersonalizationInsightsEnabled = insightsEnabled
            lastPersonalizationTimeBucket = currentTimeOfDay to currentDayOfWeek
            val (quickAccessList, sections) = withContext(Dispatchers.Default) {
                val combinedSnapshot =
                    if (insightsEnabled && (records.isNotEmpty() || favTracks.isNotEmpty() || downloadedTracks.isNotEmpty())) {
                        OnDeviceAffinityEngine.buildSnapshot(
                            records = records,
                            favoritedTracks = favTracks,
                            downloadedTracks = downloadedTracks,
                            nowMs = nowMs,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            insightsEnabled = true,
                            exclusionFilter = exclusionFilter,
                        )
                    } else {
                        null
                    }
                val recordsOnlySnapshot =
                    if (insightsEnabled && records.isNotEmpty()) {
                        OnDeviceAffinityEngine.buildSnapshot(
                            records = records,
                            nowMs = nowMs,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            insightsEnabled = true,
                            exclusionFilter = exclusionFilter,
                        )
                    } else {
                        null
                    }

                val qaList = buildList {
                    add(
                        QuickAccessItem(
                            id = "quick_favorites",
                            title = favoritesHeaderTitle,
                            subtitle = favoritesHeaderSubtitle,
                            iconRes = org.nov0caina.sounder.R.drawable.ic_favorite_24,
                            isFavorites = true,
                        )
                    )
                    val selectedTracks = scoreAndSelectQuickAccessTracks(
                        records = records,
                        feed = feed,
                        currentTimeOfDay = currentTimeOfDay,
                        currentDayOfWeek = currentDayOfWeek,
                        insightsEnabled = insightsEnabled,
                        maxTracks = 5,
                        exclusionFilter = exclusionFilter,
                        favoritedTracks = favTracks,
                        downloadedTracks = downloadedTracks,
                        nowMs = nowMs,
                        precomputedSnapshot = combinedSnapshot,
                    ).map(::enrichTrackArtwork)
                    for (track in selectedTracks) {
                        add(
                            QuickAccessItem(
                                id = "track_${track.id}",
                                title = track.title,
                                subtitle = track.artist,
                                imageUrl = track.artworkUrl,
                                track = track,
                            )
                        )
                    }
                }
                val quickAccessTrackIds = qaList
                    .mapNotNull { it.track?.id }
                    .filter { it.isNotBlank() }
                    .toSet()

                val sections = computePersonalizedSectionsOffMain(
                    feed = feed,
                    records = records,
                    quickAccessTracks = qaList.mapNotNull { it.track },
                    quickAccessTrackIds = quickAccessTrackIds,
                    becauseYouListenTracks = becauseYouListenTracks,
                    favoriteArtistTracks = favoriteArtistTracks,
                    artistRecommendedAlbums = artistRecommendedAlbums,
                    heroTimeRadioTracks = heroTimeRadioTracks,
                    multiSeedDiscoveryTracks = multiSeedDiscoveryTracks,
                    favTracks = favTracks,
                    downloadedTracks = downloadedTracks,
                    insightsEnabled = insightsEnabled,
                    exclusionFilter = exclusionFilter,
                    currentTimeOfDay = currentTimeOfDay,
                    currentDayOfWeek = currentDayOfWeek,
                    nowMs = nowMs,
                    recordsOnlySnapshot = recordsOnlySnapshot,
                    combinedSnapshot = combinedSnapshot,
                )
                qaList to sections
            }

            _quickAccessItems.value = quickAccessList
            applyPersonalizedSectionsResult(sections)
        }
    }

    private fun rebuildPersonalizedFeedSections(
        feed: HomeFeedData = _feedData.value,
        records: List<PlaybackRecord> = _recentRecords.value,
        debounceMs: Long = 0L,
    ) {
        val quickAccessTracks = _quickAccessItems.value.mapNotNull { it.track }
        val quickAccessTrackIds = quickAccessTracks
            .map { it.id }
            .filter { it.isNotBlank() }
            .toSet()
        val favTracks = collectAllFavoritedTracks()
        val downloadedTracks = _downloadedTracks.value
        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        val exclusionFilter = exclusionManager.filter.value
        val becauseYouListenTracks = _becauseYouListenTracks.value
        val favoriteArtistTracks = _favoriteArtistTracks.value
        val artistRecommendedAlbums = _artistRecommendedAlbums.value
        val heroTimeRadioTracks = _heroTimeRadioTracks.value
        val multiSeedDiscoveryTracks = _multiSeedDiscoveryTracks.value

        personalizedSectionsRebuildJob?.cancel()
        personalizedSectionsRebuildJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val nowMs = System.currentTimeMillis()
            val (currentTimeOfDay, currentDayOfWeek) = PlaybackRecord.currentContext(nowMs)
            val sections = withContext(Dispatchers.Default) {
                val combinedSnapshot =
                    if (insightsEnabled && (records.isNotEmpty() || favoriteArtistTracks.isNotEmpty() || becauseYouListenTracks.isNotEmpty() || multiSeedDiscoveryTracks.isNotEmpty() || favTracks.isNotEmpty() || downloadedTracks.isNotEmpty())) {
                        OnDeviceAffinityEngine.buildSnapshot(
                            records = records,
                            favoritedTracks = favTracks,
                            downloadedTracks = downloadedTracks,
                            nowMs = nowMs,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            insightsEnabled = true,
                            exclusionFilter = exclusionFilter,
                        )
                    } else {
                        null
                    }
                val recordsOnlySnapshot =
                    if (insightsEnabled && records.isNotEmpty()) {
                        OnDeviceAffinityEngine.buildSnapshot(
                            records = records,
                            nowMs = nowMs,
                            currentTimeOfDay = currentTimeOfDay,
                            currentDayOfWeek = currentDayOfWeek,
                            insightsEnabled = true,
                            exclusionFilter = exclusionFilter,
                        )
                    } else {
                        null
                    }
                computePersonalizedSectionsOffMain(
                    feed = feed,
                    records = records,
                    quickAccessTracks = quickAccessTracks,
                    quickAccessTrackIds = quickAccessTrackIds,
                    becauseYouListenTracks = becauseYouListenTracks,
                    favoriteArtistTracks = favoriteArtistTracks,
                    artistRecommendedAlbums = artistRecommendedAlbums,
                    heroTimeRadioTracks = heroTimeRadioTracks,
                    multiSeedDiscoveryTracks = multiSeedDiscoveryTracks,
                    favTracks = favTracks,
                    downloadedTracks = downloadedTracks,
                    insightsEnabled = insightsEnabled,
                    exclusionFilter = exclusionFilter,
                    currentTimeOfDay = currentTimeOfDay,
                    currentDayOfWeek = currentDayOfWeek,
                    nowMs = nowMs,
                    recordsOnlySnapshot = recordsOnlySnapshot,
                    combinedSnapshot = combinedSnapshot,
                )
            }
            applyPersonalizedSectionsResult(sections)
        }
    }

    private fun computePersonalizedSectionsOffMain(
        feed: HomeFeedData,
        records: List<PlaybackRecord>,
        quickAccessTracks: List<OnlineTrack>,
        quickAccessTrackIds: Set<String>,
        becauseYouListenTracks: List<OnlineTrack>,
        favoriteArtistTracks: List<OnlineTrack>,
        artistRecommendedAlbums: List<OnlineAlbumSummary>,
        heroTimeRadioTracks: List<OnlineTrack>,
        multiSeedDiscoveryTracks: List<OnlineTrack>,
        favTracks: List<OnlineTrack>,
        downloadedTracks: List<OnlineTrack>,
        insightsEnabled: Boolean,
        exclusionFilter: RecommendationExclusionFilter,
        currentTimeOfDay: Int,
        currentDayOfWeek: Int,
        nowMs: Long,
        recordsOnlySnapshot: AffinitySnapshot?,
        combinedSnapshot: AffinitySnapshot?,
    ): PersonalizedSectionsResult {
        val trendingAlbums = blendTrendingAlbums(
            artistAlbums = artistRecommendedAlbums,
            catalogTrendingAlbums = feed.trendingAlbums,
            insightsEnabled = insightsEnabled,
            exclusionFilter = exclusionFilter,
        )

        val heroState = selectHeroSpotlight(
            records = records,
            becauseYouListenTracks = becauseYouListenTracks,
            favoriteArtistTracks = favoriteArtistTracks,
            feed = feed,
            currentTimeOfDay = currentTimeOfDay,
            currentDayOfWeek = currentDayOfWeek,
            insightsEnabled = insightsEnabled,
            exclusionFilter = exclusionFilter,
            timeBucketDiscoveryTracks = heroTimeRadioTracks,
            quickAccessTrackIds = quickAccessTrackIds,
            nowMs = nowMs,
            precomputedSnapshot = recordsOnlySnapshot,
        )?.let { state ->
            state.copy(track = enrichTrackArtwork(state.track))
        }

        val excludedFromQuickPicks = buildSet {
            addAll(quickAccessTrackIds)
            heroState?.track?.id?.takeIf { it.isNotBlank() }?.let(::add)
        }
        val picks = buildPersonalizedQuickPicks(
            records = records,
            favoriteAndContextualTracks = favoriteArtistTracks + becauseYouListenTracks,
            catalogQuickPicks = feed.quickPicks,
            insightsEnabled = insightsEnabled,
            exclusionFilter = exclusionFilter,
            discoveryTracks = multiSeedDiscoveryTracks,
            excludeTrackIds = excludedFromQuickPicks,
            maxPerArtist = 2,
            favoritedTracks = favTracks,
            downloadedTracks = downloadedTracks,
            nowMs = nowMs,
            precomputedSnapshot = combinedSnapshot,
        ).map(::enrichTrackArtwork)

        val personalTrends = buildUserTopTrends(
            records = records,
            insightsEnabled = insightsEnabled,
            maxTracks = 20,
            exclusionFilter = exclusionFilter,
            nowMs = nowMs,
            precomputedSnapshot = recordsOnlySnapshot,
        ).map(::enrichTrackArtwork)

        val missingArtwork = collectTracksMissingArtwork(
            quickAccess = quickAccessTracks,
            quickPicks = picks,
            topTrends = personalTrends,
            heroTrack = heroState?.track,
        )
        return PersonalizedSectionsResult(
            trendingAlbums = trendingAlbums,
            heroSpotlight = heroState,
            quickPicks = picks,
            personalTrends = personalTrends,
            insightsEnabled = insightsEnabled,
            missingArtwork = missingArtwork,
        )
    }

    private fun applyPersonalizedSectionsResult(result: PersonalizedSectionsResult) {
        _personalizedTrendingAlbums.value = result.trendingAlbums
        _heroSpotlight.value = result.heroSpotlight
        _personalizedQuickPicks.value = result.quickPicks
        _userTopTrends.value = result.personalTrends
        _isShowingPersonalTrends.value = result.insightsEnabled && result.personalTrends.isNotEmpty()
        scheduleArtworkLookupIfMissing(result.missingArtwork)
    }

    private fun enrichTrackArtwork(track: OnlineTrack): OnlineTrack {
        val sanitized = sanitizeTrackArtwork(
            track = track,
            isLocalPathAvailable = CoverUriValidator::isLocalCoverPathAvailable,
            isArtworkUriAvailable = { uri -> CoverUriValidator.isArtworkUriAvailable(context, uri) },
        )
        if (!sanitized.artworkUrl.isNullOrBlank() || !sanitized.localCoverPath.isNullOrBlank()) {
            return sanitized
        }

        val normKey = artworkLookupKey(sanitized)
        val cachedUrl = resolvedArtworkCache[normKey]
        if (!cachedUrl.isNullOrBlank()) {
            return sanitized.copy(artworkUrl = cachedUrl)
        }

        StreamingCacheManager.findCachedCoverFile(sanitized.id)
            ?.takeIf { it.exists() && it.length() > 0L }
            ?.let { cachedCover ->
                return sanitized.copy(localCoverPath = cachedCover.absolutePath)
            }

        downloadManager.getDownloadedFile(sanitized)?.takeIf { it.exists() }?.let { downloadedFile ->
            findCompanionCoverFile(downloadedFile.parentFile, downloadedFile.nameWithoutExtension)?.let { coverFile ->
                return sanitized.copy(localCoverPath = coverFile.absolutePath)
            }
        }

        downloadManager.findSongInLibrary(sanitized)?.let { libSong ->
            libSong.cover?.id?.takeIf { it.isNotBlank() }?.let { coverId ->
                val coverUri = CoverProvider.CONTENT_URI
                    .buildUpon()
                    .appendPath(coverId)
                    .build()
                    .toString()
                if (CoverUriValidator.isArtworkUriAvailable(context, coverUri)) {
                    return sanitized.copy(artworkUrl = coverUri)
                }
            }
            MediaDeletionUtil.resolveSongFile(context, libSong)?.let { songFile ->
                findCompanionCoverFile(songFile.parentFile, songFile.nameWithoutExtension)?.let { coverFile ->
                    return sanitized.copy(localCoverPath = coverFile.absolutePath)
                }
            }
        }

        val catalogPool = _feedData.value.quickPicks +
            _feedData.value.trendingTracks +
            _favoriteArtistTracks.value +
            _becauseYouListenTracks.value
        val catalogArtworkUrl = selectCatalogArtworkMatch(sanitized, catalogPool)
        if (!catalogArtworkUrl.isNullOrBlank()) {
            resolvedArtworkCache[normKey] = catalogArtworkUrl
            persistRecoveredArtworkIfNeeded(sanitized, catalogArtworkUrl)
            return sanitized.copy(artworkUrl = catalogArtworkUrl)
        }

        return sanitized
    }

    private fun persistRecoveredArtworkIfNeeded(track: OnlineTrack, resolvedUrl: String) {
        if (!CoverUriValidator.isRemoteUrl(resolvedUrl)) return
        if (track.title.isBlank() || track.artist.isBlank()) return
        val key = artworkLookupKey(track)
        if (!persistedArtworkKeys.add(key)) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                playbackRecordDao.updateStaleArtworkUrl(track.title, track.artist, resolvedUrl)
            } catch (e: CancellationException) {
                persistedArtworkKeys.remove(key)
                throw e
            } catch (e: Exception) {
                persistedArtworkKeys.remove(key)
                L.w(e, "Failed to persist recovered artwork URL for %s", track.title)
            }
        }
    }

    private fun findCompanionCoverFile(parentDir: File?, stem: String): File? {
        if (parentDir == null || !parentDir.exists()) return null
        return File(parentDir, "$stem.jpg").takeIf { it.exists() && it.length() > 0L }
            ?: File(parentDir, "cover.jpg").takeIf { it.exists() && it.length() > 0L }
    }

    private fun scheduleArtworkLookupIfMissing(tracks: List<OnlineTrack>) {
        if (tracks.isEmpty() || !NetworkUtil.isConnected(context)) return

        for (track in tracks) {
            val normKey = artworkLookupKey(track)
            if (!artworkLookupAttempts.tryBegin(normKey)) continue

            viewModelScope.launch {
                try {
                    val resolvedUrl = withContext(Dispatchers.IO) {
                        artworkLookupSemaphore.withPermit {
                            val query = "${track.title} ${track.artist}".trim()
                            val tracksResult = repository.querySongs(query)
                            selectBestOnlineArtworkMatch(track, tracksResult)
                        }
                    }
                    val resolved = !resolvedUrl.isNullOrBlank()
                    artworkLookupAttempts.onCompleted(
                        key = normKey,
                        resolved = resolved,
                        isConnected = NetworkUtil.isConnected(context),
                    )
                    if (!resolvedUrl.isNullOrBlank()) {
                        resolvedArtworkCache[normKey] = resolvedUrl
                        persistRecoveredArtworkIfNeeded(track, resolvedUrl)
                        rebuildQuickAccess(_feedData.value, _recentRecords.value)
                    }
                } catch (e: CancellationException) {
                    artworkLookupAttempts.onFailed(normKey)
                    throw e
                } catch (e: Exception) {
                    artworkLookupAttempts.onFailed(normKey)
                    L.w(e, "Failed background artwork lookup for %s", track.title)
                }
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
        val lookupId = if (track.id.contains("-") && track.id.length > 16) "" else track.id
        val streamInfo = repository.resolveStreamInfo(lookupId, title = track.title, artist = track.artist)
        if (streamInfo != null && streamInfo.url.isNotBlank()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
        }
        return toSong(track)
    }

    private suspend fun ensureAtLeast20Tracks(
        baseTracks: List<OnlineTrack>,
        fallbackCategory: String? = null,
        allowTrendingFallback: Boolean = false,
        seedTrack: OnlineTrack? = null,
    ): List<OnlineTrack> {
        if (baseTracks.size >= 20) return baseTracks
        val exclusionFilter = exclusionManager.filter.value
        val result = baseTracks.toMutableList()
        val seenIds = result.map { it.id }.toMutableSet()

        if (allowTrendingFallback) {
            val feed = _feedData.value
            for (t in feed.trendingTracks + feed.quickPicks) {
                if (!exclusionFilter.isTrackExcluded(t) && seenIds.add(t.id)) {
                    result.add(t)
                    if (result.size >= 25) return result
                }
            }

            if (result.size < 20 && NetworkUtil.isConnected(context)) {
                try {
                    val query = when {
                        !fallbackCategory.isNullOrBlank() -> "$fallbackCategory top hits"
                        else -> "Top 50 musica mundial"
                    }
                    val searchResult = repository.queryQuickCategorized(query)
                    for (t in searchResult.tracks) {
                        if (!exclusionFilter.isTrackExcluded(t) && seenIds.add(t.id)) {
                            result.add(t)
                            if (result.size >= 25) break
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Error fetching trending fallback tracks to reach 20")
                }
            }
            return result
        }

        // Personalized sections must NEVER inject national trendingTracks.
        // Complement strictly with native RDAMVM track radio or user's affine tracks.
        val seed = seedTrack ?: baseTracks.firstOrNull()
        if (seed != null && seed.artist.isNotBlank() && NetworkUtil.isConnected(context)) {
            try {
                val nativeRadio = repository.getTrackRadio(
                    seedTrack = seed,
                    maxTracks = 25,
                    exclusionFilter = exclusionFilter,
                )
                val radioCandidates = nativeRadio.ifEmpty {
                    repository.queryQuickCategorized("${seed.artist} radio").tracks
                }
                val filteredRadio = filterContextualRadioTracks(
                    seedTrack = seed,
                    candidates = radioCandidates,
                    maxTracks = 25,
                    exclusionFilter = exclusionFilter,
                )
                for (t in filteredRadio) {
                    if (seenIds.add(t.id)) {
                        result.add(t)
                        if (result.size >= 25) return result
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Error fetching contextual backfill tracks for %s", seed.artist)
            }
        }

        for (t in _multiSeedDiscoveryTracks.value + _favoriteArtistTracks.value + _becauseYouListenTracks.value + _personalizedQuickPicks.value) {
            if (isValidMusicTrack(t) && !exclusionFilter.isTrackExcluded(t) && seenIds.add(t.id)) {
                result.add(t)
                if (result.size >= 25) break
            }
        }
        return result
    }

    private suspend fun fetchContextualRadioTracks(seedTrack: OnlineTrack): List<OnlineTrack> {
        val collected = mutableListOf<OnlineTrack>()
        val seedArtist = seedTrack.artist.trim()
        val exclusionFilter = exclusionManager.filter.value

        if (NetworkUtil.isConnected(context) && (seedTrack.title.isNotBlank() || seedArtist.isNotBlank())) {
            try {
                val nativeRadio = repository.getTrackRadio(
                    seedTrack = seedTrack,
                    maxTracks = 25,
                    exclusionFilter = exclusionFilter,
                )
                collected.addAll(nativeRadio)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Watch-next RDAMVM radio failed for %s", seedTrack.title)
            }

            if (collected.size < 15 && seedArtist.isNotBlank()) {
                try {
                    val radioResult = repository.queryQuickCategorized("$seedArtist radio")
                    collected.addAll(radioResult.tracks)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Radio search fallback failed for %s", seedArtist)
                }
            }

            if (collected.size < 15 && seedArtist.isNotBlank()) {
                try {
                    val artistSearch = repository.queryQuickCategorized(seedArtist)
                    collected.addAll(artistSearch.tracks)
                    val artistId = artistSearch.artists.firstOrNull()?.id
                    if (collected.size < 15 && !artistId.isNullOrBlank()) {
                        val detail = repository.browseArtistOverview(artistId)
                        collected.addAll(detail.topSongs)
                        for (related in detail.relatedArtists.take(3)) {
                            if (collected.size >= 15) break
                            try {
                                val relResult = repository.queryQuickCategorized(related.name)
                                collected.addAll(relResult.tracks.take(4))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Fallback artist radio browse failed for %s", seedArtist)
                }
            }
        }

        // Offline or sparse backfill: stay strictly within user's affinity pools, NEVER trendingTracks
        val normSeedArtist = SongMatcher.normalizeArtist(seedArtist)
        val pool = _multiSeedDiscoveryTracks.value +
            _becauseYouListenTracks.value +
            _favoriteArtistTracks.value +
            _personalizedQuickPicks.value
        val sameArtistLocal = pool.filter { cand ->
            val normCand = SongMatcher.normalizeArtist(cand.artist)
            normCand.isNotEmpty() && normSeedArtist.isNotEmpty() &&
                (normCand == normSeedArtist || normCand.contains(normSeedArtist))
        }
        collected.addAll(sameArtistLocal)
        collected.addAll(_multiSeedDiscoveryTracks.value)
        collected.addAll(_becauseYouListenTracks.value)
        collected.addAll(_favoriteArtistTracks.value)
        collected.addAll(_personalizedQuickPicks.value)
        return collected
    }

    fun playRadioForTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        if (_loadingTrackId.value == track.id) return
        playbackJobCoordinator.cancelBackgroundWork()
        viewModelScope.launch {
            _loadingTrackId.value = track.id
            try {
                val targetSong = withContext(Dispatchers.Default) { resolveToPlayableSong(track) }
                playbackModel.play(targetSong, listOf(targetSong))
                val targetUid = targetSong.uid.toString()

                playbackJobCoordinator.launchQueueEnrichment(viewModelScope) {
                    val radioCandidates = fetchContextualRadioTracks(track)
                    val orderedTracks = filterContextualRadioTracks(
                        seedTrack = track,
                        candidates = radioCandidates,
                        maxTracks = 25,
                        exclusionFilter = exclusionManager.filter.value,
                    )
                    val extraTracks = orderedTracks.filter { it.id != track.id }
                    if (extraTracks.isEmpty()) return@launchQueueEnrichment
                    val extraSongs = withContext(Dispatchers.Default) { extraTracks.map { toSong(it) } }
                    if (isSameActiveTrack(playbackModel.song.value, track.id, targetUid)) {
                        playbackModel.addToQueue(extraSongs)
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.e(e, "Error starting contextual radio for %s", track.title)
            } finally {
                if (_loadingTrackId.value == track.id) {
                    _loadingTrackId.value = null
                }
            }
        }
    }

    fun playTrackWithQueue(
        track: OnlineTrack,
        sectionTracks: List<OnlineTrack>,
        playbackModel: PlaybackViewModel,
        allowTrendingFallback: Boolean = false,
    ) {
        if (_loadingTrackId.value == track.id) return
        playbackJobCoordinator.cancelBackgroundWork()
        viewModelScope.launch {
            _loadingTrackId.value = track.id
            try {
                val (targetSong, immediateQueue) = withContext(Dispatchers.Default) {
                    val resolved = resolveToPlayableSong(track)
                    val queue = sectionTracks.map { t ->
                        if (t.id == track.id) resolved else toSong(t)
                    }
                    val finalQueue = if (queue.any { it.uid.toString() == resolved.uid.toString() }) {
                        queue
                    } else {
                        listOf(resolved) + queue
                    }
                    resolved to finalQueue
                }

                playbackModel.play(targetSong, immediateQueue)
                val targetUid = targetSong.uid.toString()

                playbackJobCoordinator.scheduleTrackPrefetch(
                    scope = viewModelScope,
                    tracks = sectionTracks,
                    currentTrackId = track.id,
                    downloadManager = downloadManager,
                    streamingCacheManager = streamingCacheManager,
                    repository = repository,
                )

                if (sectionTracks.size < 20) {
                    val existingIds = sectionTracks.map { it.id }.toHashSet().apply { add(track.id) }
                    playbackJobCoordinator.launchQueueEnrichment(viewModelScope) {
                        val enrichedTracks = ensureAtLeast20Tracks(
                            baseTracks = sectionTracks,
                            fallbackCategory = currentLoadedCategory,
                            allowTrendingFallback = allowTrendingFallback,
                            seedTrack = track,
                        )
                        val extraTracks = enrichedTracks.filter { it.id !in existingIds }
                        if (extraTracks.isEmpty()) return@launchQueueEnrichment
                        val extraSongs = withContext(Dispatchers.Default) { extraTracks.map { toSong(it) } }
                        if (isSameActiveTrack(playbackModel.song.value, track.id, targetUid)) {
                            playbackModel.addToQueue(extraSongs)
                            if (selectUpcomingTracksForPrefetch(sectionTracks, track.id).isEmpty()) {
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
                L.e(e, "Error playing track %s with queue", track.title)
            } finally {
                if (_loadingTrackId.value == track.id) {
                    _loadingTrackId.value = null
                }
            }
        }
    }

    fun playTrendingTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        val ordered = buildOrderedSectionQueue(track, filteredTrendingTracks.value)
        playTrackWithQueue(track, ordered, playbackModel, allowTrendingFallback = true)
    }

    fun playHeroSpotlight(spotlight: HeroSpotlightState, playbackModel: PlaybackViewModel) {
        if (spotlight.isPersonalized) {
            playRadioForTrack(spotlight.track, playbackModel)
        } else {
            playTrendingTrack(spotlight.track, playbackModel)
        }
    }

    fun playTopChartsTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        if (_isShowingPersonalTrends.value && _userTopTrends.value.isNotEmpty()) {
            val ordered = buildOrderedSectionQueue(track, _userTopTrends.value)
            playTrackWithQueue(track, ordered, playbackModel, allowTrendingFallback = false)
        } else {
            playTrendingTrack(track, playbackModel)
        }
    }

    fun playQuickPickTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        val picks = _personalizedQuickPicks.value.take(24)
        val ordered = buildOrderedSectionQueue(track, picks)
        playTrackWithQueue(track, ordered, playbackModel, allowTrendingFallback = false)
    }

    fun playQuickAccessTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        playRadioForTrack(track, playbackModel)
    }

    fun playBecauseYouListenTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        val ordered = buildOrderedSectionQueue(track, _becauseYouListenTracks.value)
        playTrackWithQueue(track, ordered, playbackModel, allowTrendingFallback = false)
    }

    fun playTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        val picks = _personalizedQuickPicks.value.ifEmpty { _feedData.value.quickPicks }
        val userTrends = _userTopTrends.value
        val feed = _feedData.value
        when {
            picks.any { it.id == track.id } -> playQuickPickTrack(track, playbackModel)
            _becauseYouListenTracks.value.any { it.id == track.id } -> playBecauseYouListenTrack(track, playbackModel)
            userTrends.any { it.id == track.id } -> playTopChartsTrack(track, playbackModel)
            feed.trendingTracks.any { it.id == track.id } -> playTrendingTrack(track, playbackModel)
            else -> playRadioForTrack(track, playbackModel)
        }
    }

    fun playArtist(artist: OnlineArtistSummary, playbackModel: PlaybackViewModel) {
        val artistLoadingKey = "artist:${artist.id.ifBlank { artist.name }}"
        if (_loadingTrackId.value == artistLoadingKey) return
        viewModelScope.launch {
            _loadingTrackId.value = artistLoadingKey
            try {
                val resolvedId = if (artist.id.isBlank() && artist.name.isNotBlank()) {
                    val results = repository.queryCategorized(artist.name)
                    results.artists.firstOrNull()?.id ?: ""
                } else {
                    artist.id
                }
                if (resolvedId.isNotBlank()) {
                    val detail = repository.browseArtist(resolvedId)
                    var artistTracks = detail.topSongs
                    if (artistTracks.size < 20) {
                        try {
                            val searchResult = repository.queryCategorized("${detail.name} songs")
                            val combined = artistTracks.toMutableList()
                            for (t in searchResult.tracks) {
                                if (combined.none { it.id == t.id }) {
                                    combined.add(t)
                                    if (combined.size >= 25) break
                                }
                            }
                            artistTracks = combined
                        } catch (e: Exception) {
                            L.w(e, "Error fetching artist tracks")
                        }
                    }
                    val firstTrack = artistTracks.firstOrNull() ?: return@launch
                    playTrackWithQueue(firstTrack, artistTracks, playbackModel)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.e(e, "Error playing artist %s", artist.name)
            } finally {
                if (_loadingTrackId.value == artistLoadingKey) {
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
                if (streamingCacheManager.isTrackFullyCached(track.id)) {
                    val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
                    val cachedSong = OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse("sounder://stream/${track.id}"))
                    playbackModel.addToQueue(cachedSong)
                    onEnqueued?.invoke()
                    return@launch
                }
                val lookupId = if (track.id.contains("-") && track.id.length > 16) "" else track.id
        val streamInfo = repository.resolveStreamInfo(lookupId, title = track.title, artist = track.artist)
                if (streamInfo != null && streamInfo.url.isNotBlank()) {
                    val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
                    val onlineSong = OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
                    playbackModel.addToQueue(onlineSong)
                    onEnqueued?.invoke()
                } else {
                    L.w("Failed to resolve stream for track %s to enqueue", track.id)
                }
            } catch (e: Exception) {
                L.e(e, "Error resolving online track %s for queue", track.title)
            }
        }
    }

    fun downloadTrack(track: OnlineTrack) {
        downloadManager.enqueue(track)
    }

    fun isDownloaded(track: OnlineTrack): Boolean = downloadManager.isDownloaded(track)

    fun isDownloaded(trackId: String): Boolean = downloadManager.isDownloaded(trackId)

    fun isEnqueuedOrDownloading(track: OnlineTrack): Boolean = downloadManager.isEnqueuedOrDownloading(track)

    fun isEnqueuedOrDownloading(trackId: String): Boolean = downloadManager.isEnqueuedOrDownloading(trackId)

    fun recordRecentArtist(artist: OnlineArtistSummary) {
        viewModelScope.launch {
            repository.recordRecentArtist(artist)
        }
    }

    companion object {
        private const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L
        internal const val INITIAL_PERSONALIZATION_TIMEOUT_MS = 4500L
        private const val REACTIVE_REBUILD_DEBOUNCE_MS = 60L

        internal fun artworkLookupKey(track: OnlineTrack): String =
            "${SongMatcher.normalizeTitle(track.title)}|${SongMatcher.normalizeArtist(track.artist)}"

        /**
         * Strips dead local cover paths and dead local `CoverProvider` / `file://` URIs so
         * tracks whose underlying local album/song was deleted fall through to online artwork
         * recovery instead of passing broken URIs to Coil.
         */
        internal fun sanitizeTrackArtwork(
            track: OnlineTrack,
            isLocalPathAvailable: (String) -> Boolean,
            isArtworkUriAvailable: (String) -> Boolean,
        ): OnlineTrack {
            val validLocalPath = track.localCoverPath?.takeIf { it.isNotBlank() && isLocalPathAvailable(it) }
            val validArtworkUrl = track.artworkUrl?.takeIf { it.isNotBlank() && isArtworkUriAvailable(it) }
            return if (validLocalPath == track.localCoverPath && validArtworkUrl == track.artworkUrl) {
                track
            } else {
                track.copy(artworkUrl = validArtworkUrl, localCoverPath = validLocalPath)
            }
        }

        internal fun selectCatalogArtworkMatch(
            track: OnlineTrack,
            catalogPool: List<OnlineTrack>,
        ): String? =
            catalogPool.firstOrNull { candidate ->
                CoverUriValidator.isRemoteUrl(candidate.artworkUrl) &&
                    (candidate.id == track.id ||
                        SongMatcher.matches(candidate.title, candidate.artist, track.title, track.artist))
            }?.artworkUrl

        internal fun selectBestOnlineArtworkMatch(
            track: OnlineTrack,
            candidates: List<OnlineTrack>,
        ): String? =
            candidates.firstOrNull { candidate ->
                CoverUriValidator.isRemoteUrl(candidate.artworkUrl) &&
                    (candidate.id == track.id ||
                        SongMatcher.matches(candidate.title, candidate.artist, track.title, track.artist))
            }?.artworkUrl

        internal fun collectTracksMissingArtwork(
            quickAccess: List<OnlineTrack>,
            quickPicks: List<OnlineTrack>,
            topTrends: List<OnlineTrack>,
            heroTrack: OnlineTrack?,
        ): List<OnlineTrack> {
            val combined = buildList {
                addAll(quickAccess)
                addAll(quickPicks)
                addAll(topTrends)
                if (heroTrack != null) add(heroTrack)
            }
            val seenKeys = mutableSetOf<String>()
            val missing = mutableListOf<OnlineTrack>()
            for (track in combined) {
                if (
                    track.artworkUrl.isNullOrBlank() &&
                    track.localCoverPath.isNullOrBlank() &&
                    track.title.isNotBlank() &&
                    seenKeys.add(artworkLookupKey(track))
                ) {
                    missing.add(track)
                }
            }
            return missing
        }

        internal fun selectQuickAccessTracks(
            feed: HomeFeedData,
            maxTracks: Int = 5,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineTrack> {
            val seenIds = mutableSetOf<String>()
            val result = mutableListOf<OnlineTrack>()
            for (track in feed.quickPicks + feed.trendingTracks) {
                if (track.id.isBlank()) continue
                if (InnerTubeParser.hasMonthlyAudienceMetric(track.artist) || InnerTubeParser.hasArtistMetricPart(track.artist)) {
                    continue
                }
                if (exclusionFilter.isTrackExcluded(track)) continue
                if (seenIds.add(track.id)) {
                    result.add(track)
                    if (result.size >= maxTracks) break
                }
            }
            return result
        }

        private fun isValidMusicTrack(track: OnlineTrack): Boolean {
            return track.id.isNotBlank() &&
                track.title.isNotBlank() &&
                !InnerTubeParser.hasMonthlyAudienceMetric(track.artist) &&
                !InnerTubeParser.hasArtistMetricPart(track.artist)
        }

        private fun addUniqueTrack(
            target: MutableList<OnlineTrack>,
            seenIds: MutableSet<String>,
            seenKeys: MutableSet<String>,
            track: OnlineTrack,
        ): Boolean {
            if (!isValidMusicTrack(track)) return false
            val key = "${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"
            if (!seenIds.add(track.id) || !seenKeys.add(key)) return false
            target.add(track)
            return true
        }

        private fun groupValidPlaybackRecords(records: List<PlaybackRecord>): List<List<PlaybackRecord>> {
            return records
                .filter { it.trackId.isNotBlank() && it.title.isNotBlank() }
                .groupBy { "${it.title.trim().lowercase()}|${it.artist.trim().lowercase()}" }
                .values
                .toList()
        }

        private fun pickRepresentativeTrack(group: List<PlaybackRecord>): OnlineTrack {
            val representative = group.firstOrNull {
                it.sourceType == PlaybackRecord.SOURCE_STREAM && !it.artworkUrl.isNullOrBlank()
            } ?: group.firstOrNull {
                !it.artworkUrl.isNullOrBlank()
            } ?: group.firstOrNull {
                it.sourceType == PlaybackRecord.SOURCE_STREAM
            } ?: group.first()
            return representative.toOnlineTrack()
        }

        private fun primaryArtistKey(rawArtist: String): String {
            val primary = OnDeviceAffinityEngine.splitArtistCredits(rawArtist)
                .firstOrNull()?.first ?: rawArtist
            return SongMatcher.normalizeArtist(primary).ifBlank { rawArtist.trim().lowercase() }
        }

        private fun addUniqueTrackWithArtistCap(
            target: MutableList<OnlineTrack>,
            seenIds: MutableSet<String>,
            seenKeys: MutableSet<String>,
            artistCounts: MutableMap<String, Int>,
            maxPerArtist: Int,
            track: OnlineTrack,
        ): Boolean {
            if (!isValidMusicTrack(track)) return false
            val artistKey = primaryArtistKey(track.artist)
            if (maxPerArtist > 0 && artistKey.isNotEmpty() && (artistCounts[artistKey] ?: 0) >= maxPerArtist) {
                return false
            }
            if (!addUniqueTrack(target, seenIds, seenKeys, track)) return false
            if (artistKey.isNotEmpty()) {
                artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
            }
            return true
        }

        /**
         * Scores familiar local playback records by 14-day exponential decay, completion ratio,
         * and time-of-day/day-of-week habit boost, filling any remaining slots with editorial tracks.
         */
        internal fun scoreAndSelectQuickAccessTracks(
            records: List<PlaybackRecord>,
            feed: HomeFeedData,
            currentTimeOfDay: Int,
            currentDayOfWeek: Int,
            insightsEnabled: Boolean = true,
            maxTracks: Int = 5,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
            favoritedTracks: List<OnlineTrack> = emptyList(),
            downloadedTracks: List<OnlineTrack> = emptyList(),
            nowMs: Long = records.maxOfOrNull { it.timestamp }?.coerceAtLeast(1L) ?: System.currentTimeMillis(),
            precomputedSnapshot: AffinitySnapshot? = null,
        ): List<OnlineTrack> {
            val selected = mutableListOf<OnlineTrack>()
            val seenIds = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()

            if (insightsEnabled && (records.isNotEmpty() || favoritedTracks.isNotEmpty() || downloadedTracks.isNotEmpty())) {
                val snapshot = precomputedSnapshot ?: OnDeviceAffinityEngine.buildSnapshot(
                    records = records,
                    favoritedTracks = favoritedTracks,
                    downloadedTracks = downloadedTracks,
                    nowMs = nowMs,
                    currentTimeOfDay = currentTimeOfDay,
                    currentDayOfWeek = currentDayOfWeek,
                    insightsEnabled = true,
                    exclusionFilter = exclusionFilter,
                )
                for (item in snapshot.contextualFamiliarTracks) {
                    if (selected.size >= maxTracks) break
                    if (exclusionFilter.isTrackExcluded(item.track)) continue
                    addUniqueTrack(selected, seenIds, seenKeys, item.track)
                }
            }

            if (selected.size < maxTracks) {
                for (track in selectQuickAccessTracks(feed, maxTracks = maxTracks * 3, exclusionFilter = exclusionFilter)) {
                    if (selected.size >= maxTracks) break
                    addUniqueTrack(selected, seenIds, seenKeys, track)
                }
            }

            return selected
        }

        /**
         * Returns the prioritized list of seed artists using [OnDeviceAffinityEngine] across
         * favorite artists, favorited/downloaded songs, time-decayed playback records, cached tracks,
         * and recently explored artists without letting favorites starve active playback history.
         */
        internal fun selectSeedArtistsList(
            records: List<PlaybackRecord>,
            sinceTimestampMs: Long,
            insightsEnabled: Boolean = true,
            minPlays: Int = 2,
            favoriteArtists: List<OnlineArtistSummary> = emptyList(),
            cachedTracks: List<CachedTrackEntity> = emptyList(),
            recentArtists: List<OnlineArtistSummary> = emptyList(),
            maxArtists: Int = 3,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
            favoritedTracks: List<OnlineTrack> = emptyList(),
            downloadedTracks: List<OnlineTrack> = emptyList(),
            nowMs: Long = maxOf(
                records.maxOfOrNull { it.timestamp } ?: 0L,
                cachedTracks.maxOfOrNull { it.lastPlayedMs } ?: 0L,
                sinceTimestampMs,
            ).coerceAtLeast(1L),
        ): List<String> {
            if (!insightsEnabled) return emptyList()
            val snapshot = OnDeviceAffinityEngine.buildSnapshot(
                records = records,
                favoriteArtists = favoriteArtists,
                favoritedTracks = favoritedTracks,
                downloadedTracks = downloadedTracks,
                cachedTracks = cachedTracks,
                recentArtists = recentArtists,
                nowMs = nowMs,
                sinceTimestampMs = sinceTimestampMs,
                insightsEnabled = true,
                exclusionFilter = exclusionFilter,
            )
            return OnDeviceAffinityEngine.selectSeedArtists(
                snapshot = snapshot,
                minPlays = minPlays,
                maxArtists = maxArtists,
            ).map { it.displayName }
        }

        /**
         * Returns the prioritized seed artist based on the 4-tier fallback cascade.
         */
        internal fun selectTopSeedArtist(
            records: List<PlaybackRecord>,
            sinceTimestampMs: Long,
            insightsEnabled: Boolean = true,
            minPlays: Int = 3,
            favoriteArtists: List<OnlineArtistSummary> = emptyList(),
            cachedTracks: List<CachedTrackEntity> = emptyList(),
            recentArtists: List<OnlineArtistSummary> = emptyList(),
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): String? = selectSeedArtistsList(
            records = records,
            sinceTimestampMs = sinceTimestampMs,
            insightsEnabled = insightsEnabled,
            minPlays = minPlays,
            favoriteArtists = favoriteArtists,
            cachedTracks = cachedTracks,
            recentArtists = recentArtists,
            maxArtists = 1,
            exclusionFilter = exclusionFilter,
        ).firstOrNull()

        /**
         * Interleaves album buckets in round-robin order across active seed artists and similar
         * artists so no single artist monopolizes leading carousel slots.
         */
        internal fun interleaveRoundRobinAlbums(
            albumBuckets: List<List<OnlineAlbumSummary>>,
            maxAlbums: Int = 15,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineAlbumSummary> {
            if (albumBuckets.isEmpty() || maxAlbums <= 0) return emptyList()
            val result = mutableListOf<OnlineAlbumSummary>()
            val seenIds = mutableSetOf<String>()
            val seenTitles = mutableSetOf<String>()
            val maxDepth = albumBuckets.maxOfOrNull { it.size } ?: 0

            for (round in 0 until maxDepth) {
                for (bucket in albumBuckets) {
                    if (result.size >= maxAlbums) return result
                    val album = bucket.getOrNull(round) ?: continue
                    if (album.id.isBlank() || album.title.isBlank()) continue
                    if (exclusionFilter.isAlbumExcluded(album)) continue
                    val normTitle = album.title.trim().lowercase()
                    if (seenIds.add(album.id) && seenTitles.add(normTitle)) {
                        result.add(album)
                    }
                }
            }
            return result
        }

        /**
         * Blends verified, non-excluded related artists from active user seeds ahead of catalog
         * popular artists while omitting artists already saved in "Tus Artistas".
         */
        internal fun blendPopularAndRecommendedArtists(
            recommendedArtists: List<OnlineArtistSummary>,
            catalogPopularArtists: List<OnlineArtistSummary>,
            favoriteArtists: List<OnlineArtistSummary> = emptyList(),
            insightsEnabled: Boolean = true,
            maxArtists: Int = 20,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineArtistSummary> {
            val favIds = favoriteArtists.map { it.id.trim() }.filter { it.isNotEmpty() }.toSet()
            val favNormNames = favoriteArtists.map { SongMatcher.normalizeArtist(it.name) }.filter { it.isNotEmpty() }.toSet()
            val result = mutableListOf<OnlineArtistSummary>()
            val seenIds = mutableSetOf<String>()
            val seenNames = mutableSetOf<String>()

            fun addIfEligible(artist: OnlineArtistSummary, skipFavorites: Boolean) {
                if (result.size >= maxArtists) return
                if (artist.id.isBlank() || artist.name.isBlank() || artist.avatarUrl.isNullOrBlank()) return
                if (exclusionFilter.isArtistExcluded(artist.id, artist.name)) return
                val normName = SongMatcher.normalizeArtist(artist.name)
                if (skipFavorites && (artist.id.trim() in favIds || (normName.isNotEmpty() && normName in favNormNames))) {
                    return
                }
                if (seenIds.add(artist.id) && seenNames.add(normName.ifEmpty { artist.name.trim().lowercase() })) {
                    result.add(artist)
                }
            }

            if (insightsEnabled) {
                for (artist in recommendedArtists) {
                    if (result.size >= maxArtists) break
                    addIfEligible(artist, skipFavorites = true)
                }
            }
            for (artist in catalogPopularArtists) {
                if (result.size >= maxArtists) break
                addIfEligible(artist, skipFavorites = false)
            }
            return result
        }

        /**
         * Blends albums associated with the user's preferred artists ahead of catalog trending albums,
         * deduplicating by ID and normalized title.
         */
        internal fun blendTrendingAlbums(
            artistAlbums: List<OnlineAlbumSummary>,
            catalogTrendingAlbums: List<OnlineAlbumSummary>,
            insightsEnabled: Boolean = true,
            maxAlbums: Int = 15,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineAlbumSummary> {
            val result = mutableListOf<OnlineAlbumSummary>()
            val seenIds = mutableSetOf<String>()
            val seenTitles = mutableSetOf<String>()

            fun addAlbum(album: OnlineAlbumSummary) {
                if (album.id.isBlank() || album.title.isBlank()) return
                if (exclusionFilter.isAlbumExcluded(album)) return
                val normTitle = album.title.trim().lowercase()
                if (seenIds.add(album.id) && seenTitles.add(normTitle)) {
                    result.add(album)
                }
            }

            if (insightsEnabled) {
                for (album in artistAlbums) {
                    if (result.size >= maxAlbums) break
                    addAlbum(album)
                }
            }
            for (album in catalogTrendingAlbums) {
                if (result.size >= maxAlbums) break
                addAlbum(album)
            }
            return result
        }

        /**
         * Interleaves songs from [seedArtist] with tracks from similar/related artists while
         * filtering out non-song artist metric artifacts.
         */
        internal fun blendSimilarArtistTracks(
            seedArtist: String,
            seedTracks: List<OnlineTrack>,
            similarTracks: List<OnlineTrack>,
            maxTracks: Int = 18,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineTrack> {
            val seedNorm = SongMatcher.normalizeArtist(seedArtist)
            val seedTitleNorm = SongMatcher.normalizeTitle(seedArtist)

            fun matchesSeedArtist(track: OnlineTrack): Boolean {
                val normArtist = SongMatcher.normalizeArtist(track.artist)
                return normArtist.isNotEmpty() && seedNorm.isNotEmpty() &&
                    (normArtist == seedNorm || normArtist.contains(seedNorm) || normArtist.startsWith(seedNorm))
            }

            fun isUnrelatedTitleConfusion(track: OnlineTrack): Boolean {
                val trackTitleNorm = SongMatcher.normalizeTitle(track.title)
                return trackTitleNorm == seedTitleNorm && !matchesSeedArtist(track)
            }

            val validSeeds = seedTracks
                .filter(::isValidMusicTrack)
                .filter(::matchesSeedArtist)
                .filterNot(exclusionFilter::isTrackExcluded)
            val validSimilar = similarTracks
                .filter(::isValidMusicTrack)
                .filterNot(::isUnrelatedTitleConfusion)
                .filterNot(exclusionFilter::isTrackExcluded)

            val primary = validSeeds.toMutableList()
            val related = mutableListOf<OnlineTrack>()
            for (t in validSimilar) {
                if (matchesSeedArtist(t)) {
                    if (primary.none { it.id == t.id || SongMatcher.normalizeTitle(it.title) == SongMatcher.normalizeTitle(t.title) }) {
                        primary.add(t)
                    }
                } else {
                    related.add(t)
                }
            }

            val result = mutableListOf<OnlineTrack>()
            val seenIds = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()

            var pIdx = 0
            var rIdx = 0
            while (result.size < maxTracks && (pIdx < primary.size || rIdx < related.size)) {
                if (pIdx < primary.size) {
                    addUniqueTrack(result, seenIds, seenKeys, primary[pIdx++])
                }
                if (result.size < maxTracks && rIdx < related.size) {
                    addUniqueTrack(result, seenIds, seenKeys, related[rIdx++])
                }
                if (result.size < maxTracks && rIdx < related.size) {
                    addUniqueTrack(result, seenIds, seenKeys, related[rIdx++])
                }
            }
            return result
        }

        /**
         * Builds "Quick Picks" blending ~70% multi-seed contextual discovery tracks with ~30%
         * familiar tracks (disjoint from [excludeTrackIds] and capped at [maxPerArtist]),
         * falling back to catalog quick picks when local activity is sparse.
         */
        internal fun buildPersonalizedQuickPicks(
            records: List<PlaybackRecord>,
            favoriteAndContextualTracks: List<OnlineTrack>,
            catalogQuickPicks: List<OnlineTrack>,
            insightsEnabled: Boolean = true,
            maxTracks: Int = 24,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
            discoveryTracks: List<OnlineTrack> = emptyList(),
            excludeTrackIds: Set<String> = emptySet(),
            maxPerArtist: Int = 2,
            favoritedTracks: List<OnlineTrack> = emptyList(),
            downloadedTracks: List<OnlineTrack> = emptyList(),
            nowMs: Long = records.maxOfOrNull { it.timestamp }?.coerceAtLeast(1L) ?: System.currentTimeMillis(),
            precomputedSnapshot: AffinitySnapshot? = null,
        ): List<OnlineTrack> {
            val result = mutableListOf<OnlineTrack>()
            val seenIds = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()
            val artistCounts = mutableMapOf<String, Int>()

            fun addPick(track: OnlineTrack): Boolean {
                if (track.id in excludeTrackIds) return false
                if (exclusionFilter.isTrackExcluded(track)) return false
                return addUniqueTrackWithArtistCap(
                    target = result,
                    seenIds = seenIds,
                    seenKeys = seenKeys,
                    artistCounts = artistCounts,
                    maxPerArtist = maxPerArtist,
                    track = track,
                )
            }

            if (insightsEnabled && (records.isNotEmpty() || favoriteAndContextualTracks.isNotEmpty() || discoveryTracks.isNotEmpty() || favoritedTracks.isNotEmpty() || downloadedTracks.isNotEmpty())) {
                val snapshot = precomputedSnapshot ?: OnDeviceAffinityEngine.buildSnapshot(
                    records = records,
                    favoritedTracks = favoritedTracks,
                    downloadedTracks = downloadedTracks,
                    nowMs = nowMs,
                    insightsEnabled = true,
                    exclusionFilter = exclusionFilter,
                )
                val rankedFamiliar = snapshot.rankedFamiliarTracks
                    .map { it.track }
                    .filterNot { it.id in excludeTrackIds || exclusionFilter.isTrackExcluded(it) }

                val validDiscovery = (discoveryTracks + favoriteAndContextualTracks)
                    .filter(::isValidMusicTrack)
                    .filterNot { it.id in excludeTrackIds || exclusionFilter.isTrackExcluded(it) }
                    .distinctBy { it.id }

                if (discoveryTracks.isNotEmpty()) {
                    // ~70% discovery (2 discovery : 1 familiar)
                    val familiarBudget = min(rankedFamiliar.size, maxOf(1, (maxTracks * 3) / 10))
                    val cappedFamiliar = rankedFamiliar.take(familiarBudget)
                    var dIdx = 0
                    var fIdx = 0
                    while (result.size < maxTracks && (dIdx < validDiscovery.size || fIdx < cappedFamiliar.size)) {
                        var addedDiscovery = 0
                        while (addedDiscovery < 2 && result.size < maxTracks && dIdx < validDiscovery.size) {
                            if (addPick(validDiscovery[dIdx++])) addedDiscovery++
                        }
                        if (result.size < maxTracks && fIdx < cappedFamiliar.size) {
                            addPick(cappedFamiliar[fIdx++])
                        }
                    }
                    // Top up from remaining discovery or familiar tracks if artist cap skipped earlier items
                    while (result.size < maxTracks && dIdx < validDiscovery.size) {
                        addPick(validDiscovery[dIdx++])
                    }
                    while (result.size < maxTracks && fIdx < rankedFamiliar.size) {
                        addPick(rankedFamiliar[fIdx++])
                    }
                } else {
                    var hIdx = 0
                    var cIdx = 0
                    while (result.size < maxTracks && (hIdx < rankedFamiliar.size || cIdx < validDiscovery.size)) {
                        if (hIdx < rankedFamiliar.size) {
                            addPick(rankedFamiliar[hIdx++])
                        }
                        if (result.size < maxTracks && cIdx < validDiscovery.size) {
                            addPick(validDiscovery[cIdx++])
                        }
                    }
                }
            }

            for (track in catalogQuickPicks) {
                if (result.size >= maxTracks) break
                if (track.id in excludeTrackIds || exclusionFilter.isTrackExcluded(track)) continue
                addUniqueTrack(result, seenIds, seenKeys, track)
            }

            return result
        }

        /**
         * Orders a section queue starting at [selectedTrack] followed by the remaining tracks in sequence.
         */
        internal fun buildOrderedSectionQueue(
            selectedTrack: OnlineTrack,
            sectionTracks: List<OnlineTrack>,
        ): List<OnlineTrack> {
            if (sectionTracks.isEmpty()) return listOf(selectedTrack)
            val idx = sectionTracks.indexOfFirst {
                it.id == selectedTrack.id ||
                    SongMatcher.matches(it.title, it.artist, selectedTrack.title, selectedTrack.artist)
            }
            if (idx == -1) return listOf(selectedTrack) + sectionTracks
            return listOf(selectedTrack) + sectionTracks.drop(idx + 1) + sectionTracks.take(idx)
        }

        /**
         * Filters and deduplicates contextual radio candidates around [seedTrack], keeping the seed first
         * and rejecting unrelated tracks whose title matches the artist name.
         */
        internal fun filterContextualRadioTracks(
            seedTrack: OnlineTrack,
            candidates: List<OnlineTrack>,
            maxTracks: Int = 25,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        ): List<OnlineTrack> {
            val result = mutableListOf<OnlineTrack>()
            val seenIds = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()
            if (isValidMusicTrack(seedTrack)) {
                addUniqueTrack(result, seenIds, seenKeys, seedTrack)
            } else {
                result.add(seedTrack)
                seenIds.add(seedTrack.id)
            }

            val artistNorm = SongMatcher.normalizeArtist(seedTrack.artist)
            val artistTitleNorm = SongMatcher.normalizeTitle(seedTrack.artist)

            for (t in candidates) {
                if (result.size >= maxTracks) break
                if (!isValidMusicTrack(t)) continue
                if (exclusionFilter.isTrackExcluded(t)) continue
                val tTitleNorm = SongMatcher.normalizeTitle(t.title)
                val tArtistNorm = SongMatcher.normalizeArtist(t.artist)
                val matchesSeedArtist = artistNorm.isNotEmpty() && tArtistNorm.isNotEmpty() &&
                    (tArtistNorm == artistNorm || tArtistNorm.contains(artistNorm) || tArtistNorm.startsWith(artistNorm))
                if (artistTitleNorm.isNotEmpty() && tTitleNorm == artistTitleNorm && !matchesSeedArtist) {
                    continue
                }
                addUniqueTrack(result, seenIds, seenKeys, t)
            }
            return result
        }

        /**
         * Ranks the user's most played tracks from on-device playback records for personal Top Charts
         * using 14-day exponential decay and completion ratio (100% familiar).
         * Returns empty list when history is absent or insights are disabled (triggering cold-start fallback).
         */
        internal fun buildUserTopTrends(
            records: List<PlaybackRecord>,
            insightsEnabled: Boolean = true,
            maxTracks: Int = 20,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
            nowMs: Long = records.maxOfOrNull { it.timestamp }?.coerceAtLeast(1L) ?: System.currentTimeMillis(),
            precomputedSnapshot: AffinitySnapshot? = null,
        ): List<OnlineTrack> {
            if (!insightsEnabled || records.isEmpty()) return emptyList()
            val result = mutableListOf<OnlineTrack>()
            val seenIds = mutableSetOf<String>()
            val seenKeys = mutableSetOf<String>()

            val snapshot = precomputedSnapshot ?: OnDeviceAffinityEngine.buildSnapshot(
                records = records,
                nowMs = nowMs,
                insightsEnabled = true,
                exclusionFilter = exclusionFilter,
            )

            for (item in snapshot.rankedFamiliarTracks) {
                if (result.size >= maxTracks) break
                addUniqueTrack(result, seenIds, seenKeys, item.track)
            }
            return result
        }

        /**
         * Selects the Hero Spotlight track dynamically:
         * - Cold-start (no playback history or insights disabled): national trending #1.
         * - With listening history: personalized fresh discovery track from the active time-of-day
         *   seed's contextual radio (disjoint from [quickAccessTrackIds]), falling back to a
         *   time-matched familiar record when offline.
         */
        internal fun selectHeroSpotlight(
            records: List<PlaybackRecord>,
            becauseYouListenTracks: List<OnlineTrack>,
            favoriteArtistTracks: List<OnlineTrack>,
            feed: HomeFeedData,
            currentTimeOfDay: Int,
            currentDayOfWeek: Int,
            insightsEnabled: Boolean = true,
            exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
            timeBucketDiscoveryTracks: List<OnlineTrack> = emptyList(),
            quickAccessTrackIds: Set<String> = emptySet(),
            nowMs: Long = records.maxOfOrNull { it.timestamp }?.coerceAtLeast(1L) ?: System.currentTimeMillis(),
            precomputedSnapshot: AffinitySnapshot? = null,
        ): HeroSpotlightState? {
            val timeBadgeRes = when (currentTimeOfDay) {
                PlaybackRecord.TIME_MORNING -> org.nov0caina.sounder.R.string.lbl_hero_spotlight_time_morning
                PlaybackRecord.TIME_AFTERNOON -> org.nov0caina.sounder.R.string.lbl_hero_spotlight_time_afternoon
                else -> org.nov0caina.sounder.R.string.lbl_hero_spotlight_time_evening
            }

            if (insightsEnabled && (records.isNotEmpty() || becauseYouListenTracks.isNotEmpty() || favoriteArtistTracks.isNotEmpty() || timeBucketDiscoveryTracks.isNotEmpty())) {
                val validTimeDiscovery = timeBucketDiscoveryTracks
                    .filter(::isValidMusicTrack)
                    .filterNot(exclusionFilter::isTrackExcluded)
                val validPersonalized = (becauseYouListenTracks + favoriteArtistTracks)
                    .filter(::isValidMusicTrack)
                    .filterNot(exclusionFilter::isTrackExcluded)

                val snapshot = precomputedSnapshot ?: OnDeviceAffinityEngine.buildSnapshot(
                    records = records,
                    nowMs = nowMs,
                    currentTimeOfDay = currentTimeOfDay,
                    currentDayOfWeek = currentDayOfWeek,
                    insightsEnabled = true,
                    exclusionFilter = exclusionFilter,
                )
                val playedKeys = snapshot.trackScoreByKey.keys
                val timeMatchedRecord = snapshot.contextualFamiliarTracks
                    .map { it.track }
                    .firstOrNull { !exclusionFilter.isTrackExcluded(it) }

                val freshTimeRadioCandidate = validTimeDiscovery.firstOrNull { cand ->
                    cand.id !in quickAccessTrackIds &&
                        OnDeviceAffinityEngine.trackAffinityKey(cand.title, cand.artist) !in playedKeys
                } ?: validTimeDiscovery.firstOrNull { cand ->
                    cand.id !in quickAccessTrackIds && cand.id != timeMatchedRecord?.id
                } ?: validTimeDiscovery.firstOrNull { it.id !in quickAccessTrackIds }

                val spotlightTrack = freshTimeRadioCandidate
                    ?: validPersonalized.firstOrNull { cand ->
                        cand.id !in quickAccessTrackIds && cand.id != timeMatchedRecord?.id
                    }
                    ?: timeMatchedRecord
                    ?: validPersonalized.firstOrNull()

                if (spotlightTrack != null) {
                    return HeroSpotlightState(
                        track = spotlightTrack,
                        isPersonalized = true,
                        badgeResId = timeBadgeRes,
                    )
                }
            }

            val coldStartTrack = feed.trendingTracks.firstOrNull { !exclusionFilter.isTrackExcluded(it) } ?: return null
            return HeroSpotlightState(
                track = coldStartTrack,
                isPersonalized = false,
                badgeResId = org.nov0caina.sounder.R.string.header_hero_spotlight_tag,
            )
        }
    }
}
