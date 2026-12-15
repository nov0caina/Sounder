package org.nov0caina.sounder.online.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.nov0caina.sounder.online.model.OnlineAlbumDetail

@Dao
interface SavedAlbumDao {

    @Transaction
    @Query("SELECT * FROM saved_albums ORDER BY added_at DESC")
    fun observeAllWithTracks(): Flow<List<SavedAlbumWithTracks>>

    @Query("SELECT * FROM saved_albums ORDER BY added_at DESC")
    fun observeAllAlbums(): Flow<List<SavedAlbumEntity>>

    @Transaction
    @Query("SELECT * FROM saved_albums ORDER BY added_at DESC")
    suspend fun getAllWithTracks(): List<SavedAlbumWithTracks>

    @Query("SELECT * FROM saved_albums ORDER BY added_at DESC")
    suspend fun getAllAlbums(): List<SavedAlbumEntity>

    @Transaction
    @Query("SELECT * FROM saved_albums WHERE album_id = :albumId LIMIT 1")
    suspend fun getWithTracksById(albumId: String): SavedAlbumWithTracks?

    @Query("SELECT * FROM saved_albums WHERE album_id = :albumId LIMIT 1")
    suspend fun getAlbumById(albumId: String): SavedAlbumEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM saved_albums WHERE album_id = :albumId)")
    fun observeIsSaved(albumId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_albums WHERE album_id = :albumId)")
    suspend fun isSaved(albumId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbum(album: SavedAlbumEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<SavedAlbumTrackEntity>)

    @Query("DELETE FROM saved_album_tracks WHERE album_id = :albumId")
    suspend fun deleteTracksForAlbum(albumId: String)

    @Query("DELETE FROM saved_albums WHERE album_id = :albumId")
    suspend fun deleteById(albumId: String)

    @Transaction
    suspend fun upsertAlbumWithTracks(
        album: SavedAlbumEntity,
        tracks: List<SavedAlbumTrackEntity>,
    ) {
        upsertAlbum(album)
        deleteTracksForAlbum(album.albumId)
        if (tracks.isNotEmpty()) {
            insertTracks(tracks)
        }
    }

    @Transaction
    suspend fun refreshMetadataPreservingAddedAt(detail: OnlineAlbumDetail) {
        val existing = getAlbumById(detail.id) ?: return
        val updated = SavedAlbumEntity.fromDetail(detail, addedAt = existing.addedAt).let { next ->
            if (detail.tracks.isEmpty()) {
                next.copy(
                    trackCount = existing.trackCount,
                    totalDurationMs = existing.totalDurationMs,
                )
            } else {
                next
            }
        }
        upsertAlbum(updated)
        if (detail.tracks.isNotEmpty()) {
            deleteTracksForAlbum(detail.id)
            val trackEntities = detail.tracks.mapIndexed { idx, track ->
                SavedAlbumTrackEntity(
                    albumId = detail.id,
                    trackId = track.id,
                    trackIndex = track.trackNumber ?: (idx + 1),
                    discNumber = null,
                    title = track.title,
                    artist = track.artist.ifBlank { detail.artist },
                    durationMs = track.durationMs.coerceAtLeast(0L),
                    artworkUrl = track.artworkUrl ?: detail.coverUrl,
                )
            }
            insertTracks(trackEntities)
        }
    }
}
