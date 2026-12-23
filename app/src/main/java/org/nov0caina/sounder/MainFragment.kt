/*
 * Copyright (c) 2021 Auxio Project
 * MainFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import com.google.android.material.R as MR
import com.google.android.material.bottomsheet.BackportBottomSheetBehavior
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.MaterialFadeThrough
import com.leinardi.android.speeddial.SpeedDialActionItem
import com.leinardi.android.speeddial.SpeedDialView
import dagger.hilt.android.AndroidEntryPoint
import java.lang.reflect.Method
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.launch
import org.nov0caina.sounder.databinding.FragmentMainBinding
import org.nov0caina.sounder.detail.DetailViewModel
import org.nov0caina.sounder.detail.Show
import org.nov0caina.sounder.home.HomeViewModel
import org.nov0caina.sounder.home.Outer
import org.nov0caina.sounder.list.ListViewModel
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.PlaylistMessage
import org.nov0caina.sounder.online.cache.OfflineNoticeAnchor
import org.nov0caina.sounder.online.cache.OfflineNotificationPolicy
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.playback.OpenPanel
import org.nov0caina.sounder.playback.PlaybackBarFragment
import org.nov0caina.sounder.playback.PlaybackBottomSheetBehavior
import org.nov0caina.sounder.playback.PlaybackDecision
import org.nov0caina.sounder.playback.PlaybackPanelFragment
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.queue.QueueBottomSheetBehavior
import org.nov0caina.sounder.playback.queue.QueueFragment
import org.nov0caina.sounder.playback.state.PlaybackError
import org.nov0caina.sounder.playback.ui.PlaybackBarGlassPolicy
import org.nov0caina.sounder.ui.BottomNavTabPolicy
import org.nov0caina.sounder.ui.SearchTabReselectAction
import org.nov0caina.sounder.ui.DialogAwareNavigationListener
import org.nov0caina.sounder.ui.ExploreNavHostOwner
import org.nov0caina.sounder.ui.MainEventDispatchPolicy
import org.nov0caina.sounder.ui.ScrollableToTop
import org.nov0caina.sounder.online.ui.DiscoverFragment
import org.nov0caina.sounder.ui.UISettings
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.collect
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.context
import org.nov0caina.sounder.util.coordinatorLayoutBehavior
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.getDimen
import org.nov0caina.sounder.util.getSystemServiceCompat
import org.nov0caina.sounder.util.lazyReflectedMethod
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast
import org.nov0caina.sounder.util.unlikelyToBeNull
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.playlist.m3u.M3U
import timber.log.Timber as L

/**
 * A wrapper around the home fragment that shows the playback fragment and high-level navigation.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class MainFragment :
    ViewBindingFragment<FragmentMainBinding>(),
    SpeedDialView.OnActionSelectedListener,
    ExploreNavHostOwner {
    private val musicModel: MusicViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val homeModel: HomeViewModel by activityViewModels()
    private val listModel: ListViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private var sheetBackCallback: SheetBackPressedCallback? = null
    private var detailBackCallback: DetailBackPressedCallback? = null
    private var selectionBackCallback: SelectionBackPressedCallback? = null
    private var speedDialBackCallback: SpeedDialBackPressedCallback? = null
    private var tabRootBackCallback: TabRootBackPressedCallback? = null
    private var navigationListener: DialogAwareNavigationListener? = null
    private var activeTabGraphId: Int = R.id.tab_home_graph
    private var activeNavController: NavController? = null
    private val destinationChangedListener =
        NavController.OnDestinationChangedListener { controller, destination, _ ->
            updateBottomNavSelection(controller, destination)
        }
    private var isUpdatingBottomNav = false
    private var lastSearchTabReselectUptimeMs: Long = 0L
    private var elevationNormal = 0f
    private var normalCornerSize = 0f
    private var maxScaleXDistance = 0f
    private var lastDualPaneQueueTopRightCorner = Float.NaN
    private var sheetRising: Boolean? = null
    private var lastKnownOnlineState: Boolean? = null
    private var playbackSheetCallback: BackportBottomSheetBehavior.BottomSheetCallback? = null
    private var queueSheetCallback: BackportBottomSheetBehavior.BottomSheetCallback? = null
    private var sheetLayoutListener: View.OnLayoutChangeListener? = null
    private var pendingImportTarget: Playlist? = null
    private val getContentLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            val target = pendingImportTarget
            pendingImportTarget = null
            if (uri == null) {
                L.w("No URI returned from file picker")
                return@registerForActivityResult
            }

            L.d("Received playlist URI $uri")
            musicModel.importPlaylist(uri, target)
        }
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var streamingCacheManager: StreamingCacheManager
    @Inject lateinit var downloadManager: DownloadManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            activeTabGraphId = savedInstanceState.getInt(KEY_ACTIVE_TAB_GRAPH, R.id.tab_home_graph)
        }
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB_GRAPH, activeTabGraphId)
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentMainBinding.inflate(inflater)

    @SuppressLint("PrivateResource")
    override fun onBindingCreated(binding: FragmentMainBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        playbackSheetBehavior.uiSettings = uiSettings
        playbackSheetBehavior.makeBackgroundDrawable(requireContext())
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
        queueSheetBehavior?.uiSettings = uiSettings

        elevationNormal = binding.context.getDimen(MR.dimen.m3_sys_elevation_level1)

        // Currently all back press callbacks are handled in MainFragment, as it's not guaranteed
        // that instantiating these callbacks in their respective fragments would result in the
        // correct order.
        sheetBackCallback =
            SheetBackPressedCallback(
                playbackSheetBehavior = playbackSheetBehavior,
                queueSheetBehavior = queueSheetBehavior,
                onVisualUpdate = ::syncSheetVisualState,
            )
        val detailBackCallback =
            DetailBackPressedCallback(detailModel).also { detailBackCallback = it }
        val selectionBackCallback =
            SelectionBackPressedCallback(listModel).also { selectionBackCallback = it }
        speedDialBackCallback = SpeedDialBackPressedCallback()
        tabRootBackCallback = TabRootBackPressedCallback()

        navigationListener = DialogAwareNavigationListener(::onExploreNavigate)
        initPersistentTabHosts()
        registerOverlayBackCallbacks()

        if (playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED) {
            ensurePlaybackPanelAttached(binding)
        }
        if (queueSheetBehavior?.state == BackportBottomSheetBehavior.STATE_EXPANDED) {
            ensureQueueAttached(binding)
        }

        // --- UI SETUP ---
        val context = requireActivity()
        lastDualPaneQueueTopRightCorner = Float.NaN

        // Send meaningful accessibility events for bottom sheets
        ViewCompat.setAccessibilityPaneTitle(
            binding.playbackSheet,
            context.getString(R.string.lbl_playback),
        )
        ViewCompat.setAccessibilityPaneTitle(
            binding.queueSheet,
            context.getString(R.string.lbl_queue),
        )

        if (queueSheetBehavior != null) {
            // In portrait mode, set up click listeners on the stacked sheets.
            L.d("Configuring stacked bottom sheets")
            unlikelyToBeNull(binding.queueHandleWrapper).setOnClickListener {
                playbackModel.openQueue()
            }
        } else {
            // Dual-pane mode, manually style the static queue sheet.
            L.d("Configuring dual-pane bottom sheet")
            binding.queueSheet.apply {
                // Emulate the elevated bottom sheet style.
                background =
                    MaterialShapeDrawable.createWithElevationOverlay(context).apply {
                        shapeAppearanceModel =
                            ShapeAppearanceModel.builder(
                                    context,
                                    MR.style.ShapeAppearance_Material3_Corner_ExtraLarge,
                                    MR.style.ShapeAppearanceOverlay_Material3_Corner_Top,
                                )
                                .build()
                        fillColor = context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
                    }
            }
        }

        normalCornerSize = playbackSheetBehavior.sheetBackgroundDrawable.topLeftCornerResolvedSize
        val glassSurfaceColor = context.getAttrColorCompat(MR.attr.colorSurfaceContainerLow).defaultColor
        val navBackground = MaterialShapeDrawable().apply {
            fillColor = ColorStateList.valueOf(glassSurfaceColor)
            alpha = 0
            elevation = 6f
        }
        binding.mainBottomNav.background = navBackground
        val backdropBlur = binding.mainBackdropBlur
        backdropBlur.backdropSource = binding.mainContentContainer
        binding.mainContentContainer.onContentChangedListener = {
            backdropBlur.markBackdropDirty()
        }
        playbackSheetBehavior.sheetBackgroundDrawable.alpha =
            PlaybackBarGlassPolicy.sheetBackgroundAlpha(0f, hasBackdropBlur = true)
        maxScaleXDistance =
            context.getDimen(MR.dimen.m3_back_progress_bottom_container_max_scale_x_distance)

        binding.playbackSheet.elevation = 0f
        binding.playbackSheet.translationZ = 0f

        binding.mainScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.sheetScrim.setOnClickListener { binding.homeNewPlaylistFab.close() }
        binding.homeShuffleFab.setOnClickListener { playbackModel.shuffleAll() }
        binding.homeNewPlaylistFab.apply {
            inflate(R.menu.new_playlist_actions)
            setOnActionSelectedListener(this@MainFragment)
            setChangeListener(::updateSpeedDial)
        }

        binding.mainBottomNav?.post {
            val navHeight = binding.mainBottomNav?.height ?: 0
            playbackSheetBehavior.additionalBottomOffset = navHeight
            binding.playbackSheet.requestApplyInsets()

            val fabLp = binding.mainFabContainer.layoutParams as? ViewGroup.MarginLayoutParams
            if (fabLp != null) {
                fabLp.bottomMargin = navHeight
                binding.mainFabContainer.layoutParams = fabLp
            }
            syncSheetVisualState()
        }

        val pSheetCallback =
            object : BackportBottomSheetBehavior.BottomSheetCallback() {
                override fun onStateChanged(bottomSheet: View, newState: Int) {
                    val b = this@MainFragment.binding ?: return
                    if (
                        newState == BackportBottomSheetBehavior.STATE_DRAGGING ||
                            newState == BackportBottomSheetBehavior.STATE_EXPANDED
                    ) {
                        ensurePlaybackPanelAttached(b)
                    }
                    syncSheetVisualState()
                }

                override fun onSlide(bottomSheet: View, slideOffset: Float) {
                    syncSheetVisualState()
                }

                override fun onLayout(bottomSheet: View) {
                    syncSheetVisualState()
                }
            }
        playbackSheetCallback = pSheetCallback
        playbackSheetBehavior.addBottomSheetCallback(pSheetCallback)

        if (queueSheetBehavior != null) {
            val qSheetCallback =
                object : BackportBottomSheetBehavior.BottomSheetCallback() {
                    override fun onStateChanged(bottomSheet: View, newState: Int) {
                        val b = this@MainFragment.binding ?: return
                        if (
                            newState == BackportBottomSheetBehavior.STATE_DRAGGING ||
                                newState == BackportBottomSheetBehavior.STATE_EXPANDED
                        ) {
                            ensureQueueAttached(b)
                        }
                        syncSheetVisualState()
                    }

                    override fun onSlide(bottomSheet: View, slideOffset: Float) {
                        syncSheetVisualState()
                    }

                    override fun onLayout(bottomSheet: View) {
                        syncSheetVisualState()
                    }
                }
            queueSheetCallback = qSheetCallback
            queueSheetBehavior.addBottomSheetCallback(qSheetCallback)
        }

        val layoutListener =
            View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSheetVisualState() }
        sheetLayoutListener = layoutListener
        binding.mainBottomNav.addOnLayoutChangeListener(layoutListener)

        binding.mainBottomNav?.setOnItemSelectedListener { item ->
            if (isUpdatingBottomNav) return@setOnItemSelectedListener true
            val targetGraphId = BottomNavTabPolicy.graphIdForNavItem(item.itemId)
                ?: return@setOnItemSelectedListener false
            switchToPrimaryTab(targetGraphId)
            true
        }

        binding.mainBottomNav?.setOnItemReselectedListener { item ->
            val targetGraphId = BottomNavTabPolicy.graphIdForNavItem(item.itemId)
                ?: return@setOnItemReselectedListener
            val host = currentTabNavHost(targetGraphId) ?: return@setOnItemReselectedListener
            val navController = host.navController
            val rootDestId = BottomNavTabPolicy.rootDestinationIdForGraph(targetGraphId)
                ?: return@setOnItemReselectedListener
            val isAtRoot = navController.currentDestination?.id == rootDestId
            if (targetGraphId == R.id.tab_discover_graph) {
                val nowMs = SystemClock.uptimeMillis()
                val isRapidDoubleTap =
                    BottomNavTabPolicy.isRapidSearchReselect(lastSearchTabReselectUptimeMs, nowMs)
                val discover = host.childFragmentManager.primaryNavigationFragment as? DiscoverFragment
                val action =
                    BottomNavTabPolicy.resolveSearchTabReselectAction(
                        isAtDiscoverRoot = isAtRoot,
                        hasActiveQuery = discover?.hasActiveSearchOrCategory() == true,
                        isResultsAtTop = discover?.isActiveResultsAtTop() == true,
                        isRapidDoubleTap = isRapidDoubleTap,
                    )
                when (action) {
                    SearchTabReselectAction.POP_TO_DISCOVER -> {
                        lastSearchTabReselectUptimeMs = nowMs
                        navController.popBackStack(rootDestId, false)
                    }
                    SearchTabReselectAction.EXIT_TO_DISCOVER_HOME -> {
                        lastSearchTabReselectUptimeMs = 0L
                        discover?.clearSearchIfActive()
                    }
                    SearchTabReselectAction.SCROLL_TO_TOP -> {
                        lastSearchTabReselectUptimeMs =
                            if (discover?.hasActiveSearchOrCategory() == true) nowMs else 0L
                        discover?.scrollToTop()
                    }
                }
                return@setOnItemReselectedListener
            }
            if (!isAtRoot) {
                navController.popBackStack(rootDestId, false)
            } else {
                (host.childFragmentManager.primaryNavigationFragment as? ScrollableToTop)
                    ?.scrollToTop()
            }
        }

        activeNavController?.let { controller ->
            updateBottomNavSelection(controller, controller.currentDestination)
        }

        forceHideAllFabs()
        updateSpeedDial(false)
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )

        // --- VIEWMODEL SETUP ---
        // This has to be done here instead of the playback panel to make sure that it's prioritized
        // by StateFlow over any detail fragment.
        // FIXME: This is a consequence of sharing events across several consumers. There has to be
        //  a better way of doing this.
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collect(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)
        collectImmediately(detailModel.editedPlaylist, detailBackCallback::invalidateEnabled)
        collectImmediately(homeModel.showOuter.flow, ::handleShowOuter)
        collectImmediately(homeModel.currentTabType, ::updateCurrentTab)
        collectImmediately(homeModel.songList, homeModel.isFastScrolling, ::updateFab)
        collectImmediately(musicModel.indexingState, ::updateIndexerState)
        collectImmediately(listModel.selected, selectionBackCallback::invalidateEnabled)
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.openPanel.flow, ::handlePanel)
        collect(playbackModel.offlinePlaybackWarning.flow) {
            if (it != null) {
                playbackModel.offlinePlaybackWarning.consume()
                showOfflinePlaybackSnackbar()
            }
        }
        collect(playbackModel.playbackError.flow) { error ->
            if (error != null) {
                playbackModel.playbackError.consume()
                showPlaybackErrorSnackbar(error)
            }
        }

        // Monitor network connectivity transitions for contextual Offline Backup banner
        lastKnownOnlineState = NetworkUtil.isConnected(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            NetworkUtil.observeConnectivity(requireContext()).collect { isNowOnline ->
                val wasOnline = lastKnownOnlineState ?: isNowOnline
                lastKnownOnlineState = isNowOnline
                if (wasOnline && !isNowOnline) {
                    handleConnectivityLost()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Once we add the destination change callback, we will receive another initialization call,
        // so handle that by resetting the flag.
        activeNavController?.let { controller ->
            navigationListener?.attach(controller)
        }
        syncSheetVisualState()
    }

    override fun onStop() {
        super.onStop()
        activeNavController?.let { controller ->
            navigationListener?.release(controller)
        }
    }

    override fun onDestroyBinding(binding: FragmentMainBinding) {
        super.onDestroyBinding(binding)
        activeNavController?.removeOnDestinationChangedListener(destinationChangedListener)
        activeNavController = null
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as? PlaybackBottomSheetBehavior
        playbackSheetCallback?.let { playbackSheetBehavior?.removeBottomSheetCallback(it) }
        playbackSheetCallback = null
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as? QueueBottomSheetBehavior
        queueSheetCallback?.let { queueSheetBehavior?.removeBottomSheetCallback(it) }
        queueSheetCallback = null
        sheetLayoutListener?.let {
            binding.mainBottomNav.removeOnLayoutChangeListener(it)
        }
        sheetLayoutListener = null
        lastDualPaneQueueTopRightCorner = Float.NaN
        binding.mainBottomNav?.setOnItemSelectedListener(null)
        binding.mainBottomNav?.setOnItemReselectedListener(null)
        lastSearchTabReselectUptimeMs = 0L
        binding.mainContentContainer.onContentChangedListener = null
        binding.mainBackdropBlur.backdropSource = null
        tabRootBackCallback?.remove()
        speedDialBackCallback?.remove()
        sheetBackCallback?.remove()
        detailBackCallback?.remove()
        selectionBackCallback?.remove()
        tabRootBackCallback = null
        speedDialBackCallback = null
        sheetBackCallback = null
        detailBackCallback = null
        selectionBackCallback = null
        navigationListener = null
        binding.homeNewPlaylistFab.setChangeListener(null)
        binding.homeNewPlaylistFab.setOnActionSelectedListener(null)
    }

    private fun syncSheetVisualState() {
        val binding = binding ?: return
        if (binding.playbackSheet.width <= 0 || binding.mainLayout.height <= 0) return

        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?

        val rawPlaybackOffset = playbackSheetBehavior.calculateSlideOffset()
        val playbackRatio = if (rawPlaybackOffset.isFinite()) max(rawPlaybackOffset, 0f) else 0f
        if (
            playbackRatio > 0.01f ||
                playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_DRAGGING ||
                playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED ||
                (playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_SETTLING &&
                    playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED)
        ) {
            ensurePlaybackPanelAttached(binding)
        }
        // Stupid hack to prevent you from sliding the sheet up without closing the speed
        // dial. Filtering out ACTION_MOVE events will cause back gestures to close the
        // speed dial, which is super finicky behavior.
        val rising = playbackRatio > 0f
        if (rising != sheetRising) {
            sheetRising = rising
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }

        val playbackOutRatio = 1 - min(playbackRatio * 2, 1f)
        val playbackInRatio = max(playbackRatio - 0.5f, 0f) * 2

        val playbackMaxXScaleDelta = maxScaleXDistance / binding.playbackSheet.width
        val playbackEdgeRatio = max(playbackRatio - 0.9f, 0f) / 0.1f
        val playbackBackRatio =
            if (playbackMaxXScaleDelta > 0f && playbackMaxXScaleDelta.isFinite()) {
                max(1 - ((1 - binding.playbackSheet.scaleX) / playbackMaxXScaleDelta), 0f)
            } else {
                1f
            }
        val playbackLastStretchRatio = min(playbackEdgeRatio * playbackBackRatio, 1f)
        binding.mainSheetScrim.alpha = playbackLastStretchRatio
        val bottomNav = binding.mainBottomNav
        val bottomNavAlpha = 1f - min(playbackRatio * 2f, 1f)
        if (abs(bottomNav.alpha - bottomNavAlpha) > 0.005f) {
            bottomNav.alpha = bottomNavAlpha
        }
        val bottomNavInvisible = bottomNav.alpha == 0f
        if (bottomNav.isInvisible != bottomNavInvisible) {
            bottomNav.isInvisible = bottomNavInvisible
        }

        val sheetBg = playbackSheetBehavior.sheetBackgroundDrawable
        val currentCornerSize = normalCornerSize * (1 - playbackLastStretchRatio)
        if (abs(sheetBg.topLeftCornerResolvedSize - currentCornerSize) > 0.01f) {
            sheetBg.shapeAppearanceModel =
                sheetBg.shapeAppearanceModel
                    .toBuilder()
                    .setTopLeftCornerSize(currentCornerSize)
                    .setTopRightCornerSize(currentCornerSize)
                    .setBottomLeftCornerSize(0f)
                    .setBottomRightCornerSize(0f)
                    .build()
        }
        val backdropBlur = binding.mainBackdropBlur
        val targetSheetAlpha =
            PlaybackBarGlassPolicy.sheetBackgroundAlpha(playbackRatio, hasBackdropBlur = true)
        if (sheetBg.alpha != targetSheetAlpha) {
            sheetBg.alpha = targetSheetAlpha
        }
        binding.exploreNavHost.isInvisible = playbackLastStretchRatio == 1f
        val targetTranslationZ =
            PlaybackBarGlassPolicy.sheetTranslationZ(
                playbackRatio = playbackRatio,
                playbackLastStretchRatio = playbackLastStretchRatio,
                elevationNormal = elevationNormal,
                hasBackdropBlur = true,
            )
        if (abs(binding.playbackSheet.translationZ - targetTranslationZ) > 0.01f) {
            binding.playbackSheet.translationZ = targetTranslationZ
        }

        val sheetVisible =
            playbackModel.song.value != null &&
                playbackSheetBehavior.state != BackportBottomSheetBehavior.STATE_HIDDEN &&
                binding.playbackSheet.top < binding.mainLayout.height
        val bottomNavTop = bottomNav.top.takeIf { it > 0 } ?: binding.mainLayout.height
        val bottomNavVisible =
            bottomNav.isVisible && bottomNav.alpha > 0f && bottomNavTop < binding.mainLayout.height
        val isPlaybackGlassActive =
            PlaybackBarGlassPolicy.isGlassActive(playbackRatio, sheetVisible)
        val isBottomNavGlassActive =
            PlaybackBarGlassPolicy.isBottomNavGlassActive(
                bottomNavVisible = bottomNavVisible,
                sheetVisible = sheetVisible,
                sheetTop = binding.playbackSheet.top,
                bottomNavTop = bottomNavTop,
            )
        val showBackdropBlur = isPlaybackGlassActive || isBottomNavGlassActive

        if (showBackdropBlur) {
            val targetTop =
                when {
                    isPlaybackGlassActive && bottomNavVisible ->
                        min(binding.playbackSheet.top, bottomNavTop)
                    isPlaybackGlassActive -> binding.playbackSheet.top
                    else -> bottomNavTop
                }
            val targetRadius = if (isPlaybackGlassActive) currentCornerSize else 0f
            val targetScaleX = if (isPlaybackGlassActive) binding.playbackSheet.scaleX else 1f
            if (backdropBlur.isInvisible) {
                backdropBlur.isInvisible = false
            }
            if (abs(backdropBlur.translationY - targetTop.toFloat()) > 0.5f) {
                backdropBlur.translationY = targetTop.toFloat()
            }
            backdropBlur.cornerRadiusPx = targetRadius
            backdropBlur.scaleX = targetScaleX
            backdropBlur.pivotX = binding.playbackSheet.pivotX
            backdropBlur.alpha = 1f
            binding.mainContentContainer.blurBandTopY = targetTop
            backdropBlur.refreshBackdrop(forceGeometryCheck = true)
        } else {
            binding.mainContentContainer.blurBandTopY = Int.MAX_VALUE
            if (!backdropBlur.isInvisible) {
                backdropBlur.isInvisible = true
            }
        }

        val isNavCovered =
            (sheetVisible && binding.playbackSheet.top < bottomNavTop) || showBackdropBlur
        val targetNavBgAlpha =
            if (isNavCovered) 0 else PlaybackBarGlassPolicy.FROSTED_GLASS_ALPHA
        val navBg = bottomNav.background
        if (navBg != null && navBg.alpha != targetNavBgAlpha) {
            navBg.alpha = targetNavBgAlpha
        }

        if (queueSheetBehavior != null) {
            val rawQueueOffset = queueSheetBehavior.calculateSlideOffset()
            val queueRatio = if (rawQueueOffset.isFinite()) max(rawQueueOffset, 0f) else 0f
            if (
                queueRatio > 0.01f ||
                    queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_DRAGGING ||
                    queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED ||
                    (queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_SETTLING &&
                        queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED)
            ) {
                ensureQueueAttached(binding)
            }
            val queueInRatio = max(queueRatio - 0.5f, 0f) * 2

            val queueSheetWidth = binding.queueSheet.width
            val queueMaxXScaleDelta = if (queueSheetWidth > 0) maxScaleXDistance / queueSheetWidth else 0f
            val queueBackRatio =
                if (queueMaxXScaleDelta > 0f && queueMaxXScaleDelta.isFinite()) {
                    max(1 - ((1 - binding.queueSheet.scaleX) / queueMaxXScaleDelta), 0f)
                } else {
                    1f
                }

            val queueEdgeRatio = max(queueRatio - 0.9f, 0f) / 0.1f

            val queueBarEdgeRatio = max(queueEdgeRatio - 0.5f, 0f) * 2
            val queueBarBackRatio = max(queueBackRatio - 0.5f, 0f) * 2
            val queueBarRatio = min(queueBarEdgeRatio * queueBarBackRatio, 1f)

            val queuePanelEdgeRatio = min(queueEdgeRatio * 2, 1f)
            val queuePanelBackRatio = min(queueBackRatio * 2, 1f)
            val queuePanelRatio = 1 - min(queuePanelEdgeRatio * queuePanelBackRatio, 1f)

            binding.playbackBarFragment.alpha = max(playbackOutRatio, queueBarRatio)
            binding.playbackPanelFragment.alpha = min(playbackInRatio, queuePanelRatio)
            binding.queueFragment.alpha = queueInRatio

            if (playbackModel.song.value != null) {
                // Playback sheet intercepts queue sheet touch events, prevent that from
                // occurring by disabling dragging whenever the queue sheet is expanded.
                playbackSheetBehavior.isDraggable =
                    queueSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED
            }
        } else {
            // No queue sheet, fade normally based on the playback sheet
            binding.playbackBarFragment.alpha = playbackOutRatio
            binding.playbackPanelFragment.alpha = playbackInRatio
            val targetTopRightCorner = normalCornerSize * (1 - playbackLastStretchRatio)
            if (
                lastDualPaneQueueTopRightCorner.isNaN() ||
                    abs(lastDualPaneQueueTopRightCorner - targetTopRightCorner) > 0.01f
            ) {
                lastDualPaneQueueTopRightCorner = targetTopRightCorner
                (binding.queueSheet.background as MaterialShapeDrawable).shapeAppearanceModel =
                    ShapeAppearanceModel.builder()
                        .setTopLeftCornerSize(normalCornerSize)
                        .setTopRightCornerSize(targetTopRightCorner)
                        .build()
            }
        }
        // Fade out the playback bar as the panel expands.
        binding.playbackBarFragment.apply {
            // Prevent interactions when the playback bar fully fades out.
            isInvisible = alpha == 0f
        }

        // Prevent interactions when the playback panel fully fades out.
        binding.playbackPanelFragment.isInvisible = binding.playbackPanelFragment.alpha == 0f

        binding.queueSheet.apply {
            // Queue sheet (not queue content) should fade out with the playback panel.
            alpha = playbackInRatio
            // Prevent interactions when the queue sheet fully fades out.
            binding.queueSheet.isInvisible = alpha == 0f
        }

        // Prevent interactions when the queue content fully fades out.
        binding.queueFragment.isInvisible = binding.queueFragment.alpha == 0f

        if (playbackModel.song.value == null) {
            // Sometimes lingering drags can un-hide the playback sheet even when we intend to
            // hide it, make sure we keep it hidden.
            tryHideAllSheets()
        }

        requireNotNull(sheetBackCallback) { "SheetBackPressedCallback was not available" }
            .invalidateEnabled()

        syncFabContainerVisibility(binding)
    }

    private fun syncFabContainerVisibility(binding: FragmentMainBinding) {
        // Stop the FrameLayout containing the fabs from eating touch events elsewhere
        binding.mainFabContainer.isVisible =
            binding.homeNewPlaylistFab.mainFab.isVisible ||
                binding.homeNewPlaylistFab.mainFab.isOrWillBeShown ||
                binding.homeShuffleFab.isVisible ||
                binding.homeShuffleFab.isOrWillBeShown
    }

    override fun onActionSelected(actionItem: SpeedDialActionItem): Boolean {
        when (actionItem.id) {
            R.id.action_new_playlist -> {
                L.d("Creating playlist")
                musicModel.createPlaylist()
            }
            R.id.action_import_playlist -> {
                L.d("Importing playlist")
                musicModel.importPlaylist()
            }
            else -> {}
        }
        // Returning false to close the speed dial results in no animation, manually close instead.
        // Adapted from Material Files: https://github.com/zhanghai/MaterialFiles
        requireBinding().homeNewPlaylistFab.close()
        return true
    }

    private fun onExploreNavigate() {
        val binding = requireBinding()
        listModel.dropSelection()
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            homeModel.currentTabType.value,
        )
        activeNavController?.let { controller ->
            updateBottomNavSelection(controller, controller.currentDestination)
        }
    }

    private fun updateBottomNavSelection(navController: NavController, destination: NavDestination?) {
        tabRootBackCallback?.invalidateEnabled(destination?.id)
        val targetTabId =
            BottomNavTabPolicy.resolveBottomNavTabId(navController, destination)
                ?: BottomNavTabPolicy.navItemIdForGraph(activeTabGraphId).takeIf {
                    destination !is androidx.navigation.FloatingWindow &&
                        !BottomNavTabPolicy.isDialogDestination(destination?.id)
                }
                ?: return

        val nav = binding?.mainBottomNav ?: return
        if (nav.selectedItemId != targetTabId) {
            isUpdatingBottomNav = true
            nav.selectedItemId = targetTabId
            isUpdatingBottomNav = false
        }
    }

    override fun currentExploreNavController(): NavController? = activeNavController

    override fun ensureOnlineNavController(): NavController? {
        val targetGraph = BottomNavTabPolicy.targetGraphForCrossTabOnlineNavigation(activeTabGraphId)
        return if (targetGraph != null) {
            switchToPrimaryTab(targetGraph)
        } else {
            currentExploreNavController()
        }
    }

    override fun ensureLibraryNavController(): NavController? {
        val targetGraph = BottomNavTabPolicy.targetGraphForCrossTabLocalNavigation(activeTabGraphId)
        return if (targetGraph != null) {
            switchToPrimaryTab(targetGraph)
        } else {
            currentExploreNavController()
        }
    }

    override fun switchToPrimaryTab(targetGraphId: Int, popToRoot: Boolean): NavController? {
        if (targetGraphId != activeTabGraphId) {
            lastSearchTabReselectUptimeMs = 0L
        }
        val outgoingHost = currentTabNavHost(activeTabGraphId)
        val outgoingNav = outgoingHost?.navController
        while (outgoingNav?.currentDestination is androidx.navigation.FloatingWindow) {
            if (!outgoingNav.popBackStack()) break
        }
        val rootDestId = BottomNavTabPolicy.rootDestinationIdForGraph(targetGraphId)

        if (targetGraphId == activeTabGraphId && outgoingHost != null) {
            if (popToRoot && rootDestId != null && outgoingNav != null && outgoingNav.currentDestination?.id != rootDestId) {
                outgoingNav.popBackStack(rootDestId, false)
            }
            return outgoingHost.navController
        }

        if (childFragmentManager.isStateSaved) {
            return outgoingNav
        }

        detachNavControllerListeners()

        val tag = tabTagForGraph(targetGraphId)
        var incomingHost = childFragmentManager.findFragmentByTag(tag) as? NavHostFragment
        val createdNew = incomingHost == null
        if (incomingHost == null) {
            incomingHost = NavHostFragment()
        }

        childFragmentManager.commitNow {
            setReorderingAllowed(true)
            if (outgoingHost != null && outgoingHost !== incomingHost) {
                hide(outgoingHost)
                setMaxLifecycle(outgoingHost, Lifecycle.State.STARTED)
            }
            if (createdNew) {
                add(R.id.explore_nav_host, incomingHost, tag)
            } else {
                show(incomingHost)
            }
            setMaxLifecycle(incomingHost, Lifecycle.State.RESUMED)
            setPrimaryNavigationFragment(incomingHost)
        }

        val incomingNav = incomingHost.navController
        if (incomingNav.currentDestination == null) {
            val graph =
                incomingNav.navInflater.inflate(R.navigation.inner).apply {
                    setStartDestination(targetGraphId)
                }
            incomingNav.graph = graph
        }
        if (popToRoot && rootDestId != null && incomingNav.currentDestination?.id != rootDestId) {
            incomingNav.popBackStack(rootDestId, false)
        }

        activeTabGraphId = targetGraphId
        attachNavControllerListeners(incomingNav)

        if (createdNew) {
            registerOverlayBackCallbacks()
        }

        listModel.dropSelection()
        binding?.let { b ->
            updateFabVisibility(
                b,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }
        updateBottomNavSelection(incomingNav, incomingNav.currentDestination)
        return incomingNav
    }

    private fun initPersistentTabHosts() {
        val activeTag = tabTagForGraph(activeTabGraphId)
        var activeHost = childFragmentManager.findFragmentByTag(activeTag) as? NavHostFragment
        val createdNew = activeHost == null
        if (activeHost == null) {
            if (childFragmentManager.isStateSaved) return
            activeHost = NavHostFragment()
        }

        val otherHosts =
            PRIMARY_TAB_GRAPHS.mapNotNull { graphId ->
                if (graphId == activeTabGraphId) {
                    null
                } else {
                    childFragmentManager.findFragmentByTag(tabTagForGraph(graphId)) as? NavHostFragment
                }
            }

        if (createdNew || otherHosts.any { !it.isHidden } || activeHost.isHidden ||
            childFragmentManager.primaryNavigationFragment !== activeHost
        ) {
            if (!childFragmentManager.isStateSaved) {
                childFragmentManager.commitNow {
                    setReorderingAllowed(true)
                    for (other in otherHosts) {
                        if (!other.isHidden) {
                            hide(other)
                        }
                        setMaxLifecycle(other, Lifecycle.State.STARTED)
                    }
                    if (createdNew) {
                        add(R.id.explore_nav_host, activeHost, activeTag)
                    } else if (activeHost.isHidden) {
                        show(activeHost)
                    }
                    setMaxLifecycle(activeHost, Lifecycle.State.RESUMED)
                    setPrimaryNavigationFragment(activeHost)
                }
            }
        }

        val navController = activeHost.navController
        if (navController.currentDestination == null) {
            val graph =
                navController.navInflater.inflate(R.navigation.inner).apply {
                    setStartDestination(activeTabGraphId)
                }
            navController.graph = graph
        }
        attachNavControllerListeners(navController)
    }

    private fun attachNavControllerListeners(navController: NavController) {
        if (activeNavController !== navController) {
            detachNavControllerListeners()
            activeNavController = navController
            navController.addOnDestinationChangedListener(destinationChangedListener)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                navigationListener?.attach(navController)
            }
        }
    }

    private fun detachNavControllerListeners() {
        val prev = activeNavController ?: return
        prev.removeOnDestinationChangedListener(destinationChangedListener)
        navigationListener?.release(prev)
        activeNavController = null
    }

    private fun registerOverlayBackCallbacks() {
        val dispatcher = requireActivity().onBackPressedDispatcher
        listOfNotNull(
                tabRootBackCallback,
                speedDialBackCallback,
                selectionBackCallback,
                detailBackCallback,
                sheetBackCallback,
            )
            .forEach { callback ->
                callback.remove()
                dispatcher.addCallback(viewLifecycleOwner, callback)
            }
    }

    private fun currentTabNavHost(graphId: Int = activeTabGraphId): NavHostFragment? =
        childFragmentManager.findFragmentByTag(tabTagForGraph(graphId)) as? NavHostFragment

    private fun tabTagForGraph(graphId: Int): String =
        when (graphId) {
            R.id.tab_home_graph -> TAG_TAB_HOME
            R.id.tab_discover_graph -> TAG_TAB_DISCOVER
            R.id.tab_library_graph -> TAG_TAB_LIBRARY
            else -> TAG_TAB_HOME
        }

    private fun updateCurrentTab(tabType: MusicType) {
        val binding = requireBinding()
        updateFabVisibility(
            binding,
            homeModel.songList.value,
            homeModel.isFastScrolling.value,
            tabType,
        )
    }

    private fun updateIndexerState(state: IndexingState?) {
        if (state is IndexingState.Completed && state.error == null) {
            L.d("Received ok response")
            val binding = requireBinding()
            updateFabVisibility(
                binding,
                homeModel.songList.value,
                homeModel.isFastScrolling.value,
                homeModel.currentTabType.value,
            )
        }
    }

    private fun updateFab(songs: List<Song>, isFastScrolling: Boolean) {
        val binding = requireBinding()
        updateFabVisibility(binding, songs, isFastScrolling, homeModel.currentTabType.value)
    }

    private fun updateFabVisibility(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
        tabType: MusicType,
    ) {
        // If there are no songs, it's likely that the library has not been loaded, so
        // displaying the shuffle FAB makes no sense. We also don't want the fast scroll
        // popup to overlap with the FAB, so we hide the FAB when fast scrolling too.
        if (shouldHideAllFabs(binding, songs, isFastScrolling)) {
            L.d("Hiding fab: [empty: ${songs.isEmpty()} scrolling: $isFastScrolling]")
            forceHideAllFabs()
        } else {
            when (tabType) {
                MusicType.SONGS -> {
                    if (binding.homeShuffleFab.isOrWillBeShown) {
                        syncFabContainerVisibility(binding)
                        return
                    }

                    if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                        L.d("Animating transition to shuffle fab")
                        binding.homeNewPlaylistFab.hide(
                            object : FloatingActionButton.OnVisibilityChangedListener() {
                                override fun onHidden(fab: FloatingActionButton) {
                                    super.onHidden(fab)
                                    val currentBinding = this@MainFragment.binding ?: return
                                    if (
                                        shouldHideAllFabs(
                                            currentBinding,
                                            homeModel.songList.value,
                                            homeModel.isFastScrolling.value,
                                        ) || homeModel.currentTabType.value != MusicType.SONGS
                                    ) {
                                        syncFabContainerVisibility(currentBinding)
                                        return
                                    }
                                    currentBinding.homeShuffleFab.show()
                                    syncFabContainerVisibility(currentBinding)
                                }
                            }
                        )
                    } else {
                        L.d("Showing shuffle fab immediately")
                        binding.homeShuffleFab.show()
                    }
                }
                MusicType.PLAYLISTS -> {
                    L.d("Showing playlist button")
                    if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
                        syncFabContainerVisibility(binding)
                        return
                    }

                    if (binding.homeShuffleFab.isOrWillBeShown) {
                        L.d("Animating transition to new playlist fab")
                        binding.homeShuffleFab.hide(
                            object : FloatingActionButton.OnVisibilityChangedListener() {
                                override fun onHidden(fab: FloatingActionButton) {
                                    super.onHidden(fab)
                                    val currentBinding = this@MainFragment.binding ?: return
                                    if (
                                        shouldHideAllFabs(
                                            currentBinding,
                                            homeModel.songList.value,
                                            homeModel.isFastScrolling.value,
                                        ) || homeModel.currentTabType.value != MusicType.PLAYLISTS
                                    ) {
                                        syncFabContainerVisibility(currentBinding)
                                        return
                                    }
                                    currentBinding.homeNewPlaylistFab.show()
                                    syncFabContainerVisibility(currentBinding)
                                }
                            }
                        )
                    } else {
                        L.d("Showing new playlist fab immediately")
                        binding.homeNewPlaylistFab.show()
                    }
                }
                else -> {
                    // On Albums, Artists, Genres tabs: do not show any FAB
                    forceHideAllFabs()
                }
            }
        }
        syncFabContainerVisibility(binding)
    }

    private fun shouldHideAllFabs(
        binding: FragmentMainBinding,
        songs: List<Song>,
        isFastScrolling: Boolean,
    ) =
        activeNavController?.currentDestination?.id != R.id.home_fragment ||
            sheetRising == true ||
            songs.isEmpty() ||
            isFastScrolling

    private fun forceHideAllFabs() {
        val binding = requireBinding()
        if (binding.homeShuffleFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeShuffleFab, null, false)
        }
        if (binding.homeNewPlaylistFab.isOpen) {
            binding.homeNewPlaylistFab.close()
        }
        if (binding.homeNewPlaylistFab.mainFab.isOrWillBeShown) {
            FAB_HIDE_FROM_USER_FIELD.invoke(binding.homeNewPlaylistFab.mainFab, null, false)
        }
        syncFabContainerVisibility(binding)
    }

    private fun updateSpeedDial(open: Boolean) {
        requireNotNull(speedDialBackCallback) { "SpeedDialBackPressedCallback was not available" }
            .invalidateEnabled(open)
        val binding = requireBinding()
        binding.mainScrim.isInvisible = !open
        binding.sheetScrim.isInvisible = !open
    }

    private fun handleShow(show: Show?) {
        if (show == null) return
        playbackModel.openMain()
        detailModel.toShow.consume()
        when (show) {
            is Show.SongAlbumDetails -> {
                ensureLibraryNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalAlbumDetail(show.song.album.uid))
            }
            is Show.AlbumDetails -> {
                ensureLibraryNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalAlbumDetail(show.album.uid))
            }
            is Show.ArtistDetails -> {
                ensureLibraryNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalArtistDetail(show.artist.uid))
            }
            is Show.GenreDetails -> {
                ensureLibraryNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalGenreDetail(show.genre.uid))
            }
            is Show.PlaylistDetails -> {
                ensureLibraryNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalPlaylistDetail(show.playlist.uid))
            }
            is Show.SongDetails -> {
                currentExploreNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalSongDetail(show.song.uid))
            }
            is Show.SongArtistDecision -> {
                currentExploreNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                currentExploreNavController()
                    ?.navigateSafe(InnerDirections.actionGlobalArtistChoices(show.album.uid))
            }
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val navController = currentExploreNavController()
        MainEventDispatchPolicy.dispatchMenu(
            event = listModel.menu,
            isNavReady = navController != null,
            onBeforeNavigate = ::hideActiveKeyboard,
            navigate = { directions -> navController?.navigateSafe(directions) },
        )
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val navController = currentExploreNavController()
        MainEventDispatchPolicy.dispatchPlaylistDecision(
            event = musicModel.playlistDecision,
            isNavReady = navController != null,
            onImport = { target ->
                L.d("Importing playlist")
                pendingImportTarget = target
                getContentLauncher.launch(M3U.MIME_TYPE)
            },
            navigate = { directions -> navController?.navigateSafe(directions) },
        )
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        MainEventDispatchPolicy.dispatchPlaylistMessage(
            event = musicModel.playlistMessage,
            showToast = { stringRes -> requireContext().showToast(stringRes) },
        )
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val navController = currentExploreNavController()
        MainEventDispatchPolicy.dispatchPlaybackDecision(
            event = playbackModel.playbackDecision,
            isNavReady = navController != null,
            navigate = { directions -> navController?.navigateSafe(directions) },
        )
    }

    private fun hideActiveKeyboard() {
        val activity = activity ?: return
        val token = activity.currentFocus?.windowToken ?: binding?.root?.windowToken ?: return
        activity.getSystemServiceCompat(InputMethodManager::class).hideSoftInputFromWindow(token, 0)
    }

    private fun handleShowOuter(outer: Outer?) {
        val directions =
            when (outer) {
                is Outer.Settings -> MainFragmentDirections.preferences()
                is Outer.About -> MainFragmentDirections.about()
                null -> return
            }
        findNavController().navigateSafe(directions)
        homeModel.showOuter.consume()
    }

    private fun updateSong(song: Song?) {
        if (song != null) {
            tryShowSheets()
        } else {
            tryHideAllSheets()
        }
        syncSheetVisualState()
    }

    private fun handlePanel(panel: OpenPanel?) {
        if (panel == null) return
        L.d("Trying to update panel to $panel")
        when (panel) {
            OpenPanel.MAIN -> tryClosePlaybackPanel()
            OpenPanel.PLAYBACK -> tryOpenPlaybackPanel()
            OpenPanel.QUEUE -> tryOpenQueuePanel()
        }
        playbackModel.openPanel.consume()
    }

    private fun showPlaybackErrorSnackbar(error: PlaybackError) {
        val binding = binding ?: return
        val msgRes =
            when (error) {
                PlaybackError.MISSING_LOCAL_FILE -> R.string.err_local_file_not_found
                PlaybackError.UNPLAYABLE_QUEUE -> R.string.err_playback_unplayable_queue
            }
        val snackbar = Snackbar.make(binding.root, msgRes, Snackbar.LENGTH_LONG)
        if (binding.mainBottomNav.isVisible) {
            snackbar.anchorView = binding.mainBottomNav
        }
        snackbar.show()
    }

    private fun showOfflinePlaybackSnackbar() {
        val binding = binding ?: return
        val snackbar = Snackbar.make(
            binding.root,
            R.string.error_offline_track_requires_connection,
            Snackbar.LENGTH_LONG
        )
        if (binding.mainBottomNav.isVisible) {
            snackbar.anchorView = binding.mainBottomNav
        }
        snackbar.setAction(R.string.lbl_recent_downloads) {
            binding.mainBottomNav.selectedItemId = R.id.nav_library
        }
        snackbar.show()
    }

    private suspend fun handleConnectivityLost() {
        val binding = binding ?: return
        val hasCachedTracks = streamingCacheManager.getPlayableCachedTracks().isNotEmpty()
        val currentSong = playbackModel.song.value
        val isPlaying = playbackModel.isPlaying.value
        val isCurrentTrackLocalOrDownloaded = when {
            currentSong == null -> false
            currentSong !is OnlineSong -> true
            currentSong.uri.scheme == "file" -> true
            downloadManager.isDownloaded(currentSong.onlineTrack.id) -> true
            else -> false
        }
        val destId = activeNavController?.currentDestination?.id
        val isOnOnlineScreen = destId in ONLINE_SCREEN_DESTINATIONS

        val shouldShow = OfflineNotificationPolicy.shouldShowOfflineBackupNotice(
            wasOnline = true,
            isNowOnline = false,
            hasCachedTracks = hasCachedTracks,
            isPlaying = isPlaying,
            isCurrentTrackLocalOrDownloaded = isCurrentTrackLocalOrDownloaded,
            isOnOnlineScreen = isOnOnlineScreen,
        )
        if (!shouldShow) return

        showOfflineBackupReadySnackbar()
    }

    private fun showOfflineBackupReadySnackbar() {
        val binding = binding ?: return
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val isMiniPlayerCollapsedVisible =
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_COLLAPSED &&
                binding.playbackSheet.isVisible

        val snackbar = Snackbar.make(
            binding.root,
            R.string.msg_offline_backup_ready,
            Snackbar.LENGTH_LONG
        )
        when (
            OfflineNotificationPolicy.selectAnchor(
                isPlaybackBarCollapsedVisible = isMiniPlayerCollapsedVisible,
                isBottomNavVisible = binding.mainBottomNav.isVisible,
            )
        ) {
            OfflineNoticeAnchor.PLAYBACK_MINI_PLAYER -> {
                snackbar.anchorView = binding.playbackBarFragment
            }
            OfflineNoticeAnchor.BOTTOM_NAV -> {
                snackbar.anchorView = binding.mainBottomNav
            }
            OfflineNoticeAnchor.NONE -> Unit
        }
        snackbar.setAction(R.string.btn_listen) {
            tryClosePlaybackPanel()
            switchToPrimaryTab(R.id.tab_home_graph, popToRoot = true)
        }
        snackbar.show()
    }

    private fun tryOpenPlaybackPanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior

        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED) {
            // Playback sheet is not expanded and not hidden, we can expand it.
            L.d("Expanding playback sheet")
            ensurePlaybackPanelAttached(binding)
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
            return
        }

        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED
        ) {
            // Queue sheet and playback sheet is expanded, close the queue sheet so the
            // playback panel can shown.
            L.d("Collapsing queue sheet")
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
        }
    }

    private fun tryClosePlaybackPanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_EXPANDED) {
            // Playback sheet (and possibly queue) needs to be collapsed.
            L.d("Collapsing playback and queue sheets")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            playbackSheetBehavior.state = BackportBottomSheetBehavior.STATE_COLLAPSED
            queueSheetBehavior?.state = BackportBottomSheetBehavior.STATE_COLLAPSED
        }
    }

    private fun tryOpenQueuePanel() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        val queueSheetBehavior =
            (binding.queueSheet.coordinatorLayoutBehavior ?: return) as QueueBottomSheetBehavior
        if (
            playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_COLLAPSED
        ) {
            // Playback sheet is expanded and queue sheet is collapsed, we can expand it.
            ensureQueueAttached(binding)
            queueSheetBehavior.state = BackportBottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun ensurePlaybackPanelAttached(binding: FragmentMainBinding) {
        if (
            childFragmentManager.findFragmentById(R.id.playback_panel_fragment) == null &&
                !childFragmentManager.isStateSaved
        ) {
            childFragmentManager.commitNow(allowStateLoss = true) {
                setReorderingAllowed(true)
                add(R.id.playback_panel_fragment, PlaybackPanelFragment())
            }
            binding.playbackPanelFragment.requestApplyInsets()
        }
        if (binding.queueSheet.coordinatorLayoutBehavior == null) {
            ensureQueueAttached(binding)
        }
    }

    private fun ensureQueueAttached(binding: FragmentMainBinding) {
        if (
            childFragmentManager.findFragmentById(R.id.queue_fragment) == null &&
                !childFragmentManager.isStateSaved
        ) {
            childFragmentManager.commitNow(allowStateLoss = true) {
                setReorderingAllowed(true)
                add(R.id.queue_fragment, QueueFragment())
            }
            binding.queueFragment.requestApplyInsets()
        }
    }

    private fun tryShowSheets() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState == BackportBottomSheetBehavior.STATE_HIDDEN) {
            L.d("Unhiding and enabling playback sheet")
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?
            // Queue sheet behavior is either collapsed or expanded, no hiding needed
            queueSheetBehavior?.isDraggable = true
            playbackSheetBehavior.apply {
                // Make sure the view is draggable, at least until the draw checks kick in.
                isDraggable = true
                state = BackportBottomSheetBehavior.STATE_COLLAPSED
            }
            syncSheetVisualState()
        }
    }

    private fun tryHideAllSheets() {
        val binding = requireBinding()
        val playbackSheetBehavior =
            binding.playbackSheet.coordinatorLayoutBehavior as PlaybackBottomSheetBehavior
        if (playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN) {
            val queueSheetBehavior =
                binding.queueSheet.coordinatorLayoutBehavior as QueueBottomSheetBehavior?

            L.d("Hiding and disabling playback and queue sheets")

            // Make both bottom sheets non-draggable so the user can't halt the hiding event.
            queueSheetBehavior?.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_COLLAPSED
            }

            playbackSheetBehavior.apply {
                isDraggable = false
                state = BackportBottomSheetBehavior.STATE_HIDDEN
            }
            syncSheetVisualState()
        }
    }

    private class SheetBackPressedCallback(
        private val playbackSheetBehavior: PlaybackBottomSheetBehavior<*>,
        private val queueSheetBehavior: QueueBottomSheetBehavior<*>?,
        private val onVisualUpdate: () -> Unit,
    ) : OnBackPressedCallback(false) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).startBackProgress(backEvent)
                onVisualUpdate()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.startBackProgress(backEvent)
                onVisualUpdate()
                return
            }
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).updateBackProgress(backEvent)
                onVisualUpdate()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.updateBackProgress(backEvent)
                onVisualUpdate()
                return
            }
        }

        override fun handleOnBackPressed() {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).handleBackInvoked()
                onVisualUpdate()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.handleBackInvoked()
                onVisualUpdate()
                return
            }
        }

        override fun handleOnBackCancelled() {
            if (queueSheetShown()) {
                unlikelyToBeNull(queueSheetBehavior).cancelBackProgress()
                onVisualUpdate()
                return
            }

            if (playbackSheetShown()) {
                playbackSheetBehavior.cancelBackProgress()
                onVisualUpdate()
                return
            }
        }

        fun invalidateEnabled() {
            isEnabled = queueSheetShown() || playbackSheetShown()
        }

        private fun playbackSheetShown() =
            playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED &&
                playbackSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_HIDDEN

        private fun queueSheetShown() =
            queueSheetBehavior != null &&
                playbackSheetBehavior.state == BackportBottomSheetBehavior.STATE_EXPANDED &&
                queueSheetBehavior.targetState != BackportBottomSheetBehavior.STATE_COLLAPSED
    }

    private class DetailBackPressedCallback(private val detailModel: DetailViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (detailModel.dropPlaylistEdit()) {
                L.d("Dropped playlist edits")
            }
        }

        fun invalidateEnabled(playlistEdit: List<Song>?) {
            isEnabled = playlistEdit != null
        }
    }

    private class SelectionBackPressedCallback(private val listModel: ListViewModel) :
        OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (listModel.dropSelection()) {
                L.d("Dropped selection")
            }
        }

        fun invalidateEnabled(selection: List<Music>) {
            isEnabled = selection.isNotEmpty()
        }
    }

    private inner class SpeedDialBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val binding = requireBinding()
            if (binding.homeNewPlaylistFab.isOpen) {
                binding.homeNewPlaylistFab.close()
            }
        }

        fun invalidateEnabled(open: Boolean) {
            isEnabled = open
        }
    }

    private inner class TabRootBackPressedCallback : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val navHost = currentTabNavHost()
            val activeFragment = navHost?.childFragmentManager?.primaryNavigationFragment
            if (activeFragment is DiscoverFragment && activeFragment.clearSearchIfActive()) {
                return
            }
            switchToPrimaryTab(R.id.tab_home_graph)
        }

        fun invalidateEnabled(destinationId: Int?) {
            isEnabled = BottomNavTabPolicy.shouldHandleRootTabBack(destinationId)
        }
    }

    private companion object {
        private const val KEY_ACTIVE_TAB_GRAPH = "active_tab_graph"
        private const val TAG_TAB_HOME = "explore_tab_home"
        private const val TAG_TAB_DISCOVER = "explore_tab_discover"
        private const val TAG_TAB_LIBRARY = "explore_tab_library"
        private val PRIMARY_TAB_GRAPHS =
            listOf(R.id.tab_home_graph, R.id.tab_discover_graph, R.id.tab_library_graph)

        val ONLINE_SCREEN_DESTINATIONS = setOf(
            R.id.home_feed_fragment,
            R.id.discover_fragment,
            R.id.online_artist_fragment,
            R.id.online_album_fragment,
        )

        val FAB_HIDE_FROM_USER_FIELD: Method by
            lazyReflectedMethod(
                FloatingActionButton::class,
                "hide",
                FloatingActionButton.OnVisibilityChangedListener::class,
                Boolean::class,
            )
    }
}
