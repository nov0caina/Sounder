package org.nov0caina.sounder.online.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineTrack

class BatchDownloadPolicyTest {

    private fun track(id: String) = OnlineTrack(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        artworkUrl = null,
    )

    @Test
    fun `all cached tracks bypass cellular confirmation even on metered network`() {
        val split = BatchDownloadActionHelper.splitTracksForNetwork(
            tracks = listOf(track("c1"), track("c2")),
            isFullyCached = { true },
            requiresCellularConfirmation = { true },
        )

        assertEquals(2, split.cachedTracks.size)
        assertTrue(split.uncachedTracks.isEmpty())
        assertFalse(split.requiresCellularConfirmation)
    }

    @Test
    fun `mixed cached and uncached tracks trigger single prompt counting only uncached tracks`() {
        val split = BatchDownloadActionHelper.splitTracksForNetwork(
            tracks = listOf(track("c1"), track("u1"), track("u2"), track("u1")),
            isFullyCached = { it == "c1" },
            requiresCellularConfirmation = { it.id != "c1" },
        )

        assertEquals(listOf("c1"), split.cachedTracks.map { it.id })
        assertEquals(listOf("u1", "u2"), split.uncachedTracks.map { it.id })
        assertTrue(split.requiresCellularConfirmation)
    }

    @Test
    fun `unmetered network never triggers cellular confirmation`() {
        val split = BatchDownloadActionHelper.splitTracksForNetwork(
            tracks = listOf(track("u1"), track("u2")),
            isFullyCached = { false },
            requiresCellularConfirmation = { false },
        )

        assertEquals(2, split.uncachedTracks.size)
        assertFalse(split.requiresCellularConfirmation)
    }
}
