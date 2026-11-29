package org.nov0caina.sounder.online.exclusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.OnlineDatabase
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class RecommendationExclusionFilterTest {

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        albumId: String? = null,
        artistId: String? = null,
    ) = OnlineTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 210_000L,
        artworkUrl = "https://img/$id.jpg",
        albumId = albumId,
        artistId = artistId,
    )

    @Test
    fun songExclusion_matchesIdAndNormalizedTitleArtist_withoutHidingOtherArtistSongs() {
        val excluded = ExcludedRecommendationEntity.fromTrack(
            track(id = "vid_1", title = "Numb", artist = "Linkin Park")
        )
        val filter = RecommendationExclusionFilter(listOf(excluded))

        assertTrue(filter.isTrackExcluded(track("vid_1", "Numb", "Linkin Park")))
        // Duplicate upload / remaster with different videoId
        assertTrue(
            filter.isTrackExcluded(track("vid_99", "Numb (Official Video)", "Linkin Park"))
        )
        // Other song by the same artist remains allowed
        assertFalse(filter.isTrackExcluded(track("vid_2", "In the End", "Linkin Park")))
        // Same song title by a different artist remains allowed
        assertFalse(filter.isTrackExcluded(track("vid_3", "Numb", "U2")))
        assertNotNull(filter.findDirectSongExclusion(track("vid_1", "Numb", "Linkin Park")))
        assertNull(filter.findDirectSongExclusion(track("vid_2", "In the End", "Linkin Park")))
    }

    @Test
    fun albumExclusion_hidesAlbumAndItsTracks_withoutHidingOtherAlbumsBySameArtist() {
        val excludedAlbum = OnlineAlbumSummary(
            id = "MPRE_1",
            title = "Meteora",
            year = "2003",
            coverUrl = "https://img/meteora.jpg",
            artistName = "Linkin Park",
            artistId = "UC_LP",
        )
        val filter = RecommendationExclusionFilter(
            listOf(ExcludedRecommendationEntity.fromAlbum(excludedAlbum))
        )

        assertTrue(filter.isAlbumExcluded(excludedAlbum))
        assertTrue(
            filter.isAlbumExcluded(
                OnlineAlbumSummary(
                    id = "MPRE_ALT",
                    title = "Meteora (Remastered)",
                    artistName = "Linkin Park",
                )
            )
        )
        // Track belonging to the excluded album (by albumId or normalized album + artist)
        assertTrue(
            filter.isTrackExcluded(
                track(
                    id = "t1",
                    title = "Faint",
                    artist = "Linkin Park",
                    album = "Meteora",
                    albumId = "MPRE_1",
                )
            )
        )
        assertTrue(
            filter.isTrackExcluded(
                track(
                    id = "t2",
                    title = "Somewhere I Belong",
                    artist = "Linkin Park",
                    album = "Meteora",
                    albumId = null,
                )
            )
        )
        // Unrelated album and artist remain allowed
        assertFalse(
            filter.isAlbumExcluded(
                OnlineAlbumSummary(
                    id = "MPRE_2",
                    title = "Hybrid Theory",
                    artistName = "Linkin Park",
                    artistId = "UC_LP",
                )
            )
        )
        assertFalse(filter.isArtistExcluded("UC_LP", "Linkin Park"))
        assertFalse(
            filter.isTrackExcluded(
                track("t3", "Papercut", "Linkin Park", album = "Hybrid Theory", albumId = "MPRE_2")
            )
        )
    }

    @Test
    fun artistExclusion_cascadesAcrossArtistAlbumsTracksSeedsAndCollaborations() {
        val excludedArtist = OnlineArtistSummary(
            id = "UC_BAD",
            name = "Bad Bunny",
            avatarUrl = "https://img/bb.jpg",
        )
        val filter = RecommendationExclusionFilter(
            listOf(ExcludedRecommendationEntity.fromArtist(excludedArtist))
        )

        assertTrue(filter.isArtistExcluded("UC_BAD", "Bad Bunny"))
        assertTrue(filter.isArtistExcluded("", "Bad Bunny"))
        assertTrue(filter.isSeedArtistExcluded("Bad Bunny"))
        assertTrue(
            filter.isAlbumExcluded(
                OnlineAlbumSummary(
                    id = "ALB_BB",
                    title = "Un Verano Sin Ti",
                    artistName = "Bad Bunny",
                    artistId = "UC_BAD",
                )
            )
        )
        assertTrue(
            filter.isTrackExcluded(
                track("t_bb", "Tití Me Preguntó", "Bad Bunny", artistId = "UC_BAD")
            )
        )
        // Collaboration credit containing excluded artist
        assertTrue(
            filter.isTrackExcluded(
                track("t_feat", "Collab Track", "J Balvin feat. Bad Bunny")
            )
        )
        // Unrelated artist (even with short similar substring) must not false-positive
        val shortFilter = RecommendationExclusionFilter(
            listOf(
                ExcludedRecommendationEntity.fromArtist(
                    OnlineArtistSummary(id = "UC_LU", name = "Lu", avatarUrl = null)
                )
            )
        )
        assertTrue(shortFilter.isArtistExcluded("UC_LU", "Lu"))
        assertFalse(shortFilter.isArtistExcluded("UC_LUNA", "Luna"))
    }

    @Test
    fun entityKeysAndMigration5To6_areDeterministicAndValid() {
        assertNotNull(OnlineDatabase.MIGRATION_5_6)
        assertEquals(5, OnlineDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, OnlineDatabase.MIGRATION_5_6.endVersion)

        val k1 = ExcludedRecommendationEntity.songKey("", "Song (Official Video)", "Artist!")
        val k2 = ExcludedRecommendationEntity.songKey("", "Song", "artist")
        assertEquals(k1, k2)
    }
}
