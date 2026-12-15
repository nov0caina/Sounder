package org.nov0caina.sounder.online.download

import android.app.Activity
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.MainActivity
import org.nov0caina.sounder.R
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveName
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.util.MediaDeletionUtil
import org.nov0caina.sounder.util.StoragePermissionHelper
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

data class BatchNetworkSplit(
    val cachedTracks: List<OnlineTrack>,
    val uncachedTracks: List<OnlineTrack>,
    val requiresCellularConfirmation: Boolean,
)

/**
 * Shared coordinator for playlist batch download, progress/cancellation dialogs,
 * multi-selection batch downloads, and safe playlist download deletion.
 */
object BatchDownloadActionHelper {

    fun splitTracksForNetwork(
        tracks: List<OnlineTrack>,
        isFullyCached: (String) -> Boolean,
        requiresCellularConfirmation: (OnlineTrack) -> Boolean,
    ): BatchNetworkSplit {
        val deduplicated = tracks.distinctBy { it.id }
        val cached = mutableListOf<OnlineTrack>()
        val uncached = mutableListOf<OnlineTrack>()
        for (track in deduplicated) {
            if (isFullyCached(track.id)) {
                cached.add(track)
            } else {
                uncached.add(track)
            }
        }
        val needsCellular = uncached.any { requiresCellularConfirmation(it) }
        return BatchNetworkSplit(
            cachedTracks = cached,
            uncachedTracks = uncached,
            requiresCellularConfirmation = needsCellular,
        )
    }

    fun handleBatchDownload(
        context: Context,
        downloadManager: DownloadManager,
        tracks: List<OnlineTrack>,
        labelForWaitingToast: String,
        onStateChanged: () -> Unit = {},
    ) {
        if (!StoragePermissionHelper.hasPermission(context)) {
            context.showToast(R.string.msg_storage_permission_required)
            return
        }

        val pending = tracks.distinctBy { it.id }.filter { !downloadManager.isDownloaded(it) }
        if (pending.isEmpty()) {
            context.showToast(R.string.msg_playlist_already_downloaded)
            onStateChanged()
            return
        }

        val split = splitTracksForNetwork(
            tracks = pending,
            isFullyCached = { trackId -> downloadManager.isTrackFullyCached(trackId) },
            requiresCellularConfirmation = { track -> downloadManager.requiresCellularConfirmation(track) },
        )

        if (split.requiresCellularConfirmation) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.dialog_download_cellular_title)
                .setMessage(
                    context.getString(
                        R.string.dialog_batch_download_cellular_message,
                        split.uncachedTracks.size,
                    )
                )
                .setPositiveButton(R.string.btn_download_now) { _, _ ->
                    val count = downloadManager.enqueueBatch(pending, allowMeteredNetwork = true)
                    if (count > 0) {
                        context.showToast(context.getString(R.string.msg_batch_enqueued_for_download, count))
                    }
                    onStateChanged()
                }
                .setNeutralButton(R.string.btn_wait_for_wifi) { _, _ ->
                    downloadManager.enqueueBatch(pending, allowMeteredNetwork = false)
                    context.showToast(context.getString(R.string.msg_download_waiting_wifi, labelForWaitingToast))
                    onStateChanged()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            val count = downloadManager.enqueueBatch(pending, allowMeteredNetwork = false)
            if (count > 0) {
                context.showToast(context.getString(R.string.msg_batch_enqueued_for_download, count))
            }
            onStateChanged()
        }
    }

    fun handlePlaylistAction(
        activity: Activity,
        scope: CoroutineScope,
        downloadManager: DownloadManager,
        musicRepository: MusicRepository,
        musicModel: MusicViewModel,
        playbackModel: PlaybackViewModel,
        playlist: Playlist,
        summary: PlaylistDownloadSummary,
        onStateChanged: () -> Unit = {},
    ) {
        when (summary.status) {
            PlaylistDownloadStatus.HIDDEN -> return
            PlaylistDownloadStatus.AVAILABLE -> {
                handleBatchDownload(
                    context = activity,
                    downloadManager = downloadManager,
                    tracks = summary.pendingTracks,
                    labelForWaitingToast = playlist.resolveName(activity),
                    onStateChanged = onStateChanged,
                )
            }
            PlaylistDownloadStatus.DOWNLOADING -> {
                val tracksToUpgrade = (summary.activeTracks + summary.pendingTracks).distinctBy { it.id }
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.dialog_playlist_downloading_title)
                    .setMessage(R.string.dialog_playlist_downloading_message)
                    .setPositiveButton(R.string.btn_download_now) { _, _ ->
                        val count = downloadManager.enqueueBatch(tracksToUpgrade, allowMeteredNetwork = true)
                        if (count > 0) {
                            activity.showToast(
                                activity.getString(R.string.msg_batch_enqueued_for_download, count)
                            )
                        }
                        onStateChanged()
                    }
                    .setNeutralButton(R.string.lbl_cancel_playlist_downloads) { _, _ ->
                        downloadManager.cancelBatch(summary.activeTrackIds)
                        activity.showToast(R.string.msg_playlist_downloads_cancelled)
                        onStateChanged()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            PlaylistDownloadStatus.COMPLETED -> {
                confirmAndDeletePlaylistDownloads(
                    activity = activity,
                    scope = scope,
                    downloadManager = downloadManager,
                    musicRepository = musicRepository,
                    musicModel = musicModel,
                    playbackModel = playbackModel,
                    playlist = playlist,
                    summary = summary,
                    onStateChanged = onStateChanged,
                )
            }
        }
    }

    private fun confirmAndDeletePlaylistDownloads(
        activity: Activity,
        scope: CoroutineScope,
        downloadManager: DownloadManager,
        musicRepository: MusicRepository,
        musicModel: MusicViewModel,
        playbackModel: PlaybackViewModel,
        playlist: Playlist,
        summary: PlaylistDownloadSummary,
        onStateChanged: () -> Unit,
    ) {
        val localSongsToDelete = summary.downloadedLocalSongs.distinctBy { it.uid }
        val onlineTracks = summary.downloadedOnlineTracks.distinctBy { it.id }
        if (localSongsToDelete.isEmpty() && onlineTracks.isEmpty()) return

        val downloadCount = maxOf(localSongsToDelete.size, onlineTracks.size)
        val appContext = activity.applicationContext
        val playlistRawName = playlist.name.resolve(appContext)
        val deletedUids = localSongsToDelete.mapTo(mutableSetOf()) { it.uid }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.lbl_delete_playlist_downloads)
            .setMessage(activity.getString(R.string.msg_confirm_delete_playlist_downloads, downloadCount))
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                if (StoragePermissionHelper.hasAllFilesAccess(activity) || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    if (!StoragePermissionHelper.hasAllFilesAccess(activity) && !StoragePermissionHelper.hasPermission(activity)) {
                        showStoragePermissionDialog(activity)
                        return@setPositiveButton
                    }
                    playbackModel.removeSongsFromQueue(deletedUids)
                    scope.launch(Dispatchers.IO) {
                        musicRepository.ensureOnlineTracksForPlaylist(playlistRawName, summary.tracksToPreserveOnline)
                        var deletedCount = MediaDeletionUtil.deleteSongFiles(appContext, localSongsToDelete)
                        deletedCount += deleteUnindexedTrackFiles(appContext, downloadManager, onlineTracks)
                        cleanTrackingAndMatcher(downloadManager, localSongsToDelete, onlineTracks)
                        withContext(Dispatchers.Main) {
                            if (deletedCount > 0 || localSongsToDelete.isEmpty()) {
                                musicModel.pruneDeletedSongs(deletedUids)
                                musicModel.refreshDebounced()
                                appContext.showToast(R.string.msg_playlist_downloads_deleted)
                                onStateChanged()
                            } else {
                                appContext.showToast(R.string.err_delete_failed)
                            }
                        }
                    }
                } else {
                    val mainAct = activity as? MainActivity
                    if (mainAct == null) {
                        appContext.showToast(R.string.err_delete_failed)
                        return@setPositiveButton
                    }
                    scope.launch(Dispatchers.IO) {
                        musicRepository.ensureOnlineTracksForPlaylist(playlistRawName, summary.tracksToPreserveOnline)
                        val preResolvedItems = localSongsToDelete.flatMap { song ->
                            val title = try { song.name.resolve(appContext) } catch (_: Exception) { null }
                            MediaDeletionUtil.getCandidateSongFiles(appContext, song)
                                .filter { it.parentFile?.exists() == true }
                                .map { it to title }
                        }
                        val uris = localSongsToDelete.map { it.uri }.distinct()
                        if (uris.isEmpty()) {
                            val directDeleted = deleteUnindexedTrackFiles(appContext, downloadManager, onlineTracks)
                            cleanTrackingAndMatcher(downloadManager, localSongsToDelete, onlineTracks)
                            withContext(Dispatchers.Main) {
                                if (directDeleted > 0) {
                                    musicModel.pruneDeletedSongs(deletedUids)
                                    musicModel.refreshDebounced()
                                    appContext.showToast(R.string.msg_playlist_downloads_deleted)
                                    onStateChanged()
                                } else {
                                    appContext.showToast(R.string.err_delete_failed)
                                }
                            }
                            return@launch
                        }

                        val intentSender = try {
                            MediaStore.createDeleteRequest(appContext.contentResolver, uris).intentSender
                        } catch (t: Throwable) {
                            L.e(t, "Failed to launch MediaStore.createDeleteRequest for playlist downloads")
                            null
                        }

                        withContext(Dispatchers.Main) {
                            if (intentSender == null) {
                                appContext.showToast(R.string.err_delete_failed)
                                return@withContext
                            }
                            if (activity.isFinishing || activity.isDestroyed) return@withContext
                            mainAct.requestMediaDeletion(intentSender) { granted ->
                                if (granted) {
                                    playbackModel.removeSongsFromQueue(deletedUids)
                                    musicModel.pruneDeletedSongs(deletedUids)
                                    scope.launch(Dispatchers.IO) {
                                        if (preResolvedItems.isNotEmpty()) {
                                            MediaDeletionUtil.cleanPostMediaStoreDeletion(appContext, preResolvedItems)
                                        }
                                        deleteUnindexedTrackFiles(appContext, downloadManager, onlineTracks)
                                        cleanTrackingAndMatcher(downloadManager, localSongsToDelete, onlineTracks)
                                        withContext(Dispatchers.Main) {
                                            musicModel.refreshDebounced()
                                            appContext.showToast(R.string.msg_playlist_downloads_deleted)
                                            onStateChanged()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteUnindexedTrackFiles(
        context: Context,
        downloadManager: DownloadManager,
        onlineTracks: List<OnlineTrack>,
    ): Int {
        var deletedCount = 0
        val deletedByDir = linkedMapOf<java.io.File, MutableList<Pair<java.io.File, String?>>>()
        val pathsToScan = mutableListOf<String>()

        for (track in onlineTracks) {
            val file = downloadManager.getDownloadedFile(track) ?: continue
            if (!file.exists()) continue
            val parent = file.parentFile
            if (parent != null) {
                val stem = file.nameWithoutExtension
                java.io.File(parent, "$stem.lrc").takeIf { it.exists() }?.delete()
                java.io.File(parent, "$stem.jpg").takeIf { it.exists() }?.delete()
                deletedByDir.getOrPut(parent) { mutableListOf() }.add(file to track.title)
            }
            if (file.delete() || !file.exists()) {
                deletedCount++
                pathsToScan.add(file.absolutePath)
            }
        }

        for ((dir, entries) in deletedByDir) {
            if (MediaDeletionUtil.cleanAlbumAndArtistDirs(dir)) {
                pathsToScan.add(dir.absolutePath)
                dir.parentFile?.let { artistDir ->
                    if (!artistDir.exists()) {
                        pathsToScan.add(artistDir.absolutePath)
                    }
                }
            } else {
                for ((file, title) in entries) {
                    MediaDeletionUtil.deleteAuxFilesForSong(dir, file, title)
                }
            }
        }

        if (pathsToScan.isNotEmpty()) {
            try {
                MediaScannerConnection.scanFile(context, pathsToScan.distinct().toTypedArray(), null, null)
            } catch (t: Throwable) {
                L.w(t, "Failed to notify MediaScanner for deleted playlist tracks")
            }
        }
        return deletedCount
    }

    private fun cleanTrackingAndMatcher(
        downloadManager: DownloadManager,
        localSongs: List<Song>,
        onlineTracks: List<OnlineTrack>,
    ) {
        downloadManager.removeDownloadsForSongs(localSongs)
        for (track in onlineTracks) {
            downloadManager.removeDownload(track.id)
        }
    }

    private fun showStoragePermissionDialog(activity: Activity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dlg_storage_manager_perm_title)
            .setMessage(R.string.dlg_storage_manager_perm_msg)
            .setPositiveButton(R.string.btn_open_settings) { _, _ ->
                try {
                    activity.startActivity(StoragePermissionHelper.createManageAllFilesAccessIntent(activity))
                } catch (_: Throwable) {
                    activity.showToast(R.string.err_no_app)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
