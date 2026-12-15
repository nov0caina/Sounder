package org.nov0caina.sounder.online.recommendation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.OnlineAlbumSummary

class OnDeviceAffinitySavedAlbumTest {

    @Test
    fun savedAlbums_boostArtistAffinityWhenInsightsEnabled() {
        val saved = listOf(
            OnlineAlbumSummary(
                id = "MPREb_1",
                title = "Zeit",
                year = "2022",
                coverUrl = null,
                artistName = "Rammstein",
                artistId = "UC_RAMMSTEIN",
            )
        )

        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            savedAlbums = saved,
            insightsEnabled = true,
        )

        val rammstein = snapshot.rankedArtists.firstOrNull { it.displayName == "Rammstein" }
        assertTrue(rammstein != null)
        assertTrue(rammstein!!.totalScore >= 5.0)
        assertTrue(rammstein.hasNonRecordSignal)
        assertEquals("UC_RAMMSTEIN", rammstein.artistId)
    }

    @Test
    fun savedAlbums_ignoredWhenInsightsDisabledOrAlbumExcluded() {
        val album = OnlineAlbumSummary(
            id = "MPREb_excluded",
            title = "Excluded Album",
            year = "2023",
            coverUrl = null,
            artistName = "Excluded Artist",
            artistId = "UC_EX",
        )

        val disabledSnapshot = OnDeviceAffinityEngine.buildSnapshot(
            savedAlbums = listOf(album),
            insightsEnabled = false,
        )
        assertTrue(disabledSnapshot.rankedArtists.isEmpty())

        val filter = RecommendationExclusionFilter(
            listOf(ExcludedRecommendationEntity.fromAlbum(album))
        )
        val excludedSnapshot = OnDeviceAffinityEngine.buildSnapshot(
            savedAlbums = listOf(album),
            insightsEnabled = true,
            exclusionFilter = filter,
        )
        assertTrue(excludedSnapshot.rankedArtists.isEmpty())
    }
}
