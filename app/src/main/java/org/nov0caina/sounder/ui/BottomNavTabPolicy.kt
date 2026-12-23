package org.nov0caina.sounder.ui

import androidx.navigation.FloatingWindow
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavOptions
import org.nov0caina.sounder.R
import timber.log.Timber as L

/** Resulting action when the user reselects the already-active `Buscar` bottom navigation tab. */
enum class SearchTabReselectAction {
    POP_TO_DISCOVER,
    SCROLL_TO_TOP,
    EXIT_TO_DISCOVER_HOME,
}

/**
 * Resolves bottom navigation tab ownership, root-tab Back eligibility, and cross-tab navigation
 * targets for multi-backstack navigation inside `inner.xml`.
 */
object BottomNavTabPolicy {
    const val SEARCH_RESELECT_DOUBLE_TAP_WINDOW_MS = 500L

    fun isRapidSearchReselect(
        lastTapUptimeMs: Long,
        nowUptimeMs: Long,
        windowMs: Long = SEARCH_RESELECT_DOUBLE_TAP_WINDOW_MS,
    ): Boolean = lastTapUptimeMs > 0L && (nowUptimeMs - lastTapUptimeMs) in 0L..windowMs

    fun resolveSearchTabReselectAction(
        isAtDiscoverRoot: Boolean,
        hasActiveQuery: Boolean,
        isResultsAtTop: Boolean,
        isRapidDoubleTap: Boolean,
    ): SearchTabReselectAction =
        when {
            !isAtDiscoverRoot -> SearchTabReselectAction.POP_TO_DISCOVER
            hasActiveQuery && (isResultsAtTop || isRapidDoubleTap) ->
                SearchTabReselectAction.EXIT_TO_DISCOVER_HOME
            else -> SearchTabReselectAction.SCROLL_TO_TOP
        }

    /**
     * Finds the innermost owning primary tab graph ID (`tab_home_graph`, `tab_discover_graph`,
     * or `tab_library_graph`) from [backStackIds], scanning from top to bottom.
     */
    fun resolveActiveTabGraphId(
        backStackIds: List<Int>,
        homeGraphId: Int = R.id.tab_home_graph,
        discoverGraphId: Int = R.id.tab_discover_graph,
        libraryGraphId: Int = R.id.tab_library_graph,
    ): Int? {
        for (i in backStackIds.lastIndex downTo 0) {
            when (val id = backStackIds[i]) {
                homeGraphId,
                discoverGraphId,
                libraryGraphId -> return id
            }
        }
        return null
    }

    /** Zero-allocation equivalent for live [NavController] back-stack entries. */
    fun activeTabGraphId(
        navController: NavController,
        homeGraphId: Int = R.id.tab_home_graph,
        discoverGraphId: Int = R.id.tab_discover_graph,
        libraryGraphId: Int = R.id.tab_library_graph,
    ): Int? {
        val backStack: List<NavBackStackEntry> = navController.currentBackStack.value
        for (i in backStack.lastIndex downTo 0) {
            when (val id = backStack[i].destination.id) {
                homeGraphId,
                discoverGraphId,
                libraryGraphId -> return id
            }
        }
        return null
    }

    /**
     * Resolves which bottom-navigation item ID (`nav_home`, `nav_search`, `nav_library`, or
     * `null` for dialogs/unknown) should appear selected given the live [backStackIds] and
     * [currentDestinationId]. Inspects graph ownership first so shared detail screens launched from
     * `Inicio` retain `nav_home` selection.
     */
    fun resolveBottomNavTabId(
        backStackIds: List<Int>,
        currentDestinationId: Int?,
        homeGraphId: Int = R.id.tab_home_graph,
        discoverGraphId: Int = R.id.tab_discover_graph,
        libraryGraphId: Int = R.id.tab_library_graph,
        navHomeId: Int = R.id.nav_home,
        navSearchId: Int = R.id.nav_search,
        navLibraryId: Int = R.id.nav_library,
        homeFeedDestId: Int = R.id.home_feed_fragment,
        discoverDestId: Int = R.id.discover_fragment,
        onlineArtistDestId: Int = R.id.online_artist_fragment,
        onlineAlbumDestId: Int = R.id.online_album_fragment,
        homeDestId: Int = R.id.home_fragment,
        searchDestId: Int = R.id.search_fragment,
        albumDetailDestId: Int = R.id.album_detail_fragment,
        artistDetailDestId: Int = R.id.artist_detail_fragment,
        genreDetailDestId: Int = R.id.genre_detail_fragment,
        playlistDetailDestId: Int = R.id.playlist_detail_fragment,
    ): Int? {
        if (isDialogDestination(currentDestinationId)) {
            return null
        }
        val activeGraphId =
            resolveActiveTabGraphId(
                backStackIds = backStackIds,
                homeGraphId = homeGraphId,
                discoverGraphId = discoverGraphId,
                libraryGraphId = libraryGraphId,
            )
        when (activeGraphId) {
            homeGraphId -> return navHomeId
            discoverGraphId -> return navSearchId
            libraryGraphId -> return navLibraryId
        }
        return when (currentDestinationId) {
            homeFeedDestId -> navHomeId
            discoverDestId,
            onlineArtistDestId,
            onlineAlbumDestId -> navSearchId
            homeDestId,
            searchDestId,
            albumDetailDestId,
            artistDetailDestId,
            genreDetailDestId,
            playlistDetailDestId -> navLibraryId
            else -> null
        }
    }

    /**
     * Returns true when system Back should switch from a secondary root tab (`discover_fragment`
     * or `home_fragment`) back to `Inicio` rather than exiting the app.
     */
    fun shouldHandleRootTabBack(
        currentDestinationId: Int?,
        discoverDestId: Int = R.id.discover_fragment,
        homeDestId: Int = R.id.home_fragment,
    ): Boolean = currentDestinationId == discoverDestId || currentDestinationId == homeDestId

    /**
     * Returns the target tab graph when navigating to a local library detail screen from an online
     * tab, or `null` if already on the Library stack.
     */
    fun targetGraphForCrossTabLocalNavigation(
        activeTabGraphId: Int?,
        libraryGraphId: Int = R.id.tab_library_graph,
    ): Int? = if (activeTabGraphId != libraryGraphId) libraryGraphId else null

    /**
     * Returns the target tab graph when navigating to an online artist/album screen while on the
     * Library tab, or `null` if already on `Inicio` or `Buscar`.
     */
    fun targetGraphForCrossTabOnlineNavigation(
        activeTabGraphId: Int?,
        discoverGraphId: Int = R.id.tab_discover_graph,
        libraryGraphId: Int = R.id.tab_library_graph,
    ): Int? = if (activeTabGraphId == libraryGraphId) discoverGraphId else null

    /** Maps a nested tab graph ID to its bottom-nav menu item ID. */
    fun navItemIdForGraph(graphId: Int): Int? =
        when (graphId) {
            R.id.tab_home_graph -> R.id.nav_home
            R.id.tab_discover_graph -> R.id.nav_search
            R.id.tab_library_graph -> R.id.nav_library
            else -> null
        }

    /**
     * Resolves bottom-nav menu item ID for a live [NavController] + [destination] without
     * allocating an intermediate ID list, classifying any [FloatingWindow] as a dialog.
     */
    fun resolveBottomNavTabId(
        navController: NavController,
        destination: NavDestination?,
    ): Int? {
        if (destination is FloatingWindow || isDialogDestination(destination?.id)) {
            return null
        }
        activeTabGraphId(navController)?.let { graphId ->
            navItemIdForGraph(graphId)?.let { return it }
        }
        return when (val id = destination?.id) {
            R.id.home_feed_fragment -> R.id.nav_home
            R.id.discover_fragment,
            R.id.online_artist_fragment,
            R.id.online_album_fragment -> R.id.nav_search
            R.id.home_fragment,
            R.id.search_fragment,
            R.id.album_detail_fragment,
            R.id.artist_detail_fragment,
            R.id.genre_detail_fragment,
            R.id.playlist_detail_fragment -> R.id.nav_library
            else -> {
                val _unused = id
                null
            }
        }
    }

    /** Maps a primary bottom-nav menu item ID to its nested tab graph ID. */
    fun graphIdForNavItem(navItemId: Int): Int? =
        when (navItemId) {
            R.id.nav_home -> R.id.tab_home_graph
            R.id.nav_search -> R.id.tab_discover_graph
            R.id.nav_library -> R.id.tab_library_graph
            else -> null
        }

    /** Maps a nested tab graph ID to its root fragment destination ID. */
    fun rootDestinationIdForGraph(graphId: Int): Int? =
        when (graphId) {
            R.id.tab_home_graph -> R.id.home_feed_fragment
            R.id.tab_discover_graph -> R.id.discover_fragment
            R.id.tab_library_graph -> R.id.home_fragment
            else -> null
        }

    /**
     * Switches to [targetGraphId] using Navigation `saveState`/`restoreState` so each tab
     * preserves its back stack, scroll position, and ViewModel state. Returns `true` if a tab
     * switch occurred.
     */
    fun switchPrimaryTab(navController: NavController, targetGraphId: Int): Boolean {
        while (navController.currentDestination is FloatingWindow) {
            if (!navController.popBackStack()) break
        }
        val activeGraphId = activeTabGraphId(navController)
        if (activeGraphId == targetGraphId) {
            return false
        }
        val popTargetId = activeGraphId ?: R.id.tab_home_graph
        val options =
            NavOptions.Builder()
                .setLaunchSingleTop(true)
                .setRestoreState(true)
                .setPopUpTo(popTargetId, inclusive = true, saveState = true)
                .build()
        return try {
            navController.navigate(targetGraphId, null, options)
            true
        } catch (e: IllegalArgumentException) {
            L.w(e, "Failed to switch primary tab to %d", targetGraphId)
            false
        } catch (e: IllegalStateException) {
            L.w(e, "Failed to switch primary tab to %d", targetGraphId)
            false
        }
    }

    /**
     * Ensures that navigating to an online artist/album while on `Tu Biblioteca` first switches to
     * `tab_discover_graph` (saving Library state), while keeping `Inicio` or `Buscar` unchanged.
     */
    fun ensureOnlineTabForCrossTabNav(navController: NavController) {
        val activeGraphId = activeTabGraphId(navController)
        val targetGraph = targetGraphForCrossTabOnlineNavigation(activeGraphId)
        if (targetGraph != null) {
            switchPrimaryTab(navController, targetGraph)
        }
    }

    internal fun isDialogDestination(destinationId: Int?): Boolean =
        when (destinationId) {
            R.id.error_details_dialog,
            R.id.song_sort_dialog,
            R.id.album_sort_dialog,
            R.id.artist_sort_dialog,
            R.id.genre_sort_dialog,
            R.id.playlist_sort_dialog,
            R.id.album_song_sort_dialog,
            R.id.artist_song_sort_dialog,
            R.id.genre_song_sort_dialog,
            R.id.playlist_song_sort_dialog,
            R.id.song_detail_dialog,
            R.id.new_playlist_dialog,
            R.id.rename_playlist_dialog,
            R.id.export_playlist_dialog,
            R.id.delete_playlist_dialog,
            R.id.add_to_playlist_dialog,
            R.id.show_artist_choices_dialog,
            R.id.play_from_artist_dialog,
            R.id.play_from_genre_dialog,
            R.id.song_menu_dialog,
            R.id.album_menu_dialog,
            R.id.artist_menu_dialog,
            R.id.genre_menu_dialog,
            R.id.playlist_menu_dialog,
            R.id.selection_menu_dialog,
            R.id.music_locations_dialog,
            R.id.artist_photo_picker_dialog,
            R.id.online_album_menu_dialog,
            R.id.online_artist_menu_dialog,
            R.id.online_album_detail_dialog -> true
            else -> false
        }
}
