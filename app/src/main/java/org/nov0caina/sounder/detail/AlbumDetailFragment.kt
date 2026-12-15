/*
 * Copyright (c) 2021 Auxio Project
 * AlbumDetailFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder.detail

import android.net.Uri
import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentDetailBinding
import org.nov0caina.sounder.detail.list.AlbumDetailListAdapter
import org.nov0caina.sounder.list.Item
import org.nov0caina.sounder.list.ListFragment
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.PlaylistMessage
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.onlineArtistId
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.PlaybackDecision
import org.nov0caina.sounder.playback.formatDurationMs
import org.nov0caina.sounder.ui.BottomNavTabPolicy
import org.nov0caina.sounder.ui.ExploreNavHostOwner
import org.nov0caina.sounder.util.ConnectivityObserver
import org.nov0caina.sounder.util.SongMatcher
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.getPlural
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * A [ListFragment] that shows information about an [Album].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AlbumDetailFragment :
    DetailFragment<Album, Song>(), AlbumDetailListAdapter.Listener {
    // Information about what album to display is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel an album.
    private val args: AlbumDetailFragmentArgs by navArgs()
    private val albumListAdapter = AlbumDetailListAdapter(this)
    private var lastObservedConnected: Boolean? = null
    private var lastObservedStatuses: Map<String, DownloadStatus>? = null

    @Inject lateinit var downloadManager: DownloadManager
    @Inject lateinit var streamingCacheManager: StreamingCacheManager
    @Inject lateinit var onlineMusicRepository: OnlineMusicRepository
    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var connectivityObserver: ConnectivityObserver

    override fun getDetailListAdapter() = albumListAdapter

    override fun getToolbarParent() = detailModel.currentAlbum.value

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // -- VIEWMODEL SETUP ---
        // DetailViewModel handles most initialization from the navigation argument.
        detailModel.setAlbum(args.albumUid)
        collectImmediately(detailModel.currentAlbum, ::updateAlbum)
        collectImmediately(detailModel.albumSongList, ::updateList)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collectImmediately(listModel.selected, ::updateSelection)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collect(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)
        lastObservedConnected = connectivityObserver.currentConnection
        lastObservedStatuses = downloadManager.downloadStatuses.value
        collect(downloadManager.downloadStatuses) { statusMap ->
            if (statusMap != lastObservedStatuses) {
                lastObservedStatuses = statusMap
                albumListAdapter.notifyOfflineStateChanged()
            }
        }
        collect(connectivityObserver.isConnected) { connected ->
            if (connected != lastObservedConnected) {
                lastObservedConnected = connected
                albumListAdapter.notifyOfflineStateChanged()
            }
        }
    }

    override fun isSongDisabledOffline(song: Song): Boolean {
        return AlbumOfflinePlaybackPolicy.isSongDisabledOffline(
            song = song,
            isConnected = connectivityObserver.currentConnection,
            isTrackAvailableOffline = { id ->
                downloadManager.isDownloaded(id) || streamingCacheManager.isTrackFullyCached(id)
            },
        )
    }

    override fun onDisabledOfflineSongClick(song: Song) {
        requireContext().showToast(R.string.error_offline_track_requires_connection)
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        super.onDestroyBinding(binding)
        // Avoid possible race conditions that could cause a bad replace instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        detailModel.albumSongInstructions.consume()
    }

    override fun onPlayParent(parent: Album) {
        playAlbumWithOfflineCheck(parent, shuffle = false)
    }

    override fun onShuffleParent(parent: Album) {
        playAlbumWithOfflineCheck(parent, shuffle = true)
    }

    private fun playAlbumWithOfflineCheck(album: Album, shuffle: Boolean) {
        val ctx = context ?: return
        val isOnline = connectivityObserver.currentConnection
        if (!isOnline) {
            val sortedSongs = detailModel.albumSongSort.songs(album.songs)
            val playable = AlbumOfflinePlaybackPolicy.filterPlayableSongs(
                songs = sortedSongs,
                isConnected = false,
                isTrackAvailableOffline = { id ->
                    downloadManager.isDownloaded(id) || streamingCacheManager.isTrackFullyCached(id)
                },
            )
            if (playable.isEmpty()) {
                ctx.showToast(R.string.error_no_offline_tracks_in_album)
                return
            }
            if (shuffle) {
                playbackModel.shuffle(playable)
            } else {
                playbackModel.play(playable)
            }
            return
        }

        if (shuffle) {
            playbackModel.shuffle(album)
        } else {
            playbackModel.play(album)
        }
    }

    override fun onRealClick(item: Song) {
        if (isSongDisabledOffline(item)) {
            onDisabledOfflineSongClick(item)
            return
        }
        if (item is OnlineSong && item.uri.toString().contains("watch?v=")) {
            if (!connectivityObserver.currentConnection) {
                requireContext().showToast(R.string.error_offline_track_requires_connection)
                return
            }
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val streamInfo = onlineMusicRepository.resolveStreamInfo(
                        item.onlineTrack.id,
                        title = item.onlineTrack.title,
                        artist = item.onlineTrack.artist,
                    )
                    if (streamInfo != null && streamInfo.url.isNotBlank()) {
                        val duration =
                            if (item.onlineTrack.durationMs > 0) item.onlineTrack.durationMs
                            else streamInfo.durationMs
                        val resolvedSong = OnlineSong(
                            onlineTrack = item.onlineTrack.copy(durationMs = duration),
                            uri = Uri.parse(streamInfo.url),
                            track = item.track,
                            disc = item.disc,
                            parentAlbumProvider = { item.album },
                        )
                        playbackModel.play(resolvedSong, detailModel.playInAlbumWith)
                    } else {
                        context?.showToast(R.string.error_offline_track_requires_connection)
                    }
                } catch (e: Exception) {
                    L.e(e, "Failed to resolve online album track stream")
                    context?.showToast(R.string.error_offline_track_requires_connection)
                }
            }
            return
        }
        playbackModel.play(item, detailModel.playInAlbumWith)
    }

    override fun onOpenParentMenu() {
        val currentAlbum = detailModel.currentAlbum.value ?: return
        listModel.openMenu(R.menu.detail_album, currentAlbum)
    }

    override fun onOpenMenu(item: Song) {
        listModel.openMenu(R.menu.album_song, item, detailModel.playInAlbumWith)
    }

    override fun onOpenSortMenu() {
        findNavController().navigateSafe(AlbumDetailFragmentDirections.sort())
    }

    private fun updateAlbum(album: Album?) {
        if (album == null) {
            L.d("No album to show, navigating away")
            if (isAdded && !isDetached) {
                try {
                    findNavController().navigateUp()
                } catch (e: Exception) {
                    L.w("Failed to navigate up: $e")
                }
            }
            return
        }

        val binding = requireBinding()
        val context = requireContext()
        val name = album.name.resolve(context)

        binding.detailNormalToolbar.title = name
        binding.detailCover.bind(album)
        if (album.covers.covers.isEmpty()) {
            clearHeaderGlow()
        }
        // The type text depends on the release type (Album, EP, Single, etc.)
        binding.detailType.text = album.releaseType.resolve(context)
        binding.detailName.text = name
        // Artist name maps to the subhead text
        binding.detailSubhead.apply {
            text = album.artists.resolveNames(context)

            // Add a QoL behavior where navigation to the artist will occur if the artist
            // name is pressed.
            setOnClickListener { openAlbumArtist(album) }
        }

        // Date, song count, and duration map to the info text
        binding.detailInfo.apply {
            // Fall back to a friendlier "No date" text if the album doesn't have date information
            val date = album.dates?.resolve(context) ?: context.getString(R.string.def_date)
            val songCount = context.getPlural(R.plurals.fmt_song_count, album.songs.size)
            val duration = album.durationMs.formatDurationMs(true)
            text = context.getString(R.string.fmt_three, date, songCount, duration)
        }

        binding.detailPlayButton?.setOnClickListener { onPlayParent(album) }
        binding.detailShuffleButton?.setOnClickListener { onShuffleParent(album) }
        setToolbarPlaybackButtonsEnabled(true)
        updatePlayback(
            playbackModel.song.value,
            playbackModel.parent.value,
            playbackModel.isPlaying.value,
        )
    }

    private fun openAlbumArtist(album: Album) {
        val ctx = context ?: return
        val localArtists = musicRepository.library?.artists.orEmpty()
        val albumArtistNames = album.artists.mapNotNull { (it.name as? Name.Known)?.raw }
        val matchingLocalArtist = album.artists.firstOrNull { albumArtist ->
            localArtists.any { it.uid == albumArtist.uid }
        } ?: albumArtistNames.firstNotNullOfOrNull { targetName ->
            val normTarget = SongMatcher.normalizeArtist(targetName)
            localArtists.firstOrNull { local ->
                val localRaw = (local.name as? Name.Known)?.raw ?: return@firstOrNull false
                SongMatcher.normalizeArtist(localRaw) == normTarget
            }
        }

        if (matchingLocalArtist != null) {
            if (album.artists.size > 1 && album.artists.all { a -> localArtists.any { it.uid == a.uid } }) {
                detailModel.showArtist(album)
            } else {
                detailModel.showArtist(matchingLocalArtist)
            }
            return
        }

        val artistName = albumArtistNames.firstOrNull()?.takeIf { it.isNotBlank() } ?: ""
        val artistId = album.onlineArtistId?.takeIf { it.isNotBlank() } ?: ""
        if (artistName.isBlank() && artistId.isBlank()) {
            return
        }
        if (!connectivityObserver.currentConnection) {
            ctx.showToast(R.string.home_offline_still_no_internet)
            return
        }
        val navController = ExploreNavHostOwner.ensureOnlineNavController(this) ?: return
        navController.navigate(
            R.id.action_global_online_artist,
            bundleOf("artistId" to artistId, "artistName" to artistName),
        )
    }

    private fun updateList(list: List<Item>) {
        albumListAdapter.update(list, detailModel.albumSongInstructions.consume())
    }

    private fun handleShow(show: Show?) {
        val binding = requireBinding()
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showSong(show.song.uid))
            }

            // Songs should be scrolled to if the album matches, or a new detail
            // fragment should be launched otherwise.
            is Show.SongAlbumDetails -> {
                val currentAlbum = detailModel.currentAlbum.value ?: return
                if (currentAlbum == show.song.album) {
                    L.d("Navigating to a ${show.song} in this album")
                    scrollToAlbumSong(show.song)
                    detailModel.toShow.consume()
                } else {
                    L.d("Navigating to the album of ${show.song}")
                    findNavController()
                        .navigateSafe(AlbumDetailFragmentDirections.showAlbum(show.song.album.uid))
                }
            }

            // If the album matches, no need to do anything. Otherwise launch a new
            // detail fragment.
            is Show.AlbumDetails -> {
                val currentAlbum = detailModel.currentAlbum.value ?: return
                if (currentAlbum == show.album) {
                    L.d("Navigating to the top of this album")
                    binding.detailRecycler.scrollToPosition(0)
                    detailModel.toShow.consume()
                } else {
                    L.d("Navigating to ${show.album}")
                    findNavController()
                        .navigateSafe(AlbumDetailFragmentDirections.showAlbum(show.album.uid))
                }
            }
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showArtist(show.artist.uid))
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(AlbumDetailFragmentDirections.showArtistChoices(show.album.uid))
            }
            is Show.GenreDetails,
            is Show.PlaylistDetails -> {
                error("Unexpected show command $show")
            }
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> AlbumDetailFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForAlbum -> AlbumDetailFragmentDirections.openAlbumMenu(menu.parcel)
                is Menu.ForSelection -> AlbumDetailFragmentDirections.openSelectionMenu(menu.parcel)
                is Menu.ForArtist,
                is Menu.ForGenre,
                is Menu.ForPlaylist -> error("Unexpected menu $menu")
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        albumListAdapter.setSelected(selected.toSet())

        val binding = requireBinding()
        if (selected.isNotEmpty()) {
            binding.detailSelectionToolbar.title = getString(R.string.fmt_selected, selected.size)
            binding.detailToolbar.setVisible(R.id.detail_selection_toolbar)
        } else {
            binding.detailToolbar.setVisible(R.id.detail_normal_toolbar)
        }
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.Add -> {
                    L.d("Adding ${decision.songs.size} songs to a playlist")
                    AlbumDetailFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                }
                is PlaylistDecision.New,
                is PlaylistDecision.Import,
                is PlaylistDecision.Rename,
                is PlaylistDecision.Delete,
                is PlaylistDecision.Export -> error("Unexpected playlist decision $decision")
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        albumListAdapter.setPlaying(
            song.takeIf { parent == detailModel.currentAlbum.value },
            isPlaying,
        )
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaybackDecision.PlayFromArtist -> {
                    L.d("Launching play from artist dialog for $decision")
                    AlbumDetailFragmentDirections.playFromArtist(decision.song.uid)
                }
                is PlaybackDecision.PlayFromGenre -> {
                    L.d("Launching play from artist dialog for $decision")
                    AlbumDetailFragmentDirections.playFromGenre(decision.song.uid)
                }
            }
        findNavController().navigateSafe(directions)
    }

    private fun scrollToAlbumSong(song: Song) {
        // Calculate where the item for the currently played song is
        val pos = detailModel.albumSongList.value.indexOf(song)

        if (pos != -1) {
            // Only scroll if the song is within this album.
            val binding = requireBinding()
            // RecyclerView will scroll assuming it has the total height of the screen (i.e a
            // collapsed appbar), so we need to collapse the appbar if that's the case.
            binding.detailAppbar?.setExpanded(false)
            if (!binding.detailRecycler.canScroll()) {
                // Don't scroll if the RecyclerView goes off screen. If we go anyway, overscroll
                // kicks in and creates a weird bounce effect.
                return
            }
            binding.detailRecycler.post {
                // Use a custom smooth scroller that will settle the item in the middle of
                // the screen rather than the end.
                val centerSmoothScroller =
                    object : LinearSmoothScroller(context) {
                        init {
                            targetPosition = pos
                        }

                        override fun calculateDtToFit(
                            viewStart: Int,
                            viewEnd: Int,
                            boxStart: Int,
                            boxEnd: Int,
                            snapPreference: Int,
                        ) =
                            (boxStart + (boxEnd - boxStart) / 2) -
                                (viewStart + (viewEnd - viewStart) / 2)
                    }

                // Make sure to increment the position to make up for the detail header
                binding.detailRecycler.layoutManager?.startSmoothScroll(centerSmoothScroller)
            }
        }
    }

    private fun RecyclerView.canScroll() = computeVerticalScrollRange() > height
}
