package org.nov0caina.sounder.online.model

import android.net.Uri
import java.util.UUID
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.interpret.Naming

enum class AlbumDownloadCoverage {
    DOWNLOADED,
    PARTIAL,
    ONLINE_ONLY,
}

/**
 * Library [Album] projection representing either a standalone saved online album or a saved
 * online album merged with a matching local/downloaded [Album].
 */
class SavedLibraryAlbum private constructor(
    override val uid: Music.UID,
    override val name: Name,
    override val artists: List<Artist>,
    override val releaseType: ReleaseType,
    override val dates: Date.Range?,
    override val covers: CoverCollection,
    override val addedMs: Long,
    val onlineAlbumId: String,
    val onlineArtistId: String?,
    val isSavedFavorite: Boolean,
    val downloadCoverage: AlbumDownloadCoverage,
    val localAlbum: Album?,
    songsBuilder: (() -> Album) -> List<Song>,
) : Album {

    override val songs: List<Song> = songsBuilder { this }

    override val durationMs: Long =
        songs.sumOf { it.durationMs.coerceAtLeast(0L) }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Album && uid == other.uid &&
            other is SavedLibraryAlbum &&
            downloadCoverage == other.downloadCoverage &&
            isSavedFavorite == other.isSavedFavorite &&
            songs == other.songs)

    override fun hashCode(): Int {
        var result = uid.hashCode()
        result = 31 * result + downloadCoverage.hashCode()
        result = 31 * result + isSavedFavorite.hashCode()
        result = 31 * result + songs.hashCode()
        return result
    }

    override fun toString(): String = "SavedLibraryAlbum(uid=$uid, name=$name, coverage=$downloadCoverage)"

    companion object {
        fun deterministicUid(onlineAlbumId: String): Music.UID {
            val uuid = UUID.nameUUIDFromBytes("saved_album_$onlineAlbumId".toByteArray())
            return Music.UID.fromString("uaa$uuid")!!
        }

        fun parseYearDateRange(year: String?): Date.Range? {
            val yearInt = year?.trim()?.take(4)?.toIntOrNull() ?: return null
            val date = Date.from(yearInt.toString()) ?: return null
            return Date.Range(date, date)
        }

        fun standalone(
            saved: SavedAlbumWithTracks,
            uriParser: (String) -> Uri = Uri::parse,
        ): SavedLibraryAlbum {
            val entity = saved.album
            val yearInt = entity.year?.trim()?.take(4)?.toIntOrNull()
            val albumArtist = OnlineArtist(entity.artist)
            val cover: Cover? = entity.coverUrl?.takeIf { it.isNotBlank() }?.let { url ->
                val firstTrackId = saved.orderedTracks().firstOrNull()?.trackId
                OnlineCover(
                    artworkUrl = url,
                    id = "saved_album_cover_${entity.albumId}",
                    trackId = firstTrackId,
                )
            }
            val orderedTracks = saved.orderedTracks()
            return SavedLibraryAlbum(
                uid = deterministicUid(entity.albumId),
                name = Naming.simple().name(entity.title, null),
                artists = listOf(albumArtist),
                releaseType = ReleaseType.Album(null),
                dates = parseYearDateRange(entity.year),
                covers = CoverCollection.from(listOfNotNull(cover)),
                addedMs = entity.addedAt,
                onlineAlbumId = entity.albumId,
                onlineArtistId = entity.artistId,
                isSavedFavorite = true,
                downloadCoverage = AlbumDownloadCoverage.ONLINE_ONLY,
                localAlbum = null,
            ) { selfRef ->
                orderedTracks.map { trackEntity ->
                    val onlineTrack = trackEntity.toOnlineTrack(
                        albumTitle = entity.title,
                        albumArtistId = entity.artistId,
                        albumYear = yearInt,
                        albumCoverUrl = entity.coverUrl,
                    )
                    OnlineSong(
                        onlineTrack = onlineTrack,
                        uri = uriParser("https://www.youtube.com/watch?v=${trackEntity.trackId}"),
                        track = trackEntity.trackIndex,
                        disc = trackEntity.discNumber?.let { Disc(it, null) },
                        parentAlbumProvider = selfRef,
                    )
                }
            }
        }

        fun merged(
            localAlbum: Album,
            saved: SavedAlbumWithTracks,
            mergedSongsBuilder: (() -> Album) -> List<Song>,
            coverage: AlbumDownloadCoverage,
        ): SavedLibraryAlbum {
            val entity = saved.album
            val fallbackCover = entity.coverUrl?.takeIf { it.isNotBlank() }?.let { url ->
                OnlineCover(
                    artworkUrl = url,
                    id = "saved_album_cover_${entity.albumId}",
                    trackId = saved.orderedTracks().firstOrNull()?.trackId,
                )
            }
            val covers = if (localAlbum.covers.covers.isNotEmpty()) {
                localAlbum.covers
            } else {
                CoverCollection.from(listOfNotNull(fallbackCover))
            }
            return SavedLibraryAlbum(
                uid = localAlbum.uid,
                name = localAlbum.name,
                artists = localAlbum.artists,
                releaseType = localAlbum.releaseType,
                dates = localAlbum.dates ?: parseYearDateRange(entity.year),
                covers = covers,
                addedMs = maxOf(localAlbum.addedMs, entity.addedAt),
                onlineAlbumId = entity.albumId,
                onlineArtistId = entity.artistId,
                isSavedFavorite = true,
                downloadCoverage = coverage,
                localAlbum = localAlbum,
                songsBuilder = mergedSongsBuilder,
            )
        }
    }
}

val Album.downloadCoverage: AlbumDownloadCoverage
    get() = (this as? SavedLibraryAlbum)?.downloadCoverage ?: AlbumDownloadCoverage.DOWNLOADED

val Album.isSavedFavorite: Boolean
    get() = (this as? SavedLibraryAlbum)?.isSavedFavorite == true

val Album.onlineAlbumId: String?
    get() = (this as? SavedLibraryAlbum)?.onlineAlbumId

val Album.onlineArtistId: String?
    get() = (this as? SavedLibraryAlbum)?.onlineArtistId
