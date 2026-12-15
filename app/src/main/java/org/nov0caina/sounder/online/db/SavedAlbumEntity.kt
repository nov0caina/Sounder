package org.nov0caina.sounder.online.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary

@Entity(
    tableName = "saved_albums",
    indices = [
        Index(value = ["added_at"]),
    ],
)
data class SavedAlbumEntity(
    @PrimaryKey
    @ColumnInfo(name = "album_id")
    val albumId: String,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "artist")
    val artist: String,

    @ColumnInfo(name = "artist_id")
    val artistId: String?,

    @ColumnInfo(name = "year")
    val year: String?,

    @ColumnInfo(name = "cover_url")
    val coverUrl: String?,

    @ColumnInfo(name = "track_count")
    val trackCount: Int,

    @ColumnInfo(name = "total_duration_ms")
    val totalDurationMs: Long,

    @ColumnInfo(name = "added_at")
    val addedAt: Long = System.currentTimeMillis(),
) {
    fun toSummary(): OnlineAlbumSummary =
        OnlineAlbumSummary(
            id = albumId,
            title = title,
            year = year,
            coverUrl = coverUrl,
            artistName = artist,
            artistId = artistId,
        )

    companion object {
        fun fromDetail(
            detail: OnlineAlbumDetail,
            addedAt: Long = System.currentTimeMillis(),
        ): SavedAlbumEntity =
            SavedAlbumEntity(
                albumId = detail.id,
                title = detail.title,
                artist = detail.artist,
                artistId = detail.artistId,
                year = detail.year,
                coverUrl = detail.coverUrl,
                trackCount = detail.tracks.size,
                totalDurationMs = detail.tracks.sumOf { it.durationMs.coerceAtLeast(0L) },
                addedAt = addedAt,
            )
    }
}
