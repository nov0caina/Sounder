package org.nov0caina.sounder.online.ui

import android.net.Uri
import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.nov0caina.sounder.R
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.SearchHistoryStore
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackEntity
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.db.PlaybackRecordDao
import org.nov0caina.sounder.online.db.SavedAlbumDao
import org.nov0caina.sounder.online.download.DownloadItem
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.innertube.SearchAffinityHints
import org.nov0caina.sounder.online.model.HomeMoodItem
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.RecentArtist
import org.nov0caina.sounder.online.model.SearchQuerySuggestion
import org.nov0caina.sounder.online.recommendation.AffinitySnapshot
import org.nov0caina.sounder.online.recommendation.CategoryPersonalizationBlender
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.util.SongMatcher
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

enum class DiscoverRenderMode {
    SHOW_HOME,
    SHOW_SKELETON,
    KEEP_EXISTING_UNDER_REFRESH,
    SHOW_RESULTS,
    SHOW_EMPTY_OR_OFFLINE,
}

data class DiscoverResultsUiState(
    val queryState: DiscoverQueryState = DiscoverQueryState.Idle,
    val result: OnlineSearchResult = OnlineSearchResult(),
    val isSearching: Boolean = false,
) {
    fun decideRenderMode(isPullRefreshing: Boolean): DiscoverRenderMode = when {
        queryState is DiscoverQueryState.Idle -> DiscoverRenderMode.SHOW_HOME
        isSearching -> if (isPullRefreshing) {
            DiscoverRenderMode.KEEP_EXISTING_UNDER_REFRESH
        } else {
            DiscoverRenderMode.SHOW_SKELETON
        }
        result.artists.isEmpty() && result.tracks.isEmpty() ->
            DiscoverRenderMode.SHOW_EMPTY_OR_OFFLINE
        else -> DiscoverRenderMode.SHOW_RESULTS
    }
}

internal class DiscoverCategoryOverlayGate(
    private val timeoutMs: Long = DiscoverViewModel.CATEGORY_OVERLAY_TIMEOUT_MS,
) {
    private val _isAwaitingOverlay = MutableStateFlow(false)
    val isAwaitingOverlay: StateFlow<Boolean> = _isAwaitingOverlay.asStateFlow()

    fun beginCategoryWait(hasAffinitySignals: Boolean) {
        _isAwaitingOverlay.value = hasAffinitySignals
    }

    fun clearWait() {
        _isAwaitingOverlay.value = false
    }

    suspend fun <T> resolveWithinBudget(
        hasCanonicalResults: Boolean,
        repoSearching: Boolean,
        onCommit: ((T?) -> Unit)? = null,
        block: suspend () -> T?,
    ): T? {
        if (repoSearching) {
            return null
        }
        if (!hasCanonicalResults) {
            onCommit?.invoke(null)
            _isAwaitingOverlay.value = false
            return null
        }
        var resolved: T? = null
        var cancelled = false
        return try {
            resolved = withTimeoutOrNull(timeoutMs) {
                block()
            }
            resolved
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            if (!cancelled) {
                // Commit resolved overlay strictly BEFORE releasing the wait gate so observers
                // never see isSearching=false with stale/unblended canonical results.
                onCommit?.invoke(resolved)
                _isAwaitingOverlay.value = false
            }
        }
    }
}

internal class DiscoverCategoryOverlaySessionController<T>(
    private val overlayGate: DiscoverCategoryOverlayGate,
    private val insightsEnabledProvider: () -> Boolean,
    private val onCommitOverlay: (T?) -> Unit,
) {
    private var resolvedSessionId: Long = -1L

    suspend fun handleTrigger(
        canonical: OnlineSearchResult,
        repoSearching: Boolean,
        queryState: DiscoverQueryState,
        sessionId: Long,
        computeOverlay: suspend (OnlineSearchResult, DiscoverQueryState.Category) -> T?,
    ) {
        if (queryState !is DiscoverQueryState.Category || !insightsEnabledProvider()) {
            resolvedSessionId = -1L
            onCommitOverlay(null)
            overlayGate.clearWait()
            return
        }
        if (repoSearching) {
            return
        }
        if (sessionId <= 0L || resolvedSessionId == sessionId) {
            overlayGate.clearWait()
            return
        }
        val hasCanonical = canonical.tracks.isNotEmpty() || canonical.artists.isNotEmpty()
        overlayGate.resolveWithinBudget(
            hasCanonicalResults = hasCanonical,
            repoSearching = false,
            onCommit = { overlayResult ->
                resolvedSessionId = sessionId
                onCommitOverlay(overlayResult)
            },
        ) {
            computeOverlay(canonical, queryState)
        }
    }
}

internal class DiscoverQueryCoordinator(
    private val repository: OnlineMusicRepository,
    private val onCategoryStarted: ((title: String, apiQuery: String) -> Unit)? = null,
    private val onSearchOrClear: (() -> Unit)? = null,
    private val onResultsStateReset: (() -> Unit)? = null,
) {
    private val _activeQueryState = MutableStateFlow<DiscoverQueryState>(DiscoverQueryState.Idle)
    val activeQueryState: StateFlow<DiscoverQueryState> = _activeQueryState.asStateFlow()

    private val _presentationState = MutableStateFlow(DiscoverPresentationState())
    val presentationState: StateFlow<DiscoverPresentationState> = _presentationState.asStateFlow()

    private var nextCategorySessionSeq = 0L
    private val _categorySessionId = MutableStateFlow(0L)
    val categorySessionId: StateFlow<Long> = _categorySessionId.asStateFlow()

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
        _categorySessionId.value = 0L
        onSearchOrClear?.invoke()
        _activeQueryState.value = DiscoverQueryState.Search(trimmed)
        searchJob?.cancel()
        searchJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
        _categorySessionId.value = ++nextCategorySessionSeq
        onCategoryStarted?.invoke(title, trimmedQuery)
        _activeQueryState.value = DiscoverQueryState.Category(
            title = title,
            apiQuery = trimmedQuery
        )
        searchJob?.cancel()
        searchJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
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
        _categorySessionId.value = 0L
        onSearchOrClear?.invoke()
        resetResultsPresentation()
        _activeQueryState.value = DiscoverQueryState.Idle
        searchJob?.cancel()
        searchJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            repository.searchCategorized("")
        }
    }
}

sealed interface DiscoverSuggestionItem {
    val stableId: String

    data object RecentHeader : DiscoverSuggestionItem {
        override val stableId: String = "header:recent"
    }

    data class RecentQuery(val query: String) : DiscoverSuggestionItem {
        override val stableId: String = "recent:${query.lowercase()}"
    }

    data class QueryPrediction(val suggestion: SearchQuerySuggestion) : DiscoverSuggestionItem {
        override val stableId: String = "pred:${suggestion.query.lowercase()}"
    }

    data object EntityDivider : DiscoverSuggestionItem {
        override val stableId: String = "divider:entities"
    }

    data class DirectEntity(val entity: OnlineSearchSuggestionEntity) : DiscoverSuggestionItem {
        override val stableId: String = "entity:${entity.stableId}"
    }
}

internal class DiscoverSuggestionsCoordinator(
    private val scope: CoroutineScope,
    private val repository: OnlineMusicRepository,
    private val searchHistoryStore: SearchHistoryStore,
    private val exclusionFilterFlow: StateFlow<RecommendationExclusionFilter>,
    private val debounceMs: Long = SEARCH_SUGGESTIONS_DEBOUNCE_MS,
    private val enrichDelayMs: Long = ENTITY_ENRICHMENT_DELAY_MS,
) {
    private val _isOverlayOpen = MutableStateFlow(false)
    val isOverlayOpen: StateFlow<Boolean> = _isOverlayOpen.asStateFlow()

    private val _draftQuery = MutableStateFlow("")
    val draftQuery: StateFlow<String> = _draftQuery.asStateFlow()

    private var remoteSuggestions: Pair<String, OnlineSearchSuggestions>? = null
    private var lastDispatchedQuery: String = ""
    private var remoteFetchJob: Job? = null

    private val _suggestionItems = MutableStateFlow<List<DiscoverSuggestionItem>>(emptyList())
    val suggestionItems: StateFlow<List<DiscoverSuggestionItem>> = _suggestionItems.asStateFlow()

    private val _isSuggestionsVisible = MutableStateFlow(false)
    val isSuggestionsVisible: StateFlow<Boolean> = _isSuggestionsVisible.asStateFlow()

    init {
        scope.launch {
            searchHistoryStore.history.collect {
                recompute()
            }
        }
        scope.launch {
            exclusionFilterFlow.collect {
                recompute()
            }
        }
    }

    private fun recompute() {
        val open = _isOverlayOpen.value
        val items = mergeSuggestionItems(
            isOverlayOpen = open,
            rawDraft = _draftQuery.value,
            history = searchHistoryStore.history.value,
            remote = remoteSuggestions,
            exclusionFilter = exclusionFilterFlow.value,
        )
        _suggestionItems.value = items
        _isSuggestionsVisible.value = open && items.isNotEmpty()
    }

    private fun scheduleRemoteFetch() {
        val open = _isOverlayOpen.value
        val trimmed = _draftQuery.value.trim()
        if (!open || trimmed.isEmpty()) {
            remoteFetchJob?.cancel()
            remoteFetchJob = null
            lastDispatchedQuery = ""
            if (trimmed.isEmpty()) {
                remoteSuggestions = null
            }
            return
        }
        val normalized = trimmed.lowercase()
        if (normalized == lastDispatchedQuery && (remoteFetchJob?.isActive == true || remoteSuggestions?.first == normalized)) {
            return
        }
        lastDispatchedQuery = normalized
        remoteFetchJob?.cancel()
        remoteFetchJob = scope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val fetched = repository.getSearchSuggestions(trimmed)
            if (!_isOverlayOpen.value || _draftQuery.value.trim().lowercase() != normalized) {
                return@launch
            }
            remoteSuggestions = normalized to fetched
            recompute()

            if (trimmed.length >= MIN_ENRICH_QUERY_LEN && fetched.entities.size < MAX_DIRECT_ENTITIES) {
                if (enrichDelayMs > 0L) delay(enrichDelayMs)
                if (!_isOverlayOpen.value || _draftQuery.value.trim().lowercase() != normalized) {
                    return@launch
                }
                val enrichQuery = fetched.queries.firstOrNull()?.query?.takeIf { it.isNotBlank() } ?: trimmed
                val extraTracks = try {
                    repository.querySongs(enrichQuery)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (extraTracks.isEmpty()) return@launch
                if (!_isOverlayOpen.value || _draftQuery.value.trim().lowercase() != normalized) {
                    return@launch
                }
                val enrichedEntities = appendExtraTrackEntities(
                    existing = fetched.entities,
                    extraTracks = extraTracks,
                    maxEntities = MAX_DIRECT_ENTITIES,
                )
                if (enrichedEntities.size > fetched.entities.size) {
                    remoteSuggestions = normalized to fetched.copy(entities = enrichedEntities)
                    recompute()
                }
            }
        }
    }

    fun open(currentText: String) {
        _draftQuery.value = currentText
        _isOverlayOpen.value = true
        recompute()
        scheduleRemoteFetch()
    }

    fun updateDraft(text: String) {
        _draftQuery.value = text
        if (!_isOverlayOpen.value) {
            _isOverlayOpen.value = true
        }
        recompute()
        scheduleRemoteFetch()
    }

    fun dismiss() {
        _isOverlayOpen.value = false
        remoteFetchJob?.cancel()
        remoteFetchJob = null
        lastDispatchedQuery = ""
        recompute()
    }

    fun recordManualSearch(query: String) {
        searchHistoryStore.record(query)
        recompute()
    }

    fun removeRecentSearch(query: String) {
        searchHistoryStore.remove(query)
        recompute()
    }

    fun clearRecentSearches() {
        searchHistoryStore.clear()
        recompute()
    }

    companion object {
        const val SEARCH_SUGGESTIONS_DEBOUNCE_MS = 200L
        const val ENTITY_ENRICHMENT_DELAY_MS = 220L
        const val MIN_ENRICH_QUERY_LEN = 3
        const val MAX_MATCHING_HISTORY = 3
        const val MAX_QUERY_PREDICTIONS = 8
        const val MAX_DIRECT_ENTITIES = 8

        internal fun appendExtraTrackEntities(
            existing: List<OnlineSearchSuggestionEntity>,
            extraTracks: List<OnlineTrack>,
            maxEntities: Int = MAX_DIRECT_ENTITIES,
        ): List<OnlineSearchSuggestionEntity> {
            if (existing.size >= maxEntities || extraTracks.isEmpty()) return existing
            val seenTrackIds = HashSet<String>()
            val seenSignatures = HashSet<String>()
            for (entity in existing) {
                if (entity is OnlineSearchSuggestionEntity.Song) {
                    seenTrackIds.add(entity.track.id)
                    seenSignatures.add(
                        "${SongMatcher.normalizeTitle(entity.track.title)}|${SongMatcher.normalizeArtist(entity.track.artist)}"
                    )
                }
            }
            val combined = ArrayList<OnlineSearchSuggestionEntity>(maxEntities)
            combined.addAll(existing)
            for (track in extraTracks) {
                if (combined.size >= maxEntities) break
                if (track.id.isBlank()) continue
                val sig = "${SongMatcher.normalizeTitle(track.title)}|${SongMatcher.normalizeArtist(track.artist)}"
                if (seenTrackIds.add(track.id) && seenSignatures.add(sig)) {
                    combined.add(OnlineSearchSuggestionEntity.Song(track))
                }
            }
            return combined
        }

        internal fun mergeSuggestionItems(
            isOverlayOpen: Boolean,
            rawDraft: String,
            history: List<String>,
            remote: Pair<String, OnlineSearchSuggestions>?,
            exclusionFilter: RecommendationExclusionFilter,
        ): List<DiscoverSuggestionItem> {
            if (!isOverlayOpen) return emptyList()
            val trimmed = rawDraft.trim()
            if (trimmed.isEmpty()) {
                if (history.isEmpty()) return emptyList()
                return buildList(history.size + 1) {
                    add(DiscoverSuggestionItem.RecentHeader)
                    for (entry in history) {
                        add(DiscoverSuggestionItem.RecentQuery(entry))
                    }
                }
            }

            val lowerDraft = trimmed.lowercase()
            val prefixMatches = history.filter { it.lowercase().startsWith(lowerDraft) }
            val containsMatches = history.filter {
                val lower = it.lowercase()
                !lower.startsWith(lowerDraft) && lower.contains(lowerDraft)
            }
            val matchingHistory = (prefixMatches + containsMatches).take(MAX_MATCHING_HISTORY)
            val seenQueries = matchingHistory.mapTo(HashSet()) { it.trim().lowercase() }

            val activeRemote = when {
                remote == null -> OnlineSearchSuggestions.EMPTY
                remote.first == lowerDraft -> remote.second
                lowerDraft.startsWith(remote.first) && remote.first.isNotEmpty() -> {
                    OnlineSearchSuggestions(
                        queries = remote.second.queries.filter {
                            it.query.lowercase().contains(lowerDraft)
                        },
                        entities = remote.second.entities,
                    )
                }
                else -> OnlineSearchSuggestions.EMPTY
            }

            val remoteQueries = activeRemote.queries
                .filter { seenQueries.add(it.query.trim().lowercase()) }
                .take(MAX_QUERY_PREDICTIONS)

            val filteredEntities = activeRemote.entities
                .filter { entity ->
                    when (entity) {
                        is OnlineSearchSuggestionEntity.Artist ->
                            !exclusionFilter.isArtistExcluded(entity.artist.id, entity.artist.name)
                        is OnlineSearchSuggestionEntity.Song ->
                            !exclusionFilter.isTrackExcluded(entity.track)
                        is OnlineSearchSuggestionEntity.Album ->
                            !exclusionFilter.isAlbumExcluded(entity.album)
                    }
                }
                .take(MAX_DIRECT_ENTITIES)

            val hasTextRows = matchingHistory.isNotEmpty() || remoteQueries.isNotEmpty()
            return buildList {
                matchingHistory.forEach { add(DiscoverSuggestionItem.RecentQuery(it)) }
                remoteQueries.forEach { add(DiscoverSuggestionItem.QueryPrediction(it)) }
                if (hasTextRows && filteredEntities.isNotEmpty()) {
                    add(DiscoverSuggestionItem.EntityDivider)
                }
                filteredEntities.forEach { add(DiscoverSuggestionItem.DirectEntity(it)) }
            }
        }
    }
}

@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    val exclusionManager: RecommendationExclusionManager,
    private val playbackRecordDao: PlaybackRecordDao,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val onlinePlaylistTrackDao: OnlinePlaylistTrackDao,
    private val savedAlbumDao: SavedAlbumDao,
    private val onlineSettings: OnlineSettings,
    private val innerTubeClient: InnerTubeClient,
    private val searchHistoryStore: SearchHistoryStore,
) : ViewModel() {

    var artistsRecyclerState: Parcelable? = null
    var songsRecyclerState: Parcelable? = null

    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()

    private val _affinitySnapshot = MutableStateFlow(AffinitySnapshot.EMPTY)
    private val _searchAffinityHints = MutableStateFlow(SearchAffinityHints.EMPTY)
    private val _categoryPersonalOverlay = MutableStateFlow<Pair<String, OnlineSearchResult>?>(null)
    private val overlayGate = DiscoverCategoryOverlayGate(timeoutMs = CATEGORY_OVERLAY_TIMEOUT_MS)
    private val prefetchedAffinityDetails = ConcurrentHashMap<String, OnlineArtistDetail>()
    private val prefetchedAffinityRadios = ConcurrentHashMap<String, List<OnlineTrack>>()
    private var overlayPrewarmJob: Job? = null
    private var idleAffinityPrewarmJob: Job? = null

    private val queryCoordinator = DiscoverQueryCoordinator(
        repository = repository,
        onCategoryStarted = { _, _ -> startCategoryOverlayPrewarm() },
        onSearchOrClear = {
            overlayPrewarmJob?.cancel()
            overlayGate.clearWait()
        },
        onResultsStateReset = {
            artistsRecyclerState = null
            songsRecyclerState = null
            _categoryPersonalOverlay.value = null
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

    private val suggestionsCoordinator = DiscoverSuggestionsCoordinator(
        scope = viewModelScope,
        repository = repository,
        searchHistoryStore = searchHistoryStore,
        exclusionFilterFlow = exclusionManager.filter,
    )

    val isSuggestionsOverlayOpen: StateFlow<Boolean> = suggestionsCoordinator.isOverlayOpen
    val isSuggestionsVisible: StateFlow<Boolean> = suggestionsCoordinator.isSuggestionsVisible
    val suggestionItems: StateFlow<List<DiscoverSuggestionItem>> = suggestionsCoordinator.suggestionItems

    fun openSuggestions(currentText: String) = suggestionsCoordinator.open(currentText)

    fun onSearchDraftChanged(text: String) = suggestionsCoordinator.updateDraft(text)

    fun dismissSuggestions() = suggestionsCoordinator.dismiss()

    fun removeRecentSearch(query: String) = suggestionsCoordinator.removeRecentSearch(query)

    fun clearRecentSearches() = suggestionsCoordinator.clearRecentSearches()

    val searchResults: StateFlow<List<OnlineTrack>> = repository.searchResults
    val categorizedResults: StateFlow<OnlineSearchResult> =
        combine(
            repository.categorizedResults,
            activeQueryState,
            exclusionManager.filter,
            _categoryPersonalOverlay,
        ) { result, queryState, filter, overlay ->
            if (queryState is DiscoverQueryState.Category && onlineSettings.enableLocalListeningInsights) {
                val overlayKey = categoryOverlayKey(queryState)
                val matchedOverlay = overlay?.takeIf { it.first == overlayKey }?.second
                CategoryPersonalizationBlender.blendCategoryResults(
                    canonical = result,
                    personalTracks = matchedOverlay?.tracks.orEmpty(),
                    personalArtists = matchedOverlay?.artists.orEmpty(),
                    isChristianCategory = CategoryPersonalizationBlender.isChristianCategory(
                        queryState.title,
                        queryState.apiQuery,
                    ),
                    categoryApiQuery = queryState.apiQuery,
                    exclusionFilter = filter,
                )
            } else {
                applyDiscoverExclusions(result, queryState, filter)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, OnlineSearchResult())
    val recentArtists: StateFlow<List<RecentArtist>> = repository.recentArtists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val isSearching: StateFlow<Boolean> =
        combine(repository.isSearching, overlayGate.isAwaitingOverlay) { repoSearching, awaitingOverlay ->
            repoSearching || awaitingOverlay
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val resultsUiState: StateFlow<DiscoverResultsUiState> =
        combine(
            activeQueryState,
            repository.categorizedResults,
            exclusionManager.filter,
            _categoryPersonalOverlay,
            isSearching,
        ) { queryState, result, filter, overlay, searching ->
            val blended = if (queryState is DiscoverQueryState.Category && onlineSettings.enableLocalListeningInsights) {
                val overlayKey = categoryOverlayKey(queryState)
                val matchedOverlay = overlay?.takeIf { it.first == overlayKey }?.second
                CategoryPersonalizationBlender.blendCategoryResults(
                    canonical = result,
                    personalTracks = matchedOverlay?.tracks.orEmpty(),
                    personalArtists = matchedOverlay?.artists.orEmpty(),
                    isChristianCategory = CategoryPersonalizationBlender.isChristianCategory(
                        queryState.title,
                        queryState.apiQuery,
                    ),
                    categoryApiQuery = queryState.apiQuery,
                    exclusionFilter = filter,
                )
            } else {
                applyDiscoverExclusions(result, queryState, filter)
            }
            DiscoverResultsUiState(
                queryState = queryState,
                result = blended,
                isSearching = searching,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, DiscoverResultsUiState())

    val activeDownloadsCount: StateFlow<Int> = downloadManager.activeCount
    val downloads: StateFlow<List<DownloadItem>> = downloadManager.downloads
    val downloadStatuses: StateFlow<Map<String, DownloadStatus>> = downloadManager.downloadStatuses

    private val _loadingTrackId = MutableStateFlow<String?>(null)
    val loadingTrackId: StateFlow<String?> = _loadingTrackId.asStateFlow()

    private val _rawNationalTrendingTracks = MutableStateFlow<List<OnlineTrack>>(emptyList())
    val nationalTrendingTracks: StateFlow<List<OnlineTrack>> =
        combine(_rawNationalTrendingTracks, exclusionManager.filter) { tracks, filter ->
            filter.filterTracks(tracks)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isRefreshingTrends = MutableStateFlow(false)
    val isRefreshingTrends: StateFlow<Boolean> = _isRefreshingTrends.asStateFlow()

    private val _isTrendingExpanded = MutableStateFlow(false)
    val isTrendingExpanded: StateFlow<Boolean> = _isTrendingExpanded.asStateFlow()

    init {
        innerTubeClient.affinityHintsProvider = {
            if (onlineSettings.enableLocalListeningInsights) {
                _searchAffinityHints.value
            } else {
                SearchAffinityHints.EMPTY
            }
        }
        loadNationalTrends()
        viewModelScope.launch(Dispatchers.IO) {
            repository.prewarmMoodsDirectory()
        }
        observeAffinitySignals()
        observeCategoryPersonalization()
    }

    private fun categoryOverlayKey(state: DiscoverQueryState.Category): String =
        "${state.apiQuery.trim().lowercase()}|${state.title.trim().lowercase()}"

    private data class AffinityRawInputs(
        val records: List<PlaybackRecord>,
        val favArtists: List<FavoriteArtistEntity>,
        val playlistTracks: List<OnlinePlaylistTrackEntity>,
        val dlTracks: List<OnlineTrack>,
        val exclusion: RecommendationExclusionFilter,
    )

    private fun observeAffinitySignals() {
        viewModelScope.launch {
            val completedDownloadsFlow = downloadManager.downloads
                .map { downloadItems ->
                    downloadItems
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
                }
                .distinctUntilChanged()

            combine(
                combine(
                    playbackRecordDao.observeRecentRecords(800),
                    favoriteArtistDao.observeFavoriteArtists(),
                    onlinePlaylistTrackDao.observeAll(),
                    completedDownloadsFlow,
                    exclusionManager.filter,
                ) { records, favArtists, playlistTracks, dlTracks, exclusion ->
                    AffinityRawInputs(records, favArtists, playlistTracks, dlTracks, exclusion)
                },
                savedAlbumDao.observeAllAlbums(),
            ) { raw, savedAlbumEntities ->
                val records = raw.records
                val favArtists = raw.favArtists
                val playlistTracks = raw.playlistTracks
                val dlTracks = raw.dlTracks
                val exclusion = raw.exclusion
                val insightsEnabled = onlineSettings.enableLocalListeningInsights
                val nowMs = System.currentTimeMillis()
                val (timeOfDay, dayOfWeek) = PlaybackRecord.currentContext(nowMs)
                val favArtistSummaries = favArtists.map { it.toSummary() }
                val savedAlbumSummaries = savedAlbumEntities.map { it.toSummary() }
                val favTracks = playlistTracks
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
                val snapshot = OnDeviceAffinityEngine.buildSnapshot(
                    records = records.take(800),
                    favoriteArtists = favArtistSummaries,
                    favoritedTracks = favTracks,
                    downloadedTracks = dlTracks,
                    savedAlbums = savedAlbumSummaries,
                    nowMs = nowMs,
                    currentTimeOfDay = timeOfDay,
                    currentDayOfWeek = dayOfWeek,
                    insightsEnabled = insightsEnabled,
                    exclusionFilter = exclusion,
                )
                val favNorms = favArtistSummaries
                    .map { SongMatcher.normalizeArtist(it.name) }
                    .filter { it.isNotEmpty() }
                    .toSet()
                val hints = SearchAffinityHints(
                    favoriteArtistNorms = favNorms,
                    artistScoreByNormName = snapshot.artistScoreByNormName,
                    trackScoreByKey = snapshot.trackScoreByKey,
                )
                snapshot to hints
            }
                .flowOn(Dispatchers.Default)
                .collectLatest { (snapshot, hints) ->
                _affinitySnapshot.value = snapshot
                _searchAffinityHints.value = hints
                if (onlineSettings.enableLocalListeningInsights && snapshot.rankedArtists.isNotEmpty()) {
                    scheduleIdleAffinityPrewarm(snapshot)
                }
            }
        }
    }

    private fun scheduleIdleAffinityPrewarm(snapshot: AffinitySnapshot) {
        val candidates = snapshot.rankedArtists.take(3)
        val hasUncached = candidates.any { c ->
            (!c.artistId.isNullOrBlank() && !prefetchedAffinityDetails.containsKey(c.normalizedName)) ||
                (c.topSeedTracks.isNotEmpty() && !prefetchedAffinityRadios.containsKey(c.normalizedName))
        }
        if (!hasUncached) return
        idleAffinityPrewarmJob?.cancel()
        idleAffinityPrewarmJob = viewModelScope.launch(Dispatchers.IO) {
            prewarmAffinityCandidates(
                candidates = candidates,
                concurrency = 2,
                filter = exclusionManager.filter.value,
            )
        }
    }

    private suspend fun prewarmAffinityCandidates(
        candidates: List<org.nov0caina.sounder.online.recommendation.ArtistAffinity>,
        concurrency: Int,
        filter: RecommendationExclusionFilter,
    ) {
        val semaphore = Semaphore(concurrency)
        coroutineScope {
            candidates.forEach { candidate ->
                val artistId = candidate.artistId?.takeIf { it.isNotBlank() }
                if (artistId != null && !prefetchedAffinityDetails.containsKey(candidate.normalizedName)) {
                    async {
                        semaphore.withPermit {
                            try {
                                val detail = repository.browseArtistOverview(artistId)
                                prefetchedAffinityDetails[candidate.normalizedName] = detail
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                val seedTrack = candidate.topSeedTracks.firstOrNull {
                    OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
                } ?: candidate.topSeedTracks.firstOrNull()
                if (seedTrack != null && !prefetchedAffinityRadios.containsKey(candidate.normalizedName)) {
                    async {
                        semaphore.withPermit {
                            try {
                                val radio = repository.getTrackRadio(
                                    seedTrack = seedTrack,
                                    maxTracks = 12,
                                    exclusionFilter = filter,
                                )
                                if (radio.isNotEmpty()) {
                                    prefetchedAffinityRadios[candidate.normalizedName] = radio
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startCategoryOverlayPrewarm() {
        val snapshot = _affinitySnapshot.value
        val insightsEnabled = onlineSettings.enableLocalListeningInsights
        if (!insightsEnabled || snapshot.rankedArtists.isEmpty()) {
            overlayGate.clearWait()
            return
        }
        overlayGate.beginCategoryWait(hasAffinitySignals = true)
        overlayPrewarmJob?.cancel()
        overlayPrewarmJob = viewModelScope.launch(Dispatchers.IO) {
            prewarmAffinityCandidates(
                candidates = snapshot.rankedArtists.take(4),
                concurrency = 4,
                filter = exclusionManager.filter.value,
            )
        }
    }

    private fun observeCategoryPersonalization() {
        val sessionController = DiscoverCategoryOverlaySessionController<Pair<String, OnlineSearchResult>>(
            overlayGate = overlayGate,
            insightsEnabledProvider = { onlineSettings.enableLocalListeningInsights },
            onCommitOverlay = { overlayResult -> _categoryPersonalOverlay.value = overlayResult },
        )
        viewModelScope.launch {
            combine(
                repository.categorizedResults,
                repository.isSearching,
                activeQueryState,
                queryCoordinator.categorySessionId,
            ) { canonical, repoSearching, queryState, sessionId ->
                OverlayTriggerState(canonical, repoSearching, queryState, sessionId)
            }.collectLatest { (canonical, repoSearching, queryState, sessionId) ->
                sessionController.handleTrigger(
                    canonical = canonical,
                    repoSearching = repoSearching,
                    queryState = queryState,
                    sessionId = sessionId,
                ) { resolvedCanonical, categoryState ->
                    val snapshot = _affinitySnapshot.value
                    val filter = exclusionManager.filter.value
                    val isChristian = CategoryPersonalizationBlender.isChristianCategory(
                        categoryState.title,
                        categoryState.apiQuery,
                    )
                    val semaphore = Semaphore(4)
                    var seeds = CategoryPersonalizationBlender.selectCompatibleSeeds(
                        snapshot = snapshot,
                        categoryTitle = categoryState.title,
                        categoryApiQuery = categoryState.apiQuery,
                        canonicalResult = resolvedCanonical,
                        maxSeeds = 2,
                    )

                    val prefetchedRadioBySeed = HashMap<String, List<OnlineTrack>>()
                    val prefetchedDetailBySeed = HashMap<String, OnlineArtistDetail>()
                    if (seeds.size < 2 && !isChristian && snapshot.rankedArtists.isNotEmpty()) {
                        val matchedNorms = seeds.map { it.normalizedName }.toSet()
                        val probeCandidates = snapshot.rankedArtists
                            .filter {
                                it.normalizedName !in matchedNorms &&
                                    (it.isFavoriteArtist || it.hasNonRecordSignal || it.qualifyingPlayCount >= 2) &&
                                    (it.artistId != null || it.topSeedTracks.isNotEmpty())
                            }
                            .take(3)
                        if (probeCandidates.isNotEmpty()) {
                            val relatedMap = HashMap<String, Set<String>>()
                            coroutineScope {
                                probeCandidates.map { candidate ->
                                    async {
                                        semaphore.withPermit {
                                            val neighborNorms = HashSet<String>()
                                            val warmDetail = prefetchedAffinityDetails[candidate.normalizedName]
                                            val detail = warmDetail ?: candidate.artistId?.takeIf { it.isNotBlank() }?.let { id ->
                                                try {
                                                    repository.browseArtistOverview(id).also {
                                                        prefetchedAffinityDetails[candidate.normalizedName] = it
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    null
                                                }
                                            }
                                            if (detail != null) {
                                                prefetchedDetailBySeed[candidate.normalizedName] = detail
                                                detail.relatedArtists.forEach { rel ->
                                                    val n = SongMatcher.normalizeArtist(rel.name)
                                                    if (n.isNotEmpty()) neighborNorms.add(n)
                                                }
                                            }
                                            val seedTrack = candidate.topSeedTracks.firstOrNull {
                                                OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
                                            } ?: candidate.topSeedTracks.firstOrNull()
                                            if (seedTrack != null && neighborNorms.size < 4) {
                                                val warmRadio = prefetchedAffinityRadios[candidate.normalizedName]
                                                val radio = warmRadio ?: try {
                                                    repository.getTrackRadio(seedTrack, maxTracks = 10, exclusionFilter = filter).also {
                                                        if (it.isNotEmpty()) {
                                                            prefetchedAffinityRadios[candidate.normalizedName] = it
                                                        }
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    emptyList()
                                                }
                                                if (radio.isNotEmpty()) {
                                                    prefetchedRadioBySeed[candidate.normalizedName] = radio
                                                    radio.forEach { tr ->
                                                        OnDeviceAffinityEngine.splitArtistCredits(tr.artist).forEach { (credit, _) ->
                                                            val n = SongMatcher.normalizeArtist(credit)
                                                            if (n.isNotEmpty()) neighborNorms.add(n)
                                                        }
                                                    }
                                                }
                                            }
                                            candidate.normalizedName to neighborNorms
                                        }
                                    }
                                }.awaitAll().forEach { (norm, neighbors) ->
                                    if (neighbors.isNotEmpty()) relatedMap[norm] = neighbors
                                }
                            }
                            if (relatedMap.isNotEmpty()) {
                                seeds = CategoryPersonalizationBlender.selectCompatibleSeeds(
                                    snapshot = snapshot,
                                    categoryTitle = categoryState.title,
                                    categoryApiQuery = categoryState.apiQuery,
                                    canonicalResult = resolvedCanonical,
                                    maxSeeds = 2,
                                    relatedArtistNormsBySeedNorm = relatedMap,
                                )
                            }
                        }
                    }
                    if (seeds.isEmpty()) {
                        return@handleTrigger null
                    }

                    val overlayKey = categoryOverlayKey(categoryState)
                    val personalTracks = mutableListOf<OnlineTrack>()
                    val personalArtists = mutableListOf<OnlineArtistSummary>()
                    coroutineScope {
                        val radioTasks = seeds.mapNotNull { seed ->
                            val cachedRadio = prefetchedRadioBySeed[seed.normalizedName]
                                ?: prefetchedAffinityRadios[seed.normalizedName]
                            if (cachedRadio != null) {
                                personalTracks.addAll(cachedRadio)
                                null
                            } else {
                                val seedTrack = seed.topSeedTracks.firstOrNull {
                                    OnDeviceAffinityEngine.isYoutubeVideoId(it.id)
                                } ?: seed.topSeedTracks.firstOrNull()
                                seedTrack?.let { tr ->
                                    async {
                                        semaphore.withPermit {
                                            try {
                                                repository.getTrackRadio(tr, maxTracks = 12, exclusionFilter = filter).also {
                                                    if (it.isNotEmpty()) {
                                                        prefetchedAffinityRadios[seed.normalizedName] = it
                                                    }
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                emptyList()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val artistTasks = seeds.mapNotNull { seed ->
                            val cachedDetail = prefetchedDetailBySeed[seed.normalizedName]
                                ?: prefetchedAffinityDetails[seed.normalizedName]
                            if (cachedDetail != null) {
                                val avatar = cachedDetail.avatarUrl
                                if (!avatar.isNullOrBlank() && cachedDetail.name.isNotBlank()) {
                                    personalArtists.add(
                                        OnlineArtistSummary(
                                            id = cachedDetail.id,
                                            name = cachedDetail.name,
                                            avatarUrl = avatar,
                                            subtitle = cachedDetail.subscribers,
                                        )
                                    )
                                }
                                personalArtists.addAll(cachedDetail.relatedArtists.take(4))
                                null
                            } else {
                                seed.artistId?.takeIf { it.isNotBlank() }?.let { artistId ->
                                    async {
                                        semaphore.withPermit {
                                            try {
                                                repository.browseArtistOverview(artistId).also {
                                                    prefetchedAffinityDetails[seed.normalizedName] = it
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                null
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        radioTasks.awaitAll().forEach { personalTracks.addAll(it) }
                        artistTasks.awaitAll().filterNotNull().forEach { detail ->
                            val avatar = detail.avatarUrl
                            if (!avatar.isNullOrBlank() && detail.name.isNotBlank()) {
                                personalArtists.add(
                                    OnlineArtistSummary(
                                        id = detail.id,
                                        name = detail.name,
                                        avatarUrl = avatar,
                                        subtitle = detail.subscribers,
                                    )
                                )
                            }
                            personalArtists.addAll(detail.relatedArtists.take(4))
                        }
                    }
                    overlayKey to OnlineSearchResult(
                        artists = personalArtists,
                        tracks = personalTracks,
                    )
                }
            }
        }
    }

    private data class OverlayTriggerState(
        val canonical: OnlineSearchResult,
        val repoSearching: Boolean,
        val queryState: DiscoverQueryState,
        val sessionId: Long,
    )

    fun loadNationalTrends(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            if (forceRefresh) _isRefreshingTrends.value = true
            try {
                val feed = repository.getHomeFeed(forceRefresh = forceRefresh)
                _rawNationalTrendingTracks.value = feed.trendingTracks
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to load national trending charts in Discover")
            } finally {
                if (forceRefresh) _isRefreshingTrends.value = false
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

    fun search(query: String) {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            suggestionsCoordinator.recordManualSearch(trimmed)
        }
        suggestionsCoordinator.dismiss()
        queryCoordinator.search(viewModelScope, query)
    }

    fun selectCategory(title: String, apiQuery: String) {
        suggestionsCoordinator.dismiss()
        queryCoordinator.selectCategory(viewModelScope, title, apiQuery)
    }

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

    fun playSuggestedTrack(
        track: OnlineTrack,
        playbackModel: PlaybackViewModel,
    ) {
        playTrackInternal(
            track = track,
            playbackModel = playbackModel,
            forceContextualRadio = true,
        )
    }

    fun playTrack(track: OnlineTrack, playbackModel: PlaybackViewModel) {
        playTrackInternal(track, playbackModel, forceContextualRadio = false)
    }

    private fun playTrackInternal(
        track: OnlineTrack,
        playbackModel: PlaybackViewModel,
        forceContextualRadio: Boolean,
    ) {
        launchSingleTrackPlayback(
            scope = viewModelScope,
            loadingTrackId = _loadingTrackId,
            track = track,
            coordinator = playbackJobCoordinator,
        ) {
            L.d("playTrack: Resolving stream for %s (%s)", track.title, track.id)
            val effectiveQueryState = if (forceContextualRadio) {
                DiscoverQueryState.Search(track.title)
            } else {
                activeQueryState.value
            }
            executeDiscoverTrackPlayback(
                track = track,
                queryState = effectiveQueryState,
                listTracks = categorizedResults.value.tracks,
                exclusionFilter = exclusionManager.filter.value,
                coordinator = playbackJobCoordinator,
                scope = viewModelScope,
                resolvePlayableSong = ::resolveToPlayableSong,
                toQuickSong = ::toSong,
                fetchRadioTracks = { seed, filter ->
                    val radio = repository.getTrackRadio(seed, maxTracks = 25, exclusionFilter = filter)
                    if (radio.size >= 10) {
                        radio
                    } else {
                        radio + repository.queryQuickCategorized("${seed.artist} radio").tracks
                    }
                },
                isStillActiveTrack = { id, uid ->
                    isSameActiveTrack(playbackModel.song.value, id, uid)
                },
                onPlayImmediate = { song, queue ->
                    playbackModel.play(song, queue)
                },
                onAppendQueue = { songs, extraTracks ->
                    playbackModel.addToQueue(songs)
                    playbackJobCoordinator.scheduleTrackPrefetch(
                        scope = viewModelScope,
                        tracks = extraTracks,
                        currentTrackId = null,
                        downloadManager = downloadManager,
                        streamingCacheManager = streamingCacheManager,
                        repository = repository,
                    )
                },
                onScheduleInitialPrefetch = { queueTracks, currentId ->
                    playbackJobCoordinator.scheduleTrackPrefetch(
                        scope = viewModelScope,
                        tracks = queueTracks,
                        currentTrackId = currentId,
                        downloadManager = downloadManager,
                        streamingCacheManager = streamingCacheManager,
                        repository = repository,
                    )
                },
            )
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
         * Slicing contract for artist sections across Discover `All` and `Artists` tabs:
         * - Manual text searches highlight a singular Top Result hero + horizontal carousel on `All`
         *   and drop the hero card from the 3-column grid on `Artists`.
         * - Category & mood explorations omit the singular hero and display a 3-column multi-artist
         *   grid directly on `All` (capped at [categoryAllGridCap] with overflow button) while
         *   starting the `Artists` tab grid at index `0`.
         */
        data class DiscoverArtistPresentationSlice(
            val showTopResultHero: Boolean,
            val topHeroArtist: OnlineArtistSummary?,
            val allTabUsesGrid: Boolean,
            val allTabArtists: List<OnlineArtistSummary>,
            val showAllTabMoreArtistsButton: Boolean,
            val artistsTabGridArtists: List<OnlineArtistSummary>,
        )

        internal fun computeArtistPresentationSlice(
            queryState: DiscoverQueryState,
            artists: List<OnlineArtistSummary>,
            categoryAllGridCap: Int = 9,
        ): DiscoverArtistPresentationSlice {
            val validArtists = artists.filter { !it.avatarUrl.isNullOrBlank() }
            return if (queryState is DiscoverQueryState.Category) {
                DiscoverArtistPresentationSlice(
                    showTopResultHero = false,
                    topHeroArtist = null,
                    allTabUsesGrid = true,
                    allTabArtists = validArtists.take(categoryAllGridCap),
                    showAllTabMoreArtistsButton = validArtists.size > categoryAllGridCap,
                    artistsTabGridArtists = validArtists,
                )
            } else {
                DiscoverArtistPresentationSlice(
                    showTopResultHero = validArtists.isNotEmpty(),
                    topHeroArtist = validArtists.firstOrNull(),
                    allTabUsesGrid = false,
                    allTabArtists = validArtists,
                    showAllTabMoreArtistsButton = false,
                    artistsTabGridArtists = if (validArtists.size > 1) validArtists.drop(1) else emptyList(),
                )
            }
        }

        /**
         * Returns true when tapping a single track should spawn a contextual `RDAMVM` radio
         * continuation queue (manual text searches) instead of queuing unrelated search rows.
         */
        internal fun shouldUseContextualRadioQueue(queryState: DiscoverQueryState): Boolean =
            queryState is DiscoverQueryState.Search

        internal fun launchSingleTrackPlayback(
            scope: CoroutineScope,
            loadingTrackId: MutableStateFlow<String?>,
            track: OnlineTrack,
            coordinator: OnlinePlaybackJobCoordinator,
            execute: suspend () -> Unit,
        ): Job? {
            if (loadingTrackId.value == track.id) return null
            coordinator.cancelBackgroundWork()
            loadingTrackId.value = track.id
            return coordinator.launchPlaybackResolution(scope) {
                try {
                    execute()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.e(e, "Failed to resolve stream and play online track %s", track.title)
                } finally {
                    if (loadingTrackId.value == track.id) {
                        loadingTrackId.value = null
                    }
                }
            }
        }

        /**
         * Coordinates single-track playback in Discover:
         * - Manual text searches start the selected track immediately and enrich the queue via
         *   contextual `RDAMVM` radio asynchronously while guarding against track switches.
         * - Category/mood exploration plays the curated category track list immediately.
         */
        internal suspend fun executeDiscoverTrackPlayback(
            track: OnlineTrack,
            queryState: DiscoverQueryState,
            listTracks: List<OnlineTrack>,
            exclusionFilter: RecommendationExclusionFilter,
            coordinator: OnlinePlaybackJobCoordinator,
            scope: CoroutineScope,
            resolvePlayableSong: suspend (OnlineTrack) -> Song,
            toQuickSong: (OnlineTrack) -> Song,
            fetchRadioTracks: suspend (OnlineTrack, RecommendationExclusionFilter) -> List<OnlineTrack>,
            isStillActiveTrack: (String, String) -> Boolean,
            onPlayImmediate: (Song, List<Song>) -> Unit,
            onAppendQueue: (List<Song>, List<OnlineTrack>) -> Unit,
            onScheduleInitialPrefetch: (List<OnlineTrack>, String) -> Unit,
        ) {
            val targetSong = resolvePlayableSong(track)
            val targetUid = targetSong.uid.toString()
            if (shouldUseContextualRadioQueue(queryState)) {
                onPlayImmediate(targetSong, listOf(targetSong))
                coordinator.launchQueueEnrichment(scope) {
                    val radioCandidates = fetchRadioTracks(track, exclusionFilter)
                    val orderedTracks = HomeFeedViewModel.filterContextualRadioTracks(
                        seedTrack = track,
                        candidates = radioCandidates,
                        maxTracks = 25,
                        exclusionFilter = exclusionFilter,
                    )
                    val extraTracks = orderedTracks.filter { it.id != track.id }
                    if (extraTracks.isEmpty()) return@launchQueueEnrichment
                    if (isStillActiveTrack(track.id, targetUid)) {
                        onAppendQueue(extraTracks.map(toQuickSong), extraTracks)
                    }
                }
            } else {
                val queueTracks = if (listTracks.isNotEmpty()) listTracks else listOf(track)
                val queue = queueTracks.map { t ->
                    if (t.id == track.id) targetSong else toQuickSong(t)
                }
                val finalQueue = if (queue.any { it.uid.toString() == targetUid }) {
                    queue
                } else {
                    listOf(targetSong) + queue
                }
                onPlayImmediate(targetSong, finalQueue)
                onScheduleInitialPrefetch(queueTracks, track.id)
            }
        }

        /**
         * Filters category and mood exploration results against [filter] while leaving manual text
         * search results visible so users can locate, play, exclude, or restore items directly.
         */
        internal const val CATEGORY_OVERLAY_TIMEOUT_MS = 1200L

        internal fun computeArtistsTabList(
            queryState: DiscoverQueryState,
            artists: List<OnlineArtistSummary>,
            categoryAllGridCap: Int = 9,
        ): List<OnlineArtistSummary> =
            computeArtistPresentationSlice(
                queryState = queryState,
                artists = artists,
                categoryAllGridCap = categoryAllGridCap,
            ).artistsTabGridArtists

        internal fun computeSongsTabMoreList(
            tracks: List<OnlineTrack>,
            songsTopPicksCap: Int = 6,
        ): List<OnlineTrack> = tracks.drop(songsTopPicksCap)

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
