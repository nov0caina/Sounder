package org.nov0caina.sounder.list.menu

import org.nov0caina.sounder.online.download.PlaylistDownloadStatus
import org.nov0caina.sounder.online.download.PlaylistDownloadSummary

enum class PlaylistMenuDownloadAction {
    NONE,
    DOWNLOAD_ALL,
    DOWNLOAD_REMAINING,
    CANCEL_DOWNLOADS,
    DELETE_DOWNLOADS,
}

data class PlaylistMenuState(
    val effectiveSongCount: Int,
    val isEmpty: Boolean,
    val showDownloadAction: Boolean,
    val downloadAction: PlaylistMenuDownloadAction,
    val remainingCount: Int,
    val downloadedCount: Int,
)

object PlaylistMenuPolicy {

    fun resolve(
        effectiveSongCount: Int,
        downloadSummary: PlaylistDownloadSummary,
    ): PlaylistMenuState {
        val action = when (downloadSummary.status) {
            PlaylistDownloadStatus.HIDDEN -> PlaylistMenuDownloadAction.NONE
            PlaylistDownloadStatus.AVAILABLE -> {
                if (downloadSummary.downloadedCount > 0) {
                    PlaylistMenuDownloadAction.DOWNLOAD_REMAINING
                } else {
                    PlaylistMenuDownloadAction.DOWNLOAD_ALL
                }
            }
            PlaylistDownloadStatus.DOWNLOADING -> PlaylistMenuDownloadAction.CANCEL_DOWNLOADS
            PlaylistDownloadStatus.COMPLETED -> PlaylistMenuDownloadAction.DELETE_DOWNLOADS
        }

        return PlaylistMenuState(
            effectiveSongCount = effectiveSongCount,
            isEmpty = effectiveSongCount <= 0,
            showDownloadAction = action != PlaylistMenuDownloadAction.NONE,
            downloadAction = action,
            remainingCount = downloadSummary.pendingTracks.size,
            downloadedCount = downloadSummary.downloadedCount,
        )
    }
}
