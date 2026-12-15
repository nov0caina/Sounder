package org.nov0caina.sounder.online.download

import org.nov0caina.sounder.util.SongMatcher

data class TrackedDownloadInfo(
    val trackId: String,
    val localFilePath: String,
    val title: String,
    val artist: String,
    val album: String?,
)

object TrackedDownloadMatcher {
    /**
     * Resolves a local song to its Sounder [TrackedDownloadInfo] if and only if its physical path
     * matches a tracked download path or, when inside a Sounder download directory, its title and
     * artist match a completed tracked item. Never matches user-owned local files outside Sounder.
     */
    fun findMatch(
        candidatePaths: Collection<String>,
        isInSounderDir: Boolean,
        songTitle: String?,
        songArtist: String?,
        items: Collection<DownloadItem>,
        persistedPathToTrackId: Map<String, String> = emptyMap(),
    ): TrackedDownloadInfo? {
        val candidateSet = candidatePaths.mapTo(HashSet()) { it }
        if (candidateSet.isNotEmpty()) {
            for (item in items) {
                val path = item.localFilePath
                if (item.status == DownloadStatus.COMPLETED && !path.isNullOrBlank() && path in candidateSet) {
                    return TrackedDownloadInfo(
                        trackId = item.trackId,
                        localFilePath = path,
                        title = item.title,
                        artist = item.artist,
                        album = item.album,
                    )
                }
            }
            for (candidate in candidateSet) {
                val matchedId = persistedPathToTrackId[candidate]
                if (!matchedId.isNullOrBlank()) {
                    val file = java.io.File(candidate)
                    return TrackedDownloadInfo(
                        trackId = matchedId,
                        localFilePath = candidate,
                        title = songTitle?.takeIf { it.isNotBlank() } ?: file.nameWithoutExtension,
                        artist = songArtist?.takeIf { it.isNotBlank() }
                            ?: (file.parentFile?.parentFile?.name ?: ""),
                        album = file.parentFile?.name,
                    )
                }
            }
        }

        if (isInSounderDir && !songTitle.isNullOrBlank()) {
            val normTitle = SongMatcher.normalizeTitle(songTitle)
            val normArtist = SongMatcher.normalizeArtist(songArtist.orEmpty())
            for (item in items) {
                val path = item.localFilePath
                if (item.status == DownloadStatus.COMPLETED && !path.isNullOrBlank()) {
                    if (SongMatcher.matches(item.title, item.artist, normTitle, normArtist)) {
                        return TrackedDownloadInfo(
                            trackId = item.trackId,
                            localFilePath = path,
                            title = item.title,
                            artist = item.artist,
                            album = item.album,
                        )
                    }
                }
            }
        }

        return null
    }
}
