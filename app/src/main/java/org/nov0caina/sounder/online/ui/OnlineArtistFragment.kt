package org.nov0caina.sounder.online.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.load
import coil3.request.crossfade
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.min
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentOnlineArtistBinding
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.list.recycler.SwipeToQueueHelper
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistDetail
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
class OnlineArtistFragment :
    ViewBindingFragment<FragmentOnlineArtistBinding>(),
    AppBarLayout.OnOffsetChangedListener,
    ScrollableToTop {

    @Inject lateinit var imageLoader: ImageLoader

    private val artistModel: OnlineArtistViewModel by viewModels()
    private val catalogActionModel: OnlineCatalogActionViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val args: OnlineArtistFragmentArgs by navArgs()

    private var topSongsAdapter: OnlineTrackAdapter? = null
    private var artistTouchHelper: ItemTouchHelper? = null
    private var albumsAdapter: OnlineAlbumCardAdapter? = null
    private var singlesAdapter: OnlineAlbumCardAdapter? = null
    private var relatedAdapter: RecentArtistsAdapter? = null
    private var skeletonAnimator: ObjectAnimator? = null
    private var scrollToTopController: ScrollToTopPillController? = null
    private val collapsedSongsCap: Int = 5
    private val collapsedGridCap: Int = 6
    private var spacingSmall: Int = 0
    private var isDescriptionTruncated: Boolean = false
    private var lastAppBarVerticalOffset: Int = 0
    private var lastRenderedDetail: OnlineArtistDetail? = null
    private var lastDownloadStatuses: Map<String, DownloadStatus>? = null
    private var artistPlayLoadingDrawable: IndeterminateDrawable<CircularProgressIndicatorSpec>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater): FragmentOnlineArtistBinding =
        FragmentOnlineArtistBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentOnlineArtistBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        spacingSmall = resources.getDimensionPixelSize(R.dimen.spacing_small)
        binding.artistAppbar.addOnOffsetChangedListener(this)

        binding.artistToolbar.title = args.artistName
        binding.artistToolbar.inflateMenu(R.menu.toolbar_online_detail)
        binding.artistToolbar.setOnMenuItemClickListener { menuItem ->
            if (menuItem.itemId == R.id.action_online_more) {
                openArtistProfileMenu()
                true
            } else {
                false
            }
        }
        binding.artistToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.artistToolbar.titleContainer.setOnClickListener {
            if (binding.artistToolbar.titleContainer.alpha > 0.5f) {
                scrollToTop()
            }
        }
        scrollToTopController =
            ScrollToTopPillController(binding.scrollToTopPill.root) { scrollToTop() }.apply {
                attachNestedScrollView(binding.artistScroll)
                setSuppressed(!binding.artistScroll.isVisible)
            }
        animateToolbarTitle(binding, 1f)

        binding.artistHeaderName.text = args.artistName

        topSongsAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    artistModel.playTrack(track, playbackModel)
                }
            },
            onDownloadClick = { track ->
                org.nov0caina.sounder.online.download.DownloadActionHelper.handleTrackDownloadClick(
                    context = requireContext(),
                    lifecycleOwner = viewLifecycleOwner,
                    downloadManager = artistModel.downloadManager,
                    track = track,
                    onStateChanged = { topSongsAdapter?.refreshTrackStates() },
                    onDeleted = { musicModel.refresh() }
                )
            },
            isDownloaded = { track -> artistModel.isDownloaded(track) },
            isDownloading = { track -> artistModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            showRanking = true,
            onTrackLongClick = { track ->
                openSongMenu(track)
            }
        )
        binding.artistTopSongsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = topSongsAdapter
        }

        artistTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { true },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = topSongsAdapter?.currentList?.getOrNull(pos)
                        if (track != null) {
                            artistModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.artistTopSongsRecycler) }

        albumsAdapter = OnlineAlbumCardAdapter(
            onAlbumClick = { album ->
                val resolvedArtistName =
                    artistModel.artistDetail.value?.name?.takeIf { it.isNotBlank() } ?: args.artistName
                val resolvedArtistId =
                    artistModel.artistDetail.value?.id?.takeIf { it.isNotBlank() } ?: args.artistId
                findNavController().navigateSafe(
                    OnlineArtistFragmentDirections.showOnlineAlbum(
                        album.id,
                        album.title,
                        resolvedArtistName,
                        resolvedArtistId,
                    )
                )
            },
            onAlbumLongClick = { album -> openArtistReleaseMenu(album) },
        )
        binding.artistAlbumsRecycler.adapter = albumsAdapter

        singlesAdapter = OnlineAlbumCardAdapter(
            onAlbumClick = { single ->
                val resolvedArtistName =
                    artistModel.artistDetail.value?.name?.takeIf { it.isNotBlank() } ?: args.artistName
                val resolvedArtistId =
                    artistModel.artistDetail.value?.id?.takeIf { it.isNotBlank() } ?: args.artistId
                findNavController().navigateSafe(
                    OnlineArtistFragmentDirections.showOnlineAlbum(
                        single.id,
                        single.title,
                        resolvedArtistName,
                        resolvedArtistId,
                    )
                )
            },
            onAlbumLongClick = { single -> openArtistReleaseMenu(single) },
        )
        binding.artistSinglesRecycler.adapter = singlesAdapter

        relatedAdapter = RecentArtistsAdapter(
            onArtistClick = { related ->
                findNavController().navigateSafe(
                    OnlineArtistFragmentDirections.showOnlineArtist(related.id, related.name)
                )
            },
            onArtistLongClick = { related ->
                findNavController().navigateSafe(
                    InnerDirections.actionGlobalOnlineArtistMenu(
                        OnlineArtistMenuArgs(
                            artistId = related.id,
                            name = related.name,
                            avatarUrl = related.avatarUrl,
                            subtitle = related.subtitle,
                            hideGoToArtist = false,
                            showRemoveRecent = false,
                        )
                    )
                )
            },
        )
        binding.artistRelatedRecycler.adapter = relatedAdapter

        binding.artistTopSongsToggleBtn.setOnClickListener {
            artistModel.toggleTopSongsExpanded()
            updateTopSongsList(artistModel.artistDetail.value?.topSongs.orEmpty())
        }

        binding.artistAlbumsViewToggleBtn.setOnClickListener {
            artistModel.toggleAlbumsGridMode()
            updateAlbumsSection(artistModel.artistDetail.value?.albums.orEmpty())
        }

        binding.artistAlbumsExpandBtn.setOnClickListener {
            artistModel.toggleAlbumsGridExpanded()
            updateAlbumsSection(artistModel.artistDetail.value?.albums.orEmpty())
        }

        binding.artistSinglesViewToggleBtn.setOnClickListener {
            artistModel.toggleSinglesGridMode()
            updateSinglesSection(artistModel.artistDetail.value?.singles.orEmpty())
        }

        binding.artistSinglesExpandBtn.setOnClickListener {
            artistModel.toggleSinglesGridExpanded()
            updateSinglesSection(artistModel.artistDetail.value?.singles.orEmpty())
        }

        binding.artistPlayButton.setOnClickListener {
            if (artistModel.loadingTrackId.value != null) return@setOnClickListener
            if (isArtistCurrentSong()) {
                playbackModel.togglePlaying()
            } else {
                artistModel.playTopSongs(playbackModel)
            }
        }

        binding.artistShuffleButton.setOnClickListener {
            val songs = artistModel.artistDetail.value?.topSongs.orEmpty()
            if (songs.isNotEmpty()) {
                artistModel.playTopSongs(playbackModel, shuffle = true)
                context?.showToast(R.string.lbl_shuffle)
            }
        }

        binding.artistFavoriteButton.apply {
            attachSpringTouchFeedback(MotionPhysics.ICON_SQUISH_SCALE)
            setOnClickListener { button ->
                artistModel.toggleFavorite { isFav ->
                    if (!isAdded || this@OnlineArtistFragment.binding == null) {
                        return@toggleFavorite
                    }
                    if (MotionPhysics.shouldTriggerFavoritePop(isFav)) {
                        button.performSpringPop()
                    }
                    context?.showToast(
                        if (isFav) R.string.lng_added_favorite else R.string.lng_removed_favorite
                    )
                }
            }
        }

        val toggleDescription = {
            val currentlyExpanded = artistModel.uiState.value.isDescriptionExpanded
            if (isDescriptionTruncated || currentlyExpanded) {
                artistModel.toggleDescriptionExpanded()
                applyDescriptionExpansion(
                    binding = binding,
                    isExpanded = artistModel.uiState.value.isDescriptionExpanded,
                    animateChevron = true,
                )
            }
        }
        binding.artistDescription.setOnClickListener { toggleDescription() }
        binding.artistDescriptionCard.setOnClickListener { toggleDescription() }

        OfflineStateHelper.setup(
            binding = binding.artistOfflineLayout,
            onRetry = {
                artistModel.loadArtist(args.artistId, args.artistName)
            }
        )

        artistModel.loadArtist(args.artistId, args.artistName)
        artistModel.artistDetail.value?.let { cachedDetail ->
            renderArtistDetail(binding, cachedDetail, restoreScrollAndBanner = true)
        }

        collect(playbackModel.song) {
            topSongsAdapter?.refreshTrackStates()
            updateArtistPlayButton()
        }

        collect(playbackModel.isPlaying) {
            topSongsAdapter?.refreshTrackStates()
            updateArtistPlayButton()
        }

        collect(playbackModel.isBuffering) {
            topSongsAdapter?.refreshTrackStates()
            updateArtistPlayButton()
        }

        collect(artistModel.artistDetail) { detail ->
            if (detail != null && detail != lastRenderedDetail) {
                renderArtistDetail(binding, detail, restoreScrollAndBanner = false)
            }
        }

        collect(artistModel.isLoading) { isLoading ->
            val hasData = artistModel.artistDetail.value != null
            if (isLoading && !hasData) {
                binding.artistLoadingLayout.isVisible = true
                binding.artistScroll.isVisible = false
                binding.artistHeaderContainer.isVisible = false
                binding.artistAmbientGlow.isVisible = false
                binding.artistOfflineLayout.root.isVisible = false
                animateToolbarTitle(binding, 1f)
                startSkeletonPulse()
            } else if (!isLoading && !hasData) {
                stopSkeletonPulse()
                binding.artistLoadingLayout.isVisible = false
                binding.artistScroll.isVisible = false
                binding.artistHeaderContainer.isVisible = false
                binding.artistAmbientGlow.isVisible = false
                binding.artistOfflineLayout.root.isVisible = true
                animateToolbarTitle(binding, 1f)
                OfflineStateHelper.applyProposal(
                    binding = binding.artistOfflineLayout,
                    proposal = OfflineStateHelper.getNextProposal(requireContext())
                )
            } else {
                stopSkeletonPulse()
                val wasHeaderHidden = !binding.artistHeaderContainer.isVisible
                binding.artistLoadingLayout.isVisible = false
                binding.artistOfflineLayout.root.isVisible = false
                binding.artistHeaderContainer.isVisible = true
                binding.artistAmbientGlow.isVisible = true
                binding.artistScroll.isVisible = true
                if (wasHeaderHidden) {
                    applyCollapsedHeaderVisualState(
                        binding,
                        collapsed = artistModel.uiState.value.isAppBarCollapsed,
                    )
                }
            }
            scrollToTopController?.setSuppressed(!binding.artistScroll.isVisible)
            binding.artistProgress.isVisible = isLoading && hasData
        }

        collect(artistModel.isFavorite) { isFav ->
            binding.artistFavoriteButton.apply {
                setIconResource(
                    if (isFav) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24
                )
                iconTint = context?.getAttrColorCompat(
                    if (isFav) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            }
        }

        collect(artistModel.loadingTrackId) {
            topSongsAdapter?.refreshTrackStates()
            updateArtistPlayButton()
        }

        collect(artistModel.downloads) { items ->
            val statusMap = items.associate { it.trackId to it.status }
            if (statusMap != lastDownloadStatuses) {
                lastDownloadStatuses = statusMap
                topSongsAdapter?.refreshTrackStates()
            }
        }

        collect(musicModel.indexingState) { state ->
            if (state !is IndexingState.Completed && state != null) return@collect
            topSongsAdapter?.refreshTrackStates()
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
        val onlineSong = OnlineSong(track, Uri.parse("https://music.youtube.com/watch?v=${track.id}"))
        listModel.openMenu(R.menu.song, onlineSong, PlaySong.ByItself)
    }

    private fun openArtistProfileMenu() {
        val detail = artistModel.artistDetail.value
        val artistId = detail?.id?.takeIf { it.isNotBlank() } ?: args.artistId
        val artistName = detail?.name?.takeIf { it.isNotBlank() } ?: args.artistName
        if (detail != null && detail.topSongs.isNotEmpty()) {
            catalogActionModel.cachePreloadedArtistTracks(artistId, artistName, detail.topSongs)
        }
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineArtistMenu(
                OnlineArtistMenuArgs(
                    artistId = artistId,
                    name = artistName,
                    avatarUrl = detail?.avatarUrl,
                    subtitle = detail?.subscribers,
                    hideGoToArtist = true,
                    showRemoveRecent = false,
                )
            )
        )
    }

    private fun openArtistReleaseMenu(album: OnlineAlbumSummary) {
        val detail = artistModel.artistDetail.value
        val resolvedArtistName =
            album.artistName?.takeIf { it.isNotBlank() }
                ?: detail?.name?.takeIf { it.isNotBlank() }
                ?: args.artistName
        val resolvedArtistId =
            album.artistId?.takeIf { it.isNotBlank() }
                ?: detail?.id?.takeIf { it.isNotBlank() }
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
                    hideGoToArtist = true,
                )
            )
        )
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

    private fun isArtistCurrentSong(): Boolean {
        val currentSong = playbackModel.song.value ?: return false
        val detail = artistModel.artistDetail.value
        if (detail != null && detail.topSongs.any { isTrackMatching(it, currentSong) }) {
            return true
        }
        val artistName = detail?.name ?: args.artistName
        if (artistName.isNotBlank()) {
            val ctx = context ?: return false
            val songArtist = currentSong.artists.resolveNames(ctx)
            return songArtist.contains(artistName, ignoreCase = true) || artistName.contains(songArtist, ignoreCase = true)
        }
        return false
    }

    private fun isArtistPlaying(): Boolean {
        return playbackModel.isPlaying.value && isArtistCurrentSong()
    }

    private fun isTrackLoading(trackId: String): Boolean {
        if (artistModel.loadingTrackId.value == trackId) return true
        val activeTrackId = (playbackModel.song.value as? OnlineSong)?.onlineTrack?.id
        return playbackModel.isBuffering.value && activeTrackId == trackId
    }

    private fun updateArtistPlayButton() {
        val b = binding ?: return
        val isResolving = artistModel.loadingTrackId.value != null
        val isBufferingArtist = playbackModel.isBuffering.value && isArtistCurrentSong()
        if (isResolving || isBufferingArtist) {
            b.artistPlayButton.isClickable = !isResolving
            b.artistPlayButton.setText(R.string.btn_loading)
            val drawable =
                artistPlayLoadingDrawable
                    ?: createButtonLoadingDrawable(
                        context = requireContext(),
                        sizeDp = 18,
                        indicatorColor =
                            requireContext()
                                .getAttrColorCompat(
                                    com.google.android.material.R.attr.colorOnPrimary
                                )
                                .defaultColor,
                    ).also { artistPlayLoadingDrawable = it }
            b.artistPlayButton.icon = drawable
            b.artistPlayButton.contentDescription = getString(R.string.desc_loading_playback)
            return
        }
        b.artistPlayButton.isClickable = true
        val playing = isArtistPlaying()
        if (playing) {
            b.artistPlayButton.setText(R.string.btn_pause)
            b.artistPlayButton.setIconResource(R.drawable.ic_pause_24)
            b.artistPlayButton.contentDescription = getString(R.string.btn_pause)
        } else {
            b.artistPlayButton.setText(R.string.btn_play)
            b.artistPlayButton.setIconResource(R.drawable.ic_play_24)
            b.artistPlayButton.contentDescription = getString(R.string.btn_play)
        }
    }

    private fun startSkeletonPulse() {
        val b = binding ?: return
        val target = b.artistLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.artistLoadingLayout
        if (skeletonAnimator == null) {
            skeletonAnimator = ObjectAnimator.ofFloat(target, "alpha", 0.35f, 0.85f).apply {
                duration = 900
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
            }
        }
        if (skeletonAnimator?.isStarted != true) {
            skeletonAnimator?.start()
        }
    }

    private fun stopSkeletonPulse() {
        skeletonAnimator?.cancel()
        val b = binding ?: return
        val target = b.artistLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.artistLoadingLayout
        target.alpha = 1.0f
    }

    private fun applyDescriptionExpansion(
        binding: FragmentOnlineArtistBinding,
        isExpanded: Boolean,
        animateChevron: Boolean,
    ) {
        binding.artistDescription.maxLines = if (isExpanded) Int.MAX_VALUE else 4
        binding.artistDescription.ellipsize =
            if (isExpanded) null else android.text.TextUtils.TruncateAt.END
        val targetRotation = if (isExpanded) 180f else 0f
        if (animateChevron) {
            binding.artistDescriptionChevron.animate()
                .rotation(targetRotation)
                .setDuration(200)
                .start()
        } else {
            binding.artistDescriptionChevron.rotation = targetRotation
        }
    }

    private fun applyCollapsedHeaderVisualState(
        binding: FragmentOnlineArtistBinding,
        collapsed: Boolean,
    ) {
        val headerAlpha = if (collapsed) 0f else 1f
        val headerScale = if (collapsed) 0.88f else 1f
        binding.artistHeaderContainer.apply {
            alpha = headerAlpha
            scaleX = headerScale
            scaleY = headerScale
        }
        binding.artistAmbientGlow.apply {
            alpha = headerAlpha
            scaleX = headerScale
            scaleY = headerScale
        }
        animateToolbarTitle(binding, if (collapsed) 1f else 0f)
    }

    private fun renderArtistDetail(
        binding: FragmentOnlineArtistBinding,
        detail: OnlineArtistDetail,
        restoreScrollAndBanner: Boolean,
    ) {
        val previousDetail = lastRenderedDetail
        lastRenderedDetail = detail

        stopSkeletonPulse()
        val wasHeaderHidden = !binding.artistHeaderContainer.isVisible
        binding.artistLoadingLayout.isVisible = false
        binding.artistOfflineLayout.root.isVisible = false
        binding.artistHeaderContainer.isVisible = true
        binding.artistAmbientGlow.isVisible = true
        binding.artistScroll.isVisible = true

        val uiState = artistModel.uiState.value
        val avatarChanged =
            previousDetail == null ||
                previousDetail.id != detail.id ||
                previousDetail.avatarUrl != detail.avatarUrl

        binding.artistToolbar.title = detail.name
        binding.artistHeaderName.text = detail.name

        if (avatarChanged) {
            if (!detail.avatarUrl.isNullOrBlank()) {
                binding.artistAvatar.load(detail.avatarUrl) {
                    crossfade(!restoreScrollAndBanner)
                }
                binding.artistAmbientGlow.bindData(detail.avatarUrl, detail.id, imageLoader)
            } else {
                binding.artistAvatar.setImageResource(R.drawable.ic_artist_24)
                binding.artistAmbientGlow.clearGlow()
            }
        }

        if (!detail.subscribers.isNullOrBlank()) {
            binding.artistHeaderAudience.isVisible = true
            binding.artistHeaderAudience.text = detail.subscribers
        } else {
            binding.artistHeaderAudience.isVisible = false
        }

        val hasDesc = !detail.description.isNullOrBlank()
        binding.artistDescriptionCard.isVisible = hasDesc
        binding.artistDescription.isVisible = hasDesc
        applyDescriptionExpansion(
            binding = binding,
            isExpanded = uiState.isDescriptionExpanded,
            animateChevron = false,
        )
        binding.artistDescriptionChevron.isVisible = uiState.isDescriptionExpanded
        binding.artistDescription.text = detail.description?.let {
            it.replace(Regex("""(?is)[\s\n]*(From Wikipedia|De Wikipedia|Fuente:\s*Wikipedia).*$"""), "")
                .replace(Regex("""\(?\s*https?://\S+\s*\)?"""), "")
                .trim()
        }
        if (hasDesc) {
            binding.artistDescription.post {
                val b = this@OnlineArtistFragment.binding ?: return@post
                val layout = b.artistDescription.layout ?: return@post
                val lineCount = layout.lineCount
                val currentlyExpanded = artistModel.uiState.value.isDescriptionExpanded
                isDescriptionTruncated =
                    currentlyExpanded ||
                        lineCount > 4 ||
                        (lineCount > 0 && layout.getEllipsisCount(lineCount - 1) > 0)
                b.artistDescriptionChevron.isVisible = isDescriptionTruncated || currentlyExpanded
            }
        } else {
            isDescriptionTruncated = false
        }

        updateTopSongsList(detail.topSongs)
        updateAlbumsSection(detail.albums)
        updateSinglesSection(detail.singles)

        relatedAdapter?.submitList(detail.relatedArtists)
        binding.artistRelatedSection.isVisible = detail.relatedArtists.isNotEmpty()

        updateArtistPlayButton()

        if (restoreScrollAndBanner) {
            if (uiState.isAppBarCollapsed || uiState.scrollY > 0) {
                applyCollapsedHeaderVisualState(binding, collapsed = true)
                binding.artistAppbar.setExpanded(false, false)
                binding.artistScroll.post {
                    val b = this@OnlineArtistFragment.binding ?: return@post
                    if (uiState.isAppBarCollapsed) {
                        b.artistAppbar.setExpanded(false, false)
                        applyCollapsedHeaderVisualState(b, collapsed = true)
                    }
                    if (uiState.scrollY > 0) {
                        b.artistScroll.scrollTo(0, uiState.scrollY)
                    }
                }
            } else {
                applyCollapsedHeaderVisualState(binding, collapsed = false)
                binding.artistAppbar.setExpanded(true, false)
            }
        } else if (wasHeaderHidden) {
            applyCollapsedHeaderVisualState(binding, collapsed = uiState.isAppBarCollapsed)
        }
        scrollToTopController?.setSuppressed(false)
    }

    override fun scrollToTop() {
        val b = binding ?: return
        scrollToTopController?.reset()
        SmartScrollToTop.scrollNestedToTop(b.artistScroll, b.artistAppbar)
    }

    private fun updateTopSongsList(songs: List<OnlineTrack>) {
        val binding = binding ?: return
        if (songs.isEmpty()) {
            binding.artistTopSongsSection.isVisible = false
            binding.artistTopSongsToggleBtn.isVisible = false
            topSongsAdapter?.submitList(emptyList())
            return
        }
        val isExpanded = artistModel.uiState.value.isTopSongsExpanded
        binding.artistTopSongsSection.isVisible = true
        val hasOverflow = songs.size > collapsedSongsCap
        binding.artistTopSongsToggleBtn.isVisible = hasOverflow
        val listToSubmit = if (isExpanded) songs else songs.take(collapsedSongsCap)
        val buttonTextRes = if (isExpanded) R.string.btn_show_less_tracks else R.string.btn_show_more_tracks
        binding.artistTopSongsToggleBtn.setText(buttonTextRes)
        topSongsAdapter?.submitList(listToSubmit)
    }

    private fun updateAlbumsSection(albums: List<OnlineAlbumSummary>) {
        val b = binding ?: return
        val uiState = artistModel.uiState.value
        updateReleasesSection(
            releases = albums,
            section = b.artistAlbumsSection,
            headerView = b.artistAlbumsHeader,
            headerTitleRes = R.string.header_albums,
            recycler = b.artistAlbumsRecycler,
            adapter = albumsAdapter,
            viewToggleBtn = b.artistAlbumsViewToggleBtn,
            expandBtn = b.artistAlbumsExpandBtn,
            isGridMode = uiState.isAlbumsGridMode,
            isExpanded = uiState.isAlbumsGridExpanded
        )
    }

    private fun updateSinglesSection(singles: List<OnlineAlbumSummary>) {
        val b = binding ?: return
        val uiState = artistModel.uiState.value
        updateReleasesSection(
            releases = singles,
            section = b.artistSinglesSection,
            headerView = b.artistSinglesHeader,
            headerTitleRes = R.string.header_singles,
            recycler = b.artistSinglesRecycler,
            adapter = singlesAdapter,
            viewToggleBtn = b.artistSinglesViewToggleBtn,
            expandBtn = b.artistSinglesExpandBtn,
            isGridMode = uiState.isSinglesGridMode,
            isExpanded = uiState.isSinglesGridExpanded
        )
    }

    private fun updateReleasesSection(
        releases: List<OnlineAlbumSummary>,
        section: View,
        headerView: android.widget.TextView,
        headerTitleRes: Int,
        recycler: RecyclerView,
        adapter: OnlineAlbumCardAdapter?,
        viewToggleBtn: MaterialButton,
        expandBtn: MaterialButton,
        isGridMode: Boolean,
        isExpanded: Boolean
    ) {
        headerView.text = if (releases.isNotEmpty()) {
            "${getString(headerTitleRes)} (${releases.size})"
        } else {
            getString(headerTitleRes)
        }
        section.isVisible = releases.isNotEmpty()
        if (releases.isEmpty()) {
            viewToggleBtn.isVisible = false
            expandBtn.isVisible = false
            adapter?.submitList(emptyList())
            return
        }

        viewToggleBtn.isVisible = releases.size > 3
        if (isGridMode) {
            val gridSpans = ResponsiveLayoutMetrics.from(resources).mediaGridSpanCount
            val currentLm = recycler.layoutManager
            if (currentLm !is GridLayoutManager || currentLm.spanCount != gridSpans) {
                recycler.layoutManager = GridLayoutManager(requireContext(), gridSpans)
            }
            recycler.isNestedScrollingEnabled = false
            adapter?.setGridMode(true)
            viewToggleBtn.setText(R.string.btn_view_carousel)
            viewToggleBtn.setIconResource(R.drawable.ic_carousel_view_24)

            val hasOverflow = releases.size > collapsedGridCap
            expandBtn.isVisible = hasOverflow
            val displayed = if (isExpanded || !hasOverflow) releases else releases.take(collapsedGridCap)
            expandBtn.setText(if (isExpanded) R.string.btn_show_less else R.string.btn_show_more)
            adapter?.submitList(displayed)
        } else {
            val currentLm = recycler.layoutManager
            if (currentLm !is LinearLayoutManager || currentLm is GridLayoutManager) {
                recycler.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            }
            recycler.isNestedScrollingEnabled = true
            adapter?.setGridMode(false)
            viewToggleBtn.setText(R.string.btn_view_grid)
            viewToggleBtn.setIconResource(R.drawable.ic_grid_view_24)
            expandBtn.isVisible = false
            adapter?.submitList(releases)
        }
    }

    override fun onOffsetChanged(appBarLayout: AppBarLayout, verticalOffset: Int) {
        lastAppBarVerticalOffset = verticalOffset
        val b = binding ?: return
        if (!b.artistHeaderContainer.isVisible) {
            animateToolbarTitle(b, 1f)
            return
        }
        val range = appBarLayout.totalScrollRange
        if (range == 0) {
            b.artistHeaderContainer.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
            }
            b.artistAmbientGlow.apply {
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
        b.artistHeaderContainer.apply {
            scaleX = scale
            scaleY = scale
            alpha = 1f - outRatio
        }
        b.artistAmbientGlow.apply {
            scaleX = scale
            scaleY = scale
            alpha = 1f - outRatio
        }

        val inRatio = ((ratio - 0.75f) / 0.25f).coerceIn(0f, 1f)
        animateToolbarTitle(b, inRatio)
    }

    private fun animateToolbarTitle(binding: FragmentOnlineArtistBinding, ratio: Float) {
        val titleView = binding.artistToolbar.titleContainer
        titleView.alpha = ratio
        titleView.translationY = spacingSmall * (1f - ratio)
    }

    override fun onDestroyBinding(binding: FragmentOnlineArtistBinding) {
        val totalRange = binding.artistAppbar.totalScrollRange
        val isCollapsed = if (totalRange > 0) {
            abs(lastAppBarVerticalOffset) >= totalRange / 2
        } else {
            artistModel.uiState.value.isAppBarCollapsed
        }
        artistModel.saveScrollState(
            scrollY = binding.artistScroll.scrollY,
            isAppBarCollapsed = isCollapsed,
        )
        lastAppBarVerticalOffset = 0
        lastRenderedDetail = null
        isDescriptionTruncated = false
        super.onDestroyBinding(binding)
        scrollToTopController?.detach()
        scrollToTopController = null
        binding.artistToolbar.titleContainer.setOnClickListener(null)
        lastDownloadStatuses = null
        binding.artistAppbar.removeOnOffsetChangedListener(this)
        artistTouchHelper?.attachToRecyclerView(null)
        artistTouchHelper = null
        binding.artistTopSongsRecycler.adapter = null
        binding.artistAlbumsRecycler.adapter = null
        binding.artistSinglesRecycler.adapter = null
        binding.artistRelatedRecycler.adapter = null
        topSongsAdapter = null
        albumsAdapter = null
        singlesAdapter = null
        relatedAdapter = null
        binding.artistPlayButton.icon = null
        artistPlayLoadingDrawable = null
        stopSkeletonPulse()
        skeletonAnimator = null
    }
}

