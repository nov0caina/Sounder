package org.nov0caina.sounder.list.menu

import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.isSavedFavorite
import org.nov0caina.sounder.online.model.onlineAlbumId
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.tag.Name

data class AlbumMenuVisibilityState(
    val showDownloadAlbum: Boolean,
    val showRemoveFromLibrary: Boolean,
    val showDeleteDownloadAlbum: Boolean,
    val showOnlineAlbum: Boolean,
)

object AlbumMenuVisibility {
    fun resolve(
        album: Album,
        isTrackDownloaded: (OnlineTrack) -> Boolean,
    ): AlbumMenuVisibilityState {
        val hasLocalSongs = album.songs.any { it !is OnlineSong }
        val hasUndownloadedOnlineSongs =
            album.songs.any { it is OnlineSong && !isTrackDownloaded(it.onlineTrack) }
        val isSaved = album.isSavedFavorite
        val showOnline =
            (album.onlineAlbumId != null) || (hasLocalSongs && album.name is Name.Known)
        return AlbumMenuVisibilityState(
            showDownloadAlbum = hasUndownloadedOnlineSongs,
            showRemoveFromLibrary = isSaved,
            showDeleteDownloadAlbum = hasLocalSongs,
            showOnlineAlbum = showOnline,
        )
    }
}
