package org.nov0caina.sounder.list.menu

import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.oxycblt.musikr.Song

object SelectionDownloadPolicy {

    /**
     * Extracts unique, undownloaded [OnlineTrack] instances from a multi-selection of [songs],
     * preserving selection order and skipping local files or already-downloaded tracks.
     */
    fun extractDownloadableTracks(
        songs: List<Song>,
        isDownloaded: (OnlineTrack) -> Boolean,
    ): List<OnlineTrack> {
        if (songs.isEmpty()) return emptyList()
        val seenIds = HashSet<String>()
        val result = mutableListOf<OnlineTrack>()
        for (song in songs) {
            if (song !is OnlineSong) continue
            val track = song.onlineTrack
            if (track.id.isBlank() || !seenIds.add(track.id)) continue
            if (!isDownloaded(track)) {
                result.add(track)
            }
        }
        return result
    }
}
