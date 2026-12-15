package org.nov0caina.sounder.online.ui

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSnapHelper
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import java.util.Calendar
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentHomeFeedBinding
import org.nov0caina.sounder.databinding.LayoutHomeFeedSectionsBinding
import org.nov0caina.sounder.databinding.LayoutHomeFeedSkeletonBinding
import org.nov0caina.sounder.databinding.LayoutOfflineBackupBinding
import org.nov0caina.sounder.databinding.LayoutOfflineBackupHeaderBinding
import org.nov0caina.sounder.databinding.LayoutOfflineStateBinding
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
import org.nov0caina.sounder.playback.ui.loadWithPairedGlow
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.home.HomeViewModel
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

internal class SupportHeroPlacementCache {
    var cachedPlacement: SupportMilestoneManager.HeroBannerPlacement? = null
        private set
    private var appliedPlacement: SupportMilestoneManager.HeroBannerPlacement? = null
    private var appliedTopMargin: Int = Int.MIN_VALUE
    private var appliedBottomMargin: Int = Int.MIN_VALUE

    fun updateCachedPlacement(placement: SupportMilestoneManager.HeroBannerPlacement) {
        cachedPlacement = placement
    }

    fun resolveForScroll(
        fetchPlacement: () -> SupportMilestoneManager.HeroBannerPlacement,
    ): SupportMilestoneManager.HeroBannerPlacement = cachedPlacement ?: fetchPlacement().also { cachedPlacement = it }

    fun shouldApplyLayout(
        placement: SupportMilestoneManager.HeroBannerPlacement,
        topMargin: Int,
        bottomMargin: Int,
    ): Boolean {
        if (
            appliedPlacement == placement &&
                appliedTopMargin == topMargin &&
                appliedBottomMargin == bottomMargin
        ) {
            return false
        }
        appliedPlacement = placement
        appliedTopMargin = topMargin
        appliedBottomMargin = bottomMargin
        return true
    }

    fun reset() {
        cachedPlacement = null
        appliedPlacement = null
        appliedTopMargin = Int.MIN_VALUE
        appliedBottomMargin = Int.MIN_VALUE
    }
}

@AndroidEntryPoint
class HomeFeedFragment : ViewBindingFragment<FragmentHomeFeedBinding>(), ScrollableToTop {

    @Inject lateinit var supportMilestoneManager: SupportMilestoneManager

    private val feedModel: HomeFeedViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()

    private data class HomeViewRenderInputs(
        val data: HomeFeedData,
        val isLoading: Boolean,
        val isOffline: Boolean,
        val error: String?,
    )

    private var sectionsBinding: LayoutHomeFeedSectionsBinding? = null
    private var homeConcatAdapter: ConcatAdapter? = null
    private var greetingSectionAdapter: ConcatSectionAdapter? = null
    private var supportHeroSectionAdapter: ConcatSectionAdapter? = null
    private var heroSpotlightSectionAdapter: ConcatSectionAdapter? = null
    private var quickAccessSectionAdapter: ConcatSectionAdapter? = null
    private var quickPicksSectionAdapter: ConcatSectionAdapter? = null
    private var favoriteArtistsSectionAdapter: ConcatSectionAdapter? = null
    private var becauseYouListenSectionAdapter: ConcatSectionAdapter? = null
    private var trendingAlbumsSectionAdapter: ConcatSectionAdapter? = null
    private var popularArtistsSectionAdapter: ConcatSectionAdapter? = null
    private var trendingTracksHeaderSectionAdapter: ConcatSectionAdapter? = null
    private var trendingTracksToggleSectionAdapter: ConcatSectionAdapter? = null
    private var homeScrollListener: RecyclerView.OnScrollListener? = null
    private var quickAccessAdapter: HomeQuickAccessAdapter? = null
    private var trendingTracksAdapter: OnlineTrackAdapter? = null
    private var trendingAlbumsAdapter: OnlineAlbumCardAdapter? = null
    private var popularArtistsAdapter: RecentArtistsAdapter? = null
    private var favoriteArtistsAdapter: HomeFavoriteArtistsAdapter? = null
    private var quickPicksAdapter: QuickPicksColumnAdapter? = null
    private var becauseYouListenAdapter: QuickPicksColumnAdapter? = null
    private var offlineBackupAdapter: OnlineTrackAdapter? = null
    private var offlineBackupConcatAdapter: ConcatAdapter? = null
    private var offlineBackupHeaderBinding: LayoutOfflineBackupHeaderBinding? = null
    private var currentHeroTrack: OnlineTrack? = null
    private var lastBoundHeroTrackId: String? = null
    private var lastBoundHeroBadgeRes: Int = 0
    private var lastBoundHeroCoverKey: String? = null
    private var trendingTouchHelper: ItemTouchHelper? = null
    private val skeletonPulse = SkeletonPulseController()
    private var homeSkeletonBinding: LayoutHomeFeedSkeletonBinding? = null
    private var homeOfflineBinding: LayoutOfflineStateBinding? = null
    private var homeOfflineBackupBinding: LayoutOfflineBackupBinding? = null
    private var lastLayoutMetrics: ResponsiveLayoutMetrics? = null
    private val supportHeroCache = SupportHeroPlacementCache()
    private val supportHeroVisibleRect = Rect()
    private var scrollToTopController: ScrollToTopPillController? = null
    private var lastDownloadStatuses: Map<String, DownloadStatus>? = null
    private var hasAnimatedSupportHero: Boolean = false
    private var hasCheckedMilestoneThisResume: Boolean = false
    private var hasUserScrolled: Boolean = false
    private var hasPinnedInitialTop: Boolean = false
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

        val sections = LayoutHomeFeedSectionsBinding.inflate(
            LayoutInflater.from(requireContext()),
        )
        sectionsBinding = sections

        binding.homeFeedToolbar.inflateMenu(R.menu.toolbar_home_feed)
        binding.homeFeedToolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_settings -> {
                    homeModel.showSettings()
                    true
                }
                R.id.action_about -> {
                    homeModel.showAbout()
                    true
                }
                else -> false
            }
        }
        binding.homeFeedToolbar.titleContainer.setOnClickListener { scrollToTop() }
        scrollToTopController =
            ScrollToTopPillController(binding.scrollToTopPill.root) { scrollToTop() }
        sections.homeHeroSpotlight.heroSpotlightCard.attachSpringTouchFeedback(
            MotionPhysics.DEFAULT_SQUISH_SCALE
        )
        sections.homeHeroSpotlight.heroSpotlightLikeBtn.attachSpringTouchFeedback(
            MotionPhysics.ICON_SQUISH_SCALE
        )

        val layoutMetrics = ResponsiveLayoutMetrics.from(resources)
        lastLayoutMetrics = layoutMetrics
        applyHeroResponsiveLayout(sections, layoutMetrics)

        // Setup Greeting text
        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greetingRes = when (currentHour) {
            in 5..11 -> R.string.home_greeting_morning
            in 12..19 -> R.string.home_greeting_afternoon
            else -> R.string.home_greeting_evening
        }
        sections.homeGreetingText.setText(greetingRes)

        val sharedHorizontalPool = RecyclerView.RecycledViewPool()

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
        sections.homeQuickAccessRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), layoutMetrics.quickAccessSpanCount)
            adapter = quickAccessAdapter
            isNestedScrollingEnabled = false
        }

        // Setup Top Charts adapter (User Personal Trends or Cold-Start Billboard)
        val chartsAdapter = OnlineTrackAdapter(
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
        trendingTracksAdapter = chartsAdapter

        // Setup Trending Albums horizontal adapter
        trendingAlbumsAdapter = OnlineAlbumCardAdapter(
            onAlbumClick = { album -> onAlbumSelected(album) },
            onAlbumLongClick = { album -> openAlbumMenu(album) },
        )
        sections.trendingAlbumsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = trendingAlbumsAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        // Setup Popular Artists horizontal adapter
        popularArtistsAdapter = RecentArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist) },
        )
        sections.popularArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = popularArtistsAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        // Setup Favorite Artists ("Tus Artistas") adapter
        favoriteArtistsAdapter = HomeFavoriteArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist) },
        )
        sections.favoriteArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = favoriteArtistsAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        sections.favoriteArtistsViewToggleBtn.setOnClickListener {
            feedModel.toggleFavoriteArtistsGridMode()
            updateFavoriteArtistsSection(feedModel.favoriteArtists.value)
        }

        sections.favoriteArtistsExpandBtn.setOnClickListener {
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
        sections.quickPicksRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = quickPicksAdapter
            setRecycledViewPool(sharedHorizontalPool)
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
        sections.becauseYouListenRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = becauseYouListenAdapter
            setRecycledViewPool(sharedHorizontalPool)
            if (onFlingListener == null) {
                LinearSnapHelper().attachToRecyclerView(this)
            }
        }

        // Trending tracks toggle button (Top 5 vs Top 20) with rotating chevron
        sections.trendingTracksToggleContainer.setOnClickListener {
            feedModel.toggleTopChartsExpanded()
        }
        sections.trendingTracksToggleBtn.setOnClickListener {
            feedModel.toggleTopChartsExpanded()
        }

        val greetingSection = ConcatSectionAdapter(sections.homeGreetingText, initiallyVisible = true)
            .also { greetingSectionAdapter = it }
        val supportHeroSection = ConcatSectionAdapter(sections.homeSupportHero.root, initiallyVisible = false)
            .also { supportHeroSectionAdapter = it }
        val heroSection = ConcatSectionAdapter(sections.homeHeroSpotlight.root, initiallyVisible = false)
            .also { heroSpotlightSectionAdapter = it }
        val quickAccessSection = ConcatSectionAdapter(sections.homeQuickAccessSection, initiallyVisible = false)
            .also { quickAccessSectionAdapter = it }
        val quickPicksSection = ConcatSectionAdapter(sections.quickPicksSection, initiallyVisible = false)
            .also { quickPicksSectionAdapter = it }
        val favoriteArtistsSection = ConcatSectionAdapter(sections.favoriteArtistsSection, initiallyVisible = false)
            .also { favoriteArtistsSectionAdapter = it }
        val becauseYouListenSection = ConcatSectionAdapter(sections.becauseYouListenSection, initiallyVisible = false)
            .also { becauseYouListenSectionAdapter = it }
        val trendingAlbumsSection = ConcatSectionAdapter(sections.trendingAlbumsSection, initiallyVisible = false)
            .also { trendingAlbumsSectionAdapter = it }
        val popularArtistsSection = ConcatSectionAdapter(sections.popularArtistsSection, initiallyVisible = false)
            .also { popularArtistsSectionAdapter = it }
        val trendingHeaderSection = ConcatSectionAdapter(sections.trendingTracksSection, initiallyVisible = false)
            .also { trendingTracksHeaderSectionAdapter = it }
        val trendingToggleSection = ConcatSectionAdapter(sections.trendingTracksToggleContainer, initiallyVisible = false)
            .also { trendingTracksToggleSectionAdapter = it }

        val concatAdapter = ConcatAdapter(
            greetingSection,
            supportHeroSection,
            heroSection,
            quickAccessSection,
            quickPicksSection,
            favoriteArtistsSection,
            becauseYouListenSection,
            trendingAlbumsSection,
            popularArtistsSection,
            trendingHeaderSection,
            chartsAdapter,
            trendingToggleSection,
        )
        homeConcatAdapter = concatAdapter

        binding.homeFeedScroll.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = concatAdapter
            itemAnimator = null
            setHasFixedSize(false)
        }
        trendingTouchHelper =
            ItemTouchHelper(
                SwipeToQueueHelper(
                    canSwipe = { viewHolder -> viewHolder.bindingAdapter === chartsAdapter },
                    onEnqueue = { viewHolder ->
                        val pos = viewHolder.bindingAdapterPosition
                        if (pos != RecyclerView.NO_POSITION) {
                            val track = chartsAdapter.currentList.getOrNull(pos)
                            if (track != null) {
                                requireContext().showToast(R.string.lng_queue_added)
                                feedModel.enqueueTrack(track, playbackModel)
                            }
                        }
                    },
                )
            ).also {
                it.attachToRecyclerView(binding.homeFeedScroll)
            }
        scrollToTopController?.attachRecyclerView(binding.homeFeedScroll)

        setupSupportHeroBanner(binding, sections)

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

        hydrateInitialFeedIfCached(binding)

        // Collect Offline Backup tracks & filters (without inflating stub unless already active)
        collect(feedModel.offlineBackupTracks) { allCached ->
            offlineBackupHeaderBinding?.let { headerBinding ->
                headerBinding.offlineBackupSubtitle.text =
                    getString(R.string.offline_backup_subtitle, allCached.size)
                OfflineBackupUiBinder.renderFilterState(
                    binding = headerBinding,
                    allTracks = allCached,
                    state = feedModel.offlineBackupFilter.value,
                    onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
                )
            }
        }
        collect(feedModel.offlineBackupFilter) { filterState ->
            offlineBackupHeaderBinding?.let { headerBinding ->
                OfflineBackupUiBinder.renderFilterState(
                    binding = headerBinding,
                    allTracks = feedModel.offlineBackupTracks.value,
                    state = filterState,
                    onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
                )
            }
        }
        collect(feedModel.filteredOfflineBackupTracks) { filtered ->
            offlineBackupAdapter?.submitList(filtered)
        }

        // Coalesced view-state pipeline (feed, loading, offline, error, backup count)
        collectFlow(
            combine(
                combine(
                    feedModel.feedData,
                    feedModel.isLoading,
                    feedModel.isOffline,
                    feedModel.error,
                    feedModel.isAwaitingInitialPersonalization,
                ) { data, loading, isOffline, error, _ ->
                    HomeViewRenderInputs(data, loading, isOffline, error)
                },
                feedModel.offlineBackupTracks,
            ) { inputs, _ -> inputs }
        ) { inputs ->
            val b = this@HomeFeedFragment.binding ?: return@collectFlow
            if (!inputs.isLoading) {
                b.homeSwipeRefresh.isRefreshing = false
            }
            b.homeFeedProgress.isVisible = inputs.isLoading && !b.homeSwipeRefresh.isRefreshing
            updateViewState(inputs.data, inputs.isLoading, inputs.isOffline, inputs.error)
            val hasData = inputs.data.trendingTracks.isNotEmpty() ||
                inputs.data.trendingAlbums.isNotEmpty() ||
                inputs.data.popularArtists.isNotEmpty()
            if (hasData && !feedModel.isAwaitingInitialPersonalization.value &&
                feedModel.filteredTrendingTracks.value.isEmpty() &&
                feedModel.userTopTrends.value.isEmpty()
            ) {
                revealContent()
            }
        }

        // Coalesced Top Charts pipeline
        collectFlow(
            combine(
                feedModel.feedData,
                feedModel.isAwaitingInitialPersonalization,
                feedModel.filteredTrendingTracks,
                feedModel.userTopTrends,
                feedModel.isShowingPersonalTrends,
            ) { _, awaiting, _, _, _ -> awaiting }
                .combine(feedModel.isTopChartsExpanded) { awaiting, _ -> awaiting }
        ) { awaiting ->
            if (!awaiting) {
                refreshTopCharts()
            }
        }

        collect(feedModel.popularArtists) { artists ->
            popularArtistsSectionAdapter?.setVisible(artists.isNotEmpty())
            popularArtistsAdapter?.submitList(artists)
        }

        collect(feedModel.heroSpotlight) { state ->
            updateHeroSpotlight(state)
        }

        collect(feedModel.personalizedTrendingAlbums) { albums ->
            trendingAlbumsSectionAdapter?.setVisible(albums.isNotEmpty())
            trendingAlbumsAdapter?.submitList(albums)
        }

        collect(feedModel.personalizedQuickPicks) { picks ->
            quickPicksSectionAdapter?.setVisible(picks.isNotEmpty())
            quickPicksAdapter?.submitList(picks.take(24).chunked(3))
        }

        // Collect favorite song UIDs for instant heart feedback on Hero Spotlight and Shortcuts
        collect(musicModel.favoriteSongUids) { uids ->
            quickAccessAdapter?.refreshItemStates()
            currentHeroTrack?.let { track ->
                val onlineSong = OnlineSong(track, Uri.parse("https://music.youtube.com/watch?v=${track.id}"))
                updateHeroFavoriteButton(onlineSong, uids)
            }
        }

        // Collect Quick Access items (2x3 grid)
        collect(feedModel.quickAccessItems) { items ->
            quickAccessSectionAdapter?.setVisible(items.isNotEmpty())
            quickAccessAdapter?.submitList(items)
        }

        // Collect "Tus Artistas"
        collect(feedModel.favoriteArtists) { artists ->
            updateFavoriteArtistsSection(artists)
        }

        // Coalesced "Because you listen to [Top Artist]" shelf
        collectFlow(
            combine(
                feedModel.becauseYouListenArtist,
                feedModel.becauseYouListenTracks,
            ) { artist, tracks -> artist to tracks }
        ) { (artist, tracks) ->
            val showSection = !artist.isNullOrBlank() && tracks.isNotEmpty()
            becauseYouListenSectionAdapter?.setVisible(showSection)
            if (!artist.isNullOrBlank()) {
                sectionsBinding?.becauseYouListenHeader?.text =
                    getString(R.string.fmt_because_you_listen_to, artist)
            }
            becauseYouListenAdapter?.submitList(tracks.take(18).chunked(3))
        }

        // Notify adapters only when track download status transitions
        collect(feedModel.downloadStatuses) { statusMap ->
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
        val awaitingPersonalization = feedModel.isAwaitingInitialPersonalization.value

        if (isOffline && hasOfflineBackup) {
            // Disconnected with cached streaming tracks: present "Respaldo Musical" directly
            hideSkeleton()
            hideOfflineLayout()
            val backupBinding = ensureOfflineBackupBinding(b)
            backupBinding.root.isVisible = true
            b.homeSwipeRefresh.isVisible = false
            scrollToTopController?.attachRecyclerView(backupBinding.offlineBackupRoot)
        } else if (((!hasData && (isLoading || error == null)) || awaitingPersonalization) && !isOffline) {
            // Still loading initial catalog or awaiting personalized shelves: show pulsing skeleton
            val skeletonBinding = ensureSkeletonBinding(b)
            skeletonBinding.root.isVisible = true
            hideOfflineLayout()
            hideOfflineBackupLayout()
            b.homeSwipeRefresh.isVisible = false
            startSkeletonPulse()
        } else if ((isOffline || error != null) && !hasData) {
            // Offline with empty cache or network error with no data: show standard offline screen
            hideSkeleton()
            hideOfflineBackupLayout()
            b.homeSwipeRefresh.isVisible = false
            OfflineStateHelper.showOrInflate(
                existingBinding = homeOfflineBinding,
                stub = b.homeOfflineStub,
                customError = if (isOffline) null else error,
                onInflated = { homeOfflineBinding = it },
                onRetry = { feedModel.loadFeed(force = true) },
            )
        } else if (hasData) {
            // Content is available: keep feed view visible without jarring skeleton flashes
            hideSkeleton()
            hideOfflineLayout()
            hideOfflineBackupLayout()
            b.homeSwipeRefresh.isVisible = true
            scrollToTopController?.attachRecyclerView(b.homeFeedScroll)
        }
        scrollToTopController?.setSuppressed(
            !b.homeSwipeRefresh.isVisible && homeOfflineBackupBinding?.root?.isVisible != true
        )
    }

    private fun ensureSkeletonBinding(binding: FragmentHomeFeedBinding): LayoutHomeFeedSkeletonBinding {
        homeSkeletonBinding?.let { return it }
        val inflated = binding.homeLoadingStub.inflate()
        return LayoutHomeFeedSkeletonBinding.bind(inflated).also { skeleton ->
            homeSkeletonBinding = skeleton
            applySkeletonResponsiveLayout(
                skeleton,
                lastLayoutMetrics ?: ResponsiveLayoutMetrics.from(resources),
            )
        }
    }

    private fun ensureOfflineBackupBinding(binding: FragmentHomeFeedBinding): LayoutOfflineBackupBinding {
        homeOfflineBackupBinding?.let { return it }
        val inflated = binding.homeOfflineBackupStub.inflate()
        val backupBinding = LayoutOfflineBackupBinding.bind(inflated)
        val headerBinding = LayoutOfflineBackupHeaderBinding.inflate(
            LayoutInflater.from(binding.root.context),
        )
        homeOfflineBackupBinding = backupBinding
        offlineBackupHeaderBinding = headerBinding

        headerBinding.offlineBackupModeBadge.isVisible = true
        val trackAdapter = offlineBackupAdapter ?: OnlineTrackAdapter(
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
        ).also { offlineBackupAdapter = it }

        val concatAdapter = ConcatAdapter(
            ConcatSectionAdapter(headerBinding.root, initiallyVisible = true),
            trackAdapter,
        )
        offlineBackupConcatAdapter = concatAdapter
        backupBinding.offlineBackupRoot.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = concatAdapter
            itemAnimator = null
            setHasFixedSize(false)
        }
        headerBinding.offlineBackupPlayAllBtn.setOnClickListener {
            feedModel.playOfflineBackup(startTrack = null, shuffle = false, playbackModel = playbackModel)
        }
        headerBinding.offlineBackupShuffleBtn.setOnClickListener {
            feedModel.playOfflineBackup(startTrack = null, shuffle = true, playbackModel = playbackModel)
        }
        OfflineBackupUiBinder.bindFilterChips(
            binding = headerBinding,
            onModeSelected = { mode -> feedModel.selectBackupFilterMode(mode) }
        )
        val allCached = feedModel.offlineBackupTracks.value
        headerBinding.offlineBackupSubtitle.text =
            getString(R.string.offline_backup_subtitle, allCached.size)
        OfflineBackupUiBinder.renderFilterState(
            binding = headerBinding,
            allTracks = allCached,
            state = feedModel.offlineBackupFilter.value,
            onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
        )
        trackAdapter.submitList(feedModel.filteredOfflineBackupTracks.value)
        return backupBinding
    }

    private fun hideSkeleton() {
        stopSkeletonPulse()
        homeSkeletonBinding?.root?.isVisible = false
    }

    private fun hideOfflineLayout() {
        homeOfflineBinding?.root?.isVisible = false
    }

    private fun hideOfflineBackupLayout() {
        homeOfflineBackupBinding?.root?.isVisible = false
    }

    private fun startSkeletonPulse() {
        val b = binding ?: return
        skeletonPulse.start(ensureSkeletonBinding(b).root)
    }

    private fun stopSkeletonPulse() {
        skeletonPulse.stop(homeSkeletonBinding?.root)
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
        if (feedModel.isAwaitingInitialPersonalization.value) return
        hideSkeleton()
        hideOfflineLayout()
        hideOfflineBackupLayout()
        b.homeSwipeRefresh.isVisible = true
        updateSupportHeroVisibility()
        if (!hasPinnedInitialTop && !hasUserScrolled && feedModel.uiState.value.savedScrollY == 0) {
            hasPinnedInitialTop = true
            b.homeFeedScroll.post {
                val cur = binding ?: return@post
                if (!hasUserScrolled && feedModel.uiState.value.savedScrollY == 0) {
                    (cur.homeFeedScroll.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                }
            }
        }
        b.homeFeedScroll.post { maybeAnimateSupportHeroBounce() }
    }

    private fun <T> collectFlow(flow: Flow<T>, block: (T) -> Unit) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                flow.collect { block(it) }
            }
        }
    }

    private fun refreshTopCharts() {
        val sections = sectionsBinding ?: return
        val isPersonal = feedModel.isShowingPersonalTrends.value && feedModel.userTopTrends.value.isNotEmpty()
        val tracks = if (isPersonal) {
            sections.trendingTracksHeader.setText(R.string.lbl_user_top_trends)
            sections.trendingTracksSub.setText(R.string.lbl_user_top_trends_sub)
            feedModel.userTopTrends.value
        } else {
            sections.trendingTracksHeader.setText(R.string.header_trending_tracks)
            sections.trendingTracksSub.setText(R.string.header_trending_tracks_sub)
            feedModel.filteredTrendingTracks.value
        }
        updateTopCharts(tracks, feedModel.isTopChartsExpanded.value)
    }

    private fun updateTopCharts(allTracks: List<OnlineTrack>, isExpanded: Boolean) {
        val sections = sectionsBinding ?: return
        val hasTrendingTracks = allTracks.isNotEmpty()
        trendingTracksHeaderSectionAdapter?.setVisible(hasTrendingTracks)
        val tracksToShow = if (isExpanded) allTracks.take(20) else allTracks.take(5)
        trendingTracksToggleSectionAdapter?.setVisible(allTracks.size > 5)
        if (isExpanded) {
            sections.trendingTracksToggleBtn.setText(R.string.home_show_top_5)
        } else {
            sections.trendingTracksToggleBtn.setText(R.string.home_show_top_20)
        }

        val targetRotation = if (isExpanded) 180f else 0f
        sections.trendingTracksToggleChevron.animate()
            .rotation(targetRotation)
            .setDuration(250)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()

        trendingTracksAdapter?.submitList(tracksToShow) {
            revealContent()
        }
    }

    private fun updateHeroSpotlight(state: HeroSpotlightState?) {
        val hero = sectionsBinding?.homeHeroSpotlight ?: return
        val topTrack = state?.track
        currentHeroTrack = topTrack
        if (state == null || topTrack == null) {
            lastBoundHeroTrackId = null
            lastBoundHeroBadgeRes = 0
            lastBoundHeroCoverKey = null
            hero.heroSpotlightAmbientGlow.clearGlow()
            heroSpotlightSectionAdapter?.setVisible(false)
            return
        }

        heroSpotlightSectionAdapter?.setVisible(true)
        hero.heroSpotlightTag.setText(state.badgeResId)
        hero.heroSpotlightTitle.text = topTrack.title
        val artistSubtitle = if (topTrack.durationMs > 0) {
            "${topTrack.artist} • ${topTrack.formattedDuration()}"
        } else {
            topTrack.artist
        }
        hero.heroSpotlightArtist.text = artistSubtitle

        val localCoverFile = topTrack.localCoverPath?.takeIf { it.isNotBlank() }?.let(::File)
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
            val data: Any? = localCoverFile ?: topTrack.artworkUrl?.takeIf { it.isNotBlank() }
            hero.heroSpotlightCover.loadWithPairedGlow(
                data = data,
                glowView = hero.heroSpotlightAmbientGlow,
                key = coverKey,
                crossfade = true,
                fallbackRes = R.drawable.ic_song_24,
            )
        }

        hero.heroSpotlightPlayBtn.setOnClickListener {
            if (feedModel.loadingTrackId.value == topTrack.id) return@setOnClickListener
            if (isCurrentTrack(topTrack)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playHeroSpotlight(state, playbackModel)
            }
        }
        hero.heroSpotlightCard.setOnClickListener {
            if (feedModel.loadingTrackId.value == topTrack.id) return@setOnClickListener
            if (isCurrentTrack(topTrack)) {
                playbackModel.togglePlaying()
            } else {
                feedModel.playHeroSpotlight(state, playbackModel)
            }
        }
        hero.heroSpotlightCard.setOnLongClickListener {
            openSongMenu(topTrack)
            true
        }
        updateHeroPlayButton(topTrack)

        val onlineSong = OnlineSong(topTrack, Uri.parse("https://music.youtube.com/watch?v=${topTrack.id}"))
        updateHeroFavoriteButton(onlineSong, musicModel.favoriteSongUids.value)

        hero.heroSpotlightLikeBtn.setOnClickListener { button ->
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
        val hero = sectionsBinding?.homeHeroSpotlight ?: return
        val track = topTrack ?: currentHeroTrack ?: return
        val playBtn = hero.heroSpotlightPlayBtn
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
        feedModel.refreshPersonalizationStateIfNeeded()
        updateSupportHeroVisibility()
        maybeCheckSupportMilestone()
    }

    private fun setupSupportHeroBanner(
        binding: FragmentHomeFeedBinding,
        sections: LayoutHomeFeedSectionsBinding,
    ) {
        val hero = sections.homeSupportHero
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
                        supportHeroCache.updateCachedPlacement(SupportMilestoneManager.HeroBannerPlacement.BOTTOM)
                        applySupportHeroPlacement(SupportMilestoneManager.HeroBannerPlacement.BOTTOM)
                    } else {
                        supportHeroCache.updateCachedPlacement(SupportMilestoneManager.HeroBannerPlacement.HIDDEN)
                        supportHeroSectionAdapter?.setVisible(false)
                    }
                }
                .start()
        }

        val listener = object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    hasUserScrolled = true
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                maybeAnimateSupportHeroBounce()
            }
        }
        homeScrollListener = listener
        binding.homeFeedScroll.addOnScrollListener(listener)
        updateSupportHeroVisibility()
    }

    private fun updateSupportHeroVisibility() {
        val placement = supportMilestoneManager.resolveHeroBannerPlacement()
        supportHeroCache.updateCachedPlacement(placement)
        applySupportHeroPlacement(placement)
    }

    private fun applySupportHeroPlacement(
        placement: SupportMilestoneManager.HeroBannerPlacement,
    ) {
        val concat = homeConcatAdapter ?: return
        val supportAdapter = supportHeroSectionAdapter ?: return
        val heroView = sectionsBinding?.homeSupportHero?.root ?: return
        when (placement) {
            SupportMilestoneManager.HeroBannerPlacement.HIDDEN -> {
                if (supportHeroCache.shouldApplyLayout(placement, 0, 0) || supportAdapter.visible) {
                    supportAdapter.setVisible(false)
                }
            }
            SupportMilestoneManager.HeroBannerPlacement.TOP -> {
                val targetIndex = 1
                if (concat.adapters.indexOf(supportAdapter) != targetIndex) {
                    concat.removeAdapter(supportAdapter)
                    concat.addAdapter(targetIndex.coerceAtMost(concat.adapters.size), supportAdapter)
                }
                val topMargin = resources.getDimensionPixelSize(R.dimen.spacing_small)
                val bottomMargin = resources.getDimensionPixelSize(R.dimen.spacing_medium)
                if (supportHeroCache.shouldApplyLayout(placement, topMargin, bottomMargin)) {
                    (heroView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        lp.topMargin = topMargin
                        lp.bottomMargin = bottomMargin
                        heroView.layoutParams = lp
                    }
                }
                supportAdapter.setVisible(true)
            }
            SupportMilestoneManager.HeroBannerPlacement.BOTTOM -> {
                if (concat.adapters.lastOrNull() !== supportAdapter) {
                    concat.removeAdapter(supportAdapter)
                    concat.addAdapter(supportAdapter)
                }
                val topMargin = resources.getDimensionPixelSize(R.dimen.spacing_large)
                val bottomMargin = (32f * resources.displayMetrics.density).toInt()
                if (supportHeroCache.shouldApplyLayout(placement, topMargin, bottomMargin)) {
                    (heroView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        lp.topMargin = topMargin
                        lp.bottomMargin = bottomMargin
                        heroView.layoutParams = lp
                    }
                }
                supportAdapter.setVisible(true)
            }
        }
    }

    private fun maybeAnimateSupportHeroBounce() {
        val b = binding ?: return
        val sections = sectionsBinding ?: return
        val placement =
            supportHeroCache.resolveForScroll { supportMilestoneManager.resolveHeroBannerPlacement() }
        if (
            hasAnimatedSupportHero ||
                placement == SupportMilestoneManager.HeroBannerPlacement.HIDDEN
        ) {
            return
        }
        val card = sections.homeSupportHero.supportHeroCard
        if (supportHeroSectionAdapter?.visible != true || !b.homeSwipeRefresh.isVisible) return

        if (!card.getGlobalVisibleRect(supportHeroVisibleRect) || supportHeroVisibleRect.height() <= 0) {
            return
        }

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
        val hero = sectionsBinding?.homeHeroSpotlight ?: return
        val isFav = song != null && favoriteUids.contains(song.uid)
        val iconRes = if (isFav) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24
        hero.heroSpotlightLikeBtn.setIconResource(iconRes)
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
            val backupBinding = ensureOfflineBackupBinding(binding)
            offlineBackupHeaderBinding?.let { headerBinding ->
                headerBinding.offlineBackupSubtitle.text =
                    getString(R.string.offline_backup_subtitle, offlineBackup.size)
                OfflineBackupUiBinder.renderFilterState(
                    binding = headerBinding,
                    allTracks = offlineBackup,
                    state = feedModel.offlineBackupFilter.value,
                    onValueSelected = { value -> feedModel.selectBackupFilterValue(value) }
                )
            }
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
        quickAccessSectionAdapter?.setVisible(quickAccess.isNotEmpty())
        quickAccessAdapter?.submitList(quickAccess)

        val displayQuickPicks = feedModel.personalizedQuickPicks.value
        quickPicksSectionAdapter?.setVisible(displayQuickPicks.isNotEmpty())
        quickPicksAdapter?.submitList(displayQuickPicks.take(24).chunked(3))

        updateFavoriteArtistsSection(feedModel.favoriteArtists.value)

        val becauseArtist = feedModel.becauseYouListenArtist.value
        val becauseTracks = feedModel.becauseYouListenTracks.value
        becauseYouListenSectionAdapter?.setVisible(!becauseArtist.isNullOrBlank() && becauseTracks.isNotEmpty())
        if (!becauseArtist.isNullOrBlank()) {
            sectionsBinding?.becauseYouListenHeader?.text =
                getString(R.string.fmt_because_you_listen_to, becauseArtist)
        }
        becauseYouListenAdapter?.submitList(becauseTracks.take(18).chunked(3))

        val displayAlbums = feedModel.personalizedTrendingAlbums.value
        trendingAlbumsSectionAdapter?.setVisible(displayAlbums.isNotEmpty())
        trendingAlbumsAdapter?.submitList(displayAlbums)

        val popularArtists = feedModel.popularArtists.value
        popularArtistsSectionAdapter?.setVisible(popularArtists.isNotEmpty())
        popularArtistsAdapter?.submitList(popularArtists)

        refreshTopCharts()

        val savedScrollY = feedModel.uiState.value.savedScrollY
        if (savedScrollY > 0) {
            binding.homeFeedScroll.post {
                val b = this@HomeFeedFragment.binding ?: return@post
                val current = b.homeFeedScroll.computeVerticalScrollOffset()
                val delta = savedScrollY - current
                if (delta > 0) {
                    b.homeFeedScroll.scrollBy(0, delta)
                }
            }
        }
    }

    private fun updateFavoriteArtistsSection(artists: List<OnlineArtistSummary>) {
        val sections = sectionsBinding ?: return
        favoriteArtistsSectionAdapter?.setVisible(artists.isNotEmpty())
        if (artists.isEmpty()) {
            sections.favoriteArtistsViewToggleBtn.isVisible = false
            sections.favoriteArtistsExpandBtn.isVisible = false
            favoriteArtistsAdapter?.submitList(emptyList())
            return
        }

        val uiState = feedModel.uiState.value
        val isGridMode = uiState.isFavoriteArtistsGridMode
        val isGridExpanded = uiState.isFavoriteArtistsGridExpanded

        sections.favoriteArtistsHeader.text = "${getString(R.string.header_favorite_artists)} (${artists.size})"
        sections.favoriteArtistsViewToggleBtn.isVisible = artists.size > 3

        if (isGridMode) {
            val gridSpans = ResponsiveLayoutMetrics.from(resources).mediaGridSpanCount
            val currentLm = sections.favoriteArtistsRecycler.layoutManager
            if (currentLm !is GridLayoutManager || currentLm.spanCount != gridSpans) {
                sections.favoriteArtistsRecycler.layoutManager = GridLayoutManager(requireContext(), gridSpans)
            }
            sections.favoriteArtistsRecycler.isNestedScrollingEnabled = false
            favoriteArtistsAdapter?.setGridMode(true)
            sections.favoriteArtistsViewToggleBtn.setText(R.string.btn_view_carousel)
            sections.favoriteArtistsViewToggleBtn.setIconResource(R.drawable.ic_carousel_view_24)

            val hasOverflow = artists.size > 6
            sections.favoriteArtistsExpandBtn.isVisible = hasOverflow
            val displayed = if (isGridExpanded || !hasOverflow) artists else artists.take(6)
            sections.favoriteArtistsExpandBtn.setText(if (isGridExpanded) R.string.btn_show_less else R.string.btn_show_more)
            favoriteArtistsAdapter?.submitList(displayed)
        } else {
            val currentLm = sections.favoriteArtistsRecycler.layoutManager
            if (currentLm !is LinearLayoutManager || currentLm is GridLayoutManager) {
                sections.favoriteArtistsRecycler.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            }
            sections.favoriteArtistsRecycler.isNestedScrollingEnabled = true
            favoriteArtistsAdapter?.setGridMode(false)
            sections.favoriteArtistsViewToggleBtn.setText(R.string.btn_view_grid)
            sections.favoriteArtistsViewToggleBtn.setIconResource(R.drawable.ic_grid_view_24)
            sections.favoriteArtistsExpandBtn.isVisible = false
            favoriteArtistsAdapter?.submitList(artists)
        }
    }

    override fun scrollToTop() {
        val b = binding ?: return
        scrollToTopController?.reset()
        val backupBinding = homeOfflineBackupBinding
        if (backupBinding != null && backupBinding.root.isVisible) {
            SmartScrollToTop.scrollRecyclerToTop(
                backupBinding.offlineBackupRoot,
                b.homeFeedAppbar,
            )
        } else {
            SmartScrollToTop.scrollRecyclerToTop(b.homeFeedScroll, b.homeFeedAppbar)
        }
    }

    private fun applyHeroResponsiveLayout(
        sections: LayoutHomeFeedSectionsBinding,
        metrics: ResponsiveLayoutMetrics,
    ) {
        val density = resources.displayMetrics.density
        val hero = sections.homeHeroSpotlight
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
        skeletonBinding: LayoutHomeFeedSkeletonBinding,
        metrics: ResponsiveLayoutMetrics,
    ) {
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

        val rowsContainer = skeletonBinding.skeletonQuickAccess2col
        val isSingleColumn = metrics.quickAccessSpanCount == 1
        val targetRowOrientation = if (isSingleColumn) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (rowIdx in 0 until rowsContainer.childCount) {
            val row = rowsContainer.getChildAt(rowIdx) as? LinearLayout ?: continue
            if (row.orientation != targetRowOrientation) {
                row.orientation = targetRowOrientation
            }
            for (colIdx in 0 until row.childCount) {
                val card = row.getChildAt(colIdx)
                val lp = card.layoutParams as? LinearLayout.LayoutParams ?: continue
                if (isSingleColumn) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    lp.weight = 0f
                } else {
                    lp.width = 0
                    lp.weight = 1f
                }
                card.layoutParams = lp
            }
        }
    }

    override fun onDestroyBinding(binding: FragmentHomeFeedBinding) {
        feedModel.saveScrollY(binding.homeFeedScroll.computeVerticalScrollOffset())
        super.onDestroyBinding(binding)
        scrollToTopController?.detach()
        scrollToTopController = null
        binding.homeFeedToolbar.setOnMenuItemClickListener(null)
        binding.homeFeedToolbar.titleContainer.setOnClickListener(null)
        homeScrollListener?.let { binding.homeFeedScroll.removeOnScrollListener(it) }
        homeScrollListener = null
        binding.homeFeedScroll.adapter = null
        homeOfflineBackupBinding?.let { backup ->
            backup.offlineBackupRoot.adapter = null
        }
        offlineBackupHeaderBinding = null
        offlineBackupConcatAdapter = null
        homeOfflineBackupBinding = null
        homeOfflineBinding = null
        skeletonPulse.release()
        homeSkeletonBinding = null
        lastLayoutMetrics = null
        supportHeroCache.reset()
        lastBoundHeroTrackId = null
        lastBoundHeroBadgeRes = 0
        lastBoundHeroCoverKey = null
        sectionsBinding?.homeSupportHero?.supportHeroAmbientGlow?.clearGlow()
        sectionsBinding?.homeHeroSpotlight?.heroSpotlightPlayBtn?.icon = null
        sectionsBinding = null
        homeConcatAdapter = null
        greetingSectionAdapter = null
        supportHeroSectionAdapter = null
        heroSpotlightSectionAdapter = null
        quickAccessSectionAdapter = null
        quickPicksSectionAdapter = null
        favoriteArtistsSectionAdapter = null
        becauseYouListenSectionAdapter = null
        trendingAlbumsSectionAdapter = null
        popularArtistsSectionAdapter = null
        trendingTracksHeaderSectionAdapter = null
        trendingTracksToggleSectionAdapter = null
        hasCheckedMilestoneThisResume = false
        hasUserScrolled = false
        hasPinnedInitialTop = false
        lastDownloadStatuses = null
        trendingTouchHelper?.attachToRecyclerView(null)
        trendingTouchHelper = null
        quickAccessAdapter = null
        trendingTracksAdapter = null
        trendingAlbumsAdapter = null
        popularArtistsAdapter = null
        favoriteArtistsAdapter = null
        quickPicksAdapter = null
        becauseYouListenAdapter = null
        offlineBackupAdapter = null
        currentHeroTrack = null
        heroPlayLoadingDrawable = null
    }
}
