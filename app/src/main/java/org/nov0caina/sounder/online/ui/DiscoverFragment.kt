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
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.list.recycler.SwipeToQueueHelper
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.download.DownloadStatus
import org.nov0caina.sounder.online.model.HomeMoodItem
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

@AndroidEntryPoint
class DiscoverFragment : ViewBindingFragment<FragmentDiscoverBinding>(), ScrollableToTop {

    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var onlineSettings: OnlineSettings

    private val discoverModel: DiscoverViewModel by viewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()

    // All tab adapters
    private var allTrackAdapter: OnlineTrackAdapter? = null
    private var relatedArtistsAdapter: RecentArtistsAdapter? = null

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

    private val artistGridInitialCap = 12
    private val collapsedTracksCapAll = 10
    private val songsTopPicksCap = 6
    private val songsMoreInitialCap = 14

    private var allTouchHelper: ItemTouchHelper? = null
    private var songsTabTouchHelper: ItemTouchHelper? = null
    private var skeletonAnimator: ObjectAnimator? = null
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
                exitResultsToHome(requireBinding())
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
            if (discoverModel.activeQueryState.value !is DiscoverQueryState.Idle) {
                exitResultsToHome(binding)
            } else {
                binding.discoverSearchInput.requestFocus()
            }
        }

        binding.discoverNormalToolbar.inflateMenu(R.menu.toolbar_discover)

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
        binding.discoverMoodsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = moodAdapter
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
        binding.recentArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = recentAdapter
        }

        // Setup Related Artists horizontal adapter for All tab
        relatedArtistsAdapter = RecentArtistsAdapter(
            onArtistClick = { artist -> onArtistSelected(artist) },
            onArtistLongClick = { artist -> openArtistMenu(artist, showRemoveRecent = false) },
        )
        binding.resultsRelatedArtistsRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = relatedArtistsAdapter
        }

        val layoutMetrics = ResponsiveLayoutMetrics.from(resources)

        // Setup Genre Adapter (leaves search bar clear)
        genreAdapter = GenreAdapter(genres = loadActiveGenres()) { genre ->
            clearSearchInputSilently(binding)
            val title = if (genre.nameRes != 0) getString(genre.nameRes) else genre.name
            discoverModel.selectCategory(title = title, apiQuery = genre.query)
            startSearchLoading()
        }
        val genreSpans = layoutMetrics.adaptiveSpanCount(minItemWidthDp = 155, maxSpans = 2)
        binding.genresRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), genreSpans)
            adapter = genreAdapter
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

        // --- National Trending Charts Section in Discover Home ---
        nationalTrendingAdapter = OnlineTrackAdapter(
            onPlayClick = { track -> discoverModel.playTrendingTrack(track, playbackModel) },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            showRanking = true,
            onTrackLongClick = { track -> openSongMenu(track) },
            onTrackMenuClick = { track -> openSongMenu(track) }
        )
        binding.discoverTrendingRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = nationalTrendingAdapter
            isNestedScrollingEnabled = false
        }
        discoverTrendingTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { true },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = nationalTrendingAdapter?.currentList?.getOrNull(pos)
                        if (track != null) {
                            discoverModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.discoverTrendingRecycler) }
        binding.discoverTrendingToggleBtn.setOnClickListener {
            discoverModel.toggleTrendingExpanded()
        }
        binding.discoverTrendingToggleContainer.setOnClickListener {
            discoverModel.toggleTrendingExpanded()
        }

        // --- TAB 1 (ALL): Ranked Tracks List ---
        allTrackAdapter = OnlineTrackAdapter(
            onPlayClick = { track -> discoverModel.playTrack(track, playbackModel) },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
            showRanking = true,
            onTrackLongClick = { track -> openSongMenu(track) },
            onTrackMenuClick = { track -> openSongMenu(track) }
        )
        binding.discoverRecycler.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = allTrackAdapter
            itemAnimator = null
            setItemViewCacheSize(24)
        }

        allTouchHelper = ItemTouchHelper(
            SwipeToQueueHelper(
                canSwipe = { true },
                onEnqueue = { viewHolder ->
                    val pos = viewHolder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        val track = allTrackAdapter?.currentList?.getOrNull(pos)
                        if (track != null) {
                            discoverModel.enqueueTrack(track, playbackModel) {
                                context?.showToast(R.string.lng_queue_added)
                            }
                        }
                    }
                }
            )
        ).also { it.attachToRecyclerView(binding.discoverRecycler) }

        binding.resultsTracksToggleBtn.setOnClickListener {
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
        val artistSpans = layoutMetrics.adaptiveSpanCount(minItemWidthDp = 112, maxSpans = 3)
        binding.discoverArtistsTabRecycler.apply {
            layoutManager = GridLayoutManager(requireContext(), artistSpans).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        val heroCount = artistsHeroAdapter?.itemCount ?: 0
                        val headerCount = artistsHeaderAdapter?.itemCount ?: 0
                        val gridCount = artistAdapter?.itemCount ?: 0
                        val gridStart = heroCount + headerCount
                        return if (position in gridStart until (gridStart + gridCount)) 1 else artistSpans
                    }
                }
            }
            adapter = artistsConcatAdapter
            itemAnimator = null
            setItemViewCacheSize(36)
        }

        // --- TAB 3 (SONGS): True Recycling Hybrid GridLayoutManager(2) + ConcatAdapter ---
        topPicksHeaderAdapter = DiscoverSectionHeaderAdapter(R.string.header_top_picks)
        topPickAdapter = OnlineTopPickAdapter(
            onPlayClick = { track -> discoverModel.playTrack(track, playbackModel) },
            onDownloadClick = handleDownloadTrack,
            onMenuClick = { track -> openSongMenu(track) },
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
        )
        moreSongsHeaderAdapter = DiscoverSectionHeaderAdapter(R.string.header_more_songs)
        compactTrackAdapter = OnlineTrackAdapter(
            onPlayClick = { track -> discoverModel.playTrack(track, playbackModel) },
            onDownloadClick = handleDownloadTrack,
            isDownloaded = { track -> discoverModel.isDownloaded(track) },
            isDownloading = { track -> discoverModel.isEnqueuedOrDownloading(track) },
            isCurrentlyLoading = { trackId -> isTrackLoading(trackId) },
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
            setItemViewCacheSize(36)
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
                recentAdapter?.notifyDataSetChanged()
                discoverModel.loadNationalTrends(forceRefresh = true)
                isRefreshing = false
            }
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
        binding.discoverSearchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(binding.discoverSearchInput.windowToken, 0)
                binding.discoverSearchInput.clearFocus()
                val query = binding.discoverSearchInput.text?.toString()?.trim().orEmpty()
                if (query.isNotEmpty()) {
                    discoverModel.search(query)
                    startSearchLoading()
                }
                true
            } else {
                false
            }
        }

        binding.discoverSearchInput.addTextChangedListener { text ->
            binding.discoverSearchClearBtn.isVisible = !text.isNullOrEmpty()
            if (isSuppressingTextWatcher) return@addTextChangedListener
            val hasText = !text.isNullOrBlank()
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
            val imm =
                context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                    as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(
                binding.discoverSearchInput,
                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT,
            )
        }

        OfflineStateHelper.setup(
            binding = binding.discoverOfflineLayout,
            onRetry = {
                if (discoverModel.activeQueryState.value !is DiscoverQueryState.Idle) {
                    discoverModel.retryActiveQuery()
                    startSearchLoading()
                }
            }
        )

        hydrateInitialStateIfCached(binding)
        binding.discoverSearchClearBtn.isVisible = !binding.discoverSearchInput.text.isNullOrEmpty()

        collect(discoverModel.activeQueryState) { queryState ->
            val b = this.binding ?: return@collect
            searchBackPressedCallback?.isEnabled = queryState !is DiscoverQueryState.Idle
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
            val b = this.binding ?: return@collect
            recentAdapter?.submitList(recents)
            b.recentArtistsSection.isVisible = recents.isNotEmpty()
        }

        // Collect Categorized Search Results
        collect(discoverModel.categorizedResults) { result ->
            val b = this.binding ?: return@collect
            val hasActiveQuery = discoverModel.activeQueryState.value !is DiscoverQueryState.Idle
            if (!hasActiveQuery) {
                lastRenderedSearchResult = null
                b.discoverResultsSwipeRefresh.isRefreshing = false
                updateSearchDisplayState()
                return@collect
            }

            if (result.artists.isEmpty() && result.tracks.isEmpty()) {
                lastRenderedSearchResult = null
                if (discoverModel.isSearching.value) {
                    if (!b.discoverResultsSwipeRefresh.isRefreshing) {
                        b.discoverHomeSwipeRefresh.isVisible = false
                        b.discoverResultsSwipeRefresh.isVisible = false
                        b.resultsFilterChipsBar.isVisible = false
                        b.resultsSongsActionBar.isVisible = false
                        hideEmptyAndOfflineState(b)
                        b.discoverLoadingLayout.isVisible = true
                        startSkeletonPulse()
                    }
                } else {
                    b.discoverResultsSwipeRefresh.isRefreshing = false
                    clearResultAdapters()
                    b.resultsFilterChipsBar.isVisible = false
                    b.resultsSongsActionBar.isVisible = false
                    stopSkeletonPulse()
                    b.discoverHomeSwipeRefresh.isVisible = false
                    b.discoverLoadingLayout.isVisible = false
                    b.discoverResultsSwipeRefresh.isVisible = false
                    showEmptyOrOfflineState(b)
                }
                updateLiftOnScrollTarget(b)
                return@collect
            }

            if (result === lastRenderedSearchResult && b.discoverResultsSwipeRefresh.isVisible) {
                b.discoverResultsSwipeRefresh.isRefreshing = discoverModel.isSearching.value
                return@collect
            }
            lastRenderedSearchResult = result

            // Reattach All tab adapters if detached cleanly
            if (b.discoverRecycler.adapter == null) {
                b.discoverRecycler.adapter = allTrackAdapter
            }
            if (b.resultsRelatedArtistsRecycler.adapter == null) {
                b.resultsRelatedArtistsRecycler.adapter = relatedArtistsAdapter
            }

            // Pre-populate ALL 3 tabs immediately in the same pass for 0ms chip switching
            populateAllTabs(b, result)
            applyTabVisibility(b, result)
            prefetchUpcomingArtwork(result)

            val wasRefreshing = b.discoverResultsSwipeRefresh.isRefreshing
            val alreadyRevealed = discoverModel.presentationState.value.hasRevealedResultsForActiveQuery
            val shouldResetScroll = !wasRefreshing && !alreadyRevealed
            discoverModel.markResultsRevealed()
            b.discoverHomeSwipeRefresh.isVisible = false
            hideEmptyAndOfflineState(b)
            b.resultsFilterChipsBar.isVisible = true
            b.discoverResultsSwipeRefresh.isVisible = true

            if (shouldResetScroll) {
                b.discoverResultsScroll.scrollTo(0, 0)
                b.discoverArtistsTabRecycler.scrollToPosition(0)
                b.discoverSongsTabRecycler.scrollToPosition(0)
            }

            b.discoverResultsTabsContainer.post {
                val currentBinding = this.binding ?: return@post
                val queryActive = discoverModel.activeQueryState.value !is DiscoverQueryState.Idle
                if (queryActive) {
                    stopSkeletonPulse()
                    currentBinding.discoverLoadingLayout.isVisible = false
                    hideEmptyAndOfflineState(currentBinding)
                    currentBinding.discoverHomeSwipeRefresh.isVisible = false
                    currentBinding.resultsFilterChipsBar.isVisible = true
                    currentBinding.discoverResultsSwipeRefresh.isVisible = true
                    currentBinding.discoverResultsSwipeRefresh.isRefreshing = discoverModel.isSearching.value
                    searchBackPressedCallback?.isEnabled = true
                    updateLiftOnScrollTarget(currentBinding)
                    val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(currentBinding.discoverSearchInput.windowToken, 0)
                    currentBinding.discoverSearchInput.clearFocus()
                }
            }
        }

        // Collect Searching Progress State
        collect(discoverModel.isSearching) { isSearching ->
            val b = this.binding ?: return@collect
            if (!isSearching) {
                b.discoverResultsSwipeRefresh.isRefreshing = false
            }
            val hasActiveQuery = discoverModel.activeQueryState.value !is DiscoverQueryState.Idle
            if (hasActiveQuery) {
                if (isSearching) {
                    if (!b.discoverResultsSwipeRefresh.isRefreshing) {
                        b.discoverHomeSwipeRefresh.isVisible = false
                        b.discoverResultsSwipeRefresh.isVisible = false
                        b.resultsFilterChipsBar.isVisible = false
                        b.resultsSongsActionBar.isVisible = false
                        hideEmptyAndOfflineState(b)
                        b.discoverLoadingLayout.isVisible = true
                        startSkeletonPulse()
                    }
                } else {
                    val result = discoverModel.categorizedResults.value
                    if (result.artists.isEmpty() && result.tracks.isEmpty()) {
                        stopSkeletonPulse()
                        b.discoverLoadingLayout.isVisible = false
                        b.discoverResultsSwipeRefresh.isVisible = false
                        b.resultsFilterChipsBar.isVisible = false
                        b.resultsSongsActionBar.isVisible = false
                        showEmptyOrOfflineState(b)
                    }
                }
                syncScrollToTopTarget(b)
            }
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

        collect(discoverModel.downloads) { items ->
            val statusMap = items.associate { it.trackId to it.status }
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
        binding.recentArtistsSection.isVisible = cachedRecents.isNotEmpty()
        val cachedTrends = discoverModel.nationalTrendingTracks.value
        if (cachedTrends.isNotEmpty()) {
            updateDiscoverTrendingCharts(cachedTrends, discoverModel.isTrendingExpanded.value)
        }

        if (queryState !is DiscoverQueryState.Idle) {
            val result = discoverModel.categorizedResults.value
            val hasResults = result.artists.isNotEmpty() || result.tracks.isNotEmpty()
            if (hasResults) {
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
                stopSkeletonPulse()
                binding.discoverHomeSwipeRefresh.isVisible = false
                binding.discoverLoadingLayout.isVisible = false
                hideEmptyAndOfflineState(binding)
                binding.resultsFilterChipsBar.isVisible = true
                binding.discoverResultsSwipeRefresh.isVisible = true
                binding.discoverResultsSwipeRefresh.isRefreshing = discoverModel.isSearching.value

                val savedAllScrollY = presentation.allResultsScrollY
                if (savedAllScrollY > 0) {
                    binding.discoverResultsScroll.post {
                        this@DiscoverFragment.binding?.discoverResultsScroll?.scrollTo(0, savedAllScrollY)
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
                    this@DiscoverFragment.binding?.discoverHomeScroll?.scrollTo(0, savedHomeScrollY)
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
            binding.discoverLoadingLayout.isVisible ||
                binding.discoverEmptyState.isVisible ||
                binding.discoverOfflineLayout.root.isVisible
        controller.setSuppressed(suppressed)
    }

    override fun scrollToTop() {
        val b = binding ?: return
        scrollToTopController?.reset()
        if (discoverModel.activeQueryState.value is DiscoverQueryState.Idle) {
            SmartScrollToTop.scrollNestedToTop(b.discoverHomeScroll, b.discoverAppbar)
            return
        }
        when (discoverModel.presentationState.value.activeFilter) {
            DiscoverResultFilter.ALL ->
                SmartScrollToTop.scrollNestedToTop(b.discoverResultsScroll, b.discoverAppbar)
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
    }

    private fun clearSearchInputSilently(b: FragmentDiscoverBinding) {
        isSuppressingTextWatcher = true
        b.discoverSearchInput.text?.clear()
        isSuppressingTextWatcher = false
        b.discoverSearchInput.clearFocus()
    }

    private fun clearResultAdapters() {
        relatedArtistsAdapter?.submitList(emptyList())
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

    internal fun clearSearchIfActive(): Boolean {
        val b = binding ?: return false
        if (discoverModel.activeQueryState.value is DiscoverQueryState.Idle) return false
        exitResultsToHome(b)
        return true
    }

    private fun exitResultsToHome(b: FragmentDiscoverBinding) {
        val imm = context?.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(b.discoverSearchInput.windowToken, 0)
        lastRenderedSearchResult = null
        moodAdapter?.setSelectedMood("all")
        clearResultAdapters()
        b.topResultCard.root.isVisible = false
        b.resultsRelatedArtistsSection.isVisible = false
        b.resultsTracksSection.isVisible = false
        b.resultsFilterChipsBar.isVisible = false
        b.resultsSongsActionBar.isVisible = false
        b.discoverCategoryHeader.isVisible = false
        clearSearchInputSilently(b)
        discoverModel.clearSearch()
        scrollToTopController?.reset()
        updateFilterButtons(b)
        stopSkeletonPulse()
        b.discoverResultsSwipeRefresh.isRefreshing = false
        b.discoverHomeSwipeRefresh.isRefreshing = false
        b.discoverLoadingLayout.isVisible = false
        b.discoverResultsSwipeRefresh.isVisible = false
        hideEmptyAndOfflineState(b)
        b.discoverHomeSwipeRefresh.isVisible = true
        searchBackPressedCallback?.isEnabled = false
        updateLiftOnScrollTarget(b)
        val savedHomeY = discoverModel.presentationState.value.homeScrollY
        if (savedHomeY > 0) {
            b.discoverHomeScroll.post {
                this@DiscoverFragment.binding?.discoverHomeScroll?.scrollTo(0, savedHomeY)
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
        b.topResultCard.root.isVisible = false
        b.resultsRelatedArtistsSection.isVisible = false
        b.resultsTracksSection.isVisible = false
        b.resultsFilterChipsBar.isVisible = false
        b.resultsSongsActionBar.isVisible = false

        b.discoverHomeSwipeRefresh.isVisible = false
        b.discoverResultsSwipeRefresh.isVisible = false
        b.discoverResultsSwipeRefresh.isRefreshing = false
        hideEmptyAndOfflineState(b)
        b.discoverLoadingLayout.isVisible = true
        b.discoverResultsScroll.scrollTo(0, 0)
        updateLiftOnScrollTarget(b)
        startSkeletonPulse()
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
        val validArtists = result.artists.filter { !it.avatarUrl.isNullOrBlank() }

        // 1. Tab ALL
        updateAllTabTopResult(binding, result, validArtists.firstOrNull())
        relatedArtistsAdapter?.submitList(validArtists)
        binding.resultsRelatedArtistsSection.isVisible = validArtists.isNotEmpty()
        updateAllTracksSlice(binding, result.tracks)

        // 2. Tab ARTISTS (Hero + 3-col recycling grid)
        artistsHeroAdapter?.artist = validArtists.firstOrNull()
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
        binding: FragmentDiscoverBinding,
        result: OnlineSearchResult,
        topArtist: OnlineArtistSummary?,
    ) {
        val cardBinding = binding.topResultCard
        if (topArtist != null) {
            cardBinding.root.isVisible = true
            cardBinding.topResultTitle.text = topArtist.name
            cardBinding.topResultSubtitle.text = topArtist.subtitle ?: getString(R.string.header_artists)
            cardBinding.topResultAvatar.load(topArtist.avatarUrl) {
                crossfade(true)
            }
            if (!topArtist.avatarUrl.isNullOrBlank()) {
                cardBinding.topResultAmbientGlow.bindData(topArtist.avatarUrl, topArtist.avatarUrl)
            } else {
                cardBinding.topResultAmbientGlow.clearGlow()
            }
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
            cardBinding.root.isVisible = false
        }
    }

    private fun updateAllTracksSlice(binding: FragmentDiscoverBinding, tracks: List<OnlineTrack>) {
        if (tracks.isEmpty()) {
            binding.resultsTracksSection.isVisible = false
            binding.resultsTracksToggleBtn.isVisible = false
            allTrackAdapter?.submitList(emptyList())
            return
        }
        val isExpanded = discoverModel.presentationState.value.isAllTracksExpanded
        binding.resultsTracksSection.isVisible = true
        val hasOverflow = tracks.size > collapsedTracksCapAll
        binding.resultsTracksToggleBtn.isVisible = hasOverflow
        val listToSubmit = if (isExpanded) tracks else tracks.take(collapsedTracksCapAll)
        val buttonTextRes = if (isExpanded) R.string.btn_show_less_tracks else R.string.btn_show_more_tracks
        binding.resultsTracksToggleBtn.setText(buttonTextRes)
        allTrackAdapter?.submitList(listToSubmit)
    }

    private fun currentArtistsForGrid(result: OnlineSearchResult): List<OnlineArtistSummary> {
        val validArtists = result.artists.filter { !it.avatarUrl.isNullOrBlank() }
        return if (validArtists.size > 1) validArtists.drop(1) else emptyList()
    }

    private fun updateArtistsTabSlice(
        result: OnlineSearchResult,
        onCommitted: (() -> Unit)? = null,
    ) {
        val gridArtists = currentArtistsForGrid(result)
        if (gridArtists.isEmpty()) {
            artistsHeaderAdapter?.visible = false
            artistsToggleFooterAdapter?.textRes = null
            artistAdapter?.submitList(emptyList())
            onCommitted?.let { binding?.discoverArtistsTabRecycler?.post { it() } }
            return
        }
        val isExpanded = discoverModel.presentationState.value.isArtistsExpanded
        artistsHeaderAdapter?.visible = true
        val hasOverflow = gridArtists.size > artistGridInitialCap
        val listToSubmit = if (isExpanded) gridArtists else gridArtists.take(artistGridInitialCap)
        artistsToggleFooterAdapter?.textRes = if (!hasOverflow) {
            null
        } else if (isExpanded) {
            R.string.btn_show_less_artists
        } else {
            R.string.btn_show_more_artists
        }
        artistAdapter?.submitList(listToSubmit)
        onCommitted?.let { binding?.discoverArtistsTabRecycler?.post { it() } }
    }

    private fun updateSongsTabMoreSlice(
        allTracks: List<OnlineTrack>,
        onCommitted: (() -> Unit)? = null,
    ) {
        val moreTracks = allTracks.drop(songsTopPicksCap)
        if (moreTracks.isEmpty()) {
            moreSongsHeaderAdapter?.visible = false
            songsToggleFooterAdapter?.textRes = null
            compactTrackAdapter?.submitList(emptyList()) { onCommitted?.invoke() }
            return
        }
        val isExpanded = discoverModel.presentationState.value.isSongsExpanded
        moreSongsHeaderAdapter?.visible = true
        val hasOverflow = moreTracks.size > songsMoreInitialCap
        val listToSubmit = if (isExpanded) moreTracks else moreTracks.take(songsMoreInitialCap)
        songsToggleFooterAdapter?.textRes = if (!hasOverflow) {
            null
        } else if (isExpanded) {
            R.string.btn_show_less_tracks
        } else {
            R.string.btn_show_more_tracks
        }
        compactTrackAdapter?.submitList(listToSubmit) { onCommitted?.invoke() }
    }

    private fun prefetchUpcomingArtwork(result: OnlineSearchResult) {
        val ctx = context ?: return
        val urls = buildList {
            result.artists.drop(1).drop(artistGridInitialCap).take(18).mapNotNullTo(this) { it.avatarUrl }
            result.tracks.drop(songsTopPicksCap + songsMoreInitialCap).take(16).mapNotNullTo(this) { it.artworkUrl }
        }
        for (url in urls) {
            if (url.isNotBlank()) {
                imageLoader.enqueue(ImageRequest.Builder(ctx).data(url).build())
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

        searchBackPressedCallback?.isEnabled = hasActiveQuery

        if (hasActiveQuery) {
            b.discoverHomeSwipeRefresh.isVisible = false
            if (isSearching) {
                if (!b.discoverResultsSwipeRefresh.isRefreshing) {
                    b.discoverLoadingLayout.isVisible = true
                    b.discoverResultsSwipeRefresh.isVisible = false
                    b.resultsFilterChipsBar.isVisible = false
                    b.resultsSongsActionBar.isVisible = false
                    hideEmptyAndOfflineState(b)
                    startSkeletonPulse()
                }
            } else if (!isEmpty) {
                if (!b.discoverLoadingLayout.isVisible) {
                    stopSkeletonPulse()
                    b.resultsFilterChipsBar.isVisible = true
                    applyTabVisibility(b, result)
                    b.discoverResultsSwipeRefresh.isVisible = true
                    hideEmptyAndOfflineState(b)
                }
            } else {
                stopSkeletonPulse()
                b.discoverLoadingLayout.isVisible = false
                b.discoverResultsSwipeRefresh.isVisible = false
                b.resultsFilterChipsBar.isVisible = false
                b.resultsSongsActionBar.isVisible = false
                showEmptyOrOfflineState(b)
            }
        } else {
            stopSkeletonPulse()
            b.discoverLoadingLayout.isVisible = false
            b.discoverResultsSwipeRefresh.isVisible = false
            b.discoverResultsSwipeRefresh.isRefreshing = false
            b.resultsFilterChipsBar.isVisible = false
            b.resultsSongsActionBar.isVisible = false
            b.discoverCategoryHeader.isVisible = false
            hideEmptyAndOfflineState(b)
            b.discoverHomeSwipeRefresh.isVisible = true
        }
        b.discoverProgress.isVisible = false
        updateLiftOnScrollTarget(b)
    }

    private fun showEmptyOrOfflineState(b: FragmentDiscoverBinding) {
        val isConnected = NetworkUtil.isConnected(requireContext())
        if (!isConnected) {
            b.discoverEmptyState.isVisible = false
            b.discoverOfflineLayout.root.isVisible = true
            OfflineStateHelper.applyProposal(
                binding = b.discoverOfflineLayout,
                proposal = OfflineStateHelper.getNextProposal(requireContext())
            )
        } else {
            b.discoverOfflineLayout.root.isVisible = false
            b.discoverEmptyState.isVisible = true
        }
    }

    private fun hideEmptyAndOfflineState(b: FragmentDiscoverBinding) {
        b.discoverEmptyState.isVisible = false
        b.discoverOfflineLayout.root.isVisible = false
    }

    private fun startSkeletonPulse() {
        val b = binding ?: return
        val target = b.discoverLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.discoverLoadingLayout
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

    private fun updateDiscoverTrendingCharts(allTracks: List<OnlineTrack>, isExpanded: Boolean) {
        val b = binding ?: return
        b.discoverTrendingSection.isVisible = allTracks.isNotEmpty()
        val tracksToShow = if (isExpanded) allTracks.take(20) else allTracks.take(5)
        b.discoverTrendingToggleContainer.isVisible = allTracks.size > 5
        if (isExpanded) {
            b.discoverTrendingToggleBtn.setText(R.string.home_show_top_5)
        } else {
            b.discoverTrendingToggleBtn.setText(R.string.home_show_top_20)
        }

        val targetRotation = if (isExpanded) 180f else 0f
        b.discoverTrendingToggleChevron.animate()
            .rotation(targetRotation)
            .setDuration(250)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .start()

        nationalTrendingAdapter?.submitList(tracksToShow)
    }

    private fun stopSkeletonPulse() {
        skeletonAnimator?.cancel()
        val b = binding ?: return
        val target = b.discoverLoadingLayout.findViewById<View>(R.id.skeleton_root) ?: b.discoverLoadingLayout
        target.alpha = 1.0f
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
        discoverModel.saveHomeScrollY(binding.discoverHomeScroll.scrollY)
        discoverModel.saveAllResultsScrollY(binding.discoverResultsScroll.scrollY)
        discoverModel.artistsRecyclerState =
            binding.discoverArtistsTabRecycler.layoutManager?.onSaveInstanceState()
        discoverModel.songsRecyclerState =
            binding.discoverSongsTabRecycler.layoutManager?.onSaveInstanceState()
        lastRenderedSearchResult = null
        scrollToTopController?.detach()
        scrollToTopController = null
        attachedScrollTarget = null
        super.onDestroyBinding(binding)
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
        binding.discoverArtistsTabRecycler.adapter = null
        binding.discoverSongsTabRecycler.adapter = null
        binding.discoverRecycler.adapter = null
        binding.resultsRelatedArtistsRecycler.adapter = null
        binding.recentArtistsRecycler.adapter = null
        binding.discoverMoodsRecycler.adapter = null
        binding.genresRecycler.adapter = null
        binding.discoverTrendingRecycler.adapter = null
        allTrackAdapter = null
        nationalTrendingAdapter = null
        relatedArtistsAdapter = null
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
        stopSkeletonPulse()
        skeletonAnimator = null
    }
}
