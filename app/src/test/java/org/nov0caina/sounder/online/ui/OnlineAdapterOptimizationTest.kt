package org.nov0caina.sounder.online.ui

import coil3.decode.DataSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.image.coil.NetworkOnlyCrossfadeTransitionFactory
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class OnlineAdapterOptimizationTest {

    @Test
    fun networkOnlyCrossfade_skipsMemoryAndDiskHitsAndAnimatesNetworkHits() {
        assertFalse(NetworkOnlyCrossfadeTransitionFactory.shouldCrossfade(DataSource.MEMORY_CACHE))
        assertFalse(NetworkOnlyCrossfadeTransitionFactory.shouldCrossfade(DataSource.MEMORY))
        assertFalse(NetworkOnlyCrossfadeTransitionFactory.shouldCrossfade(DataSource.DISK))
        assertTrue(NetworkOnlyCrossfadeTransitionFactory.shouldCrossfade(DataSource.NETWORK))
    }

    @Test
    fun onlineTrackDiffCallback_matchesByIdAndDetectsContentChanges() {
        val base = OnlineTrack(
            id = "vid_1",
            title = "Lateralus",
            artist = "TOOL",
            album = "Lateralus",
            durationMs = 564_000L,
            artworkUrl = "https://img/1.jpg",
        )
        val same = base.copy()
        val updatedArtwork = base.copy(artworkUrl = "https://img/2.jpg")
        val otherTrack = base.copy(id = "vid_2")

        assertTrue(OnlineTrackAdapter.Companion.DiffCallback.areItemsTheSame(base, updatedArtwork))
        assertFalse(OnlineTrackAdapter.Companion.DiffCallback.areItemsTheSame(base, otherTrack))
        assertTrue(OnlineTrackAdapter.Companion.DiffCallback.areContentsTheSame(base, same))
        assertFalse(OnlineTrackAdapter.Companion.DiffCallback.areContentsTheSame(base, updatedArtwork))
    }

    @Test
    fun onlineArtistDiffCallback_matchesByIdOrFallbackNameCaseInsensitively() {
        val artistA = OnlineArtistSummary(
            id = "UC_1",
            name = "TOOL",
            avatarUrl = "https://img/a.jpg",
            subtitle = "7M",
        )
        val updatedAvatar = artistA.copy(avatarUrl = "https://img/b.jpg")
        val blankId1 = OnlineArtistSummary(id = "", name = "Audioslave", avatarUrl = null)
        val blankId2 = OnlineArtistSummary(id = "", name = "audioslave", avatarUrl = "https://img/c.jpg")

        assertTrue(OnlineArtistAdapter.Companion.DiffCallback.areItemsTheSame(artistA, updatedAvatar))
        assertFalse(OnlineArtistAdapter.Companion.DiffCallback.areContentsTheSame(artistA, updatedAvatar))
        assertTrue(OnlineArtistAdapter.Companion.DiffCallback.areItemsTheSame(blankId1, blankId2))
        assertFalse(OnlineArtistAdapter.Companion.DiffCallback.areContentsTheSame(blankId1, blankId2))
    }

    @Test
    fun onlineTopPickDiffCallback_matchesByIdAndDetectsContentChanges() {
        val t1 = OnlineTrack("p_1", "Schism", "TOOL", "Lateralus", 407_000L, "https://img/1.jpg")
        val t1Edited = t1.copy(title = "Schism (Remastered)")
        val t2 = t1.copy(id = "p_2")

        assertTrue(OnlineTopPickAdapter.Companion.DiffCallback.areItemsTheSame(t1, t1Edited))
        assertFalse(OnlineTopPickAdapter.Companion.DiffCallback.areItemsTheSame(t1, t2))
        assertFalse(OnlineTopPickAdapter.Companion.DiffCallback.areContentsTheSame(t1, t1Edited))
        assertTrue(OnlineTopPickAdapter.Companion.DiffCallback.areContentsTheSame(t1, t1.copy()))
    }
}
