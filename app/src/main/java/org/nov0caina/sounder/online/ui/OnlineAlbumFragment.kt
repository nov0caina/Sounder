package org.nov0caina.sounder.online.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import org.nov0caina.sounder.playback.ui.loadWithPairedGlow
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentOnlineAlbumBinding
import org.nov0caina.sounder.databinding.LayoutOfflineStateBinding
import org.nov0caina.sounder.databinding.LayoutOnlineAlbumSectionsBinding
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.list.recycler.SwipeToQueueHelper
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.oxycblt.musikr.Song
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics
import org.nov0caina.sounder.ui.ScrollToTopPillController
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.ui.createButtonLoadingDrawable
import org.nov0caina.sounder.ui.performSpringPop
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast

@AndroidEntryPoint
class OnlineAlbumFragment :
    ViewBindingFragment<FragmentOnlineAlbumBinding>(),
    AppBarLayout.OnOffsetChangedListener,
    ScrollableToTop {

    @Inject lateinit var imageLoader: ImageLoader

    private val albumModel: OnlineAlbumViewModel by viewModels()
    private val catalogActionModel: OnlineCatalogActionViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val args: OnlineAlbumFragmentArgs by navArgs()

    private var sectionsBinding: LayoutOnlineAlbumSectionsBinding? = null
    private var albumConcatAdapter: ConcatAdapter? = null
    private var albumTracksHeaderSectionAdapter: ConcatSectionAdapter? = null
    private var albumMoreSectionAdapter: ConcatSectionAdapter? = null
    private var tracklistAdapter: OnlineAlbumTrackAdapter? = null
    private var moreAlbumsAdapter: OnlineAlbumCardAdapter? = null
    private var albumTouchHelper: ItemTouchHelper? = null
    private val skeletonPulse = SkeletonPulseController()
    private var albumLoadingView: View? = null
    private var albumOfflineBinding: LayoutOfflineStateBinding? = null
    private var scrollToTopController: ScrollToTopPillController? = null
    private var spacingSmall: Int = 0
    private var lastAppBarVerticalOffset: Int = 0
    private var lastRenderedDetail: OnlineAlbumDetail? = null
    private var lastDownloadStatuses: Map<String, DownloadStatus>? = null
    private var albumPlayLoadingDrawable: IndeterminateDrawable<CircularProgressIndicatorSpec>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater): FragmentOnlineAlbumBinding =
        FragmentOnlineAlbumBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentOnlineAlbumBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        spacingSmall = resources.getDimensionPixelSize(R.dimen.spacing_small)
        applyResponsiveAlbumActionsLayout(binding)
        binding.albumAppbar.addOnOffsetChangedListener(this)

        val separators = setOf("&", ",", "+", "feat.", "feat", "ft.", "ft", "with", "vs.")
        val cleanInitialTitle = if (args.albumTitle.isBlank() || args.albumTitle.trim().lowercase() in separators) "" else args.albumTitle
        binding.albumToolbar.title = cleanInitialTitle
        binding.albumToolbar.inflateMenu(R.menu.toolbar_online_detail)
        binding.albumToolbar.setOnMenuItemClickListener { menuItem ->
            if (menuItem.itemId == R.id.action_online_more) {
                openCurrentAlbumMenu()
                true
            } else {
                false
            }
        }
        binding.albumToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.albumToolbar.titleContainer.setOnClickListener {
            if (binding.albumToolbar.titleContainer.alpha > 0.5f) {
                scrollToTop()
            }
        }
        scrollToTopController =
            ScrollToTopPillController(binding.scrollToTopPill.root) { scrollToTop() }.apply {
                attachRecyclerView(binding.albumScroll)
                setSuppressed(!binding.albumScroll.isVisible)
            }
        animateToolbarTitle(binding, 1f)

        binding.albumHeaderTitle.text = cleanInitialTitle
        binding.albumHeaderArtist.text = args.artistName
        binding.albumHeaderArtist.setOnClickListener {
            val detail = albumModel.albumDetail.value
            val artistName = detail?.artist
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
                ?: binding.albumHeaderArtist.text?.toString()?.takeIf { it.isNotBlank() }
                ?: args.artistName
            val resolvedArtistId =
                detail?.artistId?.takeIf { it.isNotBlank() } ?: args.artistId
            if (artistName.isNotBlank() || resolvedArtistId.isNotBlank()) {
                val navController = findNavController()
                val prevEntry = navController.previousBackStackEntry
                val shouldPop = shouldPopToPreviousArtist(
                    previousDestinationId = prevEntry?.destination?.id,
                    previousArtistId = prevEntry?.arguments?.getString("artistId"),
                    previousArtistName = prevEntry?.arguments?.getString("artistName"),
                    targetArtistId = resolvedArtistId,
                    targetArtistName = artistName,
                )
                if (shouldPop) {
                    navController.popBackStack()
                } else {
                    navController.navigateSafe(
                        OnlineAlbumFragmentDirections.showOnlineArtist(resolvedArtistId, artistName)
                    )
                }
            }
        }

        val sections = LayoutOnlineAlbumSectionsBinding.inflate(
            LayoutInflater.from(requireContext()),
        )
        sectionsBinding = sections

        val tracksAdapter = OnlineAlbumTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    albumModel.playTrack(track, playbackModel)
                }
            },
            onDownloadClick = { track ->
                org.nov0caina.sounder.online.download.DownloadActionHelper.handleTrackDownloadClick(
                    context = requireContext(),
                    lifecycleOwner = viewLifecycleOwner,
                    downloadManager = albumModel.downloadManager,
                    track = track,
                    onStateChanged = {
                        updateAlbumDownloadButton()
                        tracklistAdapter?.refreshTrackStates()
                    },
                    onDeleted = { musicModel.refresh() }
                )
            },
            isDownloaded = { track -> albumModel.isDownloaded(track) },
            isDownloading = { track -> albumModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            albumArtist = args.artistName,
            onTrackLongClick = { track ->
                openSongMenu(track)
            }
        )
        tracklistAdapter = tracksAdapter

        moreAlbumsAdapter = OnlineAlbumCardAdapter(
            onAlbumClick = { album ->
                val resolvedArtistName =
                    album.artistName?.takeIf { it.isNotBlank() }
                        ?: albumModel.albumDetail.value?.artist
                        ?: args.artistName
                val resolvedArtistId =
                    album.artistId?.takeIf { it.isNotBlank() }
                        ?: albumModel.albumDetail.value?.artistId?.takeIf { it.isNotBlank() }
                        ?: args.artistId
                findNavController().navigateSafe(
                    OnlineAlbumFragmentDirections.showOnlineAlbum(
                        album.id,
                        album.title,
                        resolvedArtistName,
                        resolvedArtistId,
                    )
                )
            },
            onAlbumLongClick = { album -> openMoreAlbumMenu(album) },
        )
        sections.albumMoreRecycler.adapter = moreAlbumsAdapter

        val tracksHeaderSection = ConcatSectionAdapter(sections.albumTracksHeader, initiallyVisible = true)
            .also { albumTracksHeaderSectionAdapter = it }
        val moreAlbumsSection = ConcatSectionAdapter(sections.albumMoreSection, initiallyVisible = false)
            .also { albumMoreSectionAdapter = it }

        val concatAdapter = ConcatAdapter(
            tracksHeaderSection,
            tracksAdapter,
            moreAlbumsSection,
        )
        albumConcatAdapter = concatAdapter
        binding.albumScroll.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = concatAdapter
            itemAnimator = null
            setHasFixedSize(false)
        }

        albumTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { viewHolder -> viewHolder.bindingAdapter === tracksAdapter },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = tracksAdapter.currentList.getOrNull(pos)
                        if (track != null) {
                            albumModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.albumScroll) }

        binding.albumPlayButton.setOnClickListener {
            if (albumModel.isAlbumPlayLoading.value) return@setOnClickListener
            if (isAlbumCurrent()) {
                playbackModel.togglePlaying()
            } else {
                albumModel.playAlbum(playbackModel)
            }
        }

        binding.albumFavoriteButton.apply {
            attachSpringTouchFeedback(MotionPhysics.ICON_SQUISH_SCALE)
            setOnClickListener { button ->
                albumModel.toggleSaveToLibrary { isSaved ->
                    if (!isAdded || this@OnlineAlbumFragment.binding == null) {
                        return@toggleSaveToLibrary
                    }
                    if (MotionPhysics.shouldTriggerFavoritePop(isSaved)) {
                        button.performSpringPop()
                    }
                    context?.showToast(
                        if (isSaved) R.string.msg_album_saved_to_library
                        else R.string.msg_album_removed_from_library
                    )
                }
            }
        }

        binding.albumDownloadButton.setOnClickListener {
            val detail = albumModel.albumDetail.value ?: return@setOnClickListener
            val status = albumModel.getAlbumDownloadStatus()

            if (status == AlbumDownloadStatus.DOWNLOADING) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.dialog_download_waiting_title)
                    .setMessage(R.string.dialog_download_waiting_message)
                    .setPositiveButton(R.string.btn_download_now) { _, _ ->
                        albumModel.downloadAlbum(allowMeteredNetwork = true)
                        Snackbar.make(
                            binding.root,
                            getString(R.string.album_enqueued_for_download, albumModel.getUndownloadedTracksCount()),
                            Snackbar.LENGTH_SHORT
                        ).show()
                        updateAlbumDownloadButton()
                        tracklistAdapter?.refreshTrackStates()
                    }
                    .setNeutralButton(R.string.lbl_delete_download) { _, _ ->
                        for (track in detail.tracks) {
                            albumModel.downloadManager.cancel(track.id)
                            albumModel.downloadManager.removeDownload(track.id)
                        }
                        updateAlbumDownloadButton()
                        tracklistAdapter?.refreshTrackStates()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return@setOnClickListener
            }

            if (status == AlbumDownloadStatus.COMPLETED) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.lbl_delete_download_album)
                    .setMessage(R.string.msg_confirm_delete_album)
                    .setPositiveButton(R.string.btn_delete) { _, _ ->
                        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                            for (track in detail.tracks) {
                                albumModel.downloadManager.deleteDownloadedSong(
                                    OnlineSong(track, Uri.parse("sounder://stream/${track.id}"))
                                )
                            }
                            withContext(Dispatchers.Main) {
                                requireContext().showToast(R.string.msg_download_deleted)
                                musicModel.refresh()
                                updateAlbumDownloadButton()
                                tracklistAdapter?.refreshTrackStates()
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return@setOnClickListener
            }

            if (!org.nov0caina.sounder.util.StoragePermissionHelper.hasPermission(requireContext())) {
                Snackbar.make(binding.root, R.string.msg_storage_permission_required, Snackbar.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val undownloadedCount = albumModel.getUndownloadedTracksCount()
            if (undownloadedCount <= 0) {
                updateAlbumDownloadButton()
                return@setOnClickListener
            }

            val needsWifiConfirm = detail.tracks.any {
                !albumModel.isDownloaded(it) && albumModel.downloadManager.requiresCellularConfirmation(it)
            }
            if (needsWifiConfirm) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.dialog_download_cellular_title)
                    .setMessage(R.string.dialog_download_cellular_message)
                    .setPositiveButton(R.string.btn_download_now) { _, _ ->
                        albumModel.downloadAlbum(allowMeteredNetwork = true)
                        Snackbar.make(
                            binding.root,
                            getString(R.string.album_enqueued_for_download, undownloadedCount),
                            Snackbar.LENGTH_SHORT
                        ).show()
                        updateAlbumDownloadButton()
                        tracklistAdapter?.refreshTrackStates()
                    }
                    .setNeutralButton(R.string.btn_wait_for_wifi) { _, _ ->
                        albumModel.downloadAlbum(allowMeteredNetwork = false)
                        requireContext().showToast(getString(R.string.msg_download_waiting_wifi, detail.title))
                        updateAlbumDownloadButton()
                        tracklistAdapter?.refreshTrackStates()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                albumModel.downloadAlbum(allowMeteredNetwork = false)
                Snackbar.make(
                    binding.root,
                    getString(R.string.album_enqueued_for_download, undownloadedCount),
                    Snackbar.LENGTH_SHORT
                ).show()
                updateAlbumDownloadButton()
                tracklistAdapter?.refreshTrackStates()
            }
        }

        albumModel.loadAlbum(
            args.albumId,
            args.albumTitle,
            args.artistName,
            args.artistId,
            args.fallbackTrackTitle,
        )
        albumModel.albumDetail.value?.let { cachedDetail ->
            renderAlbumDetail(binding, cachedDetail, restoreScrollAndBanner = true)
        }
        val cachedMoreAlbums = albumModel.moreAlbums.value
        if (cachedMoreAlbums.isNotEmpty()) {
            moreAlbumsAdapter?.submitList(cachedMoreAlbums)
            albumMoreSectionAdapter?.setVisible(true)
        }

        collect(playbackModel.song) {
            tracklistAdapter?.refreshTrackStates()
            updateAlbumPlayButton()
        }

        collect(playbackModel.isPlaying) {
            tracklistAdapter?.refreshTrackStates()
            updateAlbumPlayButton()
        }

        collect(playbackModel.isBuffering) {
            tracklistAdapter?.refreshTrackStates()
            updateAlbumPlayButton()
        }

        collect(albumModel.albumDetail) { detail ->
            if (detail != null && detail != lastRenderedDetail) {
                renderAlbumDetail(binding, detail, restoreScrollAndBanner = false)
            }
        }

        collect(albumModel.moreAlbums) { albums ->
            moreAlbumsAdapter?.submitList(albums)
            albumMoreSectionAdapter?.setVisible(albums.isNotEmpty())
        }

        collect(albumModel.isLoading) { isLoading ->
            val hasData = albumModel.albumDetail.value != null
            if (isLoading && !hasData) {
                showSkeleton(binding)
                binding.albumScroll.isVisible = false
                binding.albumHeaderContainer.isVisible = false
                binding.albumAmbientGlow.isVisible = false
                albumOfflineBinding?.root?.isVisible = false
                animateToolbarTitle(binding, 1f)
            } else if (!isLoading && !hasData) {
                hideSkeleton()
                binding.albumScroll.isVisible = false
                binding.albumHeaderContainer.isVisible = false
                binding.albumAmbientGlow.isVisible = false
                animateToolbarTitle(binding, 1f)
                OfflineStateHelper.showOrInflate(
                    existingBinding = albumOfflineBinding,
                    stub = binding.albumOfflineStub,
                    onInflated = { albumOfflineBinding = it },
                    onRetry = {
                        albumModel.loadAlbum(
                            args.albumId,
                            args.albumTitle,
                            args.artistName,
                            args.artistId,
                            args.fallbackTrackTitle,
                        )
                    },
                )
            } else {
                hideSkeleton()
                val wasHeaderHidden = !binding.albumHeaderContainer.isVisible
                albumOfflineBinding?.root?.isVisible = false
                binding.albumHeaderContainer.isVisible = true
                binding.albumAmbientGlow.isVisible = true
                binding.albumScroll.isVisible = true
                if (wasHeaderHidden) {
                    applyCollapsedHeaderVisualState(
                        binding,
                        collapsed = albumModel.uiState.value.isAppBarCollapsed,
                    )
                }
            }
            scrollToTopController?.setSuppressed(!binding.albumScroll.isVisible)
            binding.albumProgress.isVisible = isLoading && hasData
        }

        collect(albumModel.isAlbumPlayLoading) {
            updateAlbumPlayButton()
        }

        collect(albumModel.isSavedInLibrary) { isSaved ->
            binding.albumFavoriteButton.apply {
                setIconResource(
                    if (isSaved) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24
                )
                iconTint = context?.getAttrColorCompat(
                    if (isSaved) androidx.appcompat.R.attr.colorPrimary
                    else com.google.android.material.R.attr.colorOnSurfaceVariant
                )
                contentDescription = getString(
                    if (isSaved) R.string.lbl_remove_from_library
                    else R.string.lbl_save_to_library
                )
            }
        }

        collect(albumModel.loadingTrackId) {
            tracklistAdapter?.refreshTrackStates()
        }

        collect(albumModel.downloadStatuses) { statusMap ->
            if (statusMap != lastDownloadStatuses) {
                lastDownloadStatuses = statusMap
                updateAlbumDownloadButton()
                tracklistAdapter?.refreshTrackStates()
            }
        }

        collect(musicModel.indexingState) { state ->
            if (state !is IndexingState.Completed && state != null) return@collect
            updateAlbumDownloadButton()
            tracklistAdapter?.refreshTrackStates()
        }

        collect(listModel.menu.flow) { menu ->
            if (menu is Menu.ForSong) {
                findNavController().navigateSafe(
                    InnerDirections.actionGlobalSongMenu(menu.parcel)
                )
            }
        }

        collect(musicModel.playlistDecision.flow) { decision ->
            if (decision is PlaylistDecision.Add) {
                findNavController().navigateSafe(
                    InnerDirections.actionGlobalAddToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray()
                    )
                )
            }
        }
    }

    private fun openSongMenu(track: OnlineTrack) {
        val albumCoverUrl = albumModel.albumDetail.value?.coverUrl?.takeIf { it.isNotBlank() }
        val trackForMenu = if (track.artworkUrl.isNullOrBlank() && albumCoverUrl != null) {
            track.copy(artworkUrl = albumCoverUrl)
        } else {
            track
        }
        val onlineSong = OnlineSong(trackForMenu, Uri.parse("https://music.youtube.com/watch?v=${trackForMenu.id}"))
        listModel.openMenu(R.menu.song, onlineSong, PlaySong.ByItself)
    }

    private fun openCurrentAlbumMenu() {
        val detail = albumModel.albumDetail.value
        if (detail != null) {
            catalogActionModel.cachePreloadedAlbum(detail)
        }
        val albumId = detail?.id?.takeIf { it.isNotBlank() } ?: args.albumId
        val title = detail?.title?.takeIf { it.isNotBlank() } ?: args.albumTitle
        val artistName = detail?.artist?.takeIf { it.isNotBlank() } ?: args.artistName
        val artistId = detail?.artistId?.takeIf { it.isNotBlank() } ?: args.artistId
        val trackCount = detail?.tracks?.size ?: -1
        val totalDurationMs = detail?.tracks?.sumOf { it.durationMs } ?: -1L
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineAlbumMenu(
                OnlineAlbumMenuArgs(
                    albumId = albumId,
                    title = title,
                    year = detail?.year,
                    coverUrl = detail?.coverUrl,
                    artistName = artistName,
                    artistId = artistId,
                    hideViewAlbum = true,
                    hideGoToArtist = false,
                    trackCount = trackCount,
                    totalDurationMs = totalDurationMs,
                )
            )
        )
    }

    private fun openMoreAlbumMenu(album: OnlineAlbumSummary) {
        val detail = albumModel.albumDetail.value
        val resolvedArtistName =
            album.artistName?.takeIf { it.isNotBlank() }
                ?: detail?.artist?.takeIf { it.isNotBlank() }
                ?: args.artistName
        val resolvedArtistId =
            album.artistId?.takeIf { it.isNotBlank() }
                ?: detail?.artistId?.takeIf { it.isNotBlank() }
                ?: args.artistId
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineAlbumMenu(
                OnlineAlbumMenuArgs(
                    albumId = album.id,
                    title = album.title,
                    year = album.year,
                    coverUrl = album.coverUrl,
                    artistName = resolvedArtistName,
                    artistId = resolvedArtistId,
                    hideViewAlbum = false,
                    hideGoToArtist = false,
                )
            )
        )
    }

    private fun updateAlbumDownloadButton() {
        val binding = binding ?: return
        val detail = albumModel.albumDetail.value ?: return
        val status = albumModel.getAlbumDownloadStatus()
        val undownloadedCount = albumModel.getUndownloadedTracksCount()

        when (status) {
            AlbumDownloadStatus.COMPLETED -> {
                binding.albumDownloadButton.setText(R.string.album_downloaded)
                binding.albumDownloadButton.setIconResource(R.drawable.ic_check_24)
                binding.albumDownloadButton.isEnabled = true
                binding.albumDownloadButton.alpha = 1.0f
            }
            AlbumDownloadStatus.DOWNLOADING -> {
                binding.albumDownloadButton.setText(R.string.album_downloading)
                binding.albumDownloadButton.setIconResource(R.drawable.ic_download_24)
                binding.albumDownloadButton.isEnabled = true
                binding.albumDownloadButton.alpha = 0.7f
            }
            AlbumDownloadStatus.AVAILABLE -> {
                if (undownloadedCount < detail.tracks.size) {
                    binding.albumDownloadButton.text = getString(R.string.album_download_remaining, undownloadedCount)
                } else {
                    binding.albumDownloadButton.setText(R.string.download_album)
                }
                binding.albumDownloadButton.setIconResource(R.drawable.ic_download_24)
                binding.albumDownloadButton.isEnabled = true
                binding.albumDownloadButton.alpha = 1.0f
            }
        }
    }

    private fun isTrackMatching(track: OnlineTrack?, song: Song?): Boolean {
        if (track == null || song == null) return false
        if (song is OnlineSong) {
            if (song.onlineTrack.id == track.id) return true
        }
        val ctx = context ?: return false
        val songTitle = song.name.resolve(ctx)
        val songArtist = song.artists.resolveNames(ctx)
        return songTitle.equals(track.title, ignoreCase = true) &&
            (songArtist.contains(track.artist, ignoreCase = true) || track.artist.contains(songArtist, ignoreCase = true))
    }

    private fun isTrackPlaying(track: OnlineTrack?): Boolean {
        if (track == null || !playbackModel.isPlaying.value) return false
        return isTrackMatching(track, playbackModel.song.value)
    }

    private fun isCurrentTrack(track: OnlineTrack?): Boolean {
        if (track == null) return false
        return isTrackMatching(track, playbackModel.song.value)
    }

    private fun isAlbumCurrent(): Boolean {
        val currentSong = playbackModel.song.value ?: return false
        val detail = albumModel.albumDetail.value ?: return false
        return detail.tracks.any { isTrackMatching(it, currentSong) }
    }

    private fun isAlbumPlaying(): Boolean {
        return playbackModel.isPlaying.value && isAlbumCurrent()
    }

    private fun isTrackLoading(trackId: String): Boolean {
        if (albumModel.loadingTrackId.value == trackId) return true
        val activeTrackId = (playbackModel.song.value as? OnlineSong)?.onlineTrack?.id
        return playbackModel.isBuffering.value && activeTrackId == trackId
    }

    private fun updateAlbumPlayButton() {
        val b = binding ?: return
        val isResolving = albumModel.isAlbumPlayLoading.value
        val isBufferingAlbum = playbackModel.isBuffering.value && isAlbumCurrent()
        if (isResolving || isBufferingAlbum) {
            b.albumPlayButton.isClickable = !isResolving
            b.albumPlayButton.setText(R.string.btn_loading)
            val drawable =
                albumPlayLoadingDrawable
                    ?: createButtonLoadingDrawable(
                        context = requireContext(),
                        sizeDp = 18,
                        indicatorColor =
                            requireContext()
                                .getAttrColorCompat(
                                    com.google.android.material.R.attr.colorOnPrimary
                                )
                                .defaultColor,
                    ).also { albumPlayLoadingDrawable = it }
            b.albumPlayButton.icon = drawable
            b.albumPlayButton.contentDescription = getString(R.string.desc_loading_playback)
            return
        }
        b.albumPlayButton.isClickable = true
        val playing = isAlbumPlaying()
        if (playing) {
            b.albumPlayButton.setText(R.string.btn_pause)
            b.albumPlayButton.setIconResource(R.drawable.ic_pause_24)
            b.albumPlayButton.contentDescription = getString(R.string.btn_pause)
        } else {
            b.albumPlayButton.setText(R.string.play_album)
            b.albumPlayButton.setIconResource(R.drawable.ic_play_24)
            b.albumPlayButton.contentDescription = getString(R.string.play_album)
        }
    }

    private fun showSkeleton(b: FragmentOnlineAlbumBinding) {
        val target = albumLoadingView ?: b.albumLoadingStub.inflate().also { albumLoadingView = it }
        target.isVisible = true
        skeletonPulse.start(target)
    }

    private fun hideSkeleton() {
        skeletonPulse.stop(albumLoadingView)
        albumLoadingView?.isVisible = false
    }

    private fun applyCollapsedHeaderVisualState(
        binding: FragmentOnlineAlbumBinding,
        collapsed: Boolean,
    ) {
        val headerAlpha = if (collapsed) 0f else 1f
        val headerScale = if (collapsed) 0.88f else 1f
        binding.albumHeaderContainer.apply {
            alpha = headerAlpha
            scaleX = headerScale
            scaleY = headerScale
        }
        binding.albumAmbientGlow.apply {
            alpha = headerAlpha
            scaleX = headerScale
            scaleY = headerScale
        }
        animateToolbarTitle(binding, if (collapsed) 1f else 0f)
    }

    private fun renderAlbumDetail(
        binding: FragmentOnlineAlbumBinding,
        detail: OnlineAlbumDetail,
        restoreScrollAndBanner: Boolean,
    ) {
        val previousDetail = lastRenderedDetail
        lastRenderedDetail = detail

        hideSkeleton()
        val wasHeaderHidden = !binding.albumHeaderContainer.isVisible
        albumOfflineBinding?.root?.isVisible = false
        binding.albumHeaderContainer.isVisible = true
        binding.albumAmbientGlow.isVisible = true
        binding.albumScroll.isVisible = true

        binding.albumToolbar.title = detail.title
        binding.albumHeaderTitle.text = detail.title
        binding.albumHeaderArtist.text = detail.artist

        val yearStr = detail.year ?: ""
        val countStr =
            resources.getQuantityString(R.plurals.fmt_song_count, detail.tracks.size, detail.tracks.size)
        val totalMs = detail.tracks.sumOf { it.durationMs }
        val totalDurationStr = if (totalMs > 0) {
            val totalMins = totalMs / 1000 / 60
            if (totalMins >= 60) {
                val hours = totalMins / 60
                val mins = totalMins % 60
                "${hours}h ${mins}m"
            } else {
                "${totalMins} min"
            }
        } else ""
        val infoParts = listOfNotNull(
            yearStr.takeIf { it.isNotBlank() },
            countStr,
            totalDurationStr.takeIf { it.isNotBlank() }
        )
        binding.albumHeaderInfo.text = infoParts.joinToString(" • ")
        sectionsBinding?.albumMoreHeader?.text = getString(R.string.header_more_by, detail.artist)

        val coverChanged =
            previousDetail == null ||
                previousDetail.id != detail.id ||
                previousDetail.coverUrl != detail.coverUrl
        if (coverChanged) {
            binding.albumCoverImage.loadWithPairedGlow(
                data = detail.coverUrl,
                glowView = binding.albumAmbientGlow,
                key = detail.coverUrl,
                crossfade = !restoreScrollAndBanner,
                imageLoader = imageLoader,
            )
        }

        tracklistAdapter?.submitList(detail.tracks)
        updateAlbumDownloadButton()
        updateAlbumPlayButton()

        val uiState = albumModel.uiState.value
        if (restoreScrollAndBanner) {
            if (uiState.isAppBarCollapsed || uiState.scrollY > 0) {
                applyCollapsedHeaderVisualState(binding, collapsed = true)
                binding.albumAppbar.setExpanded(false, false)
                binding.albumScroll.post {
                    val b = this@OnlineAlbumFragment.binding ?: return@post
                    if (uiState.isAppBarCollapsed) {
                        b.albumAppbar.setExpanded(false, false)
                        applyCollapsedHeaderVisualState(b, collapsed = true)
                    }
                    if (uiState.scrollY > 0) {
                        val delta = uiState.scrollY - b.albumScroll.computeVerticalScrollOffset()
                        if (delta > 0) b.albumScroll.scrollBy(0, delta)
                    }
                }
            } else {
                applyCollapsedHeaderVisualState(binding, collapsed = false)
                binding.albumAppbar.setExpanded(true, false)
            }
        } else if (wasHeaderHidden) {
            applyCollapsedHeaderVisualState(binding, collapsed = uiState.isAppBarCollapsed)
        }
        scrollToTopController?.setSuppressed(false)
    }

    override fun scrollToTop() {
        val b = binding ?: return
        scrollToTopController?.reset()
        SmartScrollToTop.scrollRecyclerToTop(b.albumScroll, b.albumAppbar)
    }

    override fun onOffsetChanged(appBarLayout: AppBarLayout, verticalOffset: Int) {
        lastAppBarVerticalOffset = verticalOffset
        val b = binding ?: return
        val range = appBarLayout.totalScrollRange
        if (range <= 0 || !b.albumHeaderContainer.isVisible) {
            b.albumHeaderContainer.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
            }
            b.albumAmbientGlow.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
            }
            animateToolbarTitle(b, 1f)
            return
        }

        val ratio = abs(verticalOffset.toFloat()) / range.toFloat()
        val outRatio = min(ratio * 2f, 1f)
        val scale = 1f - 0.12f * outRatio
        b.albumHeaderContainer.apply {
            scaleX = scale
            scaleY = scale
            alpha = 1f - outRatio
        }
        b.albumAmbientGlow.apply {
            scaleX = scale
            scaleY = scale
            alpha = 1f - outRatio
        }

        val inRatio = ((ratio - 0.75f) / 0.25f).coerceIn(0f, 1f)
        animateToolbarTitle(b, inRatio)
    }

    private fun animateToolbarTitle(binding: FragmentOnlineAlbumBinding, ratio: Float) {
        val titleView = binding.albumToolbar.titleContainer
        titleView.alpha = ratio
        titleView.translationY = spacingSmall * (1f - ratio)
    }

    override fun onDestroyBinding(binding: FragmentOnlineAlbumBinding) {
        val totalRange = binding.albumAppbar.totalScrollRange
        val isCollapsed = if (totalRange > 0) {
            abs(lastAppBarVerticalOffset) >= totalRange / 2
        } else {
            albumModel.uiState.value.isAppBarCollapsed
        }
        albumModel.saveScrollState(
            scrollY = binding.albumScroll.computeVerticalScrollOffset(),
            isAppBarCollapsed = isCollapsed,
        )
        lastAppBarVerticalOffset = 0
        lastRenderedDetail = null
        super.onDestroyBinding(binding)
        scrollToTopController?.detach()
        scrollToTopController = null
        binding.albumToolbar.titleContainer.setOnClickListener(null)
        lastDownloadStatuses = null
        binding.albumAppbar.removeOnOffsetChangedListener(this)
        albumTouchHelper?.attachToRecyclerView(null)
        albumTouchHelper = null
        binding.albumScroll.adapter = null
        sectionsBinding?.albumMoreRecycler?.adapter = null
        sectionsBinding = null
        albumConcatAdapter = null
        albumTracksHeaderSectionAdapter = null
        albumMoreSectionAdapter = null
        tracklistAdapter = null
        moreAlbumsAdapter = null
        binding.albumPlayButton.icon = null
        albumPlayLoadingDrawable = null
        skeletonPulse.release()
        albumLoadingView = null
        albumOfflineBinding = null
    }

    private fun applyResponsiveAlbumActionsLayout(binding: FragmentOnlineAlbumBinding) {
        val stackButtons = ResponsiveLayoutMetrics.from(resources).shouldStackDualButtons
        val container = binding.albumActionsContainer
        val playParams = binding.albumPlayButton.layoutParams as LinearLayout.LayoutParams
        val downloadParams = binding.albumDownloadButton.layoutParams as LinearLayout.LayoutParams
        val favoriteParams = binding.albumFavoriteButton.layoutParams as LinearLayout.LayoutParams
        val buttonSize = (44f * resources.displayMetrics.density).toInt()

        if (stackButtons) {
            container.orientation = LinearLayout.VERTICAL
            container.gravity = Gravity.CENTER_HORIZONTAL
            playParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            playParams.weight = 0f
            playParams.marginEnd = 0
            downloadParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            downloadParams.weight = 0f
            downloadParams.marginStart = 0
            downloadParams.topMargin = spacingSmall
            favoriteParams.width = buttonSize
            favoriteParams.height = buttonSize
            favoriteParams.weight = 0f
            favoriteParams.marginStart = 0
            favoriteParams.topMargin = spacingSmall
        } else {
            container.orientation = LinearLayout.HORIZONTAL
            container.gravity = Gravity.CENTER_VERTICAL
            playParams.width = 0
            playParams.weight = 1f
            playParams.marginEnd = spacingSmall
            downloadParams.width = 0
            downloadParams.weight = 1f
            downloadParams.marginStart = spacingSmall
            downloadParams.topMargin = 0
            favoriteParams.width = buttonSize
            favoriteParams.height = buttonSize
            favoriteParams.weight = 0f
            favoriteParams.marginStart = spacingSmall
            favoriteParams.topMargin = 0
        }
        binding.albumPlayButton.layoutParams = playParams
        binding.albumDownloadButton.layoutParams = downloadParams
        binding.albumFavoriteButton.layoutParams = favoriteParams
    }
}

