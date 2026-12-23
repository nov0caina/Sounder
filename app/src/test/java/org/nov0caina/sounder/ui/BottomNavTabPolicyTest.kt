package org.nov0caina.sounder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.R

class BottomNavTabPolicyTest {

    @Test
    fun resolveBottomNavTabId_preservesOriginatingTabOnSharedDrillDownScreens() {
        // Root screens map to their primary tabs
        assertEquals(
            R.id.nav_home,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds = listOf(R.id.inner, R.id.tab_home_graph, R.id.home_feed_fragment),
                currentDestinationId = R.id.home_feed_fragment,
            ),
        )
        assertEquals(
            R.id.nav_search,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds = listOf(R.id.inner, R.id.tab_discover_graph, R.id.discover_fragment),
                currentDestinationId = R.id.discover_fragment,
            ),
        )
        assertEquals(
            R.id.nav_library,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds = listOf(R.id.inner, R.id.tab_library_graph, R.id.home_fragment),
                currentDestinationId = R.id.home_fragment,
            ),
        )

        // Online artist, online album, and favorites playlist opened from Inicio retain nav_home
        assertEquals(
            R.id.nav_home,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds =
                    listOf(
                        R.id.inner,
                        R.id.tab_home_graph,
                        R.id.home_feed_fragment,
                        R.id.online_artist_fragment,
                    ),
                currentDestinationId = R.id.online_artist_fragment,
            ),
        )
        assertEquals(
            R.id.nav_home,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds =
                    listOf(
                        R.id.inner,
                        R.id.tab_home_graph,
                        R.id.home_feed_fragment,
                        R.id.online_artist_fragment,
                        R.id.online_album_fragment,
                    ),
                currentDestinationId = R.id.online_album_fragment,
            ),
        )
        assertEquals(
            R.id.nav_home,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds =
                    listOf(
                        R.id.inner,
                        R.id.tab_home_graph,
                        R.id.home_feed_fragment,
                        R.id.playlist_detail_fragment,
                    ),
                currentDestinationId = R.id.playlist_detail_fragment,
            ),
        )

        // Online artist/album opened from Buscar retain nav_search
        assertEquals(
            R.id.nav_search,
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds =
                    listOf(
                        R.id.inner,
                        R.id.tab_discover_graph,
                        R.id.discover_fragment,
                        R.id.online_artist_fragment,
                    ),
                currentDestinationId = R.id.online_artist_fragment,
            ),
        )

        // Dialogs return null so bottom nav highlight does not flicker or change
        assertNull(
            BottomNavTabPolicy.resolveBottomNavTabId(
                backStackIds =
                    listOf(
                        R.id.inner,
                        R.id.tab_home_graph,
                        R.id.home_feed_fragment,
                        R.id.song_menu_dialog,
                    ),
                currentDestinationId = R.id.song_menu_dialog,
            ),
        )
    }

    @Test
    fun rootTabBackAndCrossTabTargets_behavePerSpec() {
        assertFalse(BottomNavTabPolicy.shouldHandleRootTabBack(R.id.home_feed_fragment))
        assertTrue(BottomNavTabPolicy.shouldHandleRootTabBack(R.id.discover_fragment))
        assertTrue(BottomNavTabPolicy.shouldHandleRootTabBack(R.id.home_fragment))
        assertFalse(BottomNavTabPolicy.shouldHandleRootTabBack(R.id.online_artist_fragment))
        assertFalse(BottomNavTabPolicy.shouldHandleRootTabBack(R.id.search_fragment))

        // Local detail jump from Inicio or Buscar targets Library graph; already on Library -> null
        assertEquals(
            R.id.tab_library_graph,
            BottomNavTabPolicy.targetGraphForCrossTabLocalNavigation(R.id.tab_home_graph),
        )
        assertEquals(
            R.id.tab_library_graph,
            BottomNavTabPolicy.targetGraphForCrossTabLocalNavigation(R.id.tab_discover_graph),
        )
        assertNull(
            BottomNavTabPolicy.targetGraphForCrossTabLocalNavigation(R.id.tab_library_graph),
        )

        // Online detail jump from Library targets Discover graph; Inicio or Buscar stays in place
        assertEquals(
            R.id.tab_discover_graph,
            BottomNavTabPolicy.targetGraphForCrossTabOnlineNavigation(R.id.tab_library_graph),
        )
        assertNull(
            BottomNavTabPolicy.targetGraphForCrossTabOnlineNavigation(R.id.tab_home_graph),
        )
        assertNull(
            BottomNavTabPolicy.targetGraphForCrossTabOnlineNavigation(R.id.tab_discover_graph),
        )
    }

    @Test
    fun dialogAndMappingHelpers_coverAllInnerDialogsAndGraphMappings() {
        val missingEarlierDialogs =
            listOf(
                R.id.album_song_sort_dialog,
                R.id.artist_song_sort_dialog,
                R.id.genre_song_sort_dialog,
                R.id.playlist_song_sort_dialog,
                R.id.online_album_menu_dialog,
                R.id.online_artist_menu_dialog,
                R.id.online_album_detail_dialog,
            )
        for (dialogId in missingEarlierDialogs) {
            assertTrue(BottomNavTabPolicy.isDialogDestination(dialogId))
            assertNull(
                BottomNavTabPolicy.resolveBottomNavTabId(
                    backStackIds = listOf(R.id.inner, R.id.tab_home_graph, dialogId),
                    currentDestinationId = dialogId,
                )
            )
        }
        assertFalse(BottomNavTabPolicy.isDialogDestination(R.id.home_feed_fragment))

        assertEquals(R.id.nav_home, BottomNavTabPolicy.navItemIdForGraph(R.id.tab_home_graph))
        assertEquals(R.id.nav_search, BottomNavTabPolicy.navItemIdForGraph(R.id.tab_discover_graph))
        assertEquals(R.id.nav_library, BottomNavTabPolicy.navItemIdForGraph(R.id.tab_library_graph))
        assertEquals(R.id.tab_home_graph, BottomNavTabPolicy.graphIdForNavItem(R.id.nav_home))
        assertEquals(R.id.tab_discover_graph, BottomNavTabPolicy.graphIdForNavItem(R.id.nav_search))
        assertEquals(R.id.tab_library_graph, BottomNavTabPolicy.graphIdForNavItem(R.id.nav_library))
        assertEquals(R.id.home_feed_fragment, BottomNavTabPolicy.rootDestinationIdForGraph(R.id.tab_home_graph))
        assertEquals(R.id.discover_fragment, BottomNavTabPolicy.rootDestinationIdForGraph(R.id.tab_discover_graph))
        assertEquals(R.id.home_fragment, BottomNavTabPolicy.rootDestinationIdForGraph(R.id.tab_library_graph))
    }

    @Test
    fun searchTabReselectPolicy_handlesDetailPopScrollToTopAtTopAndRapidDoubleTap() {
        // Nested detail screen (artist/album) always pops back to Discover first
        assertEquals(
            SearchTabReselectAction.POP_TO_DISCOVER,
            BottomNavTabPolicy.resolveSearchTabReselectAction(
                isAtDiscoverRoot = false,
                hasActiveQuery = true,
                isResultsAtTop = true,
                isRapidDoubleTap = true,
            ),
        )

        // Active search/category scrolled down: first single tap scrolls to top
        assertEquals(
            SearchTabReselectAction.SCROLL_TO_TOP,
            BottomNavTabPolicy.resolveSearchTabReselectAction(
                isAtDiscoverRoot = true,
                hasActiveQuery = true,
                isResultsAtTop = false,
                isRapidDoubleTap = false,
            ),
        )

        // Active search/category already at top: single tap exits back to Discover home
        assertEquals(
            SearchTabReselectAction.EXIT_TO_DISCOVER_HOME,
            BottomNavTabPolicy.resolveSearchTabReselectAction(
                isAtDiscoverRoot = true,
                hasActiveQuery = true,
                isResultsAtTop = true,
                isRapidDoubleTap = false,
            ),
        )

        // Rapid second tap while results are scrolled down (either after scroll tap or after
        // popping from Artist/Album): exits immediately to Discover home
        assertEquals(
            SearchTabReselectAction.EXIT_TO_DISCOVER_HOME,
            BottomNavTabPolicy.resolveSearchTabReselectAction(
                isAtDiscoverRoot = true,
                hasActiveQuery = true,
                isResultsAtTop = false,
                isRapidDoubleTap = true,
            ),
        )

        // Discover home (Idle): always scrolls home to top
        assertEquals(
            SearchTabReselectAction.SCROLL_TO_TOP,
            BottomNavTabPolicy.resolveSearchTabReselectAction(
                isAtDiscoverRoot = true,
                hasActiveQuery = false,
                isResultsAtTop = true,
                isRapidDoubleTap = true,
            ),
        )

        // Double-tap window boundaries
        assertFalse(BottomNavTabPolicy.isRapidSearchReselect(lastTapUptimeMs = 0L, nowUptimeMs = 100L))
        assertTrue(BottomNavTabPolicy.isRapidSearchReselect(lastTapUptimeMs = 1000L, nowUptimeMs = 1000L))
        assertTrue(BottomNavTabPolicy.isRapidSearchReselect(lastTapUptimeMs = 1000L, nowUptimeMs = 1500L))
        assertFalse(BottomNavTabPolicy.isRapidSearchReselect(lastTapUptimeMs = 1000L, nowUptimeMs = 1501L))
        assertFalse(BottomNavTabPolicy.isRapidSearchReselect(lastTapUptimeMs = 1000L, nowUptimeMs = 999L))
    }
}
