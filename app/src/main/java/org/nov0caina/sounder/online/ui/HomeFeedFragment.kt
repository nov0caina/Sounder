package org.nov0caina.sounder.online.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import coil3.request.error
import coil3.util.CoilUtils
import java.io.File
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentHomeFeedBinding
import org.nov0caina.sounder.databinding.LayoutHomeFeedSkeletonBinding
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.QuickAccessItem
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.list.recycler.SwipeToQueueHelper
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.support.SupportBottomSheetDialogFragment
import org.nov0caina.sounder.support.SupportLinks
import org.nov0caina.sounder.support.SupportMilestoneManager
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics
import org.nov0caina.sounder.ui.ScrollToTopPillController
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.ui.createButtonLoadingDrawable
import org.nov0caina.sounder.ui.performSpringPop
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.StoragePermissionHelper
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast

internal object HeroSpotlightCoverBinding {
    fun coverKey(track: OnlineTrack, localCoverFile: File?): String =
        when {
            localCoverFile != null -> "file:${localCoverFile.absolutePath}:${localCoverFile.lastModified()}"
            !track.artworkUrl.isNullOrBlank() -> "url:${track.artworkUrl}"
            else -> "placeholder"
        }

    fun isSameHero(
        trackId: String,
        badgeResId: Int,
        coverKey: String,
        lastTrackId: String?,
        lastBadgeResId: Int,
        lastCoverKey: String?,
    ): Boolean =
        trackId == lastTrackId && badgeResId == lastBadgeResId && coverKey == lastCoverKey
}

@AndroidEntryPoint
class HomeFeedFragment : ViewBindingFragment<FragmentHomeFeedBinding>(), ScrollableToTop {

    @Inject lateinit var supportMilestoneManager: SupportMilestoneManager

    private val feedModel: HomeFeedViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()

    private var quickAccessAdapter: HomeQuickAccessAdapter? = null
    private var trendingTracksAdapter: OnlineTrackAdapter? = null
    private var trendingAlbumsAdapter: OnlineAlbumCardAdapter? = null
    private var popularArtistsAdapter: RecentArtistsAdapter? = null
    private var favoriteArtistsAdapter: HomeFavoriteArtistsAdapter? = null
    private var quickPicksAdapter: QuickPicksColumnAdapter? = null
    private var becauseYouListenAdapter: QuickPicksColumnAdapter? = null
    private var offlineBackupAdapter: OnlineTrackAdapter? = null
    private var currentHeroTrack: OnlineTrack? = null
    private var lastBoundHeroTrackId: String? = null
    private var lastBoundHeroBadgeRes: Int = 0
    private var lastBoundHeroCoverKey: String? = null
    private var trendingTouchHelper: ItemTouchHelper? = null
    private var quickPicksTouchHelper: ItemTouchHelper? = null
    private var skeletonAnimator: ObjectAnimator? = null
    private var scrollToTopController: ScrollToTopPillController? = null
    private var lastDownloadStatuses: Map<String, DownloadStatus>? = null
    private var hasAnimatedSupportHero: Boolean = false
    private var hasCheckedMilestoneThisResume: Boolean = false
    private var heroPlayLoadingDrawable: IndeterminateDrawable<CircularProgressIndicatorSpec>? = null

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Snackbar.make(requireView(), R.string.dialog_migrate_success, Snackbar.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater): FragmentHomeFeedBinding =
        FragmentHomeFeedBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeFeedBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeFeedToolbar.inflateMenu(R.menu.toolbar_home_feed)
        binding.homeFeedToolbar.titleContainer.setOnClickListener { scrollToTop() }
        scrollToTopController =
            ScrollToTopPillController(binding.scrollToTopPill.root) { scrollToTop() }
        binding.homeHeroSpotlight.heroSpotlightCard.attachSpringTouchFeedback(
            MotionPhysics.DEFAULT_SQUISH_SCALE
        )
        binding.homeHeroSpotlight.heroSpotlightLikeBtn.attachSpringTouchFeedback(
            MotionPhysics.ICON_SQUISH_SCALE
        )

        val layoutMetrics = ResponsiveLayoutMetrics.from(resources)
        applyHeroResponsiveLayout(binding, layoutMetrics)
        applySkeletonResponsiveLayout(binding, layoutMetrics)

        // Setup Greeting text
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greetingRes = when (currentHour) {
            in 5..11 -> R.string.home_greeting_morning
            in 12..19 -> R.string.home_greeting_afternoon
            else -> R.string.home_greeting_evening
        }
        binding.homeGreetingText.setText(greetingRes)

        // Setup Quick Access Grid (3-tier hybrid)
        quickAccessAdapter = HomeQuickAccessAdapter(
            onItemClick = { item -> handleQuickAccessClick(item) },
            onPlayClick = { item -> handleQuickAccessPlay(item) },
            isItemPlaying = { item -> isQuickAccessItemPlaying(item) },
            isItemLoading = { item -> isQuickAccessItemLoading(item) },
            onItemLongClick = { item ->
                if (item.track != null) {
                    val trackForMenu =
                        if (item.track.artworkUrl.isNullOrBlank() && !item.imageUrl.isNullOrBlank()) {
                            item.track.copy(artworkUrl = item.imageUrl)
                        } else {
                            item.track
                        }
                    openSongMenu(trackForMenu)
                } else if (item.artist != null) {
                    openArtistMenu(item.artist)
                } else if (item.isFavorites) {
                    openFavoritesPlaylist()
                }
            }
        ).apply {
            setLayoutMode(layoutMetrics.quickAccessMode)
        }
        binding.homeQuickAccessRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), layoutMetrics.quickAccessSpanCount)
            adapter = quickAccessAdapter
        }

        // Setup Top Charts adapter (User Personal Trends or Cold-Start Billboard)
        trendingTracksAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    feedModel.playTopChartsTrack(track, playbackModel)
                }
            },
            onDownloadClick = { track -> handleDownloadTrack(track) },
            isDownloaded = { track -> feedModel.isDownloaded(track) },
            isDownloading = { track -> feedModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            showRanking = true,
            onTrackLongClick = { track ->
                openSongMenu(track)
            }
        )
        binding.trendingTracksRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = trendingTracksAdapter
        }

        trendingTouchHelper =
            ItemTouchHelper(
                SwipeToQueueHelper(
                    canSwipe = { true },
                    onEnqueue = { viewHolder ->
                        val pos = viewHolder.bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            val track = trendingTracksAdapter?.currentList?.getOrNull(pos)
                            if (track != null) {
                                requireContext().showToast(R.string.lng_queue_added)
                                feedModel.enqueueTrack(track, playbackModel)
                            }
                        }
                    },
                )
            ).also {
                it.attachToRecyclerView(binding.trendingTracksRecycler)
            }

        // Setup Trending Albums horizontal adapter
        trendingAlbumsAdapter = OnlineAlbumCardAdapter(
            onAlbumClick = { album -> onAlbumSelected(album) },
            onAlbumLongClick = { album -> openAlbumMenu(album) },
        )
        binding.trendingAlbumsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = trendingAlbumsAdapter
        }

        // Setup Popular Artists horizontal adapter
        popularArtistsAdapter = RecentArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist) },
        )
        binding.popularArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = popularArtistsAdapter
        }

        // Setup Favorite Artists ("Tus Artistas") adapter
        favoriteArtistsAdapter = HomeFavoriteArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist) },
        )
        binding.favoriteArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = favoriteArtistsAdapter
        }

        binding.favoriteArtistsViewToggleBtn.setOnClickListener {
            feedModel.toggleFavoriteArtistsGridMode()
            updateFavoriteArtistsSection(feedModel.favoriteArtists.value)
        }

        binding.favoriteArtistsExpandBtn.setOnClickListener {
            feedModel.toggleFavoriteArtistsGridExpanded()
            updateFavoriteArtistsSection(feedModel.favoriteArtists.value)
        }

        // Setup Quick Picks horizontal columns adapter
        quickPicksAdapter = QuickPicksColumnAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    feedModel.playQuickPickTrack(track, playbackModel)
                }
            },
            onDownloadClick = { track -> handleDownloadTrack(track) },
            isDownloaded = { track -> feedModel.isDownloaded(track) },
            isDownloading = { track -> feedModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            onTrackLongClick = { track, _ ->
                openSongMenu(track)
                true
            }
        )
        binding.quickPicksRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = quickPicksAdapter
            if (onFlingListener == null) {
                LinearSnapHelper().attachToRecyclerView(this)
            }
        }

        // Setup "Because you listen to [Top Artist]" horizontal columns adapter
        becauseYouListenAdapter = QuickPicksColumnAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    feedModel.playBecauseYouListenTrack(track, playbackModel)
                }
            },
            onDownloadClick = { track -> handleDownloadTrack(track) },
            isDownloaded = { track -> feedModel.isDownloaded(track) },
            isDownloading = { track -> feedModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            onTrackLongClick = { track, _ ->
                openSongMenu(track)
                true
            }
        )
        binding.becauseYouListenRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = becauseYouListenAdapter
            if (onFlingListener == null) {
                LinearSnapHelper().attachToRecyclerView(this)
            }
        }

        // Trending tracks toggle button (Top 5 vs Top 20) with rotating chevron
        binding.trendingTracksToggleContainer.setOnClickListener {
            feedModel.toggleTopChartsExpanded()
        }
        binding.trendingTracksToggleBtn.setOnClickListener {
            feedModel.toggleTopChartsExpanded()
        }

        setupSupportHeroBanner(binding)

        // Offline / Error state setup
        OfflineStateHelper.setup(
            binding = binding.homeOfflineLayout,
            onRetry = { feedModel.loadFeed(force = true) }
        )

        val ctx = requireContext()
        binding.homeSwipeRefresh.setColorSchemeColors(
            ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        )
        binding.homeSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerHigh).defaultColor
        )
        binding.homeSwipeRefresh.setOnRefreshListener {
            feedModel.loadFeed(force = true, category = null)
        }

        // Offline Backup ("Respaldo Musical") setup for network disconnection
        binding.homeOfflineBackupLayout.offlineBackupModeBadge.isVisible = true
        offlineBackupAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isTrackPlaying(track)) {
                    playbackModel.togglePlaying()
                } else {
                    feedModel.playOfflineBackup(startTrack = track, shuffle = false, playbackModel = playbackModel)
                }
            },
            onDownloadClick = { track -> handleDownloadTrack(track) },
            isDownloaded = { track -> feedModel.isDownloaded(track) },
            isDownloading = { track -> feedModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            onTrackLongClick = { track -> openSongMenu(track) }
        )
        binding.homeOfflineBackupLayout.offlineBackupRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = offlineBackupAdapter
        }
        binding.homeOfflineBackupLayout.offlineBackupPlayAllBtn.setOnClickListener {
            feedModel.playOfflineBackup(startTrack = null, shuffle = false, playbackModel = playbackModel)
        }
        binding.homeOfflineBackupLayout.offlineBackupShuffleBtn.setOnClickListener {
            feedModel.playOfflineBackup(startTrack = null, shuffle = true, playbackModel = playbackModel)
        }
        OfflineBackupUiBinder.bindFilterChips(
            binding = binding.homeOfflineBackupLayout,
            onModeSelected = { mode -> feedModel.selectBackupFilterMode(mode) }
        )
        binding.homeOfflineBackupLayout.offlineBackupRoot.setOnScrollChangeListener { v, _, scrollY, _, oldScrollY ->
            scrollToTopController?.onNestedScrollChanged(scrollY, oldScrollY, v.height)
        }

        hydrateInitialFeedIfCached(binding)

        // Collect Offline Backup tracks & filters
        collect(feedModel.offlineBackupTracks) { allCached ->
            binding.homeOfflineBackupLayout.offlineBackupSubtitle.text =
                getString(R.string.offline_backup_subtitle, allCached.size)
            OfflineBackupUiBinder.renderFilterState(
                binding = binding.homeOfflineBackupLayout,
                allTracks = allCached,
                state = feedModel.offlineBackupFilter.value,
                onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
            )
            updateViewState(feedModel.feedData.value, feedModel.isLoading.value, feedModel.isOffline.value, feedModel.error.value)
        }
        collect(feedModel.offlineBackupFilter) { filterState ->
            OfflineBackupUiBinder.renderFilterState(
                binding = binding.homeOfflineBackupLayout,
                allTracks = feedModel.offlineBackupTracks.value,
                state = filterState,
                onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
            )
        }
        collect(feedModel.filteredOfflineBackupTracks) { filtered ->
            offlineBackupAdapter?.submitList(filtered)
        }

        // Collect feed data
        collect(feedModel.feedData) { data ->
            val hasData = data.trendingTracks.isNotEmpty() ||
                data.trendingAlbums.isNotEmpty() ||
                data.popularArtists.isNotEmpty()

            if (!hasData) {
                updateViewState(data, feedModel.isLoading.value, feedModel.isOffline.value, feedModel.error.value)
                return@collect
            }

            refreshTopCharts()
            if (feedModel.filteredTrendingTracks.value.isEmpty() && feedModel.userTopTrends.value.isEmpty()) {
                revealContent()
            }
        }

        collect(feedModel.filteredTrendingTracks) {
            refreshTopCharts()
        }

        collect(feedModel.popularArtists) { artists ->
            binding?.popularArtistsSection?.isVisible = artists.isNotEmpty()
            popularArtistsAdapter?.submitList(artists)
        }

        collect(feedModel.heroSpotlight) { state ->
            updateHeroSpotlight(state)
        }

        collect(feedModel.userTopTrends) {
            refreshTopCharts()
        }

        collect(feedModel.isShowingPersonalTrends) {
            refreshTopCharts()
        }

        collect(feedModel.personalizedTrendingAlbums) { albums ->
            binding?.trendingAlbumsSection?.isVisible = albums.isNotEmpty()
            trendingAlbumsAdapter?.submitList(albums)
        }

        collect(feedModel.personalizedQuickPicks) { picks ->
            binding?.quickPicksSection?.isVisible = picks.isNotEmpty()
            quickPicksAdapter?.submitList(picks.take(24).chunked(3))
        }

        // Collect favorite song UIDs for instant heart feedback on Hero Spotlight and Shortcuts
        collect(musicModel.favoriteSongUids) { uids ->
            quickAccessAdapter?.notifyDataSetChanged()
            currentHeroTrack?.let { track ->
                val onlineSong = OnlineSong(track, Uri.parse("https://music.youtube.com/watch?v=${track.id}"))
                updateHeroFavoriteButton(onlineSong, uids)
            }
        }

        // Collect Quick Access items (2x3 grid)
        collect(feedModel.quickAccessItems) { items ->
            binding.homeQuickAccessSection.isVisible = items.isNotEmpty()
            quickAccessAdapter?.submitList(items)
        }

        // Collect "Because you listen to [Top Artist]" contextual shelf
        collect(feedModel.favoriteArtists) { artists ->
            updateFavoriteArtistsSection(artists)
        }

        collect(feedModel.becauseYouListenArtist) { artist ->
            val tracks = feedModel.becauseYouListenTracks.value
            val showSection = !artist.isNullOrBlank() && tracks.isNotEmpty()
            binding.becauseYouListenSection.isVisible = showSection
            if (!artist.isNullOrBlank()) {
                binding.becauseYouListenHeader.text = getString(R.string.fmt_because_you_listen_to, artist)
            }
        }
        collect(feedModel.becauseYouListenTracks) { tracks ->
            val artist = feedModel.becauseYouListenArtist.value
            val showSection = !artist.isNullOrBlank() && tracks.isNotEmpty()
            binding.becauseYouListenSection.isVisible = showSection
            if (!artist.isNullOrBlank()) {
                binding.becauseYouListenHeader.text = getString(R.string.fmt_because_you_listen_to, artist)
            }
            becauseYouListenAdapter?.submitList(tracks.take(18).chunked(3))
        }

        // Collect top charts expanded state
        collect(feedModel.isTopChartsExpanded) {
            refreshTopCharts()
        }

        // Collect loading state
        collect(feedModel.isLoading) { loading ->
            val b = binding ?: return@collect
            if (!loading) {
                b.homeSwipeRefresh.isRefreshing = false
            }
            b.homeFeedProgress.isVisible = loading && !b.homeSwipeRefresh.isRefreshing
            updateViewState(feedModel.feedData.value, loading, feedModel.isOffline.value, feedModel.error.value)
        }

        // Collect offline state
        collect(feedModel.isOffline) { isOffline ->
            updateViewState(feedModel.feedData.value, feedModel.isLoading.value, isOffline, feedModel.error.value)
        }

        // Collect error state
        collect(feedModel.error) { error ->
            updateViewState(feedModel.feedData.value, feedModel.isLoading.value, feedModel.isOffline.value, error)
        }

        // Notify adapters only when track download status transitions
        collect(feedModel.downloads) { items ->
            val statusMap = items.associate { it.trackId to it.status }
            if (statusMap != lastDownloadStatuses) {
                lastDownloadStatuses = statusMap
                trendingTracksAdapter?.refreshTrackStates()
                quickPicksAdapter?.refreshTrackStates()
                becauseYouListenAdapter?.refreshTrackStates()
                offlineBackupAdapter?.refreshTrackStates()
            }
        }

        collect(musicModel.indexingState) { state ->
            if (state !is IndexingState.Completed && state != null) return@collect
            trendingTracksAdapter?.refreshTrackStates()
            quickPicksAdapter?.refreshTrackStates()
            becauseYouListenAdapter?.refreshTrackStates()
            offlineBackupAdapter?.refreshTrackStates()
            if (state == null) {
                feedModel.refreshPersonalizationState()
            }
        }

        // Collect playback song & playing state to refresh UI play/pause indicators
        collect(playbackModel.song) {
            updatePlaybackState()
        }

        collect(playbackModel.isPlaying) {
            updatePlaybackState()
        }

        collect(playbackModel.isBuffering) {
            updateLoadingState()
        }

        collect(feedModel.loadingTrackId) {
            updateLoadingState()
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

    private fun openAlbumMenu(album: OnlineAlbumSummary) {
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineAlbumMenu(
                OnlineAlbumMenuArgs(
                    albumId = album.id,
                    title = album.title,
                    year = album.year,
                    coverUrl = album.coverUrl,
                    artistName = album.artistName,
                    artistId = album.artistId,
                    hideViewAlbum = false,
                    hideGoToArtist = false,
                )
            )
        )
    }

    private fun openArtistMenu(artist: OnlineArtistSummary) {
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineArtistMenu(
                OnlineArtistMenuArgs(
                    artistId = artist.id,
                    name = artist.name,
                    avatarUrl = artist.avatarUrl,
                    subtitle = artist.subtitle,
                    hideGoToArtist = false,
                    showRemoveRecent = false,
                )
            )
        )
    }

    private fun updateViewState(
        data: HomeFeedData,
        isLoading: Boolean,
        isOffline: Boolean,
        error: String?
    ) {
        val b = binding ?: return
        val hasData = data.trendingTracks.isNotEmpty() ||
            data.trendingAlbums.isNotEmpty() ||
            data.popularArtists.isNotEmpty()
        val hasOfflineBackup = feedModel.offlineBackupTracks.value.isNotEmpty()

        if (isOffline && hasOfflineBackup) {
            // Disconnected with cached streaming tracks: present "Respaldo Musical" directly
            stopSkeletonPulse()
            b.homeLoadingLayout.isVisible = false
            b.homeOfflineLayout.root.isVisible = false
            b.homeOfflineBackupLayout.root.isVisible = true
            b.homeSwipeRefresh.isVisible = false
        } else if (!hasData && (isLoading || error == null) && !isOffline) {
            // Still loading initial data on cold start: show pulsing skeleton
            b.homeLoadingLayout.isVisible = true
            b.homeOfflineLayout.root.isVisible = false
            b.homeOfflineBackupLayout.root.isVisible = false
            b.homeSwipeRefresh.isVisible = false
            startSkeletonPulse()
        } else if ((isOffline || error != null) && !hasData) {
            // Offline with empty cache or network error with no data: show standard offline screen
            stopSkeletonPulse()
            b.homeLoadingLayout.isVisible = false
            b.homeOfflineBackupLayout.root.isVisible = false
            b.homeOfflineLayout.root.isVisible = true
            b.homeSwipeRefresh.isVisible = false

            val proposal = OfflineStateHelper.getNextProposal(requireContext())
            OfflineStateHelper.applyProposal(
                binding = b.homeOfflineLayout,
                proposal = proposal,
                customError = if (isOffline) null else error
            )
        } else if (hasData) {
            // Content is available: keep feed view visible without jarring skeleton flashes
            stopSkeletonPulse()
            b.homeLoadingLayout.isVisible = false
            b.homeOfflineLayout.root.isVisible = false
            b.homeOfflineBackupLayout.root.isVisible = false
            b.homeSwipeRefresh.isVisible = true
        }
        scrollToTopController?.setSuppressed(
            !b.homeSwipeRefresh.isVisible && !b.homeOfflineBackupLayout.root.isVisible
        )
    }

    private fun startSkeletonPulse() {
        val b = binding ?: return
        val target = b.homeLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.homeLoadingLayout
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
        val target = b.homeLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.homeLoadingLayout
        target.alpha = 1.0f
    }

    private fun handleDownloadTrack(track: OnlineTrack) {
        org.nov0caina.sounder.online.download.DownloadActionHelper.handleTrackDownloadClick(
            context = requireContext(),
            lifecycleOwner = viewLifecycleOwner,
            downloadManager = feedModel.downloadManager,
            track = track,
            onStateChanged = {
                trendingTracksAdapter?.refreshTrackStates()
                quickPicksAdapter?.refreshTrackStates()
                becauseYouListenAdapter?.refreshTrackStates()
                offlineBackupAdapter?.refreshTrackStates()
            },
            onDeleted = { musicModel.refresh() },
            onRequestPermission = {
                storagePermissionLauncher.launch(StoragePermissionHelper.getRequiredPermission())
            }
        )
    }

    private fun revealContent() {
        val b = binding ?: return
        stopSkeletonPulse()
        b.homeLoadingLayout.isVisible = false
        b.homeOfflineLayout.root.isVisible = false
        b.homeOfflineBackupLayout.root.isVisible = false
        b.homeSwipeRefresh.isVisible = true
        updateSupportHeroVisibility()
        b.homeFeedScroll.post { maybeAnimateSupportHeroBounce() }
    }

    private fun refreshTopCharts() {
        val b = binding ?: return
        val isPersonal = feedModel.isShowingPersonalTrends.value && feedModel.userTopTrends.value.isNotEmpty()
        val tracks = if (isPersonal) {
            b.trendingTracksHeader.setText(R.string.lbl_user_top_trends)
            b.trendingTracksSub.setText(R.string.lbl_user_top_trends_sub)
            feedModel.userTopTrends.value
        } else {
            b.trendingTracksHeader.setText(R.string.header_trending_tracks)
            b.trendingTracksSub.setText(R.string.header_trending_tracks_sub)
            feedModel.filteredTrendingTracks.value
        }
        updateTopCharts(tracks, feedModel.isTopChartsExpanded.value)
    }

    private fun updateTopCharts(allTracks: List<OnlineTrack>, isExpanded: Boolean) {
        val b = binding ?: return
        val hasTrendingTracks = allTracks.isNotEmpty()
        b.trendingTracksSection.isVisible = hasTrendingTracks
        val tracksToShow = if (isExpanded) allTracks.take(20) else allTracks.take(5)
        b.trendingTracksToggleContainer.isVisible = allTracks.size > 5
        if (isExpanded) {
            b.trendingTracksToggleBtn.setText(R.string.home_show_top_5)
        } else {
            b.trendingTracksToggleBtn.setText(R.string.home_show_top_20)
        }

        val targetRotation = if (isExpanded) 180f else 0f
        b.trendingTracksToggleChevron.animate()
            .rotation(targetRotation)
            .setDuration(250)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()

        trendingTracksAdapter?.submitList(tracksToShow) {
            revealContent()
        }
    }

    private fun updateHeroSpotlight(state: HeroSpotlightState?) {
        val b = binding ?: return
        val topTrack = state?.track
        currentHeroTrack = topTrack
        if (state == null || topTrack == null) {
            lastBoundHeroTrackId = null
            lastBoundHeroBadgeRes = 0
            lastBoundHeroCoverKey = null
            b.homeHeroSpotlight.heroSpotlightAmbientGlow.clearGlow()
            b.homeHeroSpotlight.root.isVisible = false
            return
        }

        b.homeHeroSpotlight.root.isVisible = true
        b.homeHeroSpotlight.heroSpotlightTag.setText(state.badgeResId)
        b.homeHeroSpotlight.heroSpotlightTitle.text = topTrack.title
        val artistSubtitle = if (topTrack.durationMs > 0) {
            "${topTrack.artist} • ${topTrack.formattedDuration()}"
        } else {
            topTrack.artist
        }
        b.homeHeroSpotlight.heroSpotlightArtist.text = artistSubtitle

        val localCoverFile = topTrack.localCoverPath?.let { File(it) }
            ?.takeIf { it.exists() && it.length() > 0L }
            ?: StreamingCacheManager.findCachedCoverFile(topTrack.id)
        val coverKey = HeroSpotlightCoverBinding.coverKey(topTrack, localCoverFile)
        val isSameHero = HeroSpotlightCoverBinding.isSameHero(
            trackId = topTrack.id,
            badgeResId = state.badgeResId,
            coverKey = coverKey,
            lastTrackId = lastBoundHeroTrackId,
            lastBadgeResId = lastBoundHeroBadgeRes,
            lastCoverKey = lastBoundHeroCoverKey,
        )
        lastBoundHeroTrackId = topTrack.id
        lastBoundHeroBadgeRes = state.badgeResId
        lastBoundHeroCoverKey = coverKey
        if (!isSameHero) {
            CoilUtils.dispose(b.homeHeroSpotlight.heroSpotlightCover)
            b.homeHeroSpotlight.heroSpotlightCover.setImageDrawable(null)
            if (localCoverFile != null) {
                b.homeHeroSpotlight.heroSpotlightCover.load(localCoverFile) {
                    crossfade(true)
                    error(R.drawable.ic_song_24)
                    listener(
                        onError = { _, _ ->
                            binding?.homeHeroSpotlight?.heroSpotlightAmbientGlow?.clearGlow()
                        }
                    )
                }
                b.homeHeroSpotlight.heroSpotlightAmbientGlow.bindData(localCoverFile, coverKey)
            } else if (!topTrack.artworkUrl.isNullOrBlank()) {
                b.homeHeroSpotlight.heroSpotlightCover.load(topTrack.artworkUrl) {
                    crossfade(true)
                    error(R.drawable.ic_song_24)
                    listener(
                        onError = { _, _ ->
                            binding?.homeHeroSpotlight?.heroSpotlightAmbientGlow?.clearGlow()
                        }
                    )
                }
                b.homeHeroSpotlight.heroSpotlightAmbientGlow.bindData(
                    topTrack.artworkUrl,
                    topTrack.artworkUrl,
                )
            } else {
                b.homeHeroSpotlight.heroSpotlightCover.setImageResource(R.drawable.ic_song_24)
                b.homeHeroSpotlight.heroSpotlightAmbientGlow.clearGlow()
            }
        }

        b.homeHeroSpotlight.heroSpotlightPlayBtn.setOnClickListener {
            if (feedModel.loadingTrackId.value == topTrack.id) return@setOnClickListener
            if (isCurrentTrack(topTrack)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playHeroSpotlight(state, playbackModel)
            }
        }
        b.homeHeroSpotlight.heroSpotlightCard.setOnClickListener {
            if (feedModel.loadingTrackId.value == topTrack.id) return@setOnClickListener
            if (isCurrentTrack(topTrack)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playHeroSpotlight(state, playbackModel)
            }
        }
        b.homeHeroSpotlight.heroSpotlightCard.setOnLongClickListener {
            openSongMenu(topTrack)
            true
        }
        updateHeroPlayButton(topTrack)

        val onlineSong = OnlineSong(topTrack, Uri.parse("https://music.youtube.com/watch?v=${topTrack.id}"))
        updateHeroFavoriteButton(onlineSong, musicModel.favoriteSongUids.value)

        b.homeHeroSpotlight.heroSpotlightLikeBtn.setOnClickListener { button ->
            musicModel.toggleFavorite(onlineSong) { isFav ->
                if (!isAdded || this@HomeFeedFragment.binding == null) {
                    return@toggleFavorite
                }
                if (MotionPhysics.shouldTriggerFavoritePop(isFav)) {
                    button.performSpringPop()
                }
                requireContext().showToast(
                    if (isFav) R.string.lng_added_favorite else R.string.lng_removed_favorite
                )
            }
        }
    }

    private fun updateHeroPlayButton(topTrack: OnlineTrack?) {
        val b = binding ?: return
        val track = topTrack ?: currentHeroTrack ?: return
        val playBtn = b.homeHeroSpotlight.heroSpotlightPlayBtn
        val isResolving = feedModel.loadingTrackId.value == track.id
        val isBufferingTrack = playbackModel.isBuffering.value && isCurrentTrack(track)
        if (isResolving || isBufferingTrack) {
            playBtn.isClickable = !isResolving
            playBtn.setText(R.string.btn_loading)
            val drawable =
                heroPlayLoadingDrawable
                    ?: createButtonLoadingDrawable(
                        context = requireContext(),
                        sizeDp = 16,
                        indicatorColor =
                            requireContext()
                                .getAttrColorCompat(
                                    com.google.android.material.R.attr.colorOnPrimary
                                )
                                .defaultColor,
                    ).also { heroPlayLoadingDrawable = it }
            playBtn.icon = drawable
            playBtn.contentDescription = getString(R.string.desc_loading_playback)
            return
        }
        playBtn.isClickable = true
        val playing = isTrackPlaying(track)
        if (playing) {
            playBtn.setText(R.string.btn_pause)
            playBtn.setIconResource(R.drawable.ic_pause_24)
            playBtn.contentDescription = getString(R.string.btn_pause)
        } else {
            playBtn.setText(R.string.btn_play)
            playBtn.setIconResource(R.drawable.ic_play_24)
            playBtn.contentDescription = getString(R.string.btn_play)
        }
    }

    private fun updatePlaybackState() = refreshPlaybackAndLoadingUi()

    private fun updateLoadingState() = refreshPlaybackAndLoadingUi()

    private fun refreshPlaybackAndLoadingUi() {
        quickAccessAdapter?.refreshItemStates()
        trendingTracksAdapter?.refreshTrackStates()
        quickPicksAdapter?.refreshTrackStates()
        becauseYouListenAdapter?.refreshTrackStates()
        offlineBackupAdapter?.refreshTrackStates()
        updateHeroPlayButton(currentHeroTrack)
    }

    override fun onResume() {
        super.onResume()
        feedModel.refreshPersonalizationState()
        updateSupportHeroVisibility()
        maybeCheckSupportMilestone()
    }

    private fun setupSupportHeroBanner(binding: FragmentHomeFeedBinding) {
        val hero = binding.homeSupportHero
        hero.supportHeroAmbientGlow.bindData(R.drawable.ic_sounder_logo, "sounder_support_hero")
        hero.supportHeroKofiBtn.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
        hero.supportHeroPaypalBtn.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
        hero.supportHeroDismissBtn.attachSpringTouchFeedback(MotionPhysics.ICON_SQUISH_SCALE)

        hero.supportHeroKofiBtn.setOnClickListener {
            SupportLinks.openKofi(requireContext())
        }
        hero.supportHeroPaypalBtn.setOnClickListener {
            SupportLinks.openPayPal(requireContext())
        }
        hero.supportHeroDismissBtn.setOnClickListener {
            val wasAtTop =
                supportMilestoneManager.resolveHeroBannerPlacement() ==
                    SupportMilestoneManager.HeroBannerPlacement.TOP
            if (wasAtTop) {
                supportMilestoneManager.dismissTopHeroBanner()
            } else {
                supportMilestoneManager.dismissHeroBannerForSession()
            }
            hero.supportHeroCard.animate()
                .alpha(0f)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .setDuration(180L)
                .withEndAction {
                    this.binding ?: return@withEndAction
                    hero.supportHeroCard.alpha = 1f
                    hero.supportHeroCard.scaleX = 1f
                    hero.supportHeroCard.scaleY = 1f
                    if (wasAtTop) {
                        hasAnimatedSupportHero = false
                        applySupportHeroPlacement(SupportMilestoneManager.HeroBannerPlacement.BOTTOM)
                    } else {
                        hero.root.isVisible = false
                    }
                }
                .start()
        }

        binding.homeFeedScroll.setOnScrollChangeListener(
            androidx.core.widget.NestedScrollView.OnScrollChangeListener { v, _, scrollY, _, oldScrollY ->
                maybeAnimateSupportHeroBounce()
                scrollToTopController?.onNestedScrollChanged(scrollY, oldScrollY, v.height)
            }
        )
        updateSupportHeroVisibility()
    }

    private fun updateSupportHeroVisibility() {
        applySupportHeroPlacement(supportMilestoneManager.resolveHeroBannerPlacement())
    }

    private fun applySupportHeroPlacement(
        placement: SupportMilestoneManager.HeroBannerPlacement,
    ) {
        val b = binding ?: return
        val container = b.homeFeedContentContainer
        val heroView = b.homeSupportHero.root
        when (placement) {
            SupportMilestoneManager.HeroBannerPlacement.HIDDEN -> {
                heroView.isVisible = false
            }
            SupportMilestoneManager.HeroBannerPlacement.TOP -> {
                val targetIndex = (container.indexOfChild(b.homeGreetingText) + 1).coerceAtLeast(0)
                if (container.indexOfChild(heroView) != targetIndex) {
                    container.removeView(heroView)
                    container.addView(heroView, targetIndex)
                }
                (heroView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.topMargin = resources.getDimensionPixelSize(R.dimen.spacing_small)
                    lp.bottomMargin = resources.getDimensionPixelSize(R.dimen.spacing_medium)
                    heroView.layoutParams = lp
                }
                heroView.isVisible = true
            }
            SupportMilestoneManager.HeroBannerPlacement.BOTTOM -> {
                val lastIndex = (container.childCount - 1).coerceAtLeast(0)
                if (container.indexOfChild(heroView) != lastIndex) {
                    container.removeView(heroView)
                    container.addView(heroView)
                }
                (heroView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.topMargin = resources.getDimensionPixelSize(R.dimen.spacing_large)
                    lp.bottomMargin = (32f * resources.displayMetrics.density).toInt()
                    heroView.layoutParams = lp
                }
                heroView.isVisible = true
            }
        }
    }

    private fun maybeAnimateSupportHeroBounce() {
        val b = binding ?: return
        if (
            hasAnimatedSupportHero ||
                supportMilestoneManager.resolveHeroBannerPlacement() ==
                    SupportMilestoneManager.HeroBannerPlacement.HIDDEN
        ) {
            return
        }
        val card = b.homeSupportHero.supportHeroCard
        if (!b.homeSupportHero.root.isVisible || !b.homeSwipeRefresh.isVisible) return

        val visibleRect = Rect()
        if (!card.getGlobalVisibleRect(visibleRect) || visibleRect.height() <= 0) return

        hasAnimatedSupportHero = true
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.translationY = 28f

        val springSpec = SpringForce(1.0f).apply {
            stiffness = SpringForce.STIFFNESS_MEDIUM
            dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
        }
        SpringAnimation(card, DynamicAnimation.SCALE_X, 1.0f).apply {
            spring = springSpec
            start()
        }
        SpringAnimation(card, DynamicAnimation.SCALE_Y, 1.0f).apply {
            spring = springSpec
            start()
        }
        SpringAnimation(card, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring = SpringForce(0f).apply {
                stiffness = SpringForce.STIFFNESS_MEDIUM
                dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
            }
            start()
        }
    }

    private fun maybeCheckSupportMilestone() {
        if (hasCheckedMilestoneThisResume) return
        hasCheckedMilestoneThisResume = true
        viewLifecycleOwner.lifecycleScope.launch {
            val evaluation = supportMilestoneManager.checkEligibleMilestone() ?: return@launch
            if (!isAdded || !isResumed) return@launch
            if (childFragmentManager.findFragmentByTag(SupportBottomSheetDialogFragment.TAG) != null) {
                return@launch
            }
            supportMilestoneManager.markMilestonePromptShown(evaluation)
            SupportBottomSheetDialogFragment.newInstance(evaluation)
                .show(childFragmentManager, SupportBottomSheetDialogFragment.TAG)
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

    private fun updateHeroFavoriteButton(song: OnlineSong?, favoriteUids: Set<Music.UID>) {
        val b = binding ?: return
        val isFav = song != null && favoriteUids.contains(song.uid)
        val iconRes = if (isFav) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24
        b.homeHeroSpotlight.heroSpotlightLikeBtn.setIconResource(iconRes)
    }

    private fun handleQuickAccessClick(item: QuickAccessItem) {
        if (item.isFavorites) {
            openFavoritesPlaylist()
        } else if (item.track != null) {
            if (isCurrentTrack(item.track)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playQuickAccessTrack(item.track, playbackModel)
            }
        } else if (item.artist != null) {
            onArtistSelected(item.artist)
        }
    }

    private fun handleQuickAccessPlay(item: QuickAccessItem) {
        if (item.isFavorites) {
            playFavorites()
        } else if (item.track != null) {
            if (isCurrentTrack(item.track)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playQuickAccessTrack(item.track, playbackModel)
            }
        } else if (item.artist != null) {
            if (isQuickAccessItemCurrent(item)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playArtist(item.artist, playbackModel)
            }
        }
    }

    private fun openFavoritesPlaylist() {
        val favPlaylist = musicModel.getFavoritesPlaylist()
        if (favPlaylist != null) {
            findNavController().navigateSafe(HomeFeedFragmentDirections.showPlaylist(favPlaylist.uid))
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                val createdFav = musicModel.getOrCreateFavoritesPlaylist()
                if (createdFav != null) {
                    findNavController().navigateSafe(HomeFeedFragmentDirections.showPlaylist(createdFav.uid))
                } else {
                    requireActivity().findViewById<NavigationBarView>(R.id.main_bottom_nav)?.selectedItemId = R.id.nav_library
                }
            }
        }
    }

    private fun playFavorites() {
        if (isFavoritesPlaying()) {
            playbackModel.togglePlaying()
            return
        }
        if (isFavoritesCurrent()) {
            playbackModel.togglePlaying()
            return
        }

        val favSongs = musicModel.getFavoritesSongs()
        if (favSongs.isEmpty()) {
            context?.showToast(R.string.lbl_empty_playlist)
            return
        }

        val favPlaylist = musicModel.getFavoritesPlaylist()
        if (favPlaylist != null) {
            playbackModel.play(favPlaylist)
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                val createdFav = musicModel.getOrCreateFavoritesPlaylist()
                if (createdFav != null) {
                    playbackModel.play(createdFav)
                } else {
                    context?.showToast(R.string.lbl_empty_playlist)
                }
            }
        }
    }

    private fun isFavoritesCurrent(): Boolean {
        val currentSong = playbackModel.song.value ?: return false
        val favUids = musicModel.favoriteSongUids.value
        return favUids.contains(currentSong.uid)
    }

    private fun isFavoritesPlaying(): Boolean {
        return playbackModel.isPlaying.value && isFavoritesCurrent()
    }

    private fun isQuickAccessItemCurrent(item: QuickAccessItem): Boolean {
        val currentSong = playbackModel.song.value ?: return false
        if (item.isFavorites) {
            return isFavoritesCurrent()
        }
        if (item.track != null) {
            return isTrackMatching(item.track, currentSong)
        }
        if (item.artist != null) {
            val ctx = context ?: return false
            val songArtist = currentSong.artists.resolveNames(ctx)
            return songArtist.contains(item.artist.name, ignoreCase = true) ||
                item.artist.name.contains(songArtist, ignoreCase = true)
        }
        return false
    }

    private fun isQuickAccessItemPlaying(item: QuickAccessItem): Boolean {
        if (!playbackModel.isPlaying.value) return false
        return isQuickAccessItemCurrent(item)
    }

    private fun isQuickAccessItemLoading(item: QuickAccessItem): Boolean {
        val loadingId = feedModel.loadingTrackId.value
        if (loadingId != null) {
            if (item.track != null && loadingId == item.track.id) {
                return true
            }
            if (item.artist != null && loadingId == "artist:${item.artist.id.ifBlank { item.artist.name }}") {
                return true
            }
        }
        return playbackModel.isBuffering.value && isQuickAccessItemCurrent(item)
    }

    private fun isTrackLoading(trackId: String): Boolean {
        if (feedModel.loadingTrackId.value == trackId) return true
        val activeTrackId = (playbackModel.song.value as? OnlineSong)?.onlineTrack?.id
        return playbackModel.isBuffering.value && activeTrackId == trackId
    }

    private fun onAlbumSelected(album: OnlineAlbumSummary) {
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineAlbum(
                album.id,
                album.title,
                album.artistName.orEmpty(),
                album.artistId.orEmpty(),
            )
        )
    }

    private fun onArtistSelected(artist: OnlineArtistSummary) {
        feedModel.recordRecentArtist(artist)
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineArtist(artist.id, artist.name)
        )
    }

    private fun hydrateInitialFeedIfCached(binding: FragmentHomeFeedBinding) {
        val data = feedModel.feedData.value
        val hasData = data.trendingTracks.isNotEmpty() ||
            data.trendingAlbums.isNotEmpty() ||
            data.popularArtists.isNotEmpty()
        val isOffline = feedModel.isOffline.value
        val offlineBackup = feedModel.offlineBackupTracks.value

        if (isOffline && offlineBackup.isNotEmpty()) {
            binding.homeOfflineBackupLayout.offlineBackupSubtitle.text =
                getString(R.string.offline_backup_subtitle, offlineBackup.size)
            OfflineBackupUiBinder.renderFilterState(
                binding = binding.homeOfflineBackupLayout,
                allTracks = offlineBackup,
                state = feedModel.offlineBackupFilter.value,
                onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
            )
            offlineBackupAdapter?.submitList(feedModel.filteredOfflineBackupTracks.value)
            updateViewState(data, feedModel.isLoading.value, isOffline, feedModel.error.value)
            return
        }

        if (!hasData) {
            updateViewState(data, feedModel.isLoading.value, isOffline, feedModel.error.value)
            return
        }

        revealContent()

        updateHeroSpotlight(feedModel.heroSpotlight.value)

        val quickAccess = feedModel.quickAccessItems.value
        binding.homeQuickAccessSection.isVisible = quickAccess.isNotEmpty()
        quickAccessAdapter?.submitList(quickAccess)

        val displayQuickPicks = feedModel.personalizedQuickPicks.value
        binding.quickPicksSection.isVisible = displayQuickPicks.isNotEmpty()
        quickPicksAdapter?.submitList(displayQuickPicks.take(24).chunked(3))

        updateFavoriteArtistsSection(feedModel.favoriteArtists.value)

        val becauseArtist = feedModel.becauseYouListenArtist.value
        val becauseTracks = feedModel.becauseYouListenTracks.value
        binding.becauseYouListenSection.isVisible = !becauseArtist.isNullOrBlank() && becauseTracks.isNotEmpty()
        if (!becauseArtist.isNullOrBlank()) {
            binding.becauseYouListenHeader.text = getString(R.string.fmt_because_you_listen_to, becauseArtist)
        }
        becauseYouListenAdapter?.submitList(becauseTracks.take(18).chunked(3))

        val displayAlbums = feedModel.personalizedTrendingAlbums.value
        binding.trendingAlbumsSection.isVisible = displayAlbums.isNotEmpty()
        trendingAlbumsAdapter?.submitList(displayAlbums)

        val popularArtists = feedModel.popularArtists.value
        binding.popularArtistsSection.isVisible = popularArtists.isNotEmpty()
        popularArtistsAdapter?.submitList(popularArtists)

        refreshTopCharts()

        val savedScrollY = feedModel.uiState.value.savedScrollY
        if (savedScrollY > 0) {
            binding.homeFeedScroll.post {
                val b = this@HomeFeedFragment.binding ?: return@post
                b.homeFeedScroll.scrollTo(0, savedScrollY)
            }
        }
    }

    private fun updateFavoriteArtistsSection(artists: List<OnlineArtistSummary>) {
        val b = this.binding ?: return
        b.favoriteArtistsSection.isVisible = artists.isNotEmpty()
        if (artists.isEmpty()) {
            b.favoriteArtistsViewToggleBtn.isVisible = false
            b.favoriteArtistsExpandBtn.isVisible = false
            favoriteArtistsAdapter?.submitList(emptyList())
            return
        }

        val uiState = feedModel.uiState.value
        val isGridMode = uiState.isFavoriteArtistsGridMode
        val isGridExpanded = uiState.isFavoriteArtistsGridExpanded

        b.favoriteArtistsHeader.text = "${getString(R.string.header_favorite_artists)} (${artists.size})"
        b.favoriteArtistsViewToggleBtn.isVisible = artists.size > 3

        if (isGridMode) {
            val gridSpans = ResponsiveLayoutMetrics.from(resources).mediaGridSpanCount
            val currentLm = b.favoriteArtistsRecycler.layoutManager
            if (currentLm !is GridLayoutManager || currentLm.spanCount != gridSpans) {
                b.favoriteArtistsRecycler.layoutManager = GridLayoutManager(requireContext(), gridSpans)
            }
            b.favoriteArtistsRecycler.isNestedScrollingEnabled = false
            favoriteArtistsAdapter?.setGridMode(true)
            b.favoriteArtistsViewToggleBtn.setText(R.string.btn_view_carousel)
            b.favoriteArtistsViewToggleBtn.setIconResource(R.drawable.ic_carousel_view_24)

            val hasOverflow = artists.size > 6
            b.favoriteArtistsExpandBtn.isVisible = hasOverflow
            val displayed = if (isGridExpanded || !hasOverflow) artists else artists.take(6)
            b.favoriteArtistsExpandBtn.setText(if (isGridExpanded) R.string.btn_show_less else R.string.btn_show_more)
            favoriteArtistsAdapter?.submitList(displayed)
        } else {
            val currentLm = b.favoriteArtistsRecycler.layoutManager
            if (currentLm !is LinearLayoutManager || currentLm is GridLayoutManager) {
                b.favoriteArtistsRecycler.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            }
            b.favoriteArtistsRecycler.isNestedScrollingEnabled = true
            favoriteArtistsAdapter?.setGridMode(false)
            b.favoriteArtistsViewToggleBtn.setText(R.string.btn_view_grid)
            b.favoriteArtistsViewToggleBtn.setIconResource(R.drawable.ic_grid_view_24)
            b.favoriteArtistsExpandBtn.isVisible = false
            favoriteArtistsAdapter?.submitList(artists)
        }
    }

    override fun scrollToTop() {
        val b = binding ?: return
        scrollToTopController?.reset()
        if (b.homeOfflineBackupLayout.root.isVisible) {
            SmartScrollToTop.scrollNestedToTop(
                b.homeOfflineBackupLayout.offlineBackupRoot,
                b.homeFeedAppbar,
            )
        } else {
            SmartScrollToTop.scrollNestedToTop(b.homeFeedScroll, b.homeFeedAppbar)
        }
    }

    private fun applyHeroResponsiveLayout(
        binding: FragmentHomeFeedBinding,
        metrics: ResponsiveLayoutMetrics,
    ) {
        val density = resources.displayMetrics.density
        val hero = binding.homeHeroSpotlight
        val coverSizePx = ((if (metrics.isHeroActionsStacked) 88 else 104) * density).toInt()
        val coverParams = hero.heroSpotlightCover.layoutParams
        if (coverParams.width != coverSizePx || coverParams.height != coverSizePx) {
            coverParams.width = coverSizePx
            coverParams.height = coverSizePx
            hero.heroSpotlightCover.layoutParams = coverParams
        }

        val actionsRow = hero.heroSpotlightActionsRow
        val playParams = hero.heroSpotlightPlayBtn.layoutParams as ConstraintLayout.LayoutParams
        val likeParams = hero.heroSpotlightLikeBtn.layoutParams as ConstraintLayout.LayoutParams

        if (metrics.isHeroActionsStacked) {
            if (actionsRow.parent !== hero.heroSpotlightBottomActionsSlot) {
                (actionsRow.parent as? ViewGroup)?.removeView(actionsRow)
                hero.heroSpotlightBottomActionsSlot.addView(
                    actionsRow,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
            hero.heroSpotlightBottomActionsSlot.isVisible = true
            playParams.width = 0
            hero.heroSpotlightPlayBtn.minHeight = (40 * density).toInt()
            hero.heroSpotlightLikeBtn.minWidth = (40 * density).toInt()
            hero.heroSpotlightLikeBtn.minHeight = (40 * density).toInt()
        } else {
            if (actionsRow.parent !== hero.heroSpotlightMetadataColumn) {
                (actionsRow.parent as? ViewGroup)?.removeView(actionsRow)
                hero.heroSpotlightMetadataColumn.addView(actionsRow)
                val rowParams = actionsRow.layoutParams as? ViewGroup.MarginLayoutParams
                if (rowParams != null) {
                    rowParams.topMargin = (10 * density).toInt()
                    actionsRow.layoutParams = rowParams
                }
            }
            hero.heroSpotlightBottomActionsSlot.isVisible = false
            playParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
            hero.heroSpotlightPlayBtn.minHeight = (36 * density).toInt()
            hero.heroSpotlightLikeBtn.minWidth = (36 * density).toInt()
            hero.heroSpotlightLikeBtn.minHeight = (36 * density).toInt()
        }
        hero.heroSpotlightPlayBtn.layoutParams = playParams
        hero.heroSpotlightLikeBtn.layoutParams = likeParams
    }

    private fun applySkeletonResponsiveLayout(
        binding: FragmentHomeFeedBinding,
        metrics: ResponsiveLayoutMetrics,
    ) {
        val skeletonRoot = binding.homeLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: return
        val skeletonBinding = LayoutHomeFeedSkeletonBinding.bind(skeletonRoot)
        val density = resources.displayMetrics.density
        val coverSizePx = ((if (metrics.isHeroActionsStacked) 88 else 104) * density).toInt()
        val coverParams = skeletonBinding.skeletonHeroCover.layoutParams
        if (coverParams.width != coverSizePx || coverParams.height != coverSizePx) {
            coverParams.width = coverSizePx
            coverParams.height = coverSizePx
            skeletonBinding.skeletonHeroCover.layoutParams = coverParams
        }
        skeletonBinding.skeletonHeroActionsInline.isVisible = !metrics.isHeroActionsStacked
        skeletonBinding.skeletonHeroActionsStacked.isVisible = metrics.isHeroActionsStacked
        skeletonBinding.skeletonQuickAccess2col.isVisible = metrics.quickAccessSpanCount == 2
        skeletonBinding.skeletonQuickAccess1col.isVisible = metrics.quickAccessSpanCount == 1
    }

    override fun onDestroyBinding(binding: FragmentHomeFeedBinding) {
        feedModel.saveScrollY(binding.homeFeedScroll.scrollY)
        super.onDestroyBinding(binding)
        scrollToTopController?.detach()
        scrollToTopController = null
        binding.homeFeedToolbar.titleContainer.setOnClickListener(null)
        binding.homeOfflineBackupLayout.offlineBackupRoot.setOnScrollChangeListener(
            null as androidx.core.widget.NestedScrollView.OnScrollChangeListener?
        )
        lastBoundHeroTrackId = null
        lastBoundHeroBadgeRes = 0
        lastBoundHeroCoverKey = null
        binding.homeFeedScroll.setOnScrollChangeListener(null as androidx.core.widget.NestedScrollView.OnScrollChangeListener?)
        binding.homeSupportHero.supportHeroAmbientGlow.clearGlow()
        hasCheckedMilestoneThisResume = false
        lastDownloadStatuses = null
        trendingTouchHelper?.attachToRecyclerView(null)
        trendingTouchHelper = null
        quickPicksTouchHelper?.attachToRecyclerView(null)
        quickPicksTouchHelper = null
        stopSkeletonPulse()
        skeletonAnimator = null
        quickAccessAdapter = null
        trendingTracksAdapter = null
        trendingAlbumsAdapter = null
        popularArtistsAdapter = null
        favoriteArtistsAdapter = null
        quickPicksAdapter = null
        becauseYouListenAdapter = null
        offlineBackupAdapter = null
        currentHeroTrack = null
        binding.homeHeroSpotlight.heroSpotlightPlayBtn.icon = null
        heroPlayLoadingDrawable = null
    }
}
