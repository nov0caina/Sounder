package org.nov0caina.sounder.online.download

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

enum class PlaylistDownloadStatus {
    HIDDEN,
    AVAILABLE,
    DOWNLOADING,
    COMPLETED,
}

data class PlaylistDownloadSummary(
    val totalOnlineCount: Int,
    val downloadedCount: Int,
    val downloadingCount: Int,
    val pendingTracks: List<OnlineTrack>,
    val activeTracks: List<OnlineTrack>,
    val activeTrackIds: List<String>,
    val downloadedLocalSongs: List<Song>,
    val downloadedOnlineTracks: List<OnlineTrack>,
    val tracksToPreserveOnline: List<OnlineSong>,
    val status: PlaylistDownloadStatus,
) {
    val isSameHeaderState: (PlaylistDownloadSummary) -> Boolean
        get() = { other ->
            status == other.status &&
                downloadedCount == other.downloadedCount &&
                totalOnlineCount == other.totalOnlineCount
        }

    fun hasSameHeaderVisuals(other: PlaylistDownloadSummary): Boolean =
        status == other.status &&
            downloadedCount == other.downloadedCount &&
            totalOnlineCount == other.totalOnlineCount

    companion object {
        val HIDDEN = PlaylistDownloadSummary(
            totalOnlineCount = 0,
            downloadedCount = 0,
            downloadingCount = 0,
            pendingTracks = emptyList(),
            activeTracks = emptyList(),
            activeTrackIds = emptyList(),
            downloadedLocalSongs = emptyList(),
            downloadedOnlineTracks = emptyList(),
            tracksToPreserveOnline = emptyList(),
            status = PlaylistDownloadStatus.HIDDEN,
        )
    }
}

object PlaylistDownloadResolver {

    suspend fun resolveAsync(
        context: Context,
        playlist: Playlist,
        musicRepository: MusicRepository,
        downloadManager: DownloadManager,
    ): PlaylistDownloadSummary =
        withContext(Dispatchers.Default) {
            resolve(context, playlist, musicRepository, downloadManager)
        }

    fun resolve(
        context: Context,
        playlist: Playlist,
        musicRepository: MusicRepository,
        downloadManager: DownloadManager,
    ): PlaylistDownloadSummary {
        val playlistName = playlist.name.resolve(context)
        val onlineTracks = musicRepository.getOnlineTracksForPlaylist(playlistName)
        val existingOnlineTrackIds = onlineTracks.mapTo(HashSet()) { it.onlineTrack.id }
        val deduplicated = SongMatcher.deduplicateSongs(
            playlist.songs + onlineTracks,
            context,
        )
        val trackedSnapshot = downloadManager.getTrackedDownloadsSnapshot()
        val persistedPathToTrackId = HashMap<String, String>(trackedSnapshot.size)
        for ((trackId, path) in trackedSnapshot) {
            persistedPathToTrackId[path] = trackId
        }
        return resolve(
            songs = deduplicated,
            isDownloaded = { track -> downloadManager.isDownloaded(track) },
            isEnqueuedOrDownloading = { track -> downloadManager.isEnqueuedOrDownloading(track) },
            findLocalLibrarySong = { track -> downloadManager.findSongInLibrary(track) },
            findTrackedDownloadForLocalSong = { song ->
                downloadManager.findTrackedDownloadForSong(context, song, persistedPathToTrackId)
            },
            localSongMetadata = { song ->
                val title = try { song.name.resolve(context) } catch (_: Exception) { "" }
                val artist = try { song.artists.resolveNames(context) } catch (_: Exception) { "" }
                val album = try { song.album.name.resolve(context) } catch (_: Exception) { null }
                Triple(title, artist, album)
            },
            existingOnlineTrackIds = existingOnlineTrackIds,
            uriBuilder = Uri::parse,
        )
    }

    fun resolve(
        songs: List<Song>,
        isDownloaded: (OnlineTrack) -> Boolean,
        isEnqueuedOrDownloading: (OnlineTrack) -> Boolean,
        findLocalLibrarySong: (OnlineTrack) -> Song?,
        findTrackedDownloadForLocalSong: (Song) -> TrackedDownloadInfo?,
        localSongMetadata: (Song) -> Triple<String, String, String?> = { Triple("", "", null) },
        existingOnlineTrackIds: Set<String> = emptySet(),
        uriBuilder: (String) -> Uri = Uri::parse,
    ): PlaylistDownloadSummary {
        if (songs.isEmpty()) return PlaylistDownloadSummary.HIDDEN

        val pendingTracks = mutableListOf<OnlineTrack>()
        val activeTracks = mutableListOf<OnlineTrack>()
        val downloadedLocalSongs = mutableListOf<Song>()
        val downloadedOnlineTracks = mutableListOf<OnlineTrack>()
        val tracksToPreserveOnline = mutableListOf<OnlineSong>()
        val seenTrackIds = HashSet<String>()

        var totalOnlineCount = 0
        var downloadedCount = 0
        var downloadingCount = 0

        for (song in songs) {
            if (song is OnlineSong) {
                val track = song.onlineTrack
                if (!seenTrackIds.add(track.id)) continue
                totalOnlineCount++

                when {
                    isDownloaded(track) -> {
                        downloadedCount++
                        downloadedOnlineTracks.add(track)
                        findLocalLibrarySong(track)?.let { downloadedLocalSongs.add(it) }
                        if (track.id !in existingOnlineTrackIds) {
                            tracksToPreserveOnline.add(
                                OnlineSong(
                                    track,
                                    uriBuilder("https://music.youtube.com/watch?v=${track.id}"),
                                )
                            )
                        }
                    }
                    isEnqueuedOrDownloading(track) -> {
                        downloadingCount++
                        activeTracks.add(track)
                    }
                    else -> {
                        pendingTracks.add(track)
                    }
                }
            } else {
                val tracked = findTrackedDownloadForLocalSong(song) ?: continue
                if (!seenTrackIds.add(tracked.trackId)) continue
                totalOnlineCount++
                downloadedCount++
                downloadedLocalSongs.add(song)

                val (resolvedTitle, resolvedArtist, resolvedAlbum) = localSongMetadata(song)
                val reconstructedTrack = OnlineTrack(
                    id = tracked.trackId,
                    title = resolvedTitle.takeIf { it.isNotBlank() } ?: tracked.title,
                    artist = resolvedArtist.takeIf { it.isNotBlank() } ?: tracked.artist,
                    album = resolvedAlbum?.takeIf { it.isNotBlank() } ?: tracked.album,
                    durationMs = song.durationMs,
                    artworkUrl = null,
                )
                downloadedOnlineTracks.add(reconstructedTrack)
                if (tracked.trackId !in existingOnlineTrackIds) {
                    tracksToPreserveOnline.add(
                        OnlineSong(
                            reconstructedTrack,
                            uriBuilder("https://music.youtube.com/watch?v=${tracked.trackId}"),
                        )
                    )
                }
            }
        }

        if (totalOnlineCount == 0) {
            return PlaylistDownloadSummary.HIDDEN
        }

        val status = when {
            activeTracks.isNotEmpty() -> PlaylistDownloadStatus.DOWNLOADING
            pendingTracks.isNotEmpty() -> PlaylistDownloadStatus.AVAILABLE
            else -> PlaylistDownloadStatus.COMPLETED
        }

        return PlaylistDownloadSummary(
            totalOnlineCount = totalOnlineCount,
            downloadedCount = downloadedCount,
            downloadingCount = downloadingCount,
            pendingTracks = pendingTracks,
            activeTracks = activeTracks,
            activeTrackIds = activeTracks.map { it.id },
            downloadedLocalSongs = downloadedLocalSongs,
            downloadedOnlineTracks = downloadedOnlineTracks,
            tracksToPreserveOnline = tracksToPreserveOnline,
            status = status,
        )
    }
}
