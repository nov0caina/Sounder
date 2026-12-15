/*
 * Copyright (c) 2021 Auxio Project
 * SearchViewModel.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.nov0caina.sounder.search

import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.nov0caina.sounder.R
import org.nov0caina.sounder.list.BasicHeader
import org.nov0caina.sounder.list.Item
import org.nov0caina.sounder.list.PlainDivider
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.SavedAlbumDao
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.repository.SavedAlbumRepository
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.db.PlaybackRecordDao
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/** Tracks distinct search query/filter generations for scroll-to-top decisions. */
internal class SearchQueryTracker {
    private val _queryGeneration = MutableStateFlow(0L)
    val queryGeneration: StateFlow<Long> = _queryGeneration.asStateFlow()

    var lastQuery: String? = null
        private set

    var lastFilters: Set<MusicType>? = null
        private set

    var hasLaunchedKeyboard: Boolean = false

    fun onSearch(query: String?, filters: Set<MusicType>): Boolean {
        val queryChanged = query != lastQuery
        val filtersChanged = lastFilters != null && filters != lastFilters
        lastQuery = query
        lastFilters = filters.toSet()
        if (queryChanged || filtersChanged) {
            _queryGeneration.value += 1
            return true
        }
        return false
    }

    fun onFiltersUpdated(filters: Set<MusicType>): Boolean {
        val changed = filters != lastFilters
        lastFilters = filters.toSet()
        if (changed) {
            _queryGeneration.value += 1
        }
        return changed
    }
}

/** Coordinates search debouncing, cancellation, and immediate blank-query clears. */
internal class SearchDispatchController(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMs: Long = SearchViewModel.SEARCH_DEBOUNCE_MS,
) {
    private var currentJob: Job? = null

    fun submit(
        query: String?,
        immediate: Boolean = false,
        onClear: () -> Unit,
        onExecute: suspend (String) -> Unit,
    ) {
        currentJob?.cancel()
        if (query.isNullOrBlank()) {
            onClear()
            return
        }
        currentJob =
            scope.launch(dispatcher) {
                if (!immediate && debounceMs > 0L) {
                    delay(debounceMs)
                }
                onExecute(query)
            }
    }
}

/**
 * An [ViewModel] that keeps performs search operations and tracks their results.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class SearchViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val searchEngine: SearchEngine,
    private val searchSettings: SearchSettings,
    private val playbackSettings: PlaybackSettings,
    private val playbackRecordDao: PlaybackRecordDao,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val onlinePlaylistTrackDao: OnlinePlaylistTrackDao,
    private val savedAlbumDao: SavedAlbumDao,
    private val onlineSettings: OnlineSettings,
    private val savedAlbumRepository: SavedAlbumRepository,
) : ViewModel(), MusicRepository.UpdateListener, SavedAlbumRepository.Listener {
    private val queryTracker = SearchQueryTracker()
    private val searchDispatcher = SearchDispatchController(viewModelScope)

    @Volatile
    private var latestAffinityWeights: LocalAffinityWeights = LocalAffinityWeights.EMPTY

    val queryGeneration: StateFlow<Long> = queryTracker.queryGeneration

    var savedLayoutManagerState: Parcelable? = null

    var hasLaunchedKeyboard: Boolean
        get() = queryTracker.hasLaunchedKeyboard
        set(value) {
            queryTracker.hasLaunchedKeyboard = value
        }

    /** The results of the last [search] call, if any. */
    val searchResults: StateFlow<List<Item>>
        field = MutableStateFlow(listOf<Item>())

    /** The [PlaySong] instructions to use when playing a [Song]. */
    val playWith
        get() = playbackSettings.playInListWith

    init {
        musicRepository.addUpdateListener(this)
        savedAlbumRepository.addListener(this)
        observeLocalAffinitySignals()
    }

    private fun observeLocalAffinitySignals() {
        viewModelScope.launch {
            combine(
                playbackRecordDao.observeAll(),
                favoriteArtistDao.observeFavoriteArtists(),
                onlinePlaylistTrackDao.observeAll(),
                savedAlbumDao.observeAllAlbums(),
            ) { records, favArtists, playlistTracks, savedAlbumEntities ->
                val favSummaries = favArtists.map { it.toSummary() }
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
                buildLocalAffinityWeights(
                    records = records.take(800),
                    favoriteArtists = favSummaries,
                    favoritedTracks = favTracks,
                    savedAlbums = savedAlbumSummaries,
                    insightsEnabled = onlineSettings.enableLocalListeningInsights,
                )
            }
                .flowOn(Dispatchers.Default)
                .collect { weights ->
                    latestAffinityWeights = weights
                }
        }
    }

    override fun onCleared() {
        savedAlbumRepository.removeListener(this)
        musicRepository.removeUpdateListener(this)
    }

    override fun onSavedAlbumsChanged() {
        val query = queryTracker.lastQuery
        if (!query.isNullOrEmpty()) {
            search(query, immediate = true)
        }
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary || changes.userLibrary) {
            L.d("Music changed, re-searching library")
            search(queryTracker.lastQuery, immediate = true)
        }
    }

    /**
     * Asynchronously search the music library. Results will be pushed to [searchResults]. Will
     * cancel any previous search operations started prior.
     *
     * @param query The query to search the music library for.
     */
    fun search(query: String?) {
        search(query, immediate = false)
    }

    internal fun search(query: String?, immediate: Boolean) {
        if (queryTracker.onSearch(query, searchSettings.filters)) {
            savedLayoutManagerState = null
        }

        val library = musicRepository.library
        if (library == null) {
            L.d("No library available for search, aborting")
            searchDispatcher.submit(null, immediate = true, onClear = { searchResults.value = listOf() }, onExecute = {})
            return
        }

        searchDispatcher.submit(
            query = query,
            immediate = immediate,
            onClear = {
                L.d("Cannot search for the empty query, clearing results")
                searchResults.value = listOf()
            },
            onExecute = { activeQuery ->
                L.d("Searching music library for $activeQuery")
                searchResults.value = searchImpl(library, activeQuery)
            },
        )
    }

    private suspend fun searchImpl(library: Library, query: String): List<Item> {
        val filters = searchSettings.filters
        val savedAlbums = savedAlbumRepository.albums.value
        val weights = if (onlineSettings.enableLocalListeningInsights) {
            latestAffinityWeights
        } else {
            LocalAffinityWeights.EMPTY
        }
        val results = searchEngine.search(library, savedAlbums, filters, query, weights)

        return buildList {
            results.artists?.let {
                L.d("Adding ${it.size} artists to search results")
                val header = BasicHeader(R.string.lbl_artists)
                add(header)
                addAll(it)
            }
            results.albums?.let {
                L.d("Adding ${it.size} albums to search results")
                val header = BasicHeader(R.string.lbl_albums)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(it)
            }
            results.playlists?.let {
                L.d("Adding ${it.size} playlists to search results")
                val header = BasicHeader(R.string.lbl_playlists)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(it)
            }
            results.genres?.let {
                L.d("Adding ${it.size} genres to search results")
                val header = BasicHeader(R.string.lbl_genres)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(it)
            }
            results.songs?.let {
                L.d("Adding ${it.size} songs to search results")
                val header = BasicHeader(R.string.lbl_songs)
                if (isNotEmpty()) {
                    add(PlainDivider(header))
                }

                add(header)
                addAll(it)
            }
        }
    }

    /** The current filters used for search. */
    val filters: Set<MusicType>
        get() = searchSettings.filters

    /**
     * Update the filters used by search. Will trigger a research.
     *
     * @param filters The new filters to use.
     */
    fun updateFilters(filters: Set<MusicType>) {
        searchSettings.filters = filters
        if (queryTracker.onFiltersUpdated(filters)) {
            savedLayoutManagerState = null
        }
        search(queryTracker.lastQuery, immediate = true)
    }

    internal companion object {
        internal const val SEARCH_DEBOUNCE_MS = 120L

        internal fun tierFromScore(score: Double): Int = when {
            score >= 12.0 -> 4
            score >= 6.0 -> 3
            score >= 2.5 -> 2
            score > 0.0 -> 1
            else -> 0
        }

        internal fun buildLocalAffinityWeights(
            records: List<PlaybackRecord>,
            favoriteArtists: List<OnlineArtistSummary>,
            favoritedTracks: List<OnlineTrack>,
            savedAlbums: List<OnlineAlbumSummary> = emptyList(),
            insightsEnabled: Boolean,
            nowMs: Long = System.currentTimeMillis(),
        ): LocalAffinityWeights {
            if (!insightsEnabled) return LocalAffinityWeights.EMPTY
            val snapshot = OnDeviceAffinityEngine.buildSnapshot(
                records = records,
                favoriteArtists = favoriteArtists,
                favoritedTracks = favoritedTracks,
                savedAlbums = savedAlbums,
                nowMs = nowMs,
                insightsEnabled = true,
            )

            val songBonusByKey = HashMap<String, Int>()
            for ((key, score) in snapshot.trackScoreByKey) {
                val tier = tierFromScore(score)
                if (tier > 0) songBonusByKey[key] = tier
            }

            val artistBonusByNorm = HashMap<String, Int>()
            for ((normName, score) in snapshot.artistScoreByNormName) {
                val tier = tierFromScore(score)
                if (tier > 0) artistBonusByNorm[normName] = tier
            }

            val albumRawScores = HashMap<String, Double>()
            fun accumulateAlbum(title: String, artist: String, album: String?) {
                val cleanAlbum = album?.trim().orEmpty()
                if (cleanAlbum.isEmpty()) return
                val trackKey = OnDeviceAffinityEngine.trackAffinityKey(title, artist)
                val trackScore = snapshot.trackScoreByKey[trackKey] ?: return
                val albumKey = "${SongMatcher.normalizeTitle(cleanAlbum)}|${SongMatcher.normalizeArtist(artist)}"
                albumRawScores[albumKey] = (albumRawScores[albumKey] ?: 0.0) + trackScore
            }
            for (record in records) {
                accumulateAlbum(record.title, record.artist, record.album)
            }
            for (fav in favoritedTracks) {
                accumulateAlbum(fav.title, fav.artist, fav.album)
            }
            val albumBonusByNormKey = HashMap<String, Int>()
            for ((albumKey, score) in albumRawScores) {
                val tier = tierFromScore(score)
                if (tier > 0) albumBonusByNormKey[albumKey] = tier
            }

            return LocalAffinityWeights(
                songBonusByKey = songBonusByKey,
                artistBonusByNormName = artistBonusByNorm,
                albumBonusByNormKey = albumBonusByNormKey,
            )
        }
    }
}
