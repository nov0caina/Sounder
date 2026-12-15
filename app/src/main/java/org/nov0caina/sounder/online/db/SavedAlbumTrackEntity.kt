package org.nov0caina.sounder.online.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import org.nov0caina.sounder.online.model.OnlineTrack

@Entity(
    tableName = "saved_album_tracks",
    primaryKeys = ["album_id", "track_id"],
    foreignKeys = [
        ForeignKey(
            entity = SavedAlbumEntity::class,
            parentColumns = ["album_id"],
            childColumns = ["album_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["album_id"]),
    ],
)
data class SavedAlbumTrackEntity(
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "track_id")
    val trackId: String,

    @ColumnInfo(name = "track_index")
    val trackIndex: Int,

    @ColumnInfo(name = "disc_number")
    val discNumber: Int? = null,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "artist")
    val artist: String,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long,

    @ColumnInfo(name = "artwork_url")
    val artworkUrl: String?,
) {
    fun toOnlineTrack(
        albumTitle: String,
        albumArtistId: String?,
        albumYear: Int?,
        albumCoverUrl: String?,
    ): OnlineTrack =
        OnlineTrack(
            id = trackId,
            title = title,
            artist = artist,
            album = albumTitle,
            durationMs = durationMs,
            artworkUrl = artworkUrl ?: albumCoverUrl,
            trackNumber = trackIndex,
            year = albumYear,
            isStudioTrack = true,
            albumId = albumId,
            artistId = albumArtistId,
        )
}
