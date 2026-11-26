/*
 * Copyright (c) 2021 Auxio Project
 * ArtistListFragment.kt is part of Auxio.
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
import javax.inject.Inject
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentHomeListBinding
import org.nov0caina.sounder.detail.DetailViewModel
import org.nov0caina.sounder.home.HomeFragment
import org.nov0caina.sounder.home.HomeViewModel
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.list.ListFragment
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.SelectableListListener
import org.nov0caina.sounder.list.adapter.SelectionIndicatorAdapter
import org.nov0caina.sounder.list.recycler.ArtistViewHolder
import org.nov0caina.sounder.list.recycler.FastScrollRecyclerView
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.online.artist.ArtistCoverResolver
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.formatDurationMsPopup
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.positiveOrNull
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

/**
 * A [ListFragment] that shows a list of [Artist]s.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class ArtistListFragment :
    ListFragment<Artist, FragmentHomeListBinding>(),
    FastScrollRecyclerView.PopupProvider,
    FastScrollRecyclerView.Listener,
    ScrollableToTop {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    @Inject lateinit var artistCoverResolver: ArtistCoverResolver
    private var lastObservedCoverRev = 0L
    private val artistAdapter =
        ArtistAdapter(this) { artist -> artistCoverResolver.scheduleResolve(artist) }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeRecycler.apply {
            id = R.id.home_artist_recycler
            adapter = artistAdapter
            popupProvider = this@ArtistListFragment
            listener = this@ArtistListFragment
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_artist_48)
            contentDescription = getString(R.string.lbl_artists)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_artists)

        binding.homeNoMusicAction.setOnClickListener { homeModel.startScanDevice() }
        binding.homeNoMusicSecondaryAction.setOnClickListener {
            homeModel.startChooseMusicLocations()
        }

        lastObservedCoverRev = ArtistCoverManager.coverChanges.value
        collectImmediately(homeModel.artistList, ::updateArtists)
        collectImmediately(homeModel.empty, musicModel.indexingState, ::updateNoMusicIndicator)
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(ArtistCoverManager.coverChanges) { rev ->
            if (rev != lastObservedCoverRev) {
                lastObservedCoverRev = rev
                if (artistAdapter.itemCount > 0) {
                    artistAdapter.notifyItemRangeChanged(0, artistAdapter.itemCount)
                }
            }
        }
        (parentFragment as? HomeFragment)?.onChildScrollViewReady(this)
    }

    override fun getScrollTargetView(): View? = binding?.homeRecycler

    override fun scrollToTop() {
        binding?.homeRecycler?.let { SmartScrollToTop.scrollRecyclerToTop(it) }
    }

    override fun onDestroyBinding(binding: FragmentHomeListBinding) {
        super.onDestroyBinding(binding)
        binding.homeRecycler.apply {
            adapter = null
            popupProvider = null
            listener = null
        }
    }

    override fun getPopupData(pos: Int): FastScrollRecyclerView.PopupProvider.PopupData? {
        val artist = homeModel.artistList.value.getOrNull(pos) ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.artistSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(artist.name.thumb() ?: "?")

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                artist.durationMs?.formatDurationMsPopup()?.let {
                    FastScrollRecyclerView.PopupProvider.PopupData(it)
                }

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                artist.songs.size.positiveOrNull()?.toString()?.let {
                    FastScrollRecyclerView.PopupProvider.PopupData(it)
                }

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Artist) {
        detailModel.showArtist(item)
    }

    override fun onOpenMenu(item: Artist) {
        listModel.openMenu(R.menu.parent, item)
    }

    private fun updateArtists(artists: List<Artist>) {
        artistAdapter.update(artists, homeModel.artistInstructions.consume())
        artistCoverResolver.scheduleResolveAll(artists)
    }

    private fun updateNoMusicIndicator(empty: Boolean, indexingState: IndexingState?) {
        val binding = requireBinding()
        binding.homeRecycler.isInvisible = empty
        binding.homeNoMusic.isInvisible = !empty
        val canShowActions =
            indexingState == null || (empty && indexingState is IndexingState.Completed)
        binding.homeNoMusicAction.isVisible = canShowActions
        binding.homeNoMusicSecondaryAction.isVisible = canShowActions
    }

    private fun updateSelection(selection: List<Music>) {
        artistAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the artist if it is currently playing, and if the currently
        // playing song is also contained within.
        val artist = (parent as? Artist)?.takeIf { song?.run { artists.contains(it) } ?: false }
        artistAdapter.setPlaying(artist, isPlaying)
    }

    /**
     * A [SelectionIndicatorAdapter] that shows a list of [Artist]s using [ArtistViewHolder].
     *
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    private class ArtistAdapter(
        private val listener: SelectableListListener<Artist>,
        private val onBindArtist: (Artist) -> Unit,
    ) : SelectionIndicatorAdapter<Artist, ArtistViewHolder>(ArtistViewHolder.DIFF_CALLBACK) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ArtistViewHolder.from(parent)

        override fun onBindViewHolder(holder: ArtistViewHolder, position: Int) {
            val item = getItem(position)
            holder.bind(item, listener)
            onBindArtist(item)
        }
    }
}
