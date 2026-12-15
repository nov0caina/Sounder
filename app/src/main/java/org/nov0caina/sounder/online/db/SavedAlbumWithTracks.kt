package org.nov0caina.sounder.online.db

import androidx.room.Embedded
import androidx.room.Relation

data class SavedAlbumWithTracks(
    @Embedded val album: SavedAlbumEntity,
    @Relation(
        parentColumn = "album_id",
        entityColumn = "album_id",
    )
    val tracks: List<SavedAlbumTrackEntity>,
) {
    fun orderedTracks(): List<SavedAlbumTrackEntity> =
        tracks.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.trackIndex }))
}
