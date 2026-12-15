package org.nov0caina.sounder.detail

import org.nov0caina.sounder.online.model.OnlineSong
import org.oxycblt.musikr.Song

/**
 * Pure policy helpers for offline presentation and playback filtering in [AlbumDetailFragment].
 */
object AlbumOfflinePlaybackPolicy {

    fun isSongDisabledOffline(
        song: Song,
        isConnected: Boolean,
        isTrackAvailableOffline: (String) -> Boolean,
    ): Boolean {
        if (isConnected) return false
        if (song !is OnlineSong) return false
        return !isTrackAvailableOffline(song.onlineTrack.id)
    }

    fun filterPlayableSongs(
        songs: Collection<Song>,
        isConnected: Boolean,
        isTrackAvailableOffline: (String) -> Boolean,
    ): List<Song> {
        if (isConnected) return songs.toList()
        return songs.filter { song ->
            !isSongDisabledOffline(song, isConnected = false, isTrackAvailableOffline = isTrackAvailableOffline)
        }
    }
}
