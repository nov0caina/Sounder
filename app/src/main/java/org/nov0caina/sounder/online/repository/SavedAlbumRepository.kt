package org.nov0caina.sounder.online.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.online.db.SavedAlbumDao
import org.nov0caina.sounder.online.db.SavedAlbumEntity
import org.nov0caina.sounder.online.db.SavedAlbumTrackEntity
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Music
import timber.log.Timber as L

/**
 * Coordinates persisted saved online albums in Room with the local [MusicRepository] library
 * and [DownloadManager], exposing a reactive unified [Album] projection for the Albums tab,
 * native detail view, menus, and local search.
 */
@Singleton
class SavedAlbumRepository
@Inject
constructor(
    private val savedAlbumDao: SavedAlbumDao,
    private val musicRepository: MusicRepository,
    private val downloadManager: DownloadManager,
) : MusicRepository.UpdateListener {

    interface Listener {
        fun onSavedAlbumsChanged()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listeners = mutableListOf<Listener>()
    private val recomputeRequests = Channel<Unit>(Channel.CONFLATED)

    private val _savedAlbums = MutableStateFlow<List<SavedAlbumWithTracks>>(emptyList())
    val savedAlbums: StateFlow<List<SavedAlbumWithTracks>> = _savedAlbums.asStateFlow()

    private val _albums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = _albums.asStateFlow()

    @Volatile
    private var albumsByUid: Map<Music.UID, Album> = emptyMap()

    private val _hasSavedAlbums = MutableStateFlow(false)
    val hasSavedAlbums: StateFlow<Boolean> = _hasSavedAlbums.asStateFlow()

    @Volatile
    private var latestSaved: List<SavedAlbumWithTracks> = emptyList()

    init {
        musicRepository.addUpdateListener(this)
        scope.launch(Dispatchers.Default) {
            for (ignored in recomputeRequests) {
                recomputeMergedAlbumsNow()
            }
        }
        scope.launch {
            savedAlbumDao.observeAllWithTracks().collect { list ->
                latestSaved = list
                _savedAlbums.value = list
                _hasSavedAlbums.value = list.isNotEmpty()
                scheduleRecompute()
            }
        }
        scope.launch {
            downloadManager.downloadStatuses.collect {
                if (latestSaved.isNotEmpty()) {
                    scheduleRecompute()
                }
            }
        }
    }

    @Synchronized
    fun addListener(listener: Listener) {
        if (listener !in listeners) {
            listeners.add(listener)
        }
    }

    @Synchronized
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary && (latestSaved.isNotEmpty() || _albums.value.isNotEmpty())) {
            scheduleRecompute()
        }
    }

    private fun scheduleRecompute() {
        recomputeRequests.trySend(Unit)
    }

    private suspend fun recomputeMergedAlbumsNow() {
        val localAlbums = musicRepository.library?.albums ?: emptySet()
        val savedSnapshot = latestSaved
        val hadSavedProjection = _albums.value.isNotEmpty()
        if (savedSnapshot.isEmpty()) {
            albumsByUid = emptyMap()
            _albums.value = emptyList()
            if (hadSavedProjection) {
                withContext(Dispatchers.Main.immediate) { notifyListeners() }
            }
            return
        }
        val merged = SavedAlbumMerger.merge(localAlbums, savedSnapshot)
        val uidMap = HashMap<Music.UID, Album>(merged.size)
        for (album in merged) {
            uidMap[album.uid] = album
        }
        albumsByUid = uidMap
        _albums.value = merged
        withContext(Dispatchers.Main.immediate) {
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        val snapshot = synchronized(this) { listeners.toList() }
        for (listener in snapshot) {
            listener.onSavedAlbumsChanged()
        }
    }

    fun findAlbum(uid: Music.UID): Album? {
        return albumsByUid[uid]
            ?: musicRepository.library?.findAlbum(uid)
    }

    fun observeIsSaved(albumId: String): Flow<Boolean> = savedAlbumDao.observeIsSaved(albumId)

    suspend fun isSaved(albumId: String): Boolean {
        if (albumId.isBlank()) return false
        return savedAlbumDao.isSaved(albumId)
    }

    fun isSavedCached(albumId: String): Boolean {
        if (albumId.isBlank()) return false
        return latestSaved.any { it.album.albumId == albumId }
    }

    fun getSavedAlbumDetail(browseId: String): OnlineAlbumDetail? {
        if (browseId.isBlank()) return null
        return latestSaved.firstOrNull { it.album.albumId == browseId }?.toAlbumDetail()
    }

    suspend fun findSavedAlbumDetail(browseId: String): OnlineAlbumDetail? {
        getSavedAlbumDetail(browseId)?.let { return it }
        if (browseId.isBlank()) return null
        return withContext(Dispatchers.IO) {
            savedAlbumDao.getWithTracksById(browseId)?.toAlbumDetail()
        }
    }

    private fun SavedAlbumWithTracks.toAlbumDetail(): OnlineAlbumDetail {
        val yearInt = album.year?.toIntOrNull()
        val albumTracks = orderedTracks().map { trackEntity ->
            trackEntity.toOnlineTrack(
                albumTitle = album.title,
                albumArtistId = album.artistId,
                albumYear = yearInt,
                albumCoverUrl = album.coverUrl,
            )
        }
        return OnlineAlbumDetail(
            id = album.albumId,
            title = album.title,
            artist = album.artist,
            artistId = album.artistId,
            year = album.year,
            coverUrl = album.coverUrl,
            tracks = albumTracks,
        )
    }

    suspend fun saveAlbum(detail: OnlineAlbumDetail) {
        if (detail.id.isBlank()) return
        withContext(Dispatchers.IO) {
            val existing = savedAlbumDao.getAlbumById(detail.id)
            val entity = SavedAlbumEntity.fromDetail(
                detail = detail,
                addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            )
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
            savedAlbumDao.upsertAlbumWithTracks(entity, trackEntities)
            L.d("Saved album ${detail.id} (${detail.title}) with ${trackEntities.size} tracks")
        }
    }

    suspend fun removeSavedAlbum(albumId: String) {
        if (albumId.isBlank()) return
        withContext(Dispatchers.IO) {
            savedAlbumDao.deleteById(albumId)
            L.d("Removed saved album $albumId from library")
        }
    }

    suspend fun refreshIfSaved(detail: OnlineAlbumDetail) {
        if (detail.id.isBlank()) return
        withContext(Dispatchers.IO) {
            try {
                savedAlbumDao.refreshMetadataPreservingAddedAt(detail)
            } catch (e: Exception) {
                L.w(e, "Failed to refresh saved album metadata for ${detail.id}")
            }
        }
    }
}
