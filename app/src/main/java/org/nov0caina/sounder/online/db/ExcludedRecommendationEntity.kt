package org.nov0caina.sounder.online.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.SongMatcher

/**
 * Type of online catalog item excluded from recommendations.
 */
enum class ExcludedRecommendationType {
    SONG,
    ALBUM,
    ARTIST;

    companion object {
        fun fromString(raw: String?): ExcludedRecommendationType =
            when (raw?.uppercase()) {
                "ALBUM" -> ALBUM
                "ARTIST" -> ARTIST
                else -> SONG
            }
    }
}

/**
 * Local persistence entity storing an excluded online song, album, or artist along with
 * display metadata so Settings > Content can render and restore exclusions even offline.
 */
@Entity(
    tableName = "excluded_recommendations",
    indices = [
        Index(value = ["excluded_at"]),
        Index(value = ["type"]),
    ],
)
data class ExcludedRecommendationEntity(
    @PrimaryKey
    @ColumnInfo(name = "entry_key")
    val entryKey: String,

    @ColumnInfo(name = "type")
    val type: String,

    @ColumnInfo(name = "item_id")
    val itemId: String,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "subtitle")
    val subtitle: String? = null,

    @ColumnInfo(name = "artist_id")
    val artistId: String? = null,

    @ColumnInfo(name = "album_id")
    val albumId: String? = null,

    @ColumnInfo(name = "artwork_url")
    val artworkUrl: String? = null,

    @ColumnInfo(name = "excluded_at")
    val excludedAt: Long = System.currentTimeMillis(),
) {
    val recommendationType: ExcludedRecommendationType
        get() = ExcludedRecommendationType.fromString(type)

    companion object {
        fun songKey(trackId: String, title: String, artist: String): String {
            val trimmedId = trackId.trim()
            return if (trimmedId.isNotEmpty()) {
                "SONG:$trimmedId"
            } else {
                "SONG:${SongMatcher.normalizeTitle(title)}|${SongMatcher.normalizeArtist(artist)}"
            }
        }

        fun albumKey(albumId: String, title: String, artistName: String?): String {
            val trimmedId = albumId.trim()
            return if (trimmedId.isNotEmpty()) {
                "ALBUM:$trimmedId"
            } else {
                "ALBUM:${SongMatcher.normalizeTitle(title)}|${SongMatcher.normalizeArtist(artistName)}"
            }
        }

        fun artistKey(artistId: String, name: String): String {
            val trimmedId = artistId.trim()
            return if (trimmedId.isNotEmpty()) {
                "ARTIST:$trimmedId"
            } else {
                "ARTIST:${SongMatcher.normalizeArtist(name)}"
            }
        }

        fun fromTrack(
            track: OnlineTrack,
            timestamp: Long = System.currentTimeMillis(),
        ): ExcludedRecommendationEntity =
            ExcludedRecommendationEntity(
                entryKey = songKey(track.id, track.title, track.artist),
                type = ExcludedRecommendationType.SONG.name,
                itemId = track.id.trim(),
                title = track.title.trim(),
                subtitle = track.artist.trim().ifBlank { null },
                artistId = track.artistId?.trim()?.ifBlank { null },
                albumId = track.albumId?.trim()?.ifBlank { null },
                artworkUrl = track.artworkUrl?.trim()?.ifBlank { null },
                excludedAt = timestamp,
            )

        fun fromAlbum(
            album: OnlineAlbumSummary,
            timestamp: Long = System.currentTimeMillis(),
        ): ExcludedRecommendationEntity =
            ExcludedRecommendationEntity(
                entryKey = albumKey(album.id, album.title, album.artistName),
                type = ExcludedRecommendationType.ALBUM.name,
                itemId = album.id.trim(),
                title = album.title.trim(),
                subtitle = album.artistName?.trim()?.ifBlank { null }
                    ?: album.year?.trim()?.ifBlank { null },
                artistId = album.artistId?.trim()?.ifBlank { null },
                albumId = album.id.trim().ifBlank { null },
                artworkUrl = album.coverUrl?.trim()?.ifBlank { null },
                excludedAt = timestamp,
            )

        fun fromArtist(
            artist: OnlineArtistSummary,
            timestamp: Long = System.currentTimeMillis(),
        ): ExcludedRecommendationEntity =
            ExcludedRecommendationEntity(
                entryKey = artistKey(artist.id, artist.name),
                type = ExcludedRecommendationType.ARTIST.name,
                itemId = artist.id.trim(),
                title = artist.name.trim(),
                subtitle = artist.subtitle?.trim()?.ifBlank { null },
                artistId = artist.id.trim().ifBlank { null },
                albumId = null,
                artworkUrl = artist.avatarUrl?.trim()?.ifBlank { null },
                excludedAt = timestamp,
            )
    }
}
