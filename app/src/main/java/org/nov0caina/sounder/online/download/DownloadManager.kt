package org.nov0caina.sounder.online.download

import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import java.io.File
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.MediaDeletionUtil
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Coordinates audio downloads, tracking overall progress and managing WorkManager jobs.
 */
@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val onlineSettings: OnlineSettings,
    private val musicRepositoryProvider: Provider<MusicRepository>,
    private val streamingCacheManagerProvider: Provider<StreamingCacheManager>,
) {
    private val streamingCacheManager: StreamingCacheManager
        get() = streamingCacheManagerProvider.get()

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs by lazy {
        context.getSharedPreferences("sounder_downloads_store", Context.MODE_PRIVATE)
    }
    private val atvPrefs by lazy {
        context.getSharedPreferences(ATV_MIGRATION_PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val hydrationComplete = CompletableDeferred<Unit>()

    private val _downloads = MutableStateFlow<List<DownloadItem>>(emptyList())
    val downloads: StateFlow<List<DownloadItem>> = _downloads.asStateFlow()

    private val _downloadStatuses = MutableStateFlow<Map<String, DownloadStatus>>(emptyMap())
    val downloadStatuses: StateFlow<Map<String, DownloadStatus>> = _downloadStatuses.asStateFlow()

    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    private val itemsMap = ConcurrentHashMap<String, DownloadItem>()
    private val pendingTracks = ConcurrentHashMap<String, OnlineTrack>()
    private val completedMatcherPaths = ConcurrentHashMap<String, String>()
    private val localFileByTrackId = ConcurrentHashMap<String, File>()
    private val lastProgressEmitMs = ConcurrentHashMap<String, Long>()
    private val observedWorkIds = ConcurrentHashMap<String, java.util.UUID>()
    private val observedWorkJobs = ConcurrentHashMap<String, Job>()
    private val workTokenByTrackId = ConcurrentHashMap<String, AtomicLong>()
    private val workIoQueue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val isWarmingLibraryIndex = AtomicBoolean(false)

    @Volatile
    private var downloadedTrackIds: Set<String> = emptySet()

    @Volatile
    private var activeQueueKeys: Set<String> = emptySet()

    @Volatile
    private var cachedLibraryPair: Pair<Any?, Map<String, List<Song>>>? = null

    private val batchScheduler = BatchDownloadQueueScheduler(
        scope = scope,
        isDownloaded = { track -> isDownloaded(track) },
        isEnqueuedOrDownloading = { track -> isEnqueuedOrDownloading(track) },
        isFullyCached = { trackId -> streamingCacheManager.isTrackFullyCached(trackId) },
        isTrackEligibleNow = { entry -> isNetworkEntryEligibleNow(entry) },
        onPrepareBatch = { accepted, upgradedIds ->
            prepareBatchState(accepted, upgradedIds)
        },
        onDispatchCachePromotion = { track ->
            enqueueWorkRequest(track, ExistingWorkPolicy.REPLACE, allowMeteredNetwork = true)
        },
        onDispatchNetworkDownload = { track, allowMetered ->
            enqueueWorkRequest(track, ExistingWorkPolicy.REPLACE, allowMeteredNetwork = allowMetered)
        },
        onCancelPreemptedWork = { trackId ->
            cancelUniqueWorkAsync(trackId)
            observedWorkIds.remove(trackId)
            observedWorkJobs.remove(trackId)?.cancel()
        },
        onCancelBatchState = { cancelledIds ->
            applyBatchCancellationState(cancelledIds)
        },
        onPersistNetworkOrder = { entries ->
            persistQueuedNetworkOrder(entries)
        },
        onStateChanged = {
            updateList()
        },
    )

    init {
        scope.launch(Dispatchers.IO) {
            for (op in workIoQueue) {
                runCatching(op).onFailure { L.w(it, "Download IO queue task failed") }
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                loadPersistedDownloadsSync()
                pruneMissingPersistedFiles()
                warmLibraryIndexIfNeeded()
                batchScheduler.reconcileAndDispatchIfIdle { id -> isWorkRunningOrEnqueued(id) }
            } finally {
                hydrationComplete.complete(Unit)
            }
            observeConnectivityForResumption()
        }
    }

    /** Suspends until persisted download metadata has hydrated off-main-thread. */
    suspend fun awaitHydrated() {
        hydrationComplete.await()
    }

    private fun loadPersistedDownloadsSync() {
        try {
            val all = prefs.all
            val restoredOrderRaw = all[QUEUED_NETWORK_ORDER_KEY] as? String
            for ((key, rawObj) in all) {
                if (key == QUEUED_NETWORK_ORDER_KEY) continue
                if (key.startsWith(PENDING_TRACK_PREFIX)) {
                    val trackId = key.removePrefix(PENDING_TRACK_PREFIX)
                    val jsonStr = rawObj as? String ?: continue
                    val track = deserializeTrackJson(jsonStr)
                    if (track != null) {
                        pendingTracks[trackId] = track
                    }
                    continue
                }

                val path = rawObj as? String ?: continue
                val file = java.io.File(path)
                val artistName = file.parentFile?.parentFile?.name ?: ""
                val albumName = file.parentFile?.name ?: ""
                val titleName = parseDisplayTitleFromFileName(file.nameWithoutExtension, artistName)
                val item = DownloadItem(
                    trackId = key,
                    title = titleName,
                    artist = artistName,
                    album = albumName,
                    artworkUrl = null,
                    durationMs = 0L,
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    localFilePath = path
                )
                val existing = itemsMap.putIfAbsent(key, item)
                if (existing == null) {
                    localFileByTrackId[key] = file
                    indexCompletedMatchKey(titleName, artistName, path)
                }
            }

            for ((trackId, track) in pendingTracks) {
                if (itemsMap[trackId]?.status == DownloadStatus.COMPLETED) {
                    prefs.edit().remove("$PENDING_TRACK_PREFIX$trackId").apply()
                    pendingTracks.remove(trackId)
                    continue
                }
                itemsMap.putIfAbsent(
                    trackId,
                    DownloadItem(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        artworkUrl = track.artworkUrl,
                        durationMs = track.durationMs,
                        status = DownloadStatus.QUEUED
                    )
                )
            }

            val restoredQueue = mutableListOf<QueuedDownloadEntry>()
            val restoredIds = HashSet<String>()
            if (!restoredOrderRaw.isNullOrBlank()) {
                try {
                    val arr = JSONArray(restoredOrderRaw)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id")
                        val allowMetered = obj.optBoolean("allowMetered", false)
                        val track = pendingTracks[id] ?: continue
                        if (itemsMap[id]?.status != DownloadStatus.COMPLETED && restoredIds.add(id)) {
                            restoredQueue.add(QueuedDownloadEntry(track, allowMetered))
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Failed parsing persisted network queue order")
                }
            }
            for ((trackId, track) in pendingTracks) {
                if (restoredIds.add(trackId) && itemsMap[trackId]?.status == DownloadStatus.QUEUED) {
                    restoredQueue.add(QueuedDownloadEntry(track, allowMeteredNetwork = false))
                }
            }
            batchScheduler.restorePersistedQueue(restoredQueue)

            updateList()
        } catch (e: Exception) {
            L.w(e, "Error loading persisted downloads")
        }
    }

    private fun pruneMissingPersistedFiles() {
        var changed = false
        for ((trackId, item) in itemsMap.entries.toList()) {
            val path = item.localFilePath ?: continue
            if (item.status == DownloadStatus.COMPLETED && !File(path).exists()) {
                itemsMap.remove(trackId)
                localFileByTrackId.remove(trackId)
                completedMatcherPaths.remove(matcherKey(item.title, item.artist))
                prefs.edit().remove(trackId).apply()
                changed = true
            }
        }
        if (changed) {
            updateList()
        }
    }

    private suspend fun observeConnectivityForResumption() {
        NetworkUtil.observeConnectivity(context).collect { isOnline ->
            if (isOnline) {
                resumePendingOrFailedDownloads()
            }
        }
    }

    private fun isNetworkReadyForDownloads(): Boolean {
        if (!NetworkUtil.isConnected(context)) return false
        if (onlineSettings.wifiOnlyDownloads) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && cm.isActiveNetworkMetered) return false
        }
        return true
    }

    private fun isNetworkEntryEligibleNow(entry: QueuedDownloadEntry): Boolean {
        if (streamingCacheManager.isTrackFullyCached(entry.track.id)) return true
        if (!NetworkUtil.isConnected(context)) return false
        if (onlineSettings.wifiOnlyDownloads && !entry.allowMeteredNetwork) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && cm.isActiveNetworkMetered) return false
        }
        return true
    }

    private fun isWorkRunningOrEnqueued(trackId: String): Boolean {
        return try {
            val infos = workManager.getWorkInfosForUniqueWork("download_$trackId").get()
            infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        } catch (_: Exception) {
            false
        }
    }

    private fun resumePendingOrFailedDownloads() {
        val candidates = pendingTracks.values.toList()
        val failedToRequeue = mutableListOf<OnlineTrack>()
        val editor = prefs.edit()
        var removedStale = false

        for (track in candidates) {
            val status = itemsMap[track.id]?.status
            if (status == DownloadStatus.COMPLETED || status == DownloadStatus.CANCELLED) {
                pendingTracks.remove(track.id)
                editor.remove("$PENDING_TRACK_PREFIX${track.id}")
                removedStale = true
                continue
            }
            if (status == DownloadStatus.FAILED && isNetworkReadyForDownloads()) {
                failedToRequeue.add(track)
            }
        }
        if (removedStale) {
            editor.apply()
        }

        if (failedToRequeue.isNotEmpty()) {
            L.d("Resuming %d failed/interrupted downloads sequentially after reconnect", failedToRequeue.size)
            batchScheduler.enqueueBatch(failedToRequeue, allowMeteredNetwork = false)
        } else if (isNetworkReadyForDownloads()) {
            batchScheduler.reconcileAndDispatchIfIdle { id -> isWorkRunningOrEnqueued(id) }
        }
    }

    fun isTrackFullyCached(trackId: String): Boolean = streamingCacheManager.isTrackFullyCached(trackId)

    /**
     * Returns true if [track] is not fully cached locally, "Download over Wi-Fi only" is enabled,
     * and the current network connection is metered (e.g., cellular data) or lacks unmetered Wi-Fi.
     */
    fun requiresCellularConfirmation(track: OnlineTrack): Boolean {
        if (!onlineSettings.wifiOnlyDownloads) return false
        if (streamingCacheManager.isTrackFullyCached(track.id)) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        val isOnline = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!isOnline) return false
        return cm.isActiveNetworkMetered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun enqueue(track: OnlineTrack, allowMeteredNetwork: Boolean = false) {
        enqueueBatch(listOf(track), allowMeteredNetwork)
    }

    /**
     * Enqueues a batch of [tracks] in a single state/persistence transaction.
     * Tracks already 100% present in streaming cache are promoted immediately, while uncached
     * network tracks are processed sequentially (concurrency 1) with anti-rate-limit cooldowns.
     *
     * @return Number of newly enqueued or metered-upgraded tracks.
     */
    fun enqueueBatch(tracks: List<OnlineTrack>, allowMeteredNetwork: Boolean = false): Int {
        return batchScheduler.enqueueBatch(tracks, allowMeteredNetwork)
    }

    private fun nextWorkToken(trackId: String): Long =
        workTokenByTrackId.computeIfAbsent(trackId) { AtomicLong(0L) }.incrementAndGet()

    private fun currentWorkToken(trackId: String): Long =
        workTokenByTrackId[trackId]?.get() ?: 0L

    private fun enqueueWorkIo(block: () -> Unit) {
        workIoQueue.trySend(block)
    }

    private fun cancelUniqueWorkAsync(trackId: String, removePendingTrackPref: Boolean = false) {
        val token = nextWorkToken(trackId)
        enqueueWorkIo {
            if (currentWorkToken(trackId) != token) return@enqueueWorkIo
            workManager.cancelUniqueWork("download_$trackId")
            if (removePendingTrackPref) {
                prefs.edit().remove("$PENDING_TRACK_PREFIX$trackId").apply()
            }
        }
    }

    private fun prepareBatchState(
        accepted: List<QueuedDownloadEntry>,
        upgradedIds: Set<String>,
    ) {
        if (accepted.isEmpty() && upgradedIds.isEmpty()) return
        val serializedTracks = ArrayList<Pair<String, OnlineTrack>>(accepted.size)
        for (entry in accepted) {
            val track = entry.track
            val item = DownloadItem(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                artworkUrl = track.artworkUrl,
                durationMs = track.durationMs,
                status = DownloadStatus.QUEUED,
            )
            itemsMap[track.id] = item
            pendingTracks[track.id] = track
            serializedTracks.add(track.id to track)
        }
        for (id in upgradedIds) {
            val existing = itemsMap[id]
            if (existing != null && existing.status == DownloadStatus.FAILED) {
                itemsMap[id] = existing.copy(status = DownloadStatus.QUEUED, error = null)
            }
        }
        if (serializedTracks.isNotEmpty()) {
            enqueueWorkIo {
                val editor = prefs.edit()
                for ((id, track) in serializedTracks) {
                    editor.putString("$PENDING_TRACK_PREFIX$id", serializeTrackJson(track))
                }
                editor.apply()
            }
        }
    }

    private fun applyBatchCancellationState(cancelledIds: Set<String>) {
        if (cancelledIds.isEmpty()) return
        val tokenSnapshot = HashMap<String, Long>(cancelledIds.size)
        for (trackId in cancelledIds) {
            tokenSnapshot[trackId] = nextWorkToken(trackId)
            observedWorkIds.remove(trackId)
            observedWorkJobs.remove(trackId)?.cancel()
            pendingTracks.remove(trackId)
            lastProgressEmitMs.remove(trackId)
            itemsMap[trackId]?.let { current ->
                if (current.status != DownloadStatus.COMPLETED) {
                    itemsMap[trackId] = current.copy(status = DownloadStatus.CANCELLED)
                }
            }
        }
        enqueueWorkIo {
            val editor = prefs.edit()
            for ((trackId, token) in tokenSnapshot) {
                if (currentWorkToken(trackId) == token) {
                    workManager.cancelUniqueWork("download_$trackId")
                }
                if (pendingTracks[trackId] == null) {
                    editor.remove("$PENDING_TRACK_PREFIX$trackId")
                }
            }
            editor.apply()
        }
    }

    private fun persistQueuedNetworkOrder(entries: List<QueuedDownloadEntry>) {
        val snapshot = entries.toList()
        enqueueWorkIo {
            val arr = JSONArray()
            for (entry in snapshot) {
                arr.put(
                    JSONObject().apply {
                        put("id", entry.track.id)
                        put("allowMetered", entry.allowMeteredNetwork)
                    }
                )
            }
            prefs.edit().putString(QUEUED_NETWORK_ORDER_KEY, arr.toString()).apply()
        }
    }

    fun onNetworkDownloadFinished(trackId: String, didUseNetwork: Boolean) {
        batchScheduler.onNetworkDownloadFinished(trackId, didUseNetwork)
    }

    fun cancelBatch(trackIds: Collection<String>) {
        batchScheduler.cancelBatch(trackIds)
    }

    private fun enqueueWorkRequest(
        track: OnlineTrack,
        policy: ExistingWorkPolicy,
        allowMeteredNetwork: Boolean = false
    ) {
        val token = nextWorkToken(track.id)
        val allowMetered = allowMeteredNetwork
        enqueueWorkIo {
            if (currentWorkToken(track.id) != token) return@enqueueWorkIo
            val isFullyCached = streamingCacheManager.isTrackFullyCached(track.id)
            val constraints = Constraints.Builder().apply {
                if (isFullyCached) {
                    setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                } else if (onlineSettings.wifiOnlyDownloads && !allowMetered) {
                    setRequiredNetworkType(NetworkType.UNMETERED)
                } else {
                    setRequiredNetworkType(NetworkType.CONNECTED)
                }
            }.build()

            val inputData = buildDownloadInputData(track)

            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .setInputData(inputData)
                .addTag("download_${track.id}")
                .build()

            if (currentWorkToken(track.id) != token) return@enqueueWorkIo

            workManager.enqueueUniqueWork(
                "download_${track.id}",
                policy,
                workRequest
            )

            observeWork(track.id, workRequest.id)
        }
    }

    /**
     * Enqueues all tracks from an album sequentially through the shared batch download engine,
     * skipping tracks that are already downloaded or queued.
     */
    fun enqueueAlbum(album: OnlineAlbumDetail, allowMeteredNetwork: Boolean = false) {
        enqueueBatch(album.tracks, allowMeteredNetwork)
    }

    /**
     * Coalesces concurrent post-download media library index requests (such as during full album
     * downloads) into a single debounced re-index via [MusicRepository].
     */
    fun requestDebouncedLibraryIndex() {
        L.d("Delegating consolidated post-download library re-index to MusicRepository")
        musicRepositoryProvider.get().requestDebouncedIndex(true)
    }

    private fun observeWork(trackId: String, workId: java.util.UUID) {
        val previous = observedWorkIds.put(trackId, workId)
        val existingJob = observedWorkJobs[trackId]
        if (previous == workId && existingJob?.isActive == true) return
        existingJob?.cancel()

        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            try {
                workManager.getWorkInfoByIdFlow(workId)
                    .transformWhile { workInfo ->
                        emit(workInfo)
                        workInfo == null || !workInfo.state.isFinished
                    }
                    .collect { workInfo ->
                        if (workInfo == null) return@collect
                        if (observedWorkIds[trackId] != workId) return@collect

                        val current = itemsMap[trackId] ?: return@collect
                        val progress = workInfo.progress.getInt(DownloadWorker.KEY_PROGRESS, current.progress)

                        val updated = when (workInfo.state) {
                            WorkInfo.State.ENQUEUED -> {
                                if (current.status == DownloadStatus.QUEUED) return@collect
                                current.copy(status = DownloadStatus.QUEUED)
                            }
                            WorkInfo.State.RUNNING -> {
                                val clamped = progress.coerceAtMost(99)
                                val now = System.currentTimeMillis()
                                val lastEmit = lastProgressEmitMs[trackId] ?: 0L
                                if (current.status == DownloadStatus.DOWNLOADING &&
                                    (clamped == current.progress || (clamped < 95 && now - lastEmit < PROGRESS_THROTTLE_MS))
                                ) {
                                    return@collect
                                }
                                lastProgressEmitMs[trackId] = now
                                current.copy(
                                    status = DownloadStatus.DOWNLOADING,
                                    progress = clamped
                                )
                            }
                            WorkInfo.State.SUCCEEDED -> {
                                observedWorkIds.remove(trackId, workId)
                                val path = workInfo.outputData.getString(DownloadWorker.KEY_LOCAL_PATH)
                                val resolvedId = workInfo.outputData.getString(DownloadWorker.KEY_RESOLVED_TRACK_ID)
                                    ?.takeIf { it.isNotBlank() } ?: trackId
                                val didUseNetwork = workInfo.outputData.getBoolean(DownloadWorker.KEY_DID_USE_NETWORK, false)
                                pendingTracks.remove(trackId)
                                lastProgressEmitMs.remove(trackId)
                                markAtvVerified(resolvedId)
                                if (resolvedId != trackId) {
                                    markAtvVerified(trackId)
                                }
                                prefs.edit()
                                    .remove("$PENDING_TRACK_PREFIX$trackId")
                                    .apply {
                                        if (!path.isNullOrBlank()) {
                                            if (resolvedId != trackId) {
                                                remove(trackId)
                                            }
                                            putString(resolvedId, path)
                                            indexCompletedMatchKey(current.title, current.artist, path)
                                        }
                                    }
                                    .apply()
                                val completedItem = current.copy(
                                    trackId = resolvedId,
                                    status = DownloadStatus.COMPLETED,
                                    progress = 100,
                                    localFilePath = path
                                )
                                if (!path.isNullOrBlank()) {
                                    localFileByTrackId[resolvedId] = File(path)
                                }
                                if (resolvedId != trackId) {
                                    itemsMap.remove(trackId)
                                    localFileByTrackId.remove(trackId)
                                    itemsMap[resolvedId] = completedItem
                                    updateList()
                                    batchScheduler.onNetworkDownloadFinished(trackId, didUseNetwork)
                                    return@collect
                                }
                                itemsMap[trackId] = completedItem
                                updateList()
                                batchScheduler.onNetworkDownloadFinished(trackId, didUseNetwork)
                                return@collect
                            }
                            WorkInfo.State.FAILED -> {
                                observedWorkIds.remove(trackId, workId)
                                lastProgressEmitMs.remove(trackId)
                                val error = workInfo.outputData.getString(DownloadWorker.KEY_ERROR)
                                itemsMap[trackId] = current.copy(status = DownloadStatus.FAILED, error = error)
                                updateList()
                                batchScheduler.onNetworkDownloadFinished(trackId, didUseNetwork = true)
                                return@collect
                            }
                            WorkInfo.State.CANCELLED -> {
                                observedWorkIds.remove(trackId, workId)
                                pendingTracks.remove(trackId)
                                lastProgressEmitMs.remove(trackId)
                                prefs.edit().remove("$PENDING_TRACK_PREFIX$trackId").apply()
                                itemsMap[trackId] = current.copy(status = DownloadStatus.CANCELLED)
                                updateList()
                                batchScheduler.onNetworkDownloadFinished(trackId, didUseNetwork = false)
                                return@collect
                            }
                            WorkInfo.State.BLOCKED -> return@collect
                        }

                        itemsMap[trackId] = updated
                        updateList()
                    }
            } finally {
                observedWorkJobs.remove(trackId, launchedJob)
            }
        }
        observedWorkJobs[trackId] = launchedJob
    }

    fun cancel(trackId: String) {
        cancelBatch(listOf(trackId))
    }

    fun removeDownload(trackId: String) {
        val token = nextWorkToken(trackId)
        observedWorkIds.remove(trackId)
        observedWorkJobs.remove(trackId)?.cancel()
        localFileByTrackId.remove(trackId)
        val removed = itemsMap.remove(trackId)
        pendingTracks.remove(trackId)
        lastProgressEmitMs.remove(trackId)
        enqueueWorkIo {
            if (currentWorkToken(trackId) == token) {
                workManager.cancelUniqueWork("download_$trackId")
            }
            prefs.edit()
                .remove(trackId)
                .remove("$PENDING_TRACK_PREFIX$trackId")
                .apply()
        }
        if (removed != null) {
            completedMatcherPaths.remove(matcherKey(removed.title, removed.artist))
        }
        batchScheduler.removeFromQueueSilently(listOf(trackId))
        updateList()
    }

    fun getDownloadedFilePath(trackId: String): String? {
        localFileByTrackId[trackId]?.let { return it.absolutePath }
        val item = itemsMap[trackId]
        if (item?.status == DownloadStatus.COMPLETED && !item.localFilePath.isNullOrBlank()) {
            return item.localFilePath
        }
        return null
    }

    fun isDownloaded(trackId: String): Boolean =
        downloadedTrackIds.contains(trackId) || itemsMap[trackId]?.status == DownloadStatus.COMPLETED

    fun isEnqueuedOrDownloading(trackId: String): Boolean {
        val s = itemsMap[trackId]?.status
        return s == DownloadStatus.QUEUED || s == DownloadStatus.DOWNLOADING
    }

    private fun isLibraryTrackMatchFast(track: OnlineTrack): Boolean {
        val grouped = getLibrarySongsByNormalizedTitle()
        val normTitle = SongMatcher.normalizeTitle(track.title)
        val candidates = grouped[normTitle] ?: return false
        return candidates.any { song ->
            val songTitle = song.name.resolve(context)
            val songArtist = song.artists.resolveNames(context)
            SongMatcher.matches(songTitle, songArtist, track.title, track.artist)
        }
    }

    private fun isOnMainThread(): Boolean =
        try {
            Looper.getMainLooper().isCurrentThread
        } catch (_: Throwable) {
            false
        }

    private fun warmLibraryIndexIfNeeded() {
        val lib = musicRepositoryProvider.get().library ?: return
        if (cachedLibraryPair?.first === lib) return
        if (!isWarmingLibraryIndex.compareAndSet(false, true)) return
        scope.launch(Dispatchers.Default) {
            try {
                buildNormalizedTitleIndex(lib)
            } finally {
                isWarmingLibraryIndex.set(false)
            }
        }
    }

    private fun buildNormalizedTitleIndex(lib: org.oxycblt.musikr.Library): Map<String, List<Song>> {
        val cached = cachedLibraryPair
        if (cached != null && cached.first === lib) {
            return cached.second
        }
        val grouped = HashMap<String, MutableList<Song>>(lib.songs.size)
        for (song in lib.songs) {
            val normTitle = SongMatcher.normalizeTitle(song.name.resolve(context))
            grouped.getOrPut(normTitle) { mutableListOf() }.add(song)
        }
        cachedLibraryPair = lib to grouped
        return grouped
    }

    private fun getLibrarySongsByNormalizedTitle(): Map<String, List<Song>> {
        val lib = musicRepositoryProvider.get().library ?: return emptyMap()
        val cached = cachedLibraryPair
        if (cached != null && cached.first === lib) {
            return cached.second
        }
        if (isOnMainThread()) {
            warmLibraryIndexIfNeeded()
            return cached?.second ?: emptyMap()
        }
        return buildNormalizedTitleIndex(lib)
    }

    fun findSongInLibrary(track: OnlineTrack): Song? {
        val grouped = getLibrarySongsByNormalizedTitle()
        val normTitle = SongMatcher.normalizeTitle(track.title)
        val candidates = grouped[normTitle] ?: return null
        return candidates.firstOrNull { song ->
            val songTitle = song.name.resolve(context)
            val songArtist = song.artists.resolveNames(context)
            if (SongMatcher.matches(songTitle, songArtist, track.title, track.artist)) {
                MediaDeletionUtil.resolveSongFile(context, song) != null
            } else {
                false
            }
        }
    }

    fun getDownloadedFile(track: OnlineTrack): java.io.File? {
        // 1. By exact track ID
        val pathById = getDownloadedFilePath(track.id)
        if (!pathById.isNullOrBlank()) {
            val file = java.io.File(pathById)
            if (file.exists()) return file
        }

        // 2. O(1) lookup by normalized title + artist in completed matcher cache
        val normTitle = SongMatcher.normalizeTitle(track.title)
        val normArtist = SongMatcher.normalizeArtist(track.artist)
        val matchedPath = completedMatcherPaths["$normTitle|$normArtist"]
        if (!matchedPath.isNullOrBlank()) {
            val file = java.io.File(matchedPath)
            if (file.exists()) {
                prefs.edit().putString(track.id, matchedPath).apply()
                return file
            } else {
                completedMatcherPaths.remove("$normTitle|$normArtist")
            }
        }

        // 3. Fallback scan across itemsMap
        for (item in itemsMap.values) {
            if (item.status == DownloadStatus.COMPLETED && !item.localFilePath.isNullOrBlank()) {
                if (SongMatcher.matches(item.title, item.artist, normTitle, normArtist)) {
                    val file = java.io.File(item.localFilePath)
                    if (file.exists()) {
                        prefs.edit().putString(track.id, item.localFilePath).apply()
                        completedMatcherPaths["$normTitle|$normArtist"] = item.localFilePath
                        return file
                    }
                }
            }
        }

        // 4. O(1) bucketed lookup in local library
        val libSong = findSongInLibrary(track)
        if (libSong != null) {
            val file = java.io.File(libSong.path.toString())
            if (file.exists()) {
                prefs.edit().putString(track.id, file.absolutePath).apply()
                return file
            }
        }

        return null
    }

    /**
     * Fast O(1)-amortized check suitable for RecyclerView binding on the main thread without
     * synchronous disk I/O, MediaStore queries, or full-library regex scans.
     */
    fun isDownloaded(track: OnlineTrack): Boolean {
        if (downloadedTrackIds.contains(track.id)) return true
        if (itemsMap[track.id]?.status == DownloadStatus.COMPLETED) return true
        val matchKey = matcherKey(track.title, track.artist)
        if (completedMatcherPaths.containsKey(matchKey)) return true
        return isLibraryTrackMatchFast(track)
    }

    /**
     * Physically deletes the downloaded audio file and its companion files (.lrc, artwork)
     * from disk, clears tracking in [DownloadManager] and [SharedPreferences], updates MediaStore,
     * and triggers a debounced library re-index.
     */
    fun deleteDownloadedSong(song: Song): Boolean {
        var deleted = false
        val track = (song as? OnlineSong)?.onlineTrack

        // 1. If matching library song exists, delete via MediaDeletionUtil
        val libSong = if (song !is OnlineSong) song else (track?.let { findSongInLibrary(it) })
        if (libSong != null) {
            deleted = MediaDeletionUtil.deleteSongFile(context, libSong)
        }

        // 2. Also check physical downloaded file from DownloadManager
        val file = if (track != null) {
            getDownloadedFile(track) ?: getDownloadedFilePath(track.id)?.let { java.io.File(it) }
        } else {
            MediaDeletionUtil.resolveSongFile(context, song)
        }

        if (file != null && file.exists()) {
            val parent = file.parentFile
            if (parent != null) {
                val songTitle = track?.title ?: try { song.name.resolve(context) } catch (_: Exception) { null }
                MediaDeletionUtil.deleteAuxFilesForSong(parent, file, songTitle)
            }
            val fileDeleted = file.delete() || !file.exists()
            if (fileDeleted) {
                deleted = true
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
                if (parent != null) {
                    MediaDeletionUtil.cleanAlbumAndArtistDirs(parent)
                }
            }
        }

        // 3. Clear tracking and invalidate caches
        if (track != null) {
            workManager.cancelUniqueWork("download_${track.id}")
            observedWorkIds.remove(track.id)
            observedWorkJobs.remove(track.id)?.cancel()
            removeDownload(track.id)
            completedMatcherPaths.remove(matcherKey(track.title, track.artist))
            val normTitle = SongMatcher.normalizeTitle(track.title)
            val normArtist = SongMatcher.normalizeArtist(track.artist)
            for ((id, item) in itemsMap.entries.toList()) {
                if (SongMatcher.matches(item.title, item.artist, normTitle, normArtist)) {
                    removeDownload(id)
                }
            }
        }
        cachedLibraryPair = null
        pruneMissingPersistedFiles()
        requestDebouncedLibraryIndex()

        return deleted
    }

    /**
     * Removes persisted and in-memory download records, WorkManager jobs, and matcher entries
     * associated with any of the given deleted [songs].
     */
    fun removeDownloadsForSongs(songs: Collection<Song>) {
        if (songs.isEmpty()) return
        val trackIdsToRemove = mutableSetOf<String>()
        val candidatePaths = mutableSetOf<String>()
        val normalizedSongKeys = mutableListOf<Pair<String, String>>()

        for (song in songs) {
            if (song is OnlineSong) {
                trackIdsToRemove.add(song.onlineTrack.id)
            }
            candidatePaths.addAll(MediaDeletionUtil.getCandidateFilePaths(context, song))
            val title = try {
                song.name.resolve(context)
            } catch (_: Exception) {
                null
            }
            val artist = try {
                song.artists.resolveNames(context)
            } catch (_: Exception) {
                null
            }
            if (!title.isNullOrBlank()) {
                normalizedSongKeys.add(
                    SongMatcher.normalizeTitle(title) to SongMatcher.normalizeArtist(artist.orEmpty())
                )
            }
        }

        for ((id, item) in itemsMap.entries.toList()) {
            val pathMatches = item.localFilePath != null && item.localFilePath in candidatePaths
            val metaMatches = normalizedSongKeys.any { (normTitle, normArtist) ->
                SongMatcher.matches(item.title, item.artist, normTitle, normArtist)
            }
            if (id in trackIdsToRemove || pathMatches || metaMatches) {
                trackIdsToRemove.add(id)
            }
        }

        if (candidatePaths.isNotEmpty()) {
            for ((key, value) in prefs.all) {
                if (key != QUEUED_NETWORK_ORDER_KEY && !key.startsWith(PENDING_TRACK_PREFIX) && value is String && value in candidatePaths) {
                    trackIdsToRemove.add(key)
                }
            }
        }

        if (trackIdsToRemove.isEmpty()) {
            cachedLibraryPair = null
            return
        }

        val editor = prefs.edit()
        var listChanged = false
        for (trackId in trackIdsToRemove) {
            val wasObserved = observedWorkIds.remove(trackId) != null
            observedWorkJobs.remove(trackId)?.cancel()
            localFileByTrackId.remove(trackId)
            val removed = itemsMap.remove(trackId)
            if (
                wasObserved ||
                    removed?.status == DownloadStatus.QUEUED ||
                    removed?.status == DownloadStatus.DOWNLOADING
            ) {
                workManager.cancelUniqueWork("download_$trackId")
            }
            pendingTracks.remove(trackId)
            lastProgressEmitMs.remove(trackId)
            if (removed != null) {
                listChanged = true
                completedMatcherPaths.remove(matcherKey(removed.title, removed.artist))
            }
            editor.remove(trackId).remove("$PENDING_TRACK_PREFIX$trackId")
        }
        editor.apply()
        batchScheduler.removeFromQueueSilently(trackIdsToRemove)
        cachedLibraryPair = null
        if (listChanged) {
            updateList()
        }
    }

    fun isEnqueuedOrDownloading(track: OnlineTrack): Boolean {
        if (isEnqueuedOrDownloading(track.id)) return true
        return activeQueueKeys.contains(matcherKey(track.title, track.artist))
    }

    private fun matcherKey(title: String, artist: String): String =
        "${SongMatcher.normalizeTitle(title)}|${SongMatcher.normalizeArtist(artist)}"

    private fun indexCompletedMatchKey(title: String, artist: String, path: String) {
        completedMatcherPaths[matcherKey(title, artist)] = path
    }

    private fun updateList() {
        val list = itemsMap.values.toList().sortedByDescending {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
        }
        val (nextStatuses, nextDownloadedIds, nextActiveQueueKeys, activeCount) =
            computeDownloadIndices(list)
        downloadedTrackIds = nextDownloadedIds
        activeQueueKeys = nextActiveQueueKeys
        _downloads.value = list
        if (_downloadStatuses.value != nextStatuses) {
            _downloadStatuses.value = nextStatuses
        }
        _activeCount.value = activeCount
    }

    private fun serializeTrackJson(track: OnlineTrack): String =
        JSONObject().apply {
            put("id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            if (track.album != null) put("album", track.album)
            put("durationMs", track.durationMs)
            if (track.artworkUrl != null) put("artworkUrl", track.artworkUrl)
            if (track.trackNumber != null) put("trackNumber", track.trackNumber)
            if (track.year != null) put("year", track.year)
            if (track.albumId != null) put("albumId", track.albumId)
            if (track.artistId != null) put("artistId", track.artistId)
        }.toString()

    private fun deserializeTrackJson(raw: String): OnlineTrack? =
        try {
            val json = JSONObject(raw)
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            OnlineTrack(
                id = id,
                title = json.optString("title", "Unknown Track"),
                artist = json.optString("artist", "Unknown Artist"),
                album = json.optString("album").takeIf { it.isNotBlank() },
                durationMs = json.optLong("durationMs", 0L),
                artworkUrl = json.optString("artworkUrl").takeIf { it.isNotBlank() },
                trackNumber = json.optInt("trackNumber", 0).takeIf { it > 0 },
                year = json.optInt("year", 0).takeIf { it > 0 },
                albumId = json.optString("albumId").takeIf { it.isNotBlank() },
                artistId = json.optString("artistId").takeIf { it.isNotBlank() },
            )
        } catch (_: Exception) {
            null
        }

    fun isAtvVerified(trackId: String): Boolean =
        trackId.isNotBlank() && atvPrefs.getString(trackId, null) == ATV_STATE_VERIFIED

    fun markAtvVerified(trackId: String) {
        if (trackId.isBlank()) return
        atvPrefs.edit().putString(trackId, ATV_STATE_VERIFIED).apply()
    }

    fun isAtvAudited(trackId: String): Boolean =
        trackId.isNotBlank() && atvPrefs.contains(trackId)

    fun markAtvNoReplacement(trackId: String) {
        if (trackId.isBlank()) return
        atvPrefs.edit().putString(trackId, ATV_STATE_NO_REPLACEMENT).apply()
    }

    /**
     * Returns a snapshot of Sounder-tracked completed downloads (`videoId -> localFilePath`).
     */
    fun getTrackedDownloadsSnapshot(): Map<String, String> {
        val snapshot = LinkedHashMap<String, String>()
        for ((key, raw) in prefs.all) {
            if (key == QUEUED_NETWORK_ORDER_KEY || key.startsWith(PENDING_TRACK_PREFIX)) continue
            val path = raw as? String ?: continue
            if (key.isNotBlank() && path.isNotBlank()) {
                snapshot[key] = path
            }
        }
        return snapshot
    }

    /**
     * Resolves a local [song] back to its tracked Sounder download record (`videoId` + metadata)
     * if it originated from Sounder downloads, returning null for user-owned local files.
     */
    fun findTrackedDownloadForSong(
        context: Context,
        song: Song,
        persistedPathToTrackId: Map<String, String>? = null,
    ): TrackedDownloadInfo? {
        if (song is OnlineSong) {
            val path = getDownloadedFilePath(song.onlineTrack.id) ?: return null
            return TrackedDownloadInfo(
                trackId = song.onlineTrack.id,
                localFilePath = path,
                title = song.onlineTrack.title,
                artist = song.onlineTrack.artist,
                album = song.onlineTrack.album,
            )
        }

        val candidatePaths = MediaDeletionUtil.getCandidateFilePaths(context, song)
        val isInSounderDir = song.path.components.toString().contains("Sounder", ignoreCase = true) ||
            candidatePaths.any { it.contains("Sounder", ignoreCase = true) && java.io.File(it).exists() }
        val resolvedPathMap =
            persistedPathToTrackId
                ?: HashMap<String, String>().apply {
                    for ((trackId, path) in getTrackedDownloadsSnapshot()) {
                        put(path, trackId)
                    }
                }
        val title = try {
            song.name.resolve(context)
        } catch (_: Exception) {
            null
        }
        val artist = try {
            song.artists.resolveNames(context)
        } catch (_: Exception) {
            null
        }

        return TrackedDownloadMatcher.findMatch(
            candidatePaths = candidatePaths,
            isInSounderDir = isInSounderDir,
            songTitle = title,
            songArtist = artist,
            items = itemsMap.values,
            persistedPathToTrackId = resolvedPathMap,
        )
    }

    /**
     * Atomically updates download persistence and in-memory state after upgrading a legacy
     * video download to its verified official `ATV` counterpart.
     */
    fun replaceMigratedDownloadRecord(
        oldTrackId: String,
        newTrackId: String,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
        newLocalPath: String,
    ) {
        prefs.edit()
            .remove(oldTrackId)
            .remove("$PENDING_TRACK_PREFIX$oldTrackId")
            .putString(newTrackId, newLocalPath)
            .apply()
        atvPrefs.edit()
            .remove(oldTrackId)
            .putString(newTrackId, ATV_STATE_VERIFIED)
            .apply()

        observedWorkIds.remove(oldTrackId)
        observedWorkJobs.remove(oldTrackId)?.cancel()
        localFileByTrackId.remove(oldTrackId)
        pendingTracks.remove(oldTrackId)
        val oldItem = itemsMap.remove(oldTrackId)
        if (oldItem != null) {
            completedMatcherPaths.remove(matcherKey(oldItem.title, oldItem.artist))
        }

        localFileByTrackId[newTrackId] = File(newLocalPath)
        val migratedItem = DownloadItem(
            trackId = newTrackId,
            title = title,
            artist = artist,
            album = album,
            artworkUrl = null,
            durationMs = durationMs,
            status = DownloadStatus.COMPLETED,
            progress = 100,
            localFilePath = newLocalPath,
        )
        itemsMap[newTrackId] = migratedItem
        indexCompletedMatchKey(title, artist, newLocalPath)
        cachedLibraryPair = null
        updateList()
    }

    /**
     * Schedules the one-time unmetered Wi-Fi migration worker if any tracked download in
     * `sounder_downloads_store` has not yet been audited for `MUSIC_VIDEO_TYPE_ATV`.
     */
    fun scheduleLegacyAtvMigrationIfNeeded() {
        scope.launch(Dispatchers.IO) {
            hydrationComplete.await()
            val hasUnaudited = getTrackedDownloadsSnapshot().any { (trackId, path) ->
                !isAtvAudited(trackId) && java.io.File(path).exists()
            }
            if (!hasUnaudited) return@launch

            workManager.enqueueUniqueWork(
                LEGACY_ATV_MIGRATION_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                LegacyDownloadAtvMigrationWorker.buildWorkRequest()
            )
        }
    }

    internal data class DownloadIndexSnapshot(
        val statuses: Map<String, DownloadStatus>,
        val downloadedTrackIds: Set<String>,
        val activeQueueKeys: Set<String>,
        val activeCount: Int,
    )

    companion object {
        private const val PENDING_TRACK_PREFIX = "pending_track_"
        private const val QUEUED_NETWORK_ORDER_KEY = "queued_network_order"
        private const val ATV_MIGRATION_PREFS_NAME = "sounder_atv_migration_store"
        private const val ATV_STATE_VERIFIED = "VERIFIED"
        private const val ATV_STATE_NO_REPLACEMENT = "NO_REPLACEMENT"
        private const val LEGACY_ATV_MIGRATION_WORK_NAME = "sounder_legacy_atv_download_migration"
        private const val PROGRESS_THROTTLE_MS = 300L

        internal fun computeDownloadIndices(items: List<DownloadItem>): DownloadIndexSnapshot {
            val statuses = HashMap<String, DownloadStatus>(items.size)
            val downloadedIds = HashSet<String>()
            val activeKeys = HashSet<String>()
            var activeCount = 0
            for (item in items) {
                statuses[item.trackId] = item.status
                when (item.status) {
                    DownloadStatus.COMPLETED -> downloadedIds.add(item.trackId)
                    DownloadStatus.QUEUED,
                    DownloadStatus.DOWNLOADING -> {
                        activeCount++
                        activeKeys.add(
                            "${SongMatcher.normalizeTitle(item.title)}|${SongMatcher.normalizeArtist(item.artist)}"
                        )
                    }
                    else -> Unit
                }
            }
            return DownloadIndexSnapshot(
                statuses = statuses,
                downloadedTrackIds = downloadedIds,
                activeQueueKeys = activeKeys,
                activeCount = activeCount,
            )
        }

        private val TRACK_NUMBER_PREFIX_REGEX = Regex("""^\d{1,3}\s*-\s+""")

        /**
         * Strips `DownloadWorker` filename prefixes (`"02 - Title"` or `"Artist - Title"`)
         * when hydrating persisted local downloads so raw filename prefixes never surface in UI
         * or break metadata deduplication.
         */
        internal fun parseDisplayTitleFromFileName(
            fileNameWithoutExtension: String,
            artistName: String = "",
        ): String {
            val trimmed = fileNameWithoutExtension.trim()
            if (trimmed.isEmpty()) return ""
            val withoutTrackNum = TRACK_NUMBER_PREFIX_REGEX.replaceFirst(trimmed, "").trim()
            if (withoutTrackNum.isNotEmpty() && withoutTrackNum != trimmed) {
                return withoutTrackNum
            }
            val cleanArtist = artistName.trim()
            if (cleanArtist.isNotEmpty()) {
                val artistPrefix = "$cleanArtist - "
                if (trimmed.startsWith(artistPrefix, ignoreCase = true)) {
                    val stripped = trimmed.substring(artistPrefix.length).trim()
                    if (stripped.isNotEmpty()) return stripped
                }
            }
            return trimmed
        }

        internal fun buildDownloadInputData(track: OnlineTrack) = workDataOf(
            DownloadWorker.KEY_TRACK_ID to track.id,
            DownloadWorker.KEY_TITLE to track.title,
            DownloadWorker.KEY_ARTIST to track.artist,
            DownloadWorker.KEY_ALBUM to track.album,
            DownloadWorker.KEY_ARTWORK_URL to track.artworkUrl,
            DownloadWorker.KEY_DURATION_MS to track.durationMs,
            DownloadWorker.KEY_TRACK_NUMBER to (track.trackNumber ?: 0),
            DownloadWorker.KEY_YEAR to (track.year ?: 0),
            DownloadWorker.KEY_ARTIST_ID to track.artistId,
        )
    }
}
