package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineArtistSummary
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
}
