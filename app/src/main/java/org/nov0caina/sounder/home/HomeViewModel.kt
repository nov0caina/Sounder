/*
 * Copyright (c) 2021 Auxio Project
 * HomeViewModel.kt is part of Auxio.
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
 
package org.nov0caina.sounder.home

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.EnumMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.nov0caina.sounder.home.tabs.Tab
import org.nov0caina.sounder.list.ListSettings
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.util.Event
import org.nov0caina.sounder.util.MutableEvent
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * The ViewModel for managing the tab data and lists of the home view.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class HomeViewModel
internal constructor(
    private val homeSettings: HomeSettings,
    private val listSettings: ListSettings,
    private val playbackSettings: PlaybackSettings,
    homeGeneratorFactory: HomeGenerator.Factory,
    computeDispatcher: CoroutineDispatcher,
) : ViewModel(), HomeGenerator.Invalidator {
    @Inject
    constructor(
        homeSettings: HomeSettings,
        listSettings: ListSettings,
        playbackSettings: PlaybackSettings,
        homeGeneratorFactory: HomeGenerator.Factory,
    ) : this(
        homeSettings = homeSettings,
        listSettings = listSettings,
        playbackSettings = playbackSettings,
        homeGeneratorFactory = homeGeneratorFactory,
        computeDispatcher = Dispatchers.Default,
    )
    /** A list of [Song]s, sorted by the preferred [Sort], to be shown in the home view. */
    val songList: StateFlow<List<Song>>
        field = MutableStateFlow(listOf<Song>())

    /** Instructions for how to update [songList] in the UI. */
    val songInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [songList]. */
    val songSort: Sort
        get() = listSettings.songSort

    /** The [PlaySong] instructions to use when playing a [Song]. */
    val playWith
        get() = playbackSettings.playInListWith

    /** A list of [Album]s, sorted by the preferred [Sort], to be shown in the home view. */
    val albumList: StateFlow<List<Album>>
        field = MutableStateFlow(listOf<Album>())

    /** Instructions for how to update [albumList] in the UI. */
    val albumInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [albumList]. */
    val albumSort: Sort
        get() = listSettings.albumSort

    private val _albumFilter = MutableStateFlow(AlbumFilter.ALL)
    val albumFilter: StateFlow<AlbumFilter> = _albumFilter.asStateFlow()

    val hasSavedAlbums: StateFlow<Boolean>
        field = MutableStateFlow(false)

    val hasAnyAlbums: StateFlow<Boolean>
        field = MutableStateFlow(false)

    private var allAlbumsCache: List<Album> = emptyList()

    private val _artistList = MutableStateFlow(listOf<Artist>())
    /**
     * A list of [Artist]s, sorted by the preferred [Sort], to be shown in the home view. Note that
     * if "Hide collaborators" is on, this list will not include collaborator [Artist]s.
     */
    val artistList: MutableStateFlow<List<Artist>>
        get() = _artistList

    /** Instructions for how to update [artistList] in the UI. */
    val artistInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [artistList]. */
    val artistSort: Sort
        get() = listSettings.artistSort

    /** A list of [Genre]s, sorted by the preferred [Sort], to be shown in the home view. */
    val genreList: StateFlow<List<Genre>>
        field = MutableStateFlow(listOf<Genre>())

    /** Instructions for how to update [genreList] in the UI. */
    val genreInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [genreList]. */
    val genreSort: Sort
        get() = listSettings.genreSort

    /** A list of [Playlist]s, sorted by the preferred [Sort], to be shown in the home view. */
    val playlistList: StateFlow<List<Playlist>>
        field = MutableStateFlow(listOf<Playlist>())

    val empty: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Instructions for how to update [genreList] in the UI. */
    val playlistInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [genreList]. */
    val playlistSort: Sort
        get() = listSettings.playlistSort

    private val homeGenerator = homeGeneratorFactory.create(this)
    private val computeScope = CoroutineScope(SupervisorJob() + computeDispatcher)
    private val listJobs = EnumMap<MusicType, Job>(MusicType::class.java)
    private val listJobsLock = Any()

    /**
     * A list of [MusicType] corresponding to the current [Tab] configuration, excluding invisible
     * [Tab]s.
     */
    var currentTabTypes = homeGenerator.tabs()
        private set

    private val _currentTabType = MutableStateFlow(currentTabTypes[0])
    /** The [MusicType] of the currently shown [Tab]. */
    val currentTabType: StateFlow<MusicType> = _currentTabType

    /**
     * A marker to re-create all library tabs, usually initiated by a settings change. When this
     * flag is true, all tabs (and their respective ViewPager2 fragments) will be re-created from
     * scratch.
     */
    val recreateTabs: Event<Unit>
        field = MutableEvent<Unit>()

    private val _isFastScrolling = MutableStateFlow(false)
    /** A marker for whether the user is fast-scrolling in the home view or not. */
    val isFastScrolling: StateFlow<Boolean> = _isFastScrolling

    val showOuter: Event<Outer>
        field = MutableEvent<Outer>()

    val chooseMusicLocations: Event<Unit>
        field = MutableEvent<Unit>()

    val scanDeviceMusic: Event<Unit>
        field = MutableEvent<Unit>()

    init {
        homeGenerator.attach()
    }

    override fun onCleared() {
        homeGenerator.release()
        computeScope.cancel()
    }

    override fun invalidateEmpty() {
        empty.value = homeGenerator.empty()
    }

    override fun invalidateMusic(type: MusicType, instructions: UpdateInstructions) {
        if (type == MusicType.DOWNLOADS || type == MusicType.OFFLINE_BACKUP) {
            return
        }
        val job =
            computeScope.launch {
                when (type) {
                    MusicType.SONGS -> {
                        val songs = homeGenerator.songs()
                        ensureActive()
                        songInstructions.put(instructions)
                        songList.value = songs
                    }
                    MusicType.ALBUMS -> {
                        val hasSaved = homeGenerator.hasSavedAlbums()
                        val sorted = homeGenerator.albums()
                        ensureActive()
                        hasSavedAlbums.value = hasSaved
                        val activeFilter =
                            if (!hasSaved && _albumFilter.value != AlbumFilter.ALL) {
                                _albumFilter.value = AlbumFilter.ALL
                                AlbumFilter.ALL
                            } else {
                                _albumFilter.value
                            }
                        val filtered = filterAlbums(sorted, activeFilter)
                        allAlbumsCache = sorted
                        hasAnyAlbums.value = sorted.isNotEmpty()
                        albumInstructions.put(instructions)
                        albumList.value = filtered
                    }
                    MusicType.ARTISTS -> {
                        val artists = homeGenerator.artists()
                        ensureActive()
                        artistInstructions.put(instructions)
                        _artistList.value = artists
                    }
                    MusicType.GENRES -> {
                        val genres = homeGenerator.genres()
                        ensureActive()
                        genreInstructions.put(instructions)
                        genreList.value = genres
                    }
                    MusicType.PLAYLISTS -> {
                        val playlists = homeGenerator.playlists()
                        ensureActive()
                        playlistInstructions.put(instructions)
                        playlistList.value = playlists
                    }
                    MusicType.DOWNLOADS,
                    MusicType.OFFLINE_BACKUP -> Unit
                }
            }
        synchronized(listJobsLock) { listJobs.put(type, job)?.cancel() }
    }

    override fun invalidateTabs() {
        val newTabs = homeGenerator.tabs()
        if (newTabs == currentTabTypes) {
            return
        }
        currentTabTypes = newTabs
        if (_currentTabType.value !in currentTabTypes && currentTabTypes.isNotEmpty()) {
            _currentTabType.value = currentTabTypes[0]
        }
        recreateTabs.put(Unit)
    }

    /**
     * Apply a new [Sort] to [songList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applySongSort(sort: Sort) {
        listSettings.songSort = sort
    }

    /**
     * Apply a new [Sort] to [albumList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyAlbumSort(sort: Sort) {
        listSettings.albumSort = sort
    }

    /**
     * Apply a new [AlbumFilter] to [albumList].
     */
    fun setAlbumFilter(filter: AlbumFilter) {
        if (_albumFilter.value == filter) return
        _albumFilter.value = filter
        albumInstructions.put(UpdateInstructions.Replace(0))
        albumList.value = filterAlbums(allAlbumsCache, filter)
    }

    /**
     * Apply a new [Sort] to [artistList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyArtistSort(sort: Sort) {
        listSettings.artistSort = sort
    }

    /**
     * Apply a new [Sort] to [genreList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreSort(sort: Sort) {
        listSettings.genreSort = sort
    }

    /**
     * Apply a new [Sort] to [playlistList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyPlaylistSort(sort: Sort) {
        listSettings.playlistSort = sort
    }

    /**
     * Update [currentTabType] to reflect a new ViewPager2 position
     *
     * @param pagerPos The new position of the ViewPager2 instance.
     */
    fun synchronizeTabPosition(pagerPos: Int) {
        if (pagerPos in currentTabTypes.indices) {
            L.d("Updating current tab to ${currentTabTypes[pagerPos]}")
            _currentTabType.value = currentTabTypes[pagerPos]
        }
    }

    /**
     * Persist a new ordering of visible [MusicType] tabs (e.g. after a drag-and-drop reorder
     * on the Library TabLayout), keeping any hidden tabs in their relative positions and
     * preserving the user's currently active [currentTabType].
     */
    fun reorderVisibleTabs(newVisibleOrder: List<MusicType>) {
        currentTabTypes = newVisibleOrder
        homeSettings.homeTabs =
            HomeSettingsImpl.reorderVisibleTabs(homeSettings.homeTabs, newVisibleOrder)
    }

    /**
     * Update whether the user is fast scrolling or not in the home view.
     *
     * @param isFastScrolling true if the user is currently fast scrolling, false otherwise.
     */
    fun setFastScrolling(isFastScrolling: Boolean) {
        L.d("Updating fast scrolling state: $isFastScrolling")
        _isFastScrolling.value = isFastScrolling
    }

    fun startChooseMusicLocations() {
        chooseMusicLocations.put(Unit)
    }

    fun startScanDevice() {
        scanDeviceMusic.put(Unit)
    }

    fun showSettings() {
        showOuter.put(Outer.Settings)
    }

    fun showAbout() {
        showOuter.put(Outer.About)
    }
}

sealed interface Outer {
    data object Settings : Outer

    data object About : Outer
}
