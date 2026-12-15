package org.nov0caina.sounder.home

import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.downloadCoverage
import org.nov0caina.sounder.online.model.isSavedFavorite
import org.oxycblt.musikr.Album

enum class AlbumFilter {
    ALL,
    FAVORITES,
    DOWNLOADED,
}

fun filterAlbums(albums: List<Album>, filter: AlbumFilter): List<Album> =
    when (filter) {
        AlbumFilter.ALL -> albums
        AlbumFilter.FAVORITES -> albums.filter { it.isSavedFavorite }
        AlbumFilter.DOWNLOADED -> albums.filter {
            it.downloadCoverage != AlbumDownloadCoverage.ONLINE_ONLY
        }
    }
