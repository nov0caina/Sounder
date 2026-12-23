package org.nov0caina.sounder.online.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.load
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentDiscoverBinding
import org.nov0caina.sounder.databinding.LayoutDiscoverEmptyBinding
import org.nov0caina.sounder.databinding.LayoutDiscoverHomeSectionsBinding
import org.nov0caina.sounder.databinding.LayoutDiscoverResultsSectionsBinding
import org.nov0caina.sounder.databinding.LayoutDiscoverSuggestionsBinding
import org.nov0caina.sounder.databinding.LayoutOfflineStateBinding
import org.nov0caina.sounder.home.HomeViewModel
import org.nov0caina.sounder.image.coil.ThumbnailUrlQuantizer
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.playback.ui.loadWithPairedGlow
import org.nov0caina.sounder.list.recycler.SwipeToQueueHelper
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.HomeMoodItem
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics
import org.nov0caina.sounder.ui.ScrollToTopPillController
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Song

internal fun matchesDiscoverTrack(
    track: OnlineTrack?,
    activeTrackId: String?,
    activeTitle: String?,
    activeArtist: String?,
): Boolean {
    if (track == null) return false
    if (!activeTrackId.isNullOrBlank() && activeTrackId == track.id) return true
    if (activeTitle.isNullOrBlank() || activeArtist.isNullOrBlank()) return false
    return activeTitle.equals(track.title, ignoreCase = true) &&
        (activeArtist.contains(track.artist, ignoreCase = true) ||
            track.artist.contains(activeArtist, ignoreCase = true))
}

@AndroidEntryPoint
class DiscoverFragment : ViewBindingFragment<FragmentDiscoverBinding>(), ScrollableToTop {

    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var onlineSettings: OnlineSettings

    private val discoverModel: DiscoverViewModel by viewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()

    // Home sections + ConcatAdapter
    private var homeSectionsBinding: LayoutDiscoverHomeSectionsBinding? = null
    private var recentArtistsSectionAdapter: ConcatSectionAdapter? = null
    private var discoverTrendingHeaderSectionAdapter: ConcatSectionAdapter? = null
    private var discoverTrendingToggleSectionAdapter: ConcatSectionAdapter? = null
    private var discoverHomeConcatAdapter: ConcatAdapter? = null

    // All tab sections + ConcatAdapter
    private var resultsSectionsBinding: LayoutDiscoverResultsSectionsBinding? = null
    private var topResultSectionAdapter: ConcatSectionAdapter? = null
    private var resultsRelatedArtistsSectionAdapter: ConcatSectionAdapter? = null
    private var resultsTracksHeaderSectionAdapter: ConcatSectionAdapter? = null
    private var resultsTracksToggleSectionAdapter: ConcatSectionAdapter? = null
    private var discoverResultsConcatAdapter: ConcatAdapter? = null

    // All tab adapters
    private var allTrackAdapter: OnlineTrackAdapter? = null
    private var relatedArtistsAdapter: RecentArtistsAdapter? = null
    private var categoryAllArtistsAdapter: OnlineArtistAdapter? = null

    // Artists tab ConcatAdapter parts
    private var artistsHeroAdapter: DiscoverHeroAdapter? = null
    private var artistsHeaderAdapter: DiscoverSectionHeaderAdapter? = null
    private var artistAdapter: OnlineArtistAdapter? = null
    private var artistsToggleFooterAdapter: DiscoverToggleFooterAdapter? = null
    private var artistsConcatAdapter: ConcatAdapter? = null

    // Songs tab ConcatAdapter parts
    private var topPicksHeaderAdapter: DiscoverSectionHeaderAdapter? = null
    private var topPickAdapter: OnlineTopPickAdapter? = null
    private var moreSongsHeaderAdapter: DiscoverSectionHeaderAdapter? = null
    private var compactTrackAdapter: OnlineTrackAdapter? = null
    private var songsToggleFooterAdapter: DiscoverToggleFooterAdapter? = null
    private var songsConcatAdapter: ConcatAdapter? = null

    // Home adapters
    private var recentAdapter: RecentArtistsAdapter? = null
    private var moodAdapter: HomeMoodAdapter? = null
    private var genreAdapter: GenreAdapter? = null
    private var nationalTrendingAdapter: OnlineTrackAdapter? = null
    private var discoverTrendingTouchHelper: ItemTouchHelper? = null

    private var isSuppressingTextWatcher = false
    private var lastRenderedSearchResult: OnlineSearchResult? = null
    private var lastGenreVisibility: Pair<Boolean, Boolean>? = null
    private var lastDownloadStatuses: Map<String, DownloadStatus>? = null

    private val categoryAllGridCap = 9
    private val collapsedTracksCapAll = 10
    private val songsTopPicksCap = 6

    private var allTouchHelper: ItemTouchHelper? = null
    private var songsTabTouchHelper: ItemTouchHelper? = null
    private val prefetchDisposables = mutableListOf<coil3.request.Disposable>()
    private val skeletonPulse = SkeletonPulseController()
    private var discoverLoadingView: View? = null
    private var discoverEmptyBinding: LayoutDiscoverEmptyBinding? = null
    private var discoverOfflineBinding: LayoutOfflineStateBinding? = null
    private var discoverSuggestionsBinding: LayoutDiscoverSuggestionsBinding? = null
    private var suggestionsAdapter: DiscoverSuggestionsAdapter? = null
    private var scrollToTopController: ScrollToTopPillController? = null
    private var attachedScrollTarget: View? = null
    private var searchBackPressedCallback: OnBackPressedCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater): FragmentDiscoverBinding =
        FragmentDiscoverBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDiscoverBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        searchBackPressedCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                val b = requireBinding()
                if (discoverModel.isSuggestionsOverlayOpen.value) {
                    dismissSuggestionsOverlay(b, restoreActiveQueryText = true)
                } else {
                    exitResultsToHome(b)
                }
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, searchBackPressedCallback!!)

        binding.discoverAppbar.apply {
            isLiftOnScroll = false
            setLifted(false)
        }

        binding.discoverCategoryBackBtn.setOnClickListener {
            exitResultsToHome(binding)
        }

        scrollToTopController =
            ScrollToTopPillController(binding.scrollToTopPill.root) { scrollToTop() }

        binding.discoverNormalToolbar.setNavigationOnClickListener {
            if (discoverModel.isSuggestionsOverlayOpen.value) {
                dismissSuggestionsOverlay(binding, restoreActiveQueryText = true)
            } else if (discoverModel.activeQueryState.value !is DiscoverQueryState.Idle) {
                exitResultsToHome(binding)
            } else {
                binding.discoverSearchInput.requestFocus()
            }
        }

        binding.discoverNormalToolbar.inflateMenu(R.menu.toolbar_discover)
        binding.discoverNormalToolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_settings -> {
                    hideSearchKeyboard(binding)
                    homeModel.showSettings()
                    true
                }
                R.id.action_about -> {
                    hideSearchKeyboard(binding)
                    homeModel.showAbout()
                    true
                }
                else -> false
            }
        }

        val layoutInflaterContext = LayoutInflater.from(requireContext())
        val homeSections = LayoutDiscoverHomeSectionsBinding.inflate(
            layoutInflaterContext,
        )
        homeSectionsBinding = homeSections
        val resultsSections = LayoutDiscoverResultsSectionsBinding.inflate(
            layoutInflaterContext,
        )
        resultsSectionsBinding = resultsSections
        val sharedHorizontalPool = RecyclerView.RecycledViewPool()

        // Setup Deduplicated Activity Mood Chips in Discover Home (leaves search bar clear)
        val quickMoods = DiscoverViewModel.ACTIVITY_MOODS
        moodAdapter = HomeMoodAdapter(
            moods = quickMoods,
            selectedMoodId = "all",
            onMoodSelected = { moodItem ->
                if (moodItem.id == "all") {
                    exitResultsToHome(binding)
                } else {
                    val title = getString(moodItem.nameRes)
                    clearSearchInputSilently(binding)
                    discoverModel.selectCategory(title = title, apiQuery = moodItem.query)
                    startSearchLoading()
                }
            }
        )
        homeSections.discoverMoodsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = moodAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        // Setup Filter Chips Bar
        setupFilterChips(binding)

        binding.resultsSongsPlayAllBtn.setOnClickListener {
            val tracks = discoverModel.categorizedResults.value.tracks
            if (tracks.isNotEmpty()) {
                discoverModel.playAllTracks(tracks, playbackModel, shuffle = false)
            }
        }
        binding.resultsSongsShuffleBtn.setOnClickListener {
            val tracks = discoverModel.categorizedResults.value.tracks
            if (tracks.isNotEmpty()) {
                discoverModel.playAllTracks(tracks, playbackModel, shuffle = true)
            }
        }

        // Setup Recent Artists horizontal adapter
        recentAdapter = RecentArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = true) },
        )
        homeSections.recentArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = recentAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        // Setup Related Artists horizontal adapter for All tab
        relatedArtistsAdapter = RecentArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = false) },
        )
        resultsSections.resultsRelatedArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = relatedArtistsAdapter
            setRecycledViewPool(sharedHorizontalPool)
        }

        val layoutMetrics = ResponsiveLayoutMetrics.from(resources)
        val artistSpans = layoutMetrics.adaptiveSpanCount(minItemWidthDp = 112, maxSpans = 3)

        // Setup Category/Mood 3-column grid adapter for All tab
        categoryAllArtistsAdapter = OnlineArtistAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = false) },
        ).apply {
            useGridLayout = true
        }
        resultsSections.resultsCategoryArtistsGridRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), artistSpans)
            adapter = categoryAllArtistsAdapter
            itemAnimator = null
            isNestedScrollingEnabled = false
        }
        resultsSections.resultsCategoryArtistsMoreBtn.setOnClickListener {
            setFilter(DiscoverResultFilter.ARTISTS)
        }

        // Setup Genre Adapter (leaves search bar clear)
        genreAdapter = GenreAdapter(genres = loadActiveGenres()) { genre ->
            clearSearchInputSilently(binding)
            val title = if (genre.nameRes != 0) getString(genre.nameRes) else genre.name
            discoverModel.selectCategory(title = title, apiQuery = genre.query)
            startSearchLoading()
        }
        val genreSpans = layoutMetrics.adaptiveSpanCount(minItemWidthDp = 155, maxSpans = 2)
        homeSections.genresRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), genreSpans)
            adapter = genreAdapter
            isNestedScrollingEnabled = false
        }

        val handleDownloadTrack: (OnlineTrack) -> Unit = { track ->
            org.nov0caina.sounder.online.download.DownloadActionHelper.handleTrackDownloadClick(
                context = requireContext(),
                lifecycleOwner = viewLifecycleOwner,
                downloadManager = discoverModel.downloadManager,
                track = track,
                onStateChanged = {
                    allTrackAdapter?.refreshTrackStates()
                    compactTrackAdapter?.refreshTrackStates()
                    topPickAdapter?.refreshTrackStates()
                    nationalTrendingAdapter?.refreshTrackStates()
                },
                onDeleted = { musicModel.refresh() }
            )
        }

        // --- National Trending Charts Section in Discover Home (ConcatAdapter) ---
        val trendingAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    discoverModel.playTrendingTrack(track, playbackModel)
                }
            },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            showRanking = true,
            onTrackLongClick = { track -> openSongMenu(track) },
            onTrackMenuClick = { track -> openSongMenu(track) }
        )
        nationalTrendingAdapter = trendingAdapter
        val moodsSection = ConcatSectionAdapter(homeSections.discoverMoodsRecycler, initiallyVisible = true)
        val recentSection = ConcatSectionAdapter(homeSections.recentArtistsSection, initiallyVisible = false)
            .also { recentArtistsSectionAdapter = it }
        val genresHeaderSection = ConcatSectionAdapter(homeSections.genresHeader, initiallyVisible = true)
        val genresGridSection = ConcatSectionAdapter(homeSections.genresRecycler, initiallyVisible = true)
        val trendingHeaderSection = ConcatSectionAdapter(homeSections.discoverTrendingSection, initiallyVisible = false)
            .also { discoverTrendingHeaderSectionAdapter = it }
        val trendingToggleSection = ConcatSectionAdapter(homeSections.discoverTrendingToggleContainer, initiallyVisible = false)
            .also { discoverTrendingToggleSectionAdapter = it }

        val homeConcat = ConcatAdapter(
            moodsSection,
            recentSection,
            genresHeaderSection,
            genresGridSection,
            trendingHeaderSection,
            trendingAdapter,
            trendingToggleSection,
        )
        discoverHomeConcatAdapter = homeConcat
        binding.discoverHomeScroll.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = homeConcat
            itemAnimator = null
            setHasFixedSize(false)
        }
        discoverTrendingTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { viewHolder -> viewHolder.bindingAdapter === trendingAdapter },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = trendingAdapter.currentList.getOrNull(pos)
                        if (track != null) {
                            discoverModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.discoverHomeScroll) }
        homeSections.discoverTrendingToggleBtn.setOnClickListener {
            discoverModel.toggleTrendingExpanded()
        }
        homeSections.discoverTrendingToggleContainer.setOnClickListener {
            discoverModel.toggleTrendingExpanded()
        }

        // --- TAB 1 (ALL): Ranked Tracks List (ConcatAdapter) ---
        val rankedAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    discoverModel.playTrack(track, playbackModel)
                }
            },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            showRanking = true,
            onTrackLongClick = { track -> openSongMenu(track) },
            onTrackMenuClick = { track -> openSongMenu(track) }
        )
        allTrackAdapter = rankedAdapter
        val topResultSection = ConcatSectionAdapter(resultsSections.topResultCard.root, initiallyVisible = false)
            .also { topResultSectionAdapter = it }
        val relatedArtistsSection = ConcatSectionAdapter(resultsSections.resultsRelatedArtistsSection, initiallyVisible = false)
            .also { resultsRelatedArtistsSectionAdapter = it }
        val resultsTracksHeaderSection = ConcatSectionAdapter(resultsSections.resultsTracksSection, initiallyVisible = false)
            .also { resultsTracksHeaderSectionAdapter = it }
        val resultsTracksToggleSection = ConcatSectionAdapter(resultsSections.resultsTracksToggleBtn, initiallyVisible = false)
            .also { resultsTracksToggleSectionAdapter = it }

        val resultsConcat = ConcatAdapter(
            topResultSection,
            relatedArtistsSection,
            resultsTracksHeaderSection,
            rankedAdapter,
            resultsTracksToggleSection,
        )
        discoverResultsConcatAdapter = resultsConcat
        binding.discoverResultsScroll.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = resultsConcat
            itemAnimator = null
            setItemViewCacheSize(8)
            setHasFixedSize(false)
        }

        allTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { viewHolder -> viewHolder.bindingAdapter === rankedAdapter },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = rankedAdapter.currentList.getOrNull(pos)
                        if (track != null) {
                            discoverModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.discoverResultsScroll) }

        resultsSections.resultsTracksToggleBtn.setOnClickListener {
            discoverModel.toggleAllTracksExpanded()
            updateAllTracksSlice(binding, discoverModel.categorizedResults.value.tracks)
        }

        // --- TAB 2 (ARTISTS): True Recycling GridLayoutManager(3) + ConcatAdapter ---
        artistsHeroAdapter = DiscoverHeroAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onPlayClick = { topArtist ->
                val tracks = discoverModel.categorizedResults.value.tracks
                val matchingTrack = tracks.firstOrNull { it.artist.contains(topArtist.name, ignoreCase = true) }
                    ?: tracks.firstOrNull()
                if (matchingTrack != null) {
                    discoverModel.playTrack(matchingTrack, playbackModel)
                } else {
                    onArtistSelected(topArtist)
                }
            },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = false) },
        )
        artistsHeaderAdapter = DiscoverSectionHeaderAdapter(R.string.header_artists)
        artistAdapter = OnlineArtistAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = false) },
        ).apply {
            useGridLayout = true
        }
        artistsToggleFooterAdapter = DiscoverToggleFooterAdapter {
            discoverModel.toggleArtistsExpanded()
            updateArtistsTabSlice(discoverModel.categorizedResults.value)
        }
        artistsConcatAdapter = ConcatAdapter(
            artistsHeroAdapter!!,
            artistsHeaderAdapter!!,
            artistAdapter!!,
            artistsToggleFooterAdapter!!,
        )
        val artistSpans2 = artistSpans
        binding.discoverArtistsTabRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), artistSpans2).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        val heroCount = artistsHeroAdapter?.itemCount ?: 0
                        val headerCount = artistsHeaderAdapter?.itemCount ?: 0
                        val gridCount = artistAdapter?.itemCount ?: 0
                        val gridStart = heroCount + headerCount
                        return if (position in gridStart until (gridStart + gridCount)) 1 else artistSpans2
                    }
                }
            }
            adapter = artistsConcatAdapter
            itemAnimator = null
            setItemViewCacheSize(8)
        }

        // --- TAB 3 (SONGS): True Recycling Hybrid GridLayoutManager(2) + ConcatAdapter ---
        topPicksHeaderAdapter = DiscoverSectionHeaderAdapter(R.string.header_top_picks)
        topPickAdapter = OnlineTopPickAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    discoverModel.playTrack(track, playbackModel)
                }
            },
            onDownloadClick = handleDownloadTrack,
            onMenuClick = { track -> openSongMenu(track) },
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
        )
        moreSongsHeaderAdapter = DiscoverSectionHeaderAdapter(R.string.header_more_songs)
        compactTrackAdapter = OnlineTrackAdapter(
            onPlayClick = { track ->
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    discoverModel.playTrack(track, playbackModel)
                }
            },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            isCurrentlyPlaying = { track -> isTrackPlaying(track) },
            showRanking = false,
            onTrackLongClick = { track -> openSongMenu(track) },
            onTrackMenuClick = { track -> openSongMenu(track) }
        ).apply {
            compactMode = true
        }
        songsToggleFooterAdapter = DiscoverToggleFooterAdapter {
            discoverModel.toggleSongsExpanded()
            updateSongsTabMoreSlice(discoverModel.categorizedResults.value.tracks)
        }
        songsConcatAdapter = ConcatAdapter(
            topPicksHeaderAdapter!!,
            topPickAdapter!!,
            moreSongsHeaderAdapter!!,
            compactTrackAdapter!!,
            songsToggleFooterAdapter!!,
        )
        val songSpans = layoutMetrics.adaptiveSpanCount(minItemWidthDp = 155, maxSpans = 2)
        binding.discoverSongsTabRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), songSpans).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        val headerCount = topPicksHeaderAdapter?.itemCount ?: 0
                        val topPickCount = topPickAdapter?.itemCount ?: 0
                        return if (position in headerCount until (headerCount + topPickCount)) 1 else songSpans
                    }
                }
            }
            adapter = songsConcatAdapter
            itemAnimator = null
            setItemViewCacheSize(8)
        }

        songsTabTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { viewHolder -> viewHolder is OnlineTrackAdapter.ViewHolder },
                onEnqueue = { viewHolder ->
                    val globalPos = viewHolder.bindingAdapterPosition
                    if (globalPos != RecyclerView.NO_POSITION) {
                        val offset = (topPicksHeaderAdapter?.itemCount ?: 0) +
                            (topPickAdapter?.itemCount ?: 0) +
                            (moreSongsHeaderAdapter?.itemCount ?: 0)
                        val track = compactTrackAdapter?.currentList?.getOrNull(globalPos - offset)
                        if (track != null) {
                            discoverModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.discoverSongsTabRecycler) }

        // Pull-to-Refresh wiring
        val ctx = requireContext()
        val refreshPrimary = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val refreshBg = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerHigh).defaultColor

        binding.discoverHomeSwipeRefresh.apply {
            setColorSchemeColors(refreshPrimary)
            setProgressBackgroundColorSchemeColor(refreshBg)
            setOnRefreshListener {
                discoverModel.loadNationalTrends(forceRefresh = true)
            }
        }
        collect(discoverModel.isRefreshingTrends) { refreshing ->
            this.binding?.discoverHomeSwipeRefresh?.isRefreshing = refreshing
        }

        binding.discoverResultsSwipeRefresh.apply {
            setColorSchemeColors(refreshPrimary)
            setProgressBackgroundColorSchemeColor(refreshBg)
            setOnChildScrollUpCallback { _, _ ->
                when (discoverModel.presentationState.value.activeFilter) {
                    DiscoverResultFilter.ALL -> binding.discoverResultsScroll.canScrollVertically(-1)
                    DiscoverResultFilter.ARTISTS -> binding.discoverArtistsTabRecycler.canScrollVertically(-1)
                    DiscoverResultFilter.SONGS -> binding.discoverSongsTabRecycler.canScrollVertically(-1)
                }
            }
            setOnRefreshListener {
                if (discoverModel.activeQueryState.value !is DiscoverQueryState.Idle) {
                    discoverModel.refreshActiveQuery()
                } else {
                    isRefreshing = false
                }
            }
        }

        // Search input handling
        binding.discoverSearchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && !isSuppressingTextWatcher) {
                discoverModel.openSuggestions(binding.discoverSearchInput.text?.toString().orEmpty())
            }
        }

        binding.discoverSearchInput.setOnClickListener {
            if (!discoverModel.isSuggestionsOverlayOpen.value) {
                discoverModel.openSuggestions(binding.discoverSearchInput.text?.toString().orEmpty())
            }
        }

        binding.discoverSearchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val query = binding.discoverSearchInput.text?.toString()?.trim().orEmpty()
                if (query.isNotEmpty()) {
                    submitSuggestedQuery(binding, query)
                } else {
                    dismissSuggestionsOverlay(binding, restoreActiveQueryText = false)
                }
                true
            } else {
                false
            }
        }

        binding.discoverSearchInput.addTextChangedListener { text ->
            binding.discoverSearchClearBtn.isVisible = !text.isNullOrEmpty()
            if (isSuppressingTextWatcher) return@addTextChangedListener
            val rawText = text?.toString().orEmpty()
            discoverModel.onSearchDraftChanged(rawText)
            val hasText = rawText.isNotBlank()
            if (!hasText && discoverModel.activeQueryState.value is DiscoverQueryState.Search) {
                lastRenderedSearchResult = null
                clearResultAdapters()
                binding.resultsFilterChipsBar.isVisible = false
                binding.resultsSongsActionBar.isVisible = false
                discoverModel.clearSearch()
                updateFilterButtons(binding)
                updateSearchDisplayState()
            }
        }

        binding.discoverSearchClearBtn.setOnClickListener {
            binding.discoverSearchInput.text?.clear()
            binding.discoverSearchInput.requestFocus()
            discoverModel.openSuggestions("")
            val imm =
                context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                    as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(
                binding.discoverSearchInput,
                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT,
            )
        }

        hydrateInitialStateIfCached(binding)
        binding.discoverSearchClearBtn.isVisible = !binding.discoverSearchInput.text.isNullOrEmpty()

        collect(discoverModel.isSuggestionsOverlayOpen) {
            updateBackCallbackState()
        }

        collect(discoverModel.isSuggestionsVisible) { visible ->
            val b = this.binding ?: return@collect
            if (visible) {
                val overlay = ensureSuggestionsOverlay(b)
                overlay.root.isVisible = true
                suggestionsAdapter?.submitList(discoverModel.suggestionItems.value)
            } else {
                discoverSuggestionsBinding?.root?.isVisible = false
            }
            updateBackCallbackState()
            syncScrollToTopTarget(b)
        }

        collect(discoverModel.suggestionItems) { items ->
            val b = this.binding ?: return@collect
            if (discoverModel.isSuggestionsVisible.value) {
                val overlay = ensureSuggestionsOverlay(b)
                overlay.root.isVisible = true
                suggestionsAdapter?.submitList(items)
            } else if (discoverSuggestionsBinding != null) {
                suggestionsAdapter?.submitList(items)
            }
        }

        collect(discoverModel.activeQueryState) { queryState ->
            val b = this.binding ?: return@collect
            updateBackCallbackState()
            if (queryState is DiscoverQueryState.Category) {
                b.discoverCategoryHeader.isVisible = true
                b.discoverCategoryTitle.text = queryState.title
                val matchingQuickMood = quickMoods.find {
                    it.id != "all" && it.query.equals(queryState.apiQuery, ignoreCase = true)
                }
                moodAdapter?.setSelectedMood(matchingQuickMood?.id ?: "all")
            } else {
                b.discoverCategoryHeader.isVisible = false
                moodAdapter?.setSelectedMood("all")
            }
            updateLiftOnScrollTarget(b)
        }

        // Collect Recent Artists
        collect(discoverModel.recentArtists) { recents ->
            recentAdapter?.submitList(recents)
            recentArtistsSectionAdapter?.setVisible(recents.isNotEmpty())
        }

        // Collect atomic search/category results + loading state for single-shot reveal
        collect(discoverModel.resultsUiState) { uiState ->
            val b = this.binding ?: return@collect
            renderResultsUiState(b, uiState)
        }

        // Collect National Trending Charts for Discover Home
        collect(discoverModel.nationalTrendingTracks) { tracks ->
            updateDiscoverTrendingCharts(tracks, discoverModel.isTrendingExpanded.value)
        }
        collect(discoverModel.isTrendingExpanded) { isExpanded ->
            updateDiscoverTrendingCharts(discoverModel.nationalTrendingTracks.value, isExpanded)
        }

        collect(discoverModel.loadingTrackId) {
            refreshTrackLoadingStates()
        }

        collect(playbackModel.isBuffering) {
            refreshTrackLoadingStates()
        }

        collect(playbackModel.song) {
            refreshTrackLoadingStates()
        }

        collect(playbackModel.isPlaying) {
            refreshTrackLoadingStates()
        }

        collect(discoverModel.downloadStatuses) { statusMap ->
            if (statusMap != lastDownloadStatuses) {
                lastDownloadStatuses = statusMap
                allTrackAdapter?.refreshTrackStates()
                compactTrackAdapter?.refreshTrackStates()
                topPickAdapter?.refreshTrackStates()
                nationalTrendingAdapter?.refreshTrackStates()
            }
        }

        collect(musicModel.indexingState) { state ->
            if (state !is IndexingState.Completed && state != null) return@collect
            allTrackAdapter?.refreshTrackStates()
            compactTrackAdapter?.refreshTrackStates()
            topPickAdapter?.refreshTrackStates()
            nationalTrendingAdapter?.refreshTrackStates()
        }
    }

    private fun renderResultsUiState(b: FragmentDiscoverBinding, uiState: DiscoverResultsUiState) {
        val isPullRefreshing = b.discoverResultsSwipeRefresh.isRefreshing
        when (uiState.decideRenderMode(isPullRefreshing = isPullRefreshing)) {
            DiscoverRenderMode.SHOW_HOME -> {
                lastRenderedSearchResult = null
                b.discoverResultsSwipeRefresh.isRefreshing = false
                updateSearchDisplayState()
            }
            DiscoverRenderMode.KEEP_EXISTING_UNDER_REFRESH -> {
                // Keep previously rendered results visible beneath the pull-to-refresh spinner
                // until both fresh canonical search and fresh 70/30 overlay resolve atomically.
                syncScrollToTopTarget(b)
            }
            DiscoverRenderMode.SHOW_SKELETON -> {
                b.discoverHomeSwipeRefresh.isVisible = false
                b.discoverResultsSwipeRefresh.isVisible = false
                b.resultsFilterChipsBar.isVisible = false
                b.resultsSongsActionBar.isVisible = false
                hideEmptyAndOfflineState()
                showSkeleton(b)
                syncScrollToTopTarget(b)
            }
            DiscoverRenderMode.SHOW_EMPTY_OR_OFFLINE -> {
                lastRenderedSearchResult = null
                b.discoverResultsSwipeRefresh.isRefreshing = false
                clearResultAdapters()
                b.resultsFilterChipsBar.isVisible = false
                b.resultsSongsActionBar.isVisible = false
                b.discoverHomeSwipeRefresh.isVisible = false
                hideSkeleton()
                b.discoverResultsSwipeRefresh.isVisible = false
                showEmptyOrOfflineState(b)
                updateLiftOnScrollTarget(b)
            }
            DiscoverRenderMode.SHOW_RESULTS -> {
                val result = uiState.result
                b.discoverResultsSwipeRefresh.isRefreshing = false
                if (result === lastRenderedSearchResult && b.discoverResultsSwipeRefresh.isVisible) {
                    syncScrollToTopTarget(b)
                    return
                }
                lastRenderedSearchResult = result

                // Reattach All tab adapters if detached cleanly
                if (b.discoverResultsScroll.adapter == null) {
                    b.discoverResultsScroll.adapter = discoverResultsConcatAdapter
                }
                if (resultsSectionsBinding?.resultsRelatedArtistsRecycler?.adapter == null) {
                    resultsSectionsBinding?.resultsRelatedArtistsRecycler?.adapter = relatedArtistsAdapter
                }
                if (resultsSectionsBinding?.resultsCategoryArtistsGridRecycler?.adapter == null) {
                    resultsSectionsBinding?.resultsCategoryArtistsGridRecycler?.adapter = categoryAllArtistsAdapter
                }

                // Pre-populate ALL 3 tabs immediately in the same pass for 0ms chip switching
                populateAllTabs(b, result)
                applyTabVisibility(b, result)
                prefetchUpcomingArtwork(result)

                val alreadyRevealed = discoverModel.presentationState.value.hasRevealedResultsForActiveQuery
                val shouldResetScroll = !isPullRefreshing && !alreadyRevealed
                val wasSkeletonVisible = discoverLoadingView?.isVisible == true
                discoverModel.markResultsRevealed()
                b.discoverHomeSwipeRefresh.isVisible = false
                hideEmptyAndOfflineState()
                b.resultsFilterChipsBar.isVisible = true
                b.discoverResultsSwipeRefresh.animate().cancel()
                if (wasSkeletonVisible && !isPullRefreshing) {
                    b.discoverResultsSwipeRefresh.alpha = 0f
                } else {
                    b.discoverResultsSwipeRefresh.alpha = 1f
                }
                b.discoverResultsSwipeRefresh.isVisible = true

                if (shouldResetScroll) {
                    b.discoverResultsScroll.scrollToPosition(0)
                    b.discoverArtistsTabRecycler.scrollToPosition(0)
                    b.discoverSongsTabRecycler.scrollToPosition(0)
                }

                b.discoverResultsTabsContainer.post {
                    val currentBinding = this.binding ?: return@post
                    val latestState = discoverModel.resultsUiState.value
                    val queryActive = latestState.queryState !is DiscoverQueryState.Idle
                    if (queryActive && !latestState.isSearching) {
                        hideSkeleton()
                        hideEmptyAndOfflineState()
                        currentBinding.discoverHomeSwipeRefresh.isVisible = false
                        currentBinding.resultsFilterChipsBar.isVisible = true
                        currentBinding.discoverResultsSwipeRefresh.isVisible = true
                        currentBinding.discoverResultsSwipeRefresh.isRefreshing = false
                        if (wasSkeletonVisible && !isPullRefreshing) {
                            currentBinding.discoverResultsSwipeRefresh.animate()
                                .alpha(1f)
                                .setDuration(150L)
                                .setInterpolator(AccelerateDecelerateInterpolator())
                                .start()
                        } else {
                            currentBinding.discoverResultsSwipeRefresh.alpha = 1f
                        }
                        searchBackPressedCallback?.isEnabled = true
                        updateLiftOnScrollTarget(currentBinding)
                        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                        imm?.hideSoftInputFromWindow(currentBinding.discoverSearchInput.windowToken, 0)
                        currentBinding.discoverSearchInput.clearFocus()
                    }
                }
            }
        }
    }

    private fun hydrateInitialStateIfCached(binding: FragmentDiscoverBinding) {
        val queryState = discoverModel.activeQueryState.value
        val presentation = discoverModel.presentationState.value
        searchBackPressedCallback?.isEnabled = queryState !is DiscoverQueryState.Idle

        if (queryState is DiscoverQueryState.Search) {
            if (binding.discoverSearchInput.text?.toString() != queryState.query) {
                isSuppressingTextWatcher = true
                binding.discoverSearchInput.setText(queryState.query)
                isSuppressingTextWatcher = false
            }
        } else if (queryState is DiscoverQueryState.Category) {
            binding.discoverCategoryHeader.isVisible = true
            binding.discoverCategoryTitle.text = queryState.title
            val matchingQuickMood = DiscoverViewModel.ACTIVITY_MOODS.find {
                it.id != "all" && it.query.equals(queryState.apiQuery, ignoreCase = true)
            }
            moodAdapter?.setSelectedMood(matchingQuickMood?.id ?: "all")
        }

        // Pre-populate Discover home sections when returning to Idle or ready
        val cachedRecents = discoverModel.recentArtists.value
        recentAdapter?.submitList(cachedRecents)
        recentArtistsSectionAdapter?.setVisible(cachedRecents.isNotEmpty())
        val cachedTrends = discoverModel.nationalTrendingTracks.value
        if (cachedTrends.isNotEmpty()) {
            updateDiscoverTrendingCharts(cachedTrends, discoverModel.isTrendingExpanded.value)
        }

        if (queryState !is DiscoverQueryState.Idle) {
            val result = discoverModel.categorizedResults.value
            val hasResults = result.artists.isNotEmpty() || result.tracks.isNotEmpty()
            if (hasResults && !discoverModel.isSearching.value) {
                lastRenderedSearchResult = result
                discoverModel.markResultsRevealed()
                val savedArtistsState = discoverModel.artistsRecyclerState
                val savedSongsState = discoverModel.songsRecyclerState
                discoverModel.artistsRecyclerState = null
                discoverModel.songsRecyclerState = null

                populateAllTabs(
                    binding = binding,
                    result = result,
                    onArtistsCommitted = {
                        if (savedArtistsState != null) {
                            this@DiscoverFragment.binding
                                ?.discoverArtistsTabRecycler
                                ?.layoutManager
                                ?.onRestoreInstanceState(savedArtistsState)
                        }
                    },
                    onSongsCommitted = {
                        if (savedSongsState != null) {
                            this@DiscoverFragment.binding
                                ?.discoverSongsTabRecycler
                                ?.layoutManager
                                ?.onRestoreInstanceState(savedSongsState)
                        }
                    },
                )
                updateFilterButtons(binding)
                applyTabVisibility(binding, result)
                binding.discoverHomeSwipeRefresh.isVisible = false
                hideSkeleton()
                hideEmptyAndOfflineState()
                binding.resultsFilterChipsBar.isVisible = true
                binding.discoverResultsSwipeRefresh.isVisible = true
                binding.discoverResultsSwipeRefresh.isRefreshing = discoverModel.isSearching.value

                val savedAllScrollY = presentation.allResultsScrollY
                if (savedAllScrollY > 0) {
                    binding.discoverResultsScroll.post {
                        val rv = this@DiscoverFragment.binding?.discoverResultsScroll ?: return@post
                        val delta = savedAllScrollY - rv.computeVerticalScrollOffset()
                        if (delta > 0) rv.scrollBy(0, delta)
                    }
                }
            } else {
                updateSearchDisplayState()
            }
        } else {
            updateFilterButtons(binding)
            updateSearchDisplayState()
            val savedHomeScrollY = presentation.homeScrollY
            if (savedHomeScrollY > 0) {
                binding.discoverHomeScroll.post {
                    val rv = this@DiscoverFragment.binding?.discoverHomeScroll ?: return@post
                    val delta = savedHomeScrollY - rv.computeVerticalScrollOffset()
                    if (delta > 0) rv.scrollBy(0, delta)
                }
            }
        }
        updateLiftOnScrollTarget(binding)
    }

    private fun updateLiftOnScrollTarget(binding: FragmentDiscoverBinding) {
        syncScrollToTopTarget(binding)
    }

    private fun syncScrollToTopTarget(binding: FragmentDiscoverBinding) {
        val controller = scrollToTopController ?: return
        val targetView: View =
            if (discoverModel.activeQueryState.value is DiscoverQueryState.Idle) {
                binding.discoverHomeScroll
            } else {
                when (discoverModel.presentationState.value.activeFilter) {
                    DiscoverResultFilter.ALL -> binding.discoverResultsScroll
                    DiscoverResultFilter.ARTISTS -> binding.discoverArtistsTabRecycler
                    DiscoverResultFilter.SONGS -> binding.discoverSongsTabRecycler
                }
            }
        if (targetView !== attachedScrollTarget) {
            attachedScrollTarget = targetView
            controller.attachScrollTarget(targetView)
        }
        val suppressed =
            discoverLoadingView?.isVisible == true ||
                discoverEmptyBinding?.root?.isVisible == true ||
                discoverOfflineBinding?.root?.isVisible == true ||
                discoverSuggestionsBinding?.root?.isVisible == true
        controller.setSuppressed(suppressed)
    }

    override fun scrollToTop() {
        val b = binding ?: return
        if (discoverModel.isSuggestionsOverlayOpen.value) {
            dismissSuggestionsOverlay(b, restoreActiveQueryText = true)
            return
        }
        scrollToTopController?.reset()
        if (discoverModel.activeQueryState.value is DiscoverQueryState.Idle) {
            SmartScrollToTop.scrollRecyclerToTop(b.discoverHomeScroll, b.discoverAppbar)
            return
        }
        when (discoverModel.presentationState.value.activeFilter) {
            DiscoverResultFilter.ALL ->
                SmartScrollToTop.scrollRecyclerToTop(b.discoverResultsScroll, b.discoverAppbar)
            DiscoverResultFilter.ARTISTS ->
                SmartScrollToTop.scrollRecyclerToTop(b.discoverArtistsTabRecycler, b.discoverAppbar)
            DiscoverResultFilter.SONGS ->
                SmartScrollToTop.scrollRecyclerToTop(b.discoverSongsTabRecycler, b.discoverAppbar)
        }
    }

    private fun openSongMenu(track: OnlineTrack) {
        val onlineSong = OnlineSong(track, Uri.parse("https://music.youtube.com/watch?v=${track.id}"))
        listModel.openMenu(R.menu.song, onlineSong, PlaySong.ByItself)
    }

    private fun openArtistMenu(artist: OnlineArtistSummary, showRemoveRecent: Boolean) {
        findNavController().navigateSafe(
            InnerDirections.actionGlobalOnlineArtistMenu(
                OnlineArtistMenuArgs(
                    artistId = artist.id,
                    name = artist.name,
                    avatarUrl = artist.avatarUrl,
                    subtitle = artist.subtitle,
                    hideGoToArtist = false,
                    showRemoveRecent = showRemoveRecent,
                )
            )
        )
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

    private fun isTrackMatching(track: OnlineTrack?, song: Song?): Boolean {
        if (track == null || song == null) return false
        val activeTrackId = (song as? OnlineSong)?.onlineTrack?.id
        if (!activeTrackId.isNullOrBlank() && activeTrackId == track.id) return true
        val ctx = context ?: return false
        return matchesDiscoverTrack(
            track = track,
            activeTrackId = activeTrackId,
            activeTitle = song.name.resolve(ctx),
            activeArtist = song.artists.resolveNames(ctx),
        )
    }

    private fun isTrackPlaying(track: OnlineTrack?): Boolean {
        if (track == null || !playbackModel.isPlaying.value) return false
        return isTrackMatching(track, playbackModel.song.value)
    }

    private fun isCurrentTrack(track: OnlineTrack?): Boolean {
        if (track == null) return false
        return isTrackMatching(track, playbackModel.song.value)
    }

    private fun isTrackLoading(trackId: String): Boolean {
        if (discoverModel.loadingTrackId.value == trackId) return true
        val activeTrackId = (playbackModel.song.value as? OnlineSong)?.onlineTrack?.id
        return playbackModel.isBuffering.value && activeTrackId == trackId
    }

    private fun refreshTrackLoadingStates() {
        allTrackAdapter?.refreshTrackStates()
        compactTrackAdapter?.refreshTrackStates()
        topPickAdapter?.refreshTrackStates()
        nationalTrendingAdapter?.refreshTrackStates()
        suggestionsAdapter?.refreshTrackStates()
    }

    private fun clearSearchInputSilently(b: FragmentDiscoverBinding) {
        isSuppressingTextWatcher = true
        b.discoverSearchInput.text?.clear()
        isSuppressingTextWatcher = false
        b.discoverSearchInput.clearFocus()
    }

    private fun clearResultAdapters() {
        relatedArtistsAdapter?.submitList(emptyList())
        categoryAllArtistsAdapter?.submitList(emptyList())
        resultsSectionsBinding?.resultsCategoryArtistsMoreBtn?.isVisible = false
        allTrackAdapter?.submitList(emptyList())
        artistsHeroAdapter?.artist = null
        artistsHeaderAdapter?.visible = false
        artistAdapter?.submitList(emptyList())
        artistsToggleFooterAdapter?.textRes = null
        topPicksHeaderAdapter?.visible = false
        topPickAdapter?.submitList(emptyList())
        moreSongsHeaderAdapter?.visible = false
        compactTrackAdapter?.submitList(emptyList())
        songsToggleFooterAdapter?.textRes = null
    }

    internal fun hasActiveSearchOrCategory(): Boolean =
        discoverModel.activeQueryState.value !is DiscoverQueryState.Idle

    internal fun isActiveResultsAtTop(): Boolean {
        val b = binding ?: return true
        if (
            discoverLoadingView?.isVisible == true ||
                discoverEmptyBinding?.root?.isVisible == true ||
                discoverOfflineBinding?.root?.isVisible == true
        ) {
            return true
        }
        val activeRecycler =
            when (discoverModel.presentationState.value.activeFilter) {
                DiscoverResultFilter.ALL -> b.discoverResultsScroll
                DiscoverResultFilter.ARTISTS -> b.discoverArtistsTabRecycler
                DiscoverResultFilter.SONGS -> b.discoverSongsTabRecycler
            }
        return !activeRecycler.canScrollVertically(-1)
    }

    internal fun clearSearchIfActive(): Boolean {
        val b = binding ?: return false
        if (discoverModel.isSuggestionsOverlayOpen.value) {
            dismissSuggestionsOverlay(b, restoreActiveQueryText = true)
            return true
        }
        if (discoverModel.activeQueryState.value is DiscoverQueryState.Idle) return false
        exitResultsToHome(b)
        return true
    }

    private fun updateBackCallbackState() {
        searchBackPressedCallback?.isEnabled =
            discoverModel.isSuggestionsOverlayOpen.value ||
                discoverModel.activeQueryState.value !is DiscoverQueryState.Idle
    }

    private fun ensureSuggestionsOverlay(b: FragmentDiscoverBinding): LayoutDiscoverSuggestionsBinding {
        discoverSuggestionsBinding?.let { return it }
        val inflated = LayoutDiscoverSuggestionsBinding.bind(b.discoverSuggestionsStub.inflate())
        val adapter = DiscoverSuggestionsAdapter(
            onQueryClick = { query ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                submitSuggestedQuery(currentBinding, query)
            },
            onFillQueryClick = { query ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                fillSearchInputWithQuery(currentBinding, query)
            },
            onRemoveRecentClick = { query ->
                discoverModel.removeRecentSearch(query)
            },
            onClearRecentClick = {
                discoverModel.clearRecentSearches()
            },
            onArtistClick = { artist ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                dismissSuggestionsOverlay(currentBinding, restoreActiveQueryText = true)
                onArtistSelected(artist)
            },
            onSongClick = { track ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                hideSearchKeyboard(currentBinding)
                if (isCurrentTrack(track)) {
                    playbackModel.togglePlaying()
                } else {
                    discoverModel.playSuggestedTrack(track, playbackModel)
                }
            },
            onAlbumClick = { album ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                dismissSuggestionsOverlay(currentBinding, restoreActiveQueryText = true)
                onAlbumSelected(album)
            },
            isTrackLoading = { trackId -> isTrackLoading(trackId) },
            isTrackPlaying = { track -> isTrackPlaying(track) },
            onArtistLongClick = { artist ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                hideSearchKeyboard(currentBinding)
                openArtistMenu(artist, showRemoveRecent = false)
            },
            onSongLongClick = { track ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                hideSearchKeyboard(currentBinding)
                openSongMenu(track)
            },
            onAlbumLongClick = { album ->
                val currentBinding = this.binding ?: return@DiscoverSuggestionsAdapter
                hideSearchKeyboard(currentBinding)
                openAlbumMenu(album)
            },
        )
        suggestionsAdapter = adapter
        inflated.discoverSuggestionsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            this.adapter = adapter
            itemAnimator = null
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        val currentBinding = this@DiscoverFragment.binding ?: return
                        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                            as? android.view.inputmethod.InputMethodManager
                        imm?.hideSoftInputFromWindow(currentBinding.discoverSearchInput.windowToken, 0)
                    }
                }
            })
        }
        discoverSuggestionsBinding = inflated
        return inflated
    }

    private fun submitSuggestedQuery(b: FragmentDiscoverBinding, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        isSuppressingTextWatcher = true
        if (b.discoverSearchInput.text?.toString() != trimmed) {
            b.discoverSearchInput.setText(trimmed)
            b.discoverSearchInput.setSelection(trimmed.length)
        }
        b.discoverSearchClearBtn.isVisible = true
        isSuppressingTextWatcher = false
        hideSearchKeyboard(b)
        discoverSuggestionsBinding?.root?.isVisible = false
        discoverModel.search(trimmed)
        startSearchLoading()
    }

    private fun fillSearchInputWithQuery(b: FragmentDiscoverBinding, query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        isSuppressingTextWatcher = true
        b.discoverSearchInput.setText(trimmed)
        b.discoverSearchInput.setSelection(trimmed.length)
        b.discoverSearchClearBtn.isVisible = true
        isSuppressingTextWatcher = false
        b.discoverSearchInput.requestFocus()
        discoverModel.onSearchDraftChanged(trimmed)
        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.showSoftInput(
            b.discoverSearchInput,
            android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT,
        )
    }

    private fun dismissSuggestionsOverlay(
        b: FragmentDiscoverBinding,
        restoreActiveQueryText: Boolean,
    ) {
        discoverModel.dismissSuggestions()
        discoverSuggestionsBinding?.root?.isVisible = false
        hideSearchKeyboard(b)
        if (restoreActiveQueryText) {
            when (val active = discoverModel.activeQueryState.value) {
                is DiscoverQueryState.Search -> {
                    if (b.discoverSearchInput.text?.toString() != active.query) {
                        isSuppressingTextWatcher = true
                        b.discoverSearchInput.setText(active.query)
                        b.discoverSearchInput.setSelection(active.query.length)
                        b.discoverSearchClearBtn.isVisible = active.query.isNotEmpty()
                        isSuppressingTextWatcher = false
                    }
                }
                is DiscoverQueryState.Category -> {
                    if (!b.discoverSearchInput.text.isNullOrEmpty()) {
                        isSuppressingTextWatcher = true
                        b.discoverSearchInput.text?.clear()
                        b.discoverSearchClearBtn.isVisible = false
                        isSuppressingTextWatcher = false
                    }
                }
                DiscoverQueryState.Idle -> Unit
            }
        }
        updateBackCallbackState()
        syncScrollToTopTarget(b)
    }

    private fun onAlbumSelected(album: OnlineAlbumSummary) {
        findNavController().navigateSafe(
            DiscoverFragmentDirections.showOnlineAlbum(
                albumId = album.id,
                albumTitle = album.title,
                artistName = album.artistName.orEmpty(),
                artistId = album.artistId.orEmpty(),
            )
        )
    }

    private fun hideSearchKeyboard(b: FragmentDiscoverBinding) {
        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(b.discoverSearchInput.windowToken, 0)
        b.discoverSearchInput.clearFocus()
    }

    private fun exitResultsToHome(b: FragmentDiscoverBinding) {
        discoverModel.dismissSuggestions()
        discoverSuggestionsBinding?.root?.isVisible = false
        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(b.discoverSearchInput.windowToken, 0)
        lastRenderedSearchResult = null
        moodAdapter?.setSelectedMood("all")
        clearResultAdapters()
        topResultSectionAdapter?.setVisible(false)
        resultsRelatedArtistsSectionAdapter?.setVisible(false)
        resultsTracksHeaderSectionAdapter?.setVisible(false)
        resultsTracksToggleSectionAdapter?.setVisible(false)
        b.resultsFilterChipsBar.isVisible = false
        b.resultsSongsActionBar.isVisible = false
        b.discoverCategoryHeader.isVisible = false
        clearSearchInputSilently(b)
        discoverModel.clearSearch()
        scrollToTopController?.reset()
        updateFilterButtons(b)
        b.discoverResultsSwipeRefresh.isRefreshing = false
        b.discoverHomeSwipeRefresh.isRefreshing = discoverModel.isRefreshingTrends.value
        hideSkeleton()
        b.discoverResultsSwipeRefresh.isVisible = false
        hideEmptyAndOfflineState()
        b.discoverHomeSwipeRefresh.isVisible = true
        searchBackPressedCallback?.isEnabled = false
        updateLiftOnScrollTarget(b)
        val savedHomeY = discoverModel.presentationState.value.homeScrollY
        if (savedHomeY > 0) {
            b.discoverHomeScroll.post {
                val rv = this@DiscoverFragment.binding?.discoverHomeScroll ?: return@post
                val delta = savedHomeY - rv.computeVerticalScrollOffset()
                if (delta > 0) rv.scrollBy(0, delta)
            }
        }
    }

    private fun startSearchLoading() {
        val b = binding ?: return
        lastRenderedSearchResult = null
        scrollToTopController?.reset()
        updateFilterButtons(b)
        searchBackPressedCallback?.isEnabled = true

        clearResultAdapters()
        topResultSectionAdapter?.setVisible(false)
        resultsRelatedArtistsSectionAdapter?.setVisible(false)
        resultsTracksHeaderSectionAdapter?.setVisible(false)
        resultsTracksToggleSectionAdapter?.setVisible(false)
        b.resultsFilterChipsBar.isVisible = false
        b.resultsSongsActionBar.isVisible = false

        b.discoverHomeSwipeRefresh.isVisible = false
        b.discoverResultsSwipeRefresh.isVisible = false
        b.resultsFilterChipsBar.isVisible = false
        b.resultsSongsActionBar.isVisible = false
        b.discoverResultsSwipeRefresh.isRefreshing = false
        hideEmptyAndOfflineState()
        showSkeleton(b)
        b.discoverResultsScroll.scrollToPosition(0)
        updateLiftOnScrollTarget(b)
    }

    private fun setupFilterChips(binding: FragmentDiscoverBinding) {
        binding.filterChipAll.setOnClickListener { setFilter(DiscoverResultFilter.ALL) }
        binding.filterChipArtists.setOnClickListener { setFilter(DiscoverResultFilter.ARTISTS) }
        binding.filterChipSongs.setOnClickListener { setFilter(DiscoverResultFilter.SONGS) }
        updateFilterButtons(binding)
    }

    private fun setFilter(filter: DiscoverResultFilter) {
        if (discoverModel.presentationState.value.activeFilter == filter) return
        discoverModel.setFilter(filter)
        scrollToTopController?.reset()
        val b = binding ?: return
        updateFilterButtons(b)
        applyTabVisibility(b, discoverModel.categorizedResults.value)
    }

    private fun updateFilterButtons(binding: FragmentDiscoverBinding) {
        val ctx = binding.root.context
        val activeFilter = discoverModel.presentationState.value.activeFilter
        val activeBg = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
        val activeText = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnPrimary)
        val inactiveBg = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val inactiveText = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)

        binding.filterChipAll.backgroundTintList = if (activeFilter == DiscoverResultFilter.ALL) activeBg else inactiveBg
        binding.filterChipAll.setTextColor(if (activeFilter == DiscoverResultFilter.ALL) activeText else inactiveText)

        binding.filterChipArtists.backgroundTintList = if (activeFilter == DiscoverResultFilter.ARTISTS) activeBg else inactiveBg
        binding.filterChipArtists.setTextColor(if (activeFilter == DiscoverResultFilter.ARTISTS) activeText else inactiveText)

        binding.filterChipSongs.backgroundTintList = if (activeFilter == DiscoverResultFilter.SONGS) activeBg else inactiveBg
        binding.filterChipSongs.setTextColor(if (activeFilter == DiscoverResultFilter.SONGS) activeText else inactiveText)
    }

    private fun populateAllTabs(
        binding: FragmentDiscoverBinding,
        result: OnlineSearchResult,
        onArtistsCommitted: (() -> Unit)? = null,
        onSongsCommitted: (() -> Unit)? = null,
    ) {
        val slice = DiscoverViewModel.computeArtistPresentationSlice(
            queryState = discoverModel.activeQueryState.value,
            artists = result.artists,
            categoryAllGridCap = categoryAllGridCap,
        )

        // 1. Tab ALL
        val resultsSections = resultsSectionsBinding ?: return
        updateAllTabTopResult(resultsSections, result, if (slice.showTopResultHero) slice.topHeroArtist else null)
        resultsSections.resultsRelatedArtistsHeader.setText(
            if (slice.allTabUsesGrid) R.string.header_artists else R.string.header_related_artists
        )
        if (slice.allTabUsesGrid) {
            resultsSections.resultsRelatedArtistsRecycler.isVisible = false
            relatedArtistsAdapter?.submitList(emptyList())
            resultsSections.resultsCategoryArtistsGridRecycler.isVisible = slice.allTabArtists.isNotEmpty()
            categoryAllArtistsAdapter?.submitList(slice.allTabArtists)
            resultsSections.resultsCategoryArtistsMoreBtn.isVisible = slice.showAllTabMoreArtistsButton
        } else {
            resultsSections.resultsCategoryArtistsGridRecycler.isVisible = false
            categoryAllArtistsAdapter?.submitList(emptyList())
            resultsSections.resultsCategoryArtistsMoreBtn.isVisible = false
            resultsSections.resultsRelatedArtistsRecycler.isVisible = slice.allTabArtists.isNotEmpty()
            relatedArtistsAdapter?.submitList(slice.allTabArtists)
        }
        resultsRelatedArtistsSectionAdapter?.setVisible(slice.allTabArtists.isNotEmpty())
        updateAllTracksSlice(binding, result.tracks)

        // 2. Tab ARTISTS (Hero in Search only + 3-col recycling grid)
        artistsHeroAdapter?.artist = if (slice.showTopResultHero) slice.topHeroArtist else null
        updateArtistsTabSlice(result, onArtistsCommitted)

        // 3. Tab SONGS (Action header + 2-col Top Picks + Compact list)
        binding.resultsSongsCountHeader.setText(R.string.header_songs)
        val topPicks = result.tracks.take(songsTopPicksCap)
        topPicksHeaderAdapter?.visible = topPicks.isNotEmpty()
        topPickAdapter?.submitList(topPicks)
        updateSongsTabMoreSlice(result.tracks, onSongsCommitted)
    }

    private fun applyTabVisibility(binding: FragmentDiscoverBinding, result: OnlineSearchResult) {
        val hasTracks = result.tracks.isNotEmpty()
        val activeFilter = discoverModel.presentationState.value.activeFilter
        binding.discoverResultsScroll.isVisible = activeFilter == DiscoverResultFilter.ALL
        binding.discoverArtistsTabRecycler.isVisible = activeFilter == DiscoverResultFilter.ARTISTS
        binding.discoverSongsTabRecycler.isVisible = activeFilter == DiscoverResultFilter.SONGS
        binding.resultsSongsActionBar.isVisible = activeFilter == DiscoverResultFilter.SONGS && hasTracks
        updateLiftOnScrollTarget(binding)
    }

    private fun updateAllTabTopResult(
        resultsSections: LayoutDiscoverResultsSectionsBinding,
        result: OnlineSearchResult,
        topArtist: OnlineArtistSummary?,
    ) {
        val cardBinding = resultsSections.topResultCard
        if (topArtist != null) {
            topResultSectionAdapter?.setVisible(true)
            cardBinding.topResultTitle.text = topArtist.name
            cardBinding.topResultSubtitle.text = topArtist.subtitle ?: getString(R.string.header_artists)
            cardBinding.topResultAvatar.loadWithPairedGlow(
                data = topArtist.avatarUrl,
                glowView = cardBinding.topResultAmbientGlow,
                key = topArtist.avatarUrl,
                crossfade = true,
                fallbackRes = R.drawable.ic_artist_24,
            )
            cardBinding.root.setOnClickListener { onArtistSelected(topArtist) }
            cardBinding.topResultAvatar.setOnClickListener { onArtistSelected(topArtist) }
            cardBinding.topResultTitle.setOnClickListener { onArtistSelected(topArtist) }
            cardBinding.topResultExploreBtn.setOnClickListener { onArtistSelected(topArtist) }
            val topLongClick = View.OnLongClickListener {
                openArtistMenu(topArtist, showRemoveRecent = false)
                true
            }
            cardBinding.root.setOnLongClickListener(topLongClick)
            cardBinding.topResultAvatar.setOnLongClickListener(topLongClick)
            cardBinding.topResultTitle.setOnLongClickListener(topLongClick)
            cardBinding.topResultPlayBtn.setOnClickListener {
                val matchingTrack = result.tracks.firstOrNull { it.artist.contains(topArtist.name, ignoreCase = true) }
                    ?: result.tracks.firstOrNull()
                if (matchingTrack != null) {
                    discoverModel.playTrack(matchingTrack, playbackModel)
                } else {
                    onArtistSelected(topArtist)
                }
            }
        } else {
            cardBinding.topResultAmbientGlow.clearGlow()
            topResultSectionAdapter?.setVisible(false)
        }
    }

    private fun updateAllTracksSlice(binding: FragmentDiscoverBinding, tracks: List<OnlineTrack>) {
        val toggleBtn = resultsSectionsBinding?.resultsTracksToggleBtn
        if (tracks.isEmpty()) {
            resultsTracksHeaderSectionAdapter?.setVisible(false)
            resultsTracksToggleSectionAdapter?.setVisible(false)
            allTrackAdapter?.submitList(emptyList())
            return
        }
        val isExpanded = discoverModel.presentationState.value.isAllTracksExpanded
        resultsTracksHeaderSectionAdapter?.setVisible(true)
        val hasOverflow = tracks.size > collapsedTracksCapAll
        resultsTracksToggleSectionAdapter?.setVisible(hasOverflow)
        val listToSubmit = if (isExpanded) tracks else tracks.take(collapsedTracksCapAll)
        val buttonTextRes = if (isExpanded) R.string.btn_show_less_tracks else R.string.btn_show_more_tracks
        toggleBtn?.setText(buttonTextRes)
        allTrackAdapter?.submitList(listToSubmit)
    }

    private fun currentArtistsForGrid(result: OnlineSearchResult): List<OnlineArtistSummary> =
        DiscoverViewModel.computeArtistPresentationSlice(
            queryState = discoverModel.activeQueryState.value,
            artists = result.artists,
            categoryAllGridCap = categoryAllGridCap,
        ).artistsTabGridArtists

    private fun updateArtistsTabSlice(
        result: OnlineSearchResult,
        onCommitted: (() -> Unit)? = null,
    ) {
        val gridArtists = currentArtistsForGrid(result)
        artistsToggleFooterAdapter?.textRes = null
        if (gridArtists.isEmpty()) {
            artistsHeaderAdapter?.visible = false
            artistAdapter?.submitList(emptyList())
            onCommitted?.let { binding?.discoverArtistsTabRecycler?.post { it() } }
            return
        }
        artistsHeaderAdapter?.visible = true
        artistAdapter?.submitList(gridArtists)
        onCommitted?.let { binding?.discoverArtistsTabRecycler?.post { it() } }
    }

    private fun updateSongsTabMoreSlice(
        allTracks: List<OnlineTrack>,
        onCommitted: (() -> Unit)? = null,
    ) {
        val moreTracks = DiscoverViewModel.computeSongsTabMoreList(allTracks, songsTopPicksCap)
        songsToggleFooterAdapter?.textRes = null
        if (moreTracks.isEmpty()) {
            moreSongsHeaderAdapter?.visible = false
            compactTrackAdapter?.submitList(emptyList()) { onCommitted?.invoke() }
            return
        }
        moreSongsHeaderAdapter?.visible = true
        compactTrackAdapter?.submitList(moreTracks) { onCommitted?.invoke() }
    }

    private fun cancelPrefetchRequests() {
        prefetchDisposables.forEach { it.dispose() }
        prefetchDisposables.clear()
    }

    private fun prefetchUpcomingArtwork(result: OnlineSearchResult) {
        val ctx = context ?: return
        cancelPrefetchRequests()
        val urls = buildList {
            result.artists.take(18).mapNotNullTo(this) { it.avatarUrl }
            result.tracks.drop(songsTopPicksCap).take(18).mapNotNullTo(this) { it.artworkUrl }
        }
        val bucketPx = ThumbnailUrlQuantizer.BUCKET_SMALL_PX
        for (url in urls) {
            if (url.isNotBlank()) {
                prefetchDisposables += imageLoader.enqueue(
                    ImageRequest.Builder(ctx)
                        .data(url)
                        .size(bucketPx, bucketPx)
                        .build()
                )
            }
        }
    }

    private fun onArtistSelected(artist: OnlineArtistSummary) {
        discoverModel.recordRecentArtist(artist)
        findNavController().navigateSafe(
            DiscoverFragmentDirections.showOnlineArtist(artist.id, artist.name)
        )
    }

    private fun updateSearchDisplayState() {
        val b = binding ?: return
        val hasActiveQuery = discoverModel.activeQueryState.value !is DiscoverQueryState.Idle
        val result = discoverModel.categorizedResults.value
        val isEmpty = result.artists.isEmpty() && result.tracks.isEmpty()
        val isSearching = discoverModel.isSearching.value

        searchBackPressedCallback?.isEnabled =
            discoverModel.isSuggestionsOverlayOpen.value || hasActiveQuery

        if (hasActiveQuery) {
            b.discoverHomeSwipeRefresh.isVisible = false
            if (isSearching) {
                if (!b.discoverResultsSwipeRefresh.isRefreshing) {
                    showSkeleton(b)
                    b.discoverResultsSwipeRefresh.isVisible = false
                    b.resultsFilterChipsBar.isVisible = false
                    b.resultsSongsActionBar.isVisible = false
                    hideEmptyAndOfflineState()
                }
            } else if (!isEmpty) {
                if (discoverLoadingView?.isVisible != true) {
                    hideSkeleton()
                    b.resultsFilterChipsBar.isVisible = true
                    applyTabVisibility(b, result)
                    b.discoverResultsSwipeRefresh.isVisible = true
                    hideEmptyAndOfflineState()
                }
            } else {
                hideSkeleton()
                b.discoverResultsSwipeRefresh.isVisible = false
                b.resultsFilterChipsBar.isVisible = false
                b.resultsSongsActionBar.isVisible = false
                showEmptyOrOfflineState(b)
            }
        } else {
            hideSkeleton()
            b.discoverResultsSwipeRefresh.isVisible = false
            b.discoverResultsSwipeRefresh.isRefreshing = false
            b.resultsFilterChipsBar.isVisible = false
            b.resultsSongsActionBar.isVisible = false
            b.discoverCategoryHeader.isVisible = false
            hideEmptyAndOfflineState()
            b.discoverHomeSwipeRefresh.isVisible = true
        }
        b.discoverProgress.isVisible = false
        updateLiftOnScrollTarget(b)
    }

    private fun showEmptyOrOfflineState(b: FragmentDiscoverBinding) {
        val isConnected = NetworkUtil.isConnected(requireContext())
        if (!isConnected) {
            discoverEmptyBinding?.root?.isVisible = false
            OfflineStateHelper.showOrInflate(
                existingBinding = discoverOfflineBinding,
                stub = b.discoverOfflineStub,
                onInflated = { discoverOfflineBinding = it },
                onRetry = {
                    if (discoverModel.activeQueryState.value !is DiscoverQueryState.Idle) {
                        discoverModel.retryActiveQuery()
                        startSearchLoading()
                    }
                },
            )
        } else {
            discoverOfflineBinding?.root?.isVisible = false
            val emptyBinding =
                discoverEmptyBinding
                    ?: LayoutDiscoverEmptyBinding.bind(b.discoverEmptyStub.inflate()).also {
                        discoverEmptyBinding = it
                    }
            emptyBinding.root.isVisible = true
        }
    }

    private fun hideEmptyAndOfflineState() {
        discoverEmptyBinding?.root?.isVisible = false
        discoverOfflineBinding?.root?.isVisible = false
    }

    private fun showSkeleton(b: FragmentDiscoverBinding) {
        b.discoverResultsSwipeRefresh.animate().cancel()
        b.discoverResultsSwipeRefresh.alpha = 1f
        val target = discoverLoadingView ?: b.discoverLoadingStub.inflate().also { discoverLoadingView = it }
        target.isVisible = true
        skeletonPulse.start(target)
    }

    private fun hideSkeleton() {
        skeletonPulse.stop(discoverLoadingView)
        discoverLoadingView?.isVisible = false
    }

    private fun updateDiscoverTrendingCharts(allTracks: List<OnlineTrack>, isExpanded: Boolean) {
        val homeSections = homeSectionsBinding ?: return
        discoverTrendingHeaderSectionAdapter?.setVisible(allTracks.isNotEmpty())
        val tracksToShow = if (isExpanded) allTracks.take(20) else allTracks.take(5)
        discoverTrendingToggleSectionAdapter?.setVisible(allTracks.size > 5)
        if (isExpanded) {
            homeSections.discoverTrendingToggleBtn.setText(R.string.home_show_top_5)
        } else {
            homeSections.discoverTrendingToggleBtn.setText(R.string.home_show_top_20)
        }

        val targetRotation = if (isExpanded) 180f else 0f
        val chevron = homeSections.discoverTrendingToggleChevron
        if (!chevron.isLaidOut || chevron.rotation == targetRotation) {
            chevron.animate().cancel()
            chevron.rotation = targetRotation
        } else {
            chevron.animate()
                .rotation(targetRotation)
                .setDuration(250)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        }

        nationalTrendingAdapter?.submitList(tracksToShow)
    }

    private fun loadActiveGenres(): List<GenreItem> {
        val showChristian = onlineSettings.showChristianGenre
        val showKpop = onlineSettings.showKpopGenre
        lastGenreVisibility = showChristian to showKpop
        return GenreAdapter.filterGenres(showChristian = showChristian, showKpop = showKpop)
    }

    override fun onResume() {
        super.onResume()
        if (binding != null) {
            val currentVisibility = onlineSettings.showChristianGenre to onlineSettings.showKpopGenre
            if (currentVisibility != lastGenreVisibility) {
                lastGenreVisibility = currentVisibility
                genreAdapter?.updateGenres(
                    GenreAdapter.filterGenres(
                        showChristian = currentVisibility.first,
                        showKpop = currentVisibility.second
                    )
                )
            }
        }
    }

    override fun onDestroyBinding(binding: FragmentDiscoverBinding) {
        cancelPrefetchRequests()
        discoverModel.saveHomeScrollY(binding.discoverHomeScroll.computeVerticalScrollOffset())
        discoverModel.saveAllResultsScrollY(binding.discoverResultsScroll.computeVerticalScrollOffset())
        discoverModel.artistsRecyclerState =
            binding.discoverArtistsTabRecycler.layoutManager?.onSaveInstanceState()
        discoverModel.songsRecyclerState =
            binding.discoverSongsTabRecycler.layoutManager?.onSaveInstanceState()
        lastRenderedSearchResult = null
        scrollToTopController?.detach()
        scrollToTopController = null
        attachedScrollTarget = null
        super.onDestroyBinding(binding)
        binding.discoverNormalToolbar.setOnMenuItemClickListener(null)
        lastGenreVisibility = null
        lastDownloadStatuses = null
        searchBackPressedCallback?.remove()
        searchBackPressedCallback = null
        allTouchHelper?.attachToRecyclerView(null)
        allTouchHelper = null
        songsTabTouchHelper?.attachToRecyclerView(null)
        songsTabTouchHelper = null
        discoverTrendingTouchHelper?.attachToRecyclerView(null)
        discoverTrendingTouchHelper = null
        binding.discoverHomeScroll.adapter = null
        binding.discoverResultsScroll.adapter = null
        binding.discoverArtistsTabRecycler.adapter = null
        binding.discoverSongsTabRecycler.adapter = null
        resultsSectionsBinding?.resultsRelatedArtistsRecycler?.adapter = null
        resultsSectionsBinding?.resultsCategoryArtistsGridRecycler?.adapter = null
        homeSectionsBinding?.recentArtistsRecycler?.adapter = null
        homeSectionsBinding?.discoverMoodsRecycler?.adapter = null
        homeSectionsBinding?.genresRecycler?.adapter = null
        homeSectionsBinding = null
        recentArtistsSectionAdapter = null
        discoverTrendingHeaderSectionAdapter = null
        discoverTrendingToggleSectionAdapter = null
        discoverHomeConcatAdapter = null
        resultsSectionsBinding = null
        topResultSectionAdapter = null
        resultsRelatedArtistsSectionAdapter = null
        resultsTracksHeaderSectionAdapter = null
        resultsTracksToggleSectionAdapter = null
        discoverResultsConcatAdapter = null
        allTrackAdapter = null
        nationalTrendingAdapter = null
        relatedArtistsAdapter = null
        categoryAllArtistsAdapter = null
        artistsHeroAdapter = null
        artistsHeaderAdapter = null
        artistAdapter = null
        artistsToggleFooterAdapter = null
        artistsConcatAdapter = null
        topPicksHeaderAdapter = null
        topPickAdapter = null
        moreSongsHeaderAdapter = null
        compactTrackAdapter = null
        songsToggleFooterAdapter = null
        songsConcatAdapter = null
        recentAdapter = null
        moodAdapter = null
        genreAdapter = null
        skeletonPulse.release()
        discoverLoadingView = null
        discoverEmptyBinding = null
        discoverOfflineBinding = null
        discoverSuggestionsBinding?.discoverSuggestionsRecycler?.adapter = null
        discoverSuggestionsBinding = null
        suggestionsAdapter = null
    }
}
