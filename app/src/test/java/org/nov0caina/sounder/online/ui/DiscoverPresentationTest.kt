package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack

class DiscoverPresentationTest {

    @Test
    fun artistsTabReturnsFullUnclippedListWithoutCapsForBothCategoryAndSearch() {
        val artists = (1..85).map { idx ->
            OnlineArtistSummary("UC_$idx", "Artist $idx", "https://art/$idx.jpg", "${90 - idx}M")
        }

        // Category mode: starts from index 0 with all 85 artists, zero 12-item cap
        val categoryTabArtists = DiscoverViewModel.computeArtistsTabList(
            queryState = DiscoverQueryState.Category("Rock", "Rock artists"),
            artists = artists,
            categoryAllGridCap = 9,
        )
        assertEquals(85, categoryTabArtists.size)
        assertEquals("UC_1", categoryTabArtists.first().id)

        // Manual search mode: Hero occupies index 0, Artists tab grid shows all remaining 84 unclipped
        val searchTabArtists = DiscoverViewModel.computeArtistsTabList(
            queryState = DiscoverQueryState.Search("Metallica"),
            artists = artists,
            categoryAllGridCap = 9,
        )
        assertEquals(84, searchTabArtists.size)
        assertEquals("UC_2", searchTabArtists.first().id)

        // All tab still enforces compact 9-item summary grid and Show More button for categories
        val allTabSlice = DiscoverViewModel.computeArtistPresentationSlice(
            queryState = DiscoverQueryState.Category("Rock", "Rock artists"),
            artists = artists,
            categoryAllGridCap = 9,
        )
        assertEquals(9, allTabSlice.allTabArtists.size)
        assertTrue(allTabSlice.showAllTabMoreArtistsButton)
    }

    @Test
    fun songsTabReturnsAllTracksAfterTopPicksUnclipped() {
        val tracks = (1..95).map { idx ->
            OnlineTrack("v_$idx", "Song $idx", "Artist $idx", "Album $idx", 200_000L, "https://img/$idx.jpg")
        }

        val moreTracks = DiscoverViewModel.computeSongsTabMoreList(
            tracks = tracks,
            songsTopPicksCap = 6,
        )
        assertEquals(89, moreTracks.size)
        assertEquals("v_7", moreTracks.first().id)
        assertEquals("v_95", moreTracks.last().id)

        // Edge case: when tracks fit inside Top Picks (<= 6), compact list is empty
        val fewMoreTracks = DiscoverViewModel.computeSongsTabMoreList(
            tracks = tracks.take(6),
            songsTopPicksCap = 6,
        )
        assertFalse(fewMoreTracks.isNotEmpty())
    }

    @Test
    fun decideRenderMode_gatesInitialRevealAndPullToRefreshStrictlyOnIsSearching() {
        val nonEmptyResult = OnlineSearchResult(
            artists = listOf(OnlineArtistSummary("UC_1", "Queen", "https://art/q.jpg", "40M")),
            tracks = listOf(OnlineTrack("v_1", "Don't Stop Me Now", "Queen", "Jazz", 209_000L, "https://img/1.jpg")),
        )
        val category = DiscoverQueryState.Category("Rock", "Rock artists")
        val search = DiscoverQueryState.Search("Queen")

        // Idle always shows home
        assertEquals(
            DiscoverRenderMode.SHOW_HOME,
            DiscoverResultsUiState(DiscoverQueryState.Idle, nonEmptyResult, isSearching = false)
                .decideRenderMode(isPullRefreshing = false),
        )

        // Initial load while isSearching=true MUST keep skeleton even if canonical results are already present
        assertEquals(
            DiscoverRenderMode.SHOW_SKELETON,
            DiscoverResultsUiState(category, nonEmptyResult, isSearching = true)
                .decideRenderMode(isPullRefreshing = false),
        )
        assertEquals(
            DiscoverRenderMode.SHOW_SKELETON,
            DiscoverResultsUiState(search, OnlineSearchResult(), isSearching = true)
                .decideRenderMode(isPullRefreshing = false),
        )

        // Pull-to-refresh while isSearching=true MUST keep existing results under spinner (never skeleton, never partial swap)
        assertEquals(
            DiscoverRenderMode.KEEP_EXISTING_UNDER_REFRESH,
            DiscoverResultsUiState(category, nonEmptyResult, isSearching = true)
                .decideRenderMode(isPullRefreshing = true),
        )

        // Once isSearching=false with non-empty results: single-shot reveal / atomic pull-to-refresh swap
        assertEquals(
            DiscoverRenderMode.SHOW_RESULTS,
            DiscoverResultsUiState(category, nonEmptyResult, isSearching = false)
                .decideRenderMode(isPullRefreshing = false),
        )
        assertEquals(
            DiscoverRenderMode.SHOW_RESULTS,
            DiscoverResultsUiState(category, nonEmptyResult, isSearching = false)
                .decideRenderMode(isPullRefreshing = true),
        )

        // Once isSearching=false with empty results: show empty or offline state
        assertEquals(
            DiscoverRenderMode.SHOW_EMPTY_OR_OFFLINE,
            DiscoverResultsUiState(category, OnlineSearchResult(), isSearching = false)
                .decideRenderMode(isPullRefreshing = false),
        )
        assertEquals(
            DiscoverRenderMode.SHOW_EMPTY_OR_OFFLINE,
            DiscoverResultsUiState(category, OnlineSearchResult(), isSearching = false)
                .decideRenderMode(isPullRefreshing = true),
        )
    }

    @Test
    fun matchesDiscoverTrack_matchesByIdAndLocalTitleArtistFallbackWithoutFalsePositives() {
        val track = OnlineTrack(
            id = "jQjdEDWDeQ8",
            title = "Engel",
            artist = "Rammstein",
            album = "Sehnsucht",
            durationMs = 265_000L,
            artworkUrl = null,
        )

        // Exact OnlineSong track ID match even if title formatting differs
        assertTrue(
            matchesDiscoverTrack(
                track = track,
                activeTrackId = "jQjdEDWDeQ8",
                activeTitle = "Engel (Remastered)",
                activeArtist = "Rammstein",
            )
        )

        // Local downloaded song fallback matches case-insensitively by title + artist substring
        assertTrue(
            matchesDiscoverTrack(
                track = track,
                activeTrackId = null,
                activeTitle = "engel",
                activeArtist = "Rammstein, Bobo",
            )
        )

        // Different track by same artist must NOT match
        assertFalse(
            matchesDiscoverTrack(
                track = track,
                activeTrackId = "QX3FNE6xbco",
                activeTitle = "Tier",
                activeArtist = "Rammstein",
            )
        )

        // Homonymous track by different artist must NOT match
        assertFalse(
            matchesDiscoverTrack(
                track = track,
                activeTrackId = "other_id",
                activeTitle = "Engel",
                activeArtist = "Studio Group",
            )
        )

        assertFalse(
            matchesDiscoverTrack(
                track = null,
                activeTrackId = "jQjdEDWDeQ8",
                activeTitle = "Engel",
                activeArtist = "Rammstein",
            )
        )
    }
}
