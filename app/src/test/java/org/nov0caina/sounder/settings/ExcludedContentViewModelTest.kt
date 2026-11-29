package org.nov0caina.sounder.settings

import org.junit.Assert.assertEquals
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class ExcludedContentViewModelTest {

    private val songEntity = ExcludedRecommendationEntity.fromTrack(
        OnlineTrack("s1", "Song 1", "Artist 1", null, 180_000L, null),
        timestamp = 100L,
    )
    private val albumEntity = ExcludedRecommendationEntity.fromAlbum(
        OnlineAlbumSummary("a1", "Album 1", "2020", null, "Artist 1", "art1"),
        timestamp = 200L,
    )
    private val artistEntity = ExcludedRecommendationEntity.fromArtist(
        OnlineArtistSummary("art2", "Artist 2", null),
        timestamp = 300L,
    )

    @Test
    fun buildState_computesCountsAndFiltersByType() {
        val allItems = listOf(artistEntity, albumEntity, songEntity)

        val allState = ExcludedContentViewModel.buildState(allItems, ExcludedContentFilter.ALL)
        assertEquals(3, allState.allCount)
        assertEquals(1, allState.songCount)
        assertEquals(1, allState.albumCount)
        assertEquals(1, allState.artistCount)
        assertEquals(3, allState.filteredItems.size)

        val songState = ExcludedContentViewModel.buildState(allItems, ExcludedContentFilter.SONG)
        assertEquals(listOf(songEntity), songState.filteredItems)

        val albumState = ExcludedContentViewModel.buildState(allItems, ExcludedContentFilter.ALBUM)
        assertEquals(listOf(albumEntity), albumState.filteredItems)

        val artistState = ExcludedContentViewModel.buildState(allItems, ExcludedContentFilter.ARTIST)
        assertEquals(listOf(artistEntity), artistState.filteredItems)

        val emptyState = ExcludedContentViewModel.buildState(emptyList(), ExcludedContentFilter.ALL)
        assertEquals(0, emptyState.allCount)
        assertEquals(0, emptyState.filteredItems.size)
    }
}
