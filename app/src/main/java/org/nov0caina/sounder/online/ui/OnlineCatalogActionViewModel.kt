package org.nov0caina.sounder.online.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.online.repository.SavedAlbumRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.StoragePermissionHelper
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Activity-scoped coordinator for executing async online album and artist menu actions
 * (Play, Shuffle, Play Next, Add to queue, Add to playlist, Download album, Favorite toggle,
 * and Recent Artist removal) without being cancelled when a bottom-sheet menu closes.
 */
@HiltViewModel
class OnlineCatalogActionViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: OnlineMusicRepository,
    val downloadManager: DownloadManager,
    private val streamingCacheManager: StreamingCacheManager,
    private val favoriteArtistDao: FavoriteArtistDao,
    private val savedAlbumRepository: SavedAlbumRepository,
) : ViewModel() {

    private val preloadedAlbums = ConcurrentHashMap<String, OnlineAlbumDetail>()
    private val preloadedArtistTracks = ConcurrentHashMap<String, List<OnlineTrack>>()
    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()

    fun cachePreloadedAlbum(detail: OnlineAlbumDetail) {
        if (detail.id.isNotBlank()) {
            preloadedAlbums[detail.id] = detail
        }
        val titleKey = "${detail.title.trim().lowercase()}|${detail.artist.trim().lowercase()}"
        preloadedAlbums[titleKey] = detail
    }

    fun getPreloadedAlbum(albumId: String, title: String, artistName: String?): OnlineAlbumDetail? {
        if (albumId.isNotBlank()) {
            preloadedAlbums[albumId]?.let { return it }
        }
        val titleKey = "${title.trim().lowercase()}|${artistName.orEmpty().trim().lowercase()}"
        return preloadedAlbums[titleKey]
    }

    fun cachePreloadedArtistTracks(artistId: String, artistName: String, tracks: List<OnlineTrack>) {
        if (tracks.isEmpty()) return
        if (artistId.isNotBlank()) {
            preloadedArtistTracks[artistId] = tracks
        }
        if (artistName.isNotBlank()) {
            preloadedArtistTracks["name:${artistName.trim().lowercase()}"] = tracks
        }
    }

    private fun getPreloadedArtistTracks(artistId: String, artistName: String): List<OnlineTrack>? {
        if (artistId.isNotBlank()) {
            preloadedArtistTracks[artistId]?.let { if (it.isNotEmpty()) return it }
        }
        if (artistName.isNotBlank()) {
            preloadedArtistTracks["name:${artistName.trim().lowercase()}"]
                ?.let { if (it.isNotEmpty()) return it }
        }
        return null
    }

    private fun toSong(track: OnlineTrack, streamUrl: String? = null): Song {
        val localFile = downloadManager.getDownloadedFile(track)
        if (localFile != null && localFile.exists()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.fromFile(localFile))
        }
        val localSong = downloadManager.findSongInLibrary(track)
        if (localSong != null) {
            return localSong
        }
        if (streamingCacheManager.isTrackFullyCached(track.id)) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse("sounder://stream/${track.id}"))
        }
        val targetUri = when {
            !streamUrl.isNullOrBlank() -> Uri.parse(streamUrl)
            !track.streamUrl.isNullOrBlank() -> Uri.parse(track.streamUrl)
            else -> Uri.parse("https://music.youtube.com/watch?v=${track.id}")
        }
        val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
        return OnlineSong(track.copy(durationMs = resolvedDuration), targetUri)
    }

    private suspend fun resolveToPlayableSong(track: OnlineTrack): Song {
        val localFile = downloadManager.getDownloadedFile(track)
        if (localFile != null && localFile.exists()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.fromFile(localFile))
        }
        val localSong = downloadManager.findSongInLibrary(track)
        if (localSong != null) {
            return localSong
        }
        if (streamingCacheManager.isTrackFullyCached(track.id)) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else 0L
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse("sounder://stream/${track.id}"))
        }
        val streamInfo = repository.resolveStreamInfo(track.id, title = track.title, artist = track.artist)
        if (streamInfo != null && streamInfo.url.isNotBlank()) {
            val resolvedDuration = if (track.durationMs > 0) track.durationMs else streamInfo.durationMs
            return OnlineSong(track.copy(durationMs = resolvedDuration), Uri.parse(streamInfo.url))
        }
        return toSong(track)
    }

    private suspend fun resolveAlbumDetailOrNotify(album: OnlineAlbumSummary): OnlineAlbumDetail? {
        getPreloadedAlbum(album.id, album.title, album.artistName)?.let { cached ->
            if (cached.tracks.isNotEmpty()) return cached
        }
        if (!NetworkUtil.isConnected(context)) {
            withContext(Dispatchers.Main) {
                context.showToast(R.string.home_offline_still_no_internet)
            }
            return null
        }
        val resolved = resolveOnlineAlbumDetail(
            repository = repository,
            browseId = album.id,
            albumTitle = album.title,
            artistName = album.artistName,
        )
        if (resolved == null || resolved.tracks.isEmpty()) {
            withContext(Dispatchers.Main) {
                context.showToast(R.string.err_album_resolve_failed)
            }
            return null
        }
        cachePreloadedAlbum(resolved)
        return resolved
    }

    private suspend fun resolveArtistTracksOrNotify(artist: OnlineArtistSummary): List<OnlineTrack>? {
        getPreloadedArtistTracks(artist.id, artist.name)?.let { cached ->
            if (cached.isNotEmpty()) return cached
        }
        if (!NetworkUtil.isConnected(context)) {
            withContext(Dispatchers.Main) {
                context.showToast(R.string.home_offline_still_no_internet)
            }
            return null
        }
        val resolvedId = if (artist.id.isNotBlank()) {
            artist.id
        } else {
            repository.queryCategorized(artist.name).artists.firstOrNull()?.id.orEmpty()
        }
        val tracks = mutableListOf<OnlineTrack>()
        if (resolvedId.isNotBlank()) {
            try {
                val detail = repository.browseArtist(resolvedId, recordRecent = false)
                tracks.addAll(detail.topSongs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to browse artist %s for menu action", artist.name)
            }
        }
        if (tracks.isEmpty() && artist.name.isNotBlank()) {
            try {
                val search = repository.queryCategorized("${artist.name} songs")
                tracks.addAll(
                    search.tracks.filter { OnlineArtistViewModel.isArtistMatch(it.artist, artist.name) }
                        .ifEmpty { search.tracks }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Fallback artist track search failed for %s", artist.name)
            }
        }
        if (tracks.isEmpty()) {
            withContext(Dispatchers.Main) {
                context.showToast(R.string.err_artist_resolve_failed)
            }
            return null
        }
        cachePreloadedArtistTracks(resolvedId.ifBlank { artist.id }, artist.name, tracks)
        return tracks
    }

    fun playAlbum(
        album: OnlineAlbumSummary,
        playbackModel: PlaybackViewModel,
        shuffle: Boolean = false,
    ) {
        viewModelScope.launch {
            val detail = resolveAlbumDetailOrNotify(album) ?: return@launch
            val tracks = detail.tracks
            val starter = if (shuffle) tracks.random() else tracks.first()
            val targetSong = resolveToPlayableSong(starter)
            val queue = tracks.map { t -> if (t.id == starter.id) targetSong else toSong(t) }
            val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) {
                queue
            } else {
                listOf(targetSong) + queue
            }
            withContext(Dispatchers.Main) {
                playbackModel.play(
                    targetSong,
                    finalQueue,
                    if (shuffle) ShuffleMode.ON else ShuffleMode.OFF,
                )
            }
            prefetchTracks(tracks, excludeId = starter.id)
        }
    }

    fun playAlbumNext(album: OnlineAlbumSummary, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            val detail = resolveAlbumDetailOrNotify(album) ?: return@launch
            val songs = detail.tracks.map { toSong(it) }
            withContext(Dispatchers.Main) {
                playbackModel.playNext(songs)
                context.showToast(R.string.lng_play_next)
            }
            prefetchTracks(detail.tracks)
        }
    }

    fun addAlbumToQueue(album: OnlineAlbumSummary, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            val detail = resolveAlbumDetailOrNotify(album) ?: return@launch
            val songs = detail.tracks.map { toSong(it) }
            withContext(Dispatchers.Main) {
                playbackModel.addToQueue(songs)
                context.showToast(R.string.lng_queue_added)
            }
            prefetchTracks(detail.tracks)
        }
    }

    fun addAlbumToPlaylist(album: OnlineAlbumSummary, musicModel: MusicViewModel) {
        viewModelScope.launch {
            val detail = resolveAlbumDetailOrNotify(album) ?: return@launch
            val songs = detail.tracks.map { toSong(it) }
            withContext(Dispatchers.Main) {
                musicModel.addToPlaylist(songs)
            }
        }
    }

    fun downloadAlbum(album: OnlineAlbumSummary) {
        if (!StoragePermissionHelper.hasPermission(context)) {
            context.showToast(R.string.msg_storage_permission_required)
            return
        }
        viewModelScope.launch {
            val detail = resolveAlbumDetailOrNotify(album) ?: return@launch
            val undownloaded = detail.tracks.count { !downloadManager.isDownloaded(it) }
            if (undownloaded <= 0) {
                withContext(Dispatchers.Main) {
                    context.showToast(R.string.album_already_downloaded)
                }
                return@launch
            }
            downloadManager.enqueueAlbum(detail, allowMeteredNetwork = false)
            withContext(Dispatchers.Main) {
                context.showToast(context.getString(R.string.album_enqueued_for_download, undownloaded))
            }
        }
    }

    fun shuffleArtist(artist: OnlineArtistSummary, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            val tracks = resolveArtistTracksOrNotify(artist) ?: return@launch
            val starter = tracks.random()
            val targetSong = resolveToPlayableSong(starter)
            val queue = tracks.map { t -> if (t.id == starter.id) targetSong else toSong(t) }
            val finalQueue = if (queue.any { it.uid.toString() == targetSong.uid.toString() }) {
                queue
            } else {
                listOf(targetSong) + queue
            }
            withContext(Dispatchers.Main) {
                playbackModel.play(targetSong, finalQueue, ShuffleMode.ON)
            }
            prefetchTracks(tracks, excludeId = starter.id)
        }
    }

    fun playArtistNext(artist: OnlineArtistSummary, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            val tracks = resolveArtistTracksOrNotify(artist) ?: return@launch
            val songs = tracks.map { toSong(it) }
            withContext(Dispatchers.Main) {
                playbackModel.playNext(songs)
                context.showToast(R.string.lng_play_next)
            }
            prefetchTracks(tracks)
        }
    }

    fun addArtistToQueue(artist: OnlineArtistSummary, playbackModel: PlaybackViewModel) {
        viewModelScope.launch {
            val tracks = resolveArtistTracksOrNotify(artist) ?: return@launch
            val songs = tracks.map { toSong(it) }
            withContext(Dispatchers.Main) {
                playbackModel.addToQueue(songs)
                context.showToast(R.string.lng_queue_added)
            }
            prefetchTracks(tracks)
        }
    }

    fun toggleSaveAlbum(album: OnlineAlbumSummary, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val isNowSaved = toggleSaveAlbumCore(
                album = album,
                isSaved = { id -> savedAlbumRepository.isSaved(id) },
                resolveDetail = { summary -> resolveAlbumDetailOrNotify(summary) },
                saveDetail = { detail -> savedAlbumRepository.saveAlbum(detail) },
                removeById = { id -> savedAlbumRepository.removeSavedAlbum(id) },
            ) ?: return@launch
            withContext(Dispatchers.Main) {
                context.showToast(
                    if (isNowSaved) R.string.msg_album_saved_to_library
                    else R.string.msg_album_removed_from_library
                )
                onResult(isNowSaved)
            }
        }
    }

    fun toggleFavoriteArtist(artist: OnlineArtistSummary, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            var resolvedArtist = artist
            if (resolvedArtist.id.isBlank() && resolvedArtist.name.isNotBlank() && NetworkUtil.isConnected(context)) {
                val found = repository.queryCategorized(resolvedArtist.name).artists.firstOrNull()
                if (found != null) {
                    resolvedArtist = found
                }
            }
            if (resolvedArtist.id.isBlank()) return@launch
            val currentlyFav = favoriteArtistDao.isFavorite(resolvedArtist.id)
            val isNowFav = if (currentlyFav) {
                favoriteArtistDao.deleteById(resolvedArtist.id)
                false
            } else {
                favoriteArtistDao.insertOrUpdate(FavoriteArtistEntity.fromSummary(resolvedArtist))
                true
            }
            withContext(Dispatchers.Main) {
                onResult(isNowFav)
            }
        }
    }

    fun removeRecentArtist(artist: OnlineArtistSummary, onRemoved: () -> Unit) {
        viewModelScope.launch {
            repository.removeRecentArtist(artist)
            withContext(Dispatchers.Main) {
                onRemoved()
            }
        }
    }

    fun restoreRecentArtist(artist: OnlineArtistSummary) {
        viewModelScope.launch {
            repository.recordRecentArtist(artist)
        }
    }

    private fun prefetchTracks(tracks: List<OnlineTrack>, excludeId: String? = null) {
        playbackJobCoordinator.scheduleTrackPrefetch(
            scope = viewModelScope,
            tracks = tracks,
            currentTrackId = excludeId,
            downloadManager = downloadManager,
            streamingCacheManager = streamingCacheManager,
            repository = repository,
        )
    }

    internal companion object {
        suspend fun toggleSaveAlbumCore(
            album: OnlineAlbumSummary,
            isSaved: suspend (String) -> Boolean,
            resolveDetail: suspend (OnlineAlbumSummary) -> OnlineAlbumDetail?,
            saveDetail: suspend (OnlineAlbumDetail) -> Unit,
            removeById: suspend (String) -> Unit,
        ): Boolean? {
            if (album.id.isNotBlank() && isSaved(album.id)) {
                removeById(album.id)
                return false
            }
            val detail = resolveDetail(album) ?: return null
            saveDetail(detail)
            return true
        }
    }
}
