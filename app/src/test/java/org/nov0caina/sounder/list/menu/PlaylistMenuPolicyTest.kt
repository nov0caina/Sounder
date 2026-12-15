package org.nov0caina.sounder.list.menu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.download.PlaylistDownloadStatus
import org.nov0caina.sounder.online.download.PlaylistDownloadSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class PlaylistMenuPolicyTest {

    private fun track(id: String) = OnlineTrack(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        artworkUrl = null,
    )

    @Test
    fun `online-only playlist is not treated as empty and shows DOWNLOAD_ALL`() {
        val summary = PlaylistDownloadSummary(
            totalOnlineCount = 5,
            downloadedCount = 0,
            downloadingCount = 0,
            pendingTracks = listOf(track("1"), track("2"), track("3"), track("4"), track("5")),
            activeTracks = emptyList(),
            activeTrackIds = emptyList(),
            downloadedLocalSongs = emptyList(),
            downloadedOnlineTracks = emptyList(),
            tracksToPreserveOnline = emptyList(),
            status = PlaylistDownloadStatus.AVAILABLE,
        )

        val state = PlaylistMenuPolicy.resolve(effectiveSongCount = 5, downloadSummary = summary)

        assertFalse(state.isEmpty)
        assertEquals(5, state.effectiveSongCount)
        assertTrue(state.showDownloadAction)
        assertEquals(PlaylistMenuDownloadAction.DOWNLOAD_ALL, state.downloadAction)
    }

    @Test
    fun `partially downloaded playlist shows DOWNLOAD_REMAINING with exact count`() {
        val summary = PlaylistDownloadSummary(
            totalOnlineCount = 5,
            downloadedCount = 2,
            downloadingCount = 0,
            pendingTracks = listOf(track("3"), track("4"), track("5")),
            activeTracks = emptyList(),
            activeTrackIds = emptyList(),
            downloadedLocalSongs = emptyList(),
            downloadedOnlineTracks = listOf(track("1"), track("2")),
            tracksToPreserveOnline = emptyList(),
            status = PlaylistDownloadStatus.AVAILABLE,
        )

        val state = PlaylistMenuPolicy.resolve(effectiveSongCount = 5, downloadSummary = summary)

        assertTrue(state.showDownloadAction)
        assertEquals(PlaylistMenuDownloadAction.DOWNLOAD_REMAINING, state.downloadAction)
        assertEquals(3, state.remainingCount)
    }

    @Test
    fun `local-only playlist hides download action`() {
        val state = PlaylistMenuPolicy.resolve(
            effectiveSongCount = 4,
            downloadSummary = PlaylistDownloadSummary.HIDDEN,
        )

        assertFalse(state.isEmpty)
        assertFalse(state.showDownloadAction)
        assertEquals(PlaylistMenuDownloadAction.NONE, state.downloadAction)
    }

    @Test
    fun `downloading playlist shows CANCEL_DOWNLOADS and completed playlist shows DELETE_DOWNLOADS`() {
        val downloadingSummary = PlaylistDownloadSummary(
            totalOnlineCount = 3,
            downloadedCount = 1,
            downloadingCount = 1,
            pendingTracks = listOf(track("3")),
            activeTracks = listOf(track("2")),
            activeTrackIds = listOf("2"),
            downloadedLocalSongs = emptyList(),
            downloadedOnlineTracks = listOf(track("1")),
            tracksToPreserveOnline = emptyList(),
            status = PlaylistDownloadStatus.DOWNLOADING,
        )
        val downloadingState = PlaylistMenuPolicy.resolve(3, downloadingSummary)
        assertTrue(downloadingState.showDownloadAction)
        assertEquals(PlaylistMenuDownloadAction.CANCEL_DOWNLOADS, downloadingState.downloadAction)

        val completedSummary = downloadingSummary.copy(
            downloadedCount = 3,
            downloadingCount = 0,
            pendingTracks = emptyList(),
            activeTracks = emptyList(),
            activeTrackIds = emptyList(),
            status = PlaylistDownloadStatus.COMPLETED,
        )
        val completedState = PlaylistMenuPolicy.resolve(3, completedSummary)
        assertTrue(completedState.showDownloadAction)
        assertEquals(PlaylistMenuDownloadAction.DELETE_DOWNLOADS, completedState.downloadAction)
    }
}
