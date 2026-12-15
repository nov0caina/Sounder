package org.nov0caina.sounder.online.recommendation

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class OnDeviceAffinityEngineTest {

    private fun record(
        trackId: String,
        title: String,
        artist: String,
        timestamp: Long,
        playedMs: Long = 180_000L,
        durationMs: Long = 200_000L,
        timeOfDay: Int = PlaybackRecord.TIME_MORNING,
        dayOfWeek: Int = Calendar.MONDAY,
    ) = PlaybackRecord(
        trackId = trackId,
        title = title,
        artist = artist,
        durationMs = durationMs,
        playedMs = playedMs,
        timestamp = timestamp,
        timeOfDay = timeOfDay,
        dayOfWeek = dayOfWeek,
        sourceType = PlaybackRecord.SOURCE_STREAM,
    )

    @Test
    fun exponentialDecayAndCompletionWeight_rankRecentCompletedPlaysAboveOldPartialPlays() {
        val nowMs = 60L * 24L * 60L * 60L * 1000L
        val twentyEightDaysAgo = nowMs - 28L * 24L * 60L * 60L * 1000L

        val records = listOf(
            // 3 old, barely-over-threshold 35s plays 28 days ago (decay=0.25, completion~0.54)
            record("old1", "Old Partial", "Old Band", twentyEightDaysAgo, playedMs = 35_000L, durationMs = 200_000L),
            record("old1", "Old Partial", "Old Band", twentyEightDaysAgo + 1_000L, playedMs = 35_000L, durationMs = 200_000L),
            record("old1", "Old Partial", "Old Band", twentyEightDaysAgo + 2_000L, playedMs = 35_000L, durationMs = 200_000L),
            // 2 recent full 100% plays today (decay=1.0, completion=1.2)
            record("new1", "Fresh Full", "Fresh Band", nowMs - 1_000L, playedMs = 200_000L, durationMs = 200_000L),
            record("new1", "Fresh Full", "Fresh Band", nowMs - 500L, playedMs = 200_000L, durationMs = 200_000L),
        )

        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = records,
            nowMs = nowMs,
            sinceTimestampMs = 0L,
        )

        assertEquals(listOf("new1", "old1"), snapshot.rankedFamiliarTracks.map { it.track.id })
        assertEquals(listOf("Fresh Band", "Old Band"), snapshot.rankedArtists.map { it.displayName })
    }

    @Test
    fun splitArtistCredits_handlesCollaborationsWhilePreservingBandNames() {
        val acdc = OnDeviceAffinityEngine.splitArtistCredits("AC/DC")
        assertEquals(listOf("AC/DC" to 1.0), acdc)

        val lilNasX = OnDeviceAffinityEngine.splitArtistCredits("Lil Nas X")
        assertEquals(listOf("Lil Nas X" to 1.0), lilNasX)

        val collab = OnDeviceAffinityEngine.splitArtistCredits("Bad Bunny, Jhayco feat. Mora")
        assertEquals(3, collab.size)
        assertEquals("Bad Bunny" to 1.0, collab[0])
        assertEquals("Jhayco" to 0.55, collab[1])
        assertEquals("Mora" to 0.55, collab[2])
    }

    @Test
    fun selectSeedArtists_preventsSavedFavoritesFromStarvingActivePlaybackHistory() {
        val nowMs = 10_000_000L
        val favorites = (1..4).map { i ->
            OnlineArtistSummary("UC_fav_$i", "FavArtist $i", null, null)
        }
        val records = (1..6).map { i ->
            record("t_$i", "Song $i", "ActivePlayedBand", nowMs - i * 1_000L)
        }

        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = records,
            favoriteArtists = favorites,
            nowMs = nowMs,
            sinceTimestampMs = nowMs - 100_000L,
        )
        val selected = OnDeviceAffinityEngine.selectSeedArtists(snapshot, minPlays = 2, maxArtists = 4)
        val names = selected.map { it.displayName }

        assertEquals(4, names.size)
        assertTrue("Active playback artist must not be starved by 4 favorites: $names", "ActivePlayedBand" in names)
    }

    @Test
    fun favoritedAndDownloadedSongs_contributeSeedsWithoutFavoriteArtists() {
        val favSong = OnlineTrack("dQw4w9WgXcQ", "Fav Song", "Hearted Artist", null, 200_000L, null)
        val dlSong = OnlineTrack("9bZkp7q19f0", "DL Song", "Downloaded Artist", null, 200_000L, null)

        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            favoritedTracks = listOf(favSong),
            downloadedTracks = listOf(dlSong),
        )
        val seeds = OnDeviceAffinityEngine.selectSeedArtists(snapshot, minPlays = 2, maxArtists = 3)
        assertEquals(listOf("Hearted Artist", "Downloaded Artist"), seeds.map { it.displayName })
    }

    @Test
    fun selectFeaturedSeedArtist_rotatesAcrossTopPoolAndRespectsExclusions() {
        val nowMs = 10_000_000L
        val excluded = OnlineArtistSummary("UC_ex", "Blocked Band", null, null)
        val filter = RecommendationExclusionFilter(listOf(ExcludedRecommendationEntity.fromArtist(excluded)))
        val favorites = listOf(
            excluded,
            OnlineArtistSummary("UC_1", "Alpha", null, null),
            OnlineArtistSummary("UC_2", "Beta", null, null),
            OnlineArtistSummary("UC_3", "Gamma", null, null),
        )

        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            favoriteArtists = favorites,
            nowMs = nowMs,
            exclusionFilter = filter,
        )
        val seeds = OnDeviceAffinityEngine.selectSeedArtists(snapshot, minPlays = 2, maxArtists = 4)
        assertFalse(seeds.any { it.displayName == "Blocked Band" })

        val draw0 = OnDeviceAffinityEngine.selectFeaturedSeedArtist(seeds, rotationCursor = 0, recentRotatedNorms = emptyList())
        val draw1 = OnDeviceAffinityEngine.selectFeaturedSeedArtist(seeds, rotationCursor = 1, recentRotatedNorms = listOf("alpha"))
        val draw2 = OnDeviceAffinityEngine.selectFeaturedSeedArtist(seeds, rotationCursor = 2, recentRotatedNorms = listOf("beta"))

        assertEquals("Alpha", draw0?.displayName)
        assertEquals("Beta", draw1?.displayName)
        assertEquals("Gamma", draw2?.displayName)
    }

    @Test
    fun buildSnapshot_returnsEmptyWhenInsightsDisabled() {
        val snapshot = OnDeviceAffinityEngine.buildSnapshot(
            records = listOf(record("1", "Song", "Artist", 1_000L)),
            insightsEnabled = false,
        )
        assertTrue(snapshot.rankedArtists.isEmpty())
        assertTrue(snapshot.rankedFamiliarTracks.isEmpty())
        assertNull(OnDeviceAffinityEngine.selectTopTimeBucketSeedTrack(snapshot, PlaybackRecord.TIME_MORNING))
    }
}
