/*
 * Copyright (c) 2021 Auxio Project
 * AlbumListFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder.home.list

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentHomeAlbumListBinding
import org.nov0caina.sounder.detail.DetailViewModel
import org.nov0caina.sounder.home.AlbumFilter
import org.nov0caina.sounder.home.HomeFragment
import org.nov0caina.sounder.home.HomeViewModel
import org.nov0caina.sounder.list.ListFragment
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.SelectableListListener
import org.nov0caina.sounder.list.adapter.SelectionIndicatorAdapter
import org.nov0caina.sounder.list.recycler.AlbumViewHolder
import org.nov0caina.sounder.list.recycler.FastScrollRecyclerView
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.formatDurationMsPopup
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.util.collectImmediately
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * A [ListFragment] that shows a list of [Album]s.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AlbumListFragment :
    ListFragment<Album, FragmentHomeAlbumListBinding>(),
    FastScrollRecyclerView.Listener,
    FastScrollRecyclerView.PopupProvider,
    ScrollableToTop {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val albumAdapter = AlbumAdapter(this)
    private val dateAddedCalendar = Calendar.getInstance()

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeAlbumListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeAlbumListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeRecycler.apply {
            id = R.id.home_album_recycler
            adapter = albumAdapter
            popupProvider = this@AlbumListFragment
            listener = this@AlbumListFragment
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_album_48)
            contentDescription = getString(R.string.lbl_albums)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_albums)

        binding.homeNoMusicAction.setOnClickListener { homeModel.startScanDevice() }
        binding.homeNoMusicSecondaryAction.setOnClickListener {
            homeModel.startChooseMusicLocations()
        }

        binding.albumFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val selectedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val filter = when (selectedId) {
                R.id.chip_albums_favorites -> AlbumFilter.FAVORITES
                R.id.chip_albums_downloaded -> AlbumFilter.DOWNLOADED
                else -> AlbumFilter.ALL
            }
            homeModel.setAlbumFilter(filter)
        }

        collectImmediately(homeModel.albumList, ::updateAlbums)
        collectImmediately(homeModel.hasSavedAlbums, ::updateFilterBarVisibility)
        collectImmediately(homeModel.albumFilter, ::updateSelectedFilterChip)
        collectImmediately(
            homeModel.empty,
            homeModel.albumList,
            musicModel.indexingState,
            ::updateNoMusicIndicator,
        )
        collectImmediately(homeModel.hasAnyAlbums) {
            updateNoMusicIndicator(
                homeModel.empty.value,
                homeModel.albumList.value,
                musicModel.indexingState.value,
            )
        }
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        (parentFragment as? HomeFragment)?.onChildScrollViewReady(this)
    }

    override fun getScrollTargetView(): View? = binding?.homeRecycler

    override fun scrollToTop() {
        binding?.homeRecycler?.let { SmartScrollToTop.scrollRecyclerToTop(it) }
    }

    override fun onDestroyBinding(binding: FragmentHomeAlbumListBinding) {
        super.onDestroyBinding(binding)
        binding.albumFilterChips.setOnCheckedStateChangeListener(null)
        binding.homeRecycler.apply {
            adapter = null
            popupProvider = null
            listener = null
        }
    }

    override fun getPopupData(pos: Int): FastScrollRecyclerView.PopupProvider.PopupData? {
        val album = homeModel.albumList.value.getOrNull(pos) ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.albumSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(album.name.thumb() ?: "?")

            // By Artist -> Use name of first artist
            is Sort.Mode.ByArtist ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    album.artists.firstOrNull()?.name?.thumb() ?: "?"
                )

            // Date -> Use year of the range minimum
            is Sort.Mode.ByDate -> {
                val year = album.dates?.min?.year ?: return null
                FastScrollRecyclerView.PopupProvider.PopupData(getString(R.string.fmt_number, year))
            }

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    album.durationMs.formatDurationMsPopup()
                )

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                FastScrollRecyclerView.PopupProvider.PopupData(album.songs.size.toString())

            // Last added -> Use year
            is Sort.Mode.ByDateAdded -> {
                dateAddedCalendar.timeInMillis = album.addedMs
                FastScrollRecyclerView.PopupProvider.PopupData(
                    getString(R.string.fmt_number, dateAddedCalendar.get(Calendar.YEAR))
                )
            }

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Album) {
        detailModel.showAlbum(item)
    }

    override fun onOpenMenu(item: Album) {
        listModel.openMenu(R.menu.album, item)
    }

    private fun updateAlbums(albums: List<Album>) {
        albumAdapter.update(albums, homeModel.albumInstructions.consume())
    }

    private fun updateFilterBarVisibility(hasSavedAlbums: Boolean) {
        requireBinding().albumFilterContainer.isVisible = hasSavedAlbums
    }

    private fun updateSelectedFilterChip(filter: AlbumFilter) {
        val chipId = when (filter) {
            AlbumFilter.ALL -> R.id.chip_albums_all
            AlbumFilter.FAVORITES -> R.id.chip_albums_favorites
            AlbumFilter.DOWNLOADED -> R.id.chip_albums_downloaded
        }
        val chips = requireBinding().albumFilterChips
        if (chips.checkedChipId != chipId) {
            chips.check(chipId)
        }
    }

    private fun updateNoMusicIndicator(
        empty: Boolean,
        albums: List<Album>,
        indexingState: IndexingState?,
    ) {
        val binding = requireBinding()
        val hasAlbums = albums.isNotEmpty()
        binding.homeRecycler.isInvisible = !hasAlbums
        binding.homeNoMusic.isInvisible = hasAlbums
        if (!hasAlbums) {
            if (homeModel.hasAnyAlbums.value) {
                binding.homeNoMusicMsg.setText(R.string.lng_empty_albums_filtered)
                binding.homeNoMusicAction.isVisible = false
                binding.homeNoMusicSecondaryAction.isVisible = false
            } else {
                binding.homeNoMusicMsg.setText(R.string.lng_empty_albums)
                val canShowActions =
                    indexingState == null || (empty && indexingState is IndexingState.Completed)
                binding.homeNoMusicAction.isVisible = canShowActions
                binding.homeNoMusicSecondaryAction.isVisible = canShowActions
            }
        }
    }

    private fun updateSelection(selection: List<Music>) {
        albumAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the album if it is currently playing, and if the currently
        // playing song is also contained within.
        val album = (parent as? Album)?.takeIf { song?.album == it }
        albumAdapter.setPlaying(album, isPlaying)
    }

    /**
     * A [SelectionIndicatorAdapter] that shows a list of [Album]s using [AlbumViewHolder].
     *
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    private class AlbumAdapter(private val listener: SelectableListListener<Album>) :
        SelectionIndicatorAdapter<Album, AlbumViewHolder>(AlbumViewHolder.DIFF_CALLBACK) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            AlbumViewHolder.from(parent)

        override fun onBindViewHolder(holder: AlbumViewHolder, position: Int) {
            holder.bind(getItem(position), listener)
        }
    }
}
