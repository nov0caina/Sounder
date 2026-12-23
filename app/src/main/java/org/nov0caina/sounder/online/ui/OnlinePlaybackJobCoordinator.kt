package org.nov0caina.sounder.online.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.oxycblt.musikr.Song
import timber.log.Timber as L

internal const val LOOKAHEAD_PREFETCH_COUNT = 3

/**
 * Selects up to [limit] distinct upcoming tracks immediately following [currentTrackId]
 * so lookahead prefetching warms only the immediate queue horizon instead of saturating HTTP pools.
 */
internal fun selectUpcomingTracksForPrefetch(
    tracks: List<OnlineTrack>,
    currentTrackId: String?,
    limit: Int = LOOKAHEAD_PREFETCH_COUNT,
): List<OnlineTrack> {
    if (tracks.isEmpty() || limit <= 0) return emptyList()
    val startIndex =
        if (currentTrackId.isNullOrBlank()) {
            0
        } else {
            val idx = tracks.indexOfFirst { it.id == currentTrackId }
            if (idx >= 0) idx + 1 else 0
        }
    val seen = HashSet<String>(limit)
    val result = ArrayList<OnlineTrack>(limit)
    for (i in startIndex until tracks.size) {
        val t = tracks[i]
        if (t.id != currentTrackId && t.id.isNotBlank() && seen.add(t.id)) {
            result.add(t)
            if (result.size >= limit) break
        }
    }
    return result
}

/**
 * Guards delayed background queue appends so tracks are added only when [activeSong]
 * still represents the started online track.
 */
internal fun isSameActiveTrack(
    activeSong: Song?,
    targetTrackId: String,
    targetSongUid: String?,
): Boolean {
    if (activeSong == null) return false
    if (activeSong is OnlineSong && activeSong.onlineTrack.id == targetTrackId) return true
    return targetSongUid != null && activeSong.uid.toString() == targetSongUid
}

/**
 * Coordinates cancellable background queue enrichment and bounded lookahead prefetching per ViewModel,
 * preventing stale tasks from outliving a user's rapid track switch.
 */
internal class OnlinePlaybackJobCoordinator {
    private var playbackResolutionJob: Job? = null
    private var queueEnrichmentJob: Job? = null
    private var prefetchJob: Job? = null

    fun cancelBackgroundWork() {
        playbackResolutionJob?.cancel()
        playbackResolutionJob = null
        queueEnrichmentJob?.cancel()
        queueEnrichmentJob = null
        prefetchJob?.cancel()
        prefetchJob = null
    }

    fun launchPlaybackResolution(
        scope: CoroutineScope,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        playbackResolutionJob?.cancel()
        return scope.launch(block = block).also { playbackResolutionJob = it }
    }

    fun launchQueueEnrichment(
        scope: CoroutineScope,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        queueEnrichmentJob?.cancel()
        return scope.launch(block = block).also { queueEnrichmentJob = it }
    }

    fun launchPrefetch(
        scope: CoroutineScope,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        prefetchJob?.cancel()
        return scope.launch(dispatcher, block = block).also { prefetchJob = it }
    }

    fun scheduleTrackPrefetch(
        scope: CoroutineScope,
        tracks: List<OnlineTrack>,
        currentTrackId: String?,
        downloadManager: DownloadManager,
        streamingCacheManager: StreamingCacheManager,
        repository: OnlineMusicRepository,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        limit: Int = LOOKAHEAD_PREFETCH_COUNT,
    ): Job? {
        val candidates = selectUpcomingTracksForPrefetch(tracks, currentTrackId, limit)
        if (candidates.isEmpty()) {
            prefetchJob?.cancel()
            prefetchJob = null
            return null
        }
        return launchPrefetch(scope, dispatcher) {
            for (track in candidates) {
                ensureActive()
                try {
                    val isLocallyAvailable =
                        downloadManager.isDownloaded(track) ||
                            streamingCacheManager.isTrackFullyCached(track.id)
                    if (!isLocallyAvailable) {
                        repository.resolveStreamInfo(
                            track.id,
                            title = track.title,
                            artist = track.artist,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.w(e, "Prefetch failed for track %s", track.title)
                }
            }
        }
    }
}
