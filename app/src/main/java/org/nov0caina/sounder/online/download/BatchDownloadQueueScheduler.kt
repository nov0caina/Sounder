package org.nov0caina.sounder.online.download

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.nov0caina.sounder.online.model.OnlineTrack

data class QueuedDownloadEntry(
    val track: OnlineTrack,
    val allowMeteredNetwork: Boolean,
)

/**
 * Thread-safe sequential batch download coordinator.
 *
 * Splits tracks into an immediate cache fast-lane (100% present in streaming cache) and a
 * concurrency-1 sequential network queue with configurable anti-rate-limit cooldowns between
 * network requests, single-batch state updates, individual failure isolation, and targeted batch
 * cancellation.
 */
class BatchDownloadQueueScheduler(
    private val scope: CoroutineScope,
    private val cooldownRangeMs: LongRange = DEFAULT_COOLDOWN_MIN_MS..DEFAULT_COOLDOWN_MAX_MS,
    private val isDownloaded: (OnlineTrack) -> Boolean,
    private val isEnqueuedOrDownloading: (OnlineTrack) -> Boolean,
    private val isFullyCached: (String) -> Boolean,
    private val isTrackEligibleNow: (QueuedDownloadEntry) -> Boolean = { true },
    private val onPrepareBatch: (accepted: List<QueuedDownloadEntry>, upgradedIds: Set<String>) -> Unit,
    private val onDispatchCachePromotion: (OnlineTrack) -> Unit,
    private val onDispatchNetworkDownload: (OnlineTrack, allowMeteredNetwork: Boolean) -> Unit,
    private val onCancelPreemptedWork: (String) -> Unit = {},
    private val onCancelBatchState: (cancelledIds: Set<String>) -> Unit,
    private val onPersistNetworkOrder: (List<QueuedDownloadEntry>) -> Unit,
    private val onStateChanged: () -> Unit,
) {
    private val lock = Any()
    private val networkQueue = ArrayList<QueuedDownloadEntry>()

    private var activeNetworkEntry: QueuedDownloadEntry? = null
    private var cooldownJob: Job? = null

    fun restorePersistedQueue(entries: List<QueuedDownloadEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val existingIds = HashSet<String>(networkQueue.size + 1)
            activeNetworkEntry?.let { existingIds.add(it.track.id) }
            networkQueue.forEach { existingIds.add(it.track.id) }
            for (entry in entries) {
                if (!isDownloaded(entry.track) && existingIds.add(entry.track.id)) {
                    networkQueue.add(entry)
                }
            }
        }
    }

    fun enqueueBatch(tracks: List<OnlineTrack>, allowMeteredNetwork: Boolean = false): Int {
        if (tracks.isEmpty()) return 0

        val deduplicated = LinkedHashMap<String, OnlineTrack>(tracks.size)
        for (track in tracks) {
            if (track.id.isNotBlank() && !deduplicated.containsKey(track.id)) {
                deduplicated[track.id] = track
            }
        }
        if (deduplicated.isEmpty()) return 0

        val accepted = ArrayList<QueuedDownloadEntry>()
        val cacheFastLane = ArrayList<OnlineTrack>()
        val upgradedIds = LinkedHashSet<String>()
        var reDispatchActiveEntry: QueuedDownloadEntry? = null
        val externalUpgrades = ArrayList<OnlineTrack>()
        val networkOrderSnapshot: List<QueuedDownloadEntry>
        val toDispatchNetwork: QueuedDownloadEntry?
        var preemptedTrackId: String? = null

        synchronized(lock) {
            for (track in deduplicated.values) {
                if (isDownloaded(track)) continue

                val activeMatches = activeNetworkEntry?.track?.id == track.id
                val queuedIdx = networkQueue.indexOfFirst { it.track.id == track.id }
                val alreadyActiveOrQueued = activeMatches || queuedIdx >= 0 || isEnqueuedOrDownloading(track)

                if (alreadyActiveOrQueued) {
                    if (!allowMeteredNetwork) continue

                    if (isFullyCached(track.id)) {
                        if (queuedIdx >= 0) {
                            networkQueue.removeAt(queuedIdx)
                        }
                        if (activeMatches) {
                            activeNetworkEntry = null
                        }
                        cacheFastLane.add(track)
                        upgradedIds.add(track.id)
                    } else if (activeMatches) {
                        val currentActive = activeNetworkEntry
                        if (currentActive != null && !currentActive.allowMeteredNetwork) {
                            val upgraded = currentActive.copy(allowMeteredNetwork = true)
                            activeNetworkEntry = upgraded
                            reDispatchActiveEntry = upgraded
                            upgradedIds.add(track.id)
                        }
                    } else if (queuedIdx >= 0) {
                        val existing = networkQueue[queuedIdx]
                        if (!existing.allowMeteredNetwork) {
                            networkQueue[queuedIdx] = existing.copy(allowMeteredNetwork = true)
                            upgradedIds.add(track.id)
                        }
                    } else {
                        val entry = QueuedDownloadEntry(track, allowMeteredNetwork = true)
                        networkQueue.add(entry)
                        upgradedIds.add(track.id)
                        externalUpgrades.add(track)
                    }
                    continue
                }

                val entry = QueuedDownloadEntry(track, allowMeteredNetwork)
                accepted.add(entry)
                if (isFullyCached(track.id)) {
                    cacheFastLane.add(track)
                } else {
                    networkQueue.add(entry)
                }
            }

            if (accepted.isEmpty() && upgradedIds.isEmpty()) {
                return 0
            }

            val dispatchResult = takeNextDispatchableNetworkLocked()
            toDispatchNetwork = dispatchResult.first
            preemptedTrackId = dispatchResult.second
            networkOrderSnapshot = snapshotNetworkOrderLocked()
        }

        if (accepted.isNotEmpty() || upgradedIds.isNotEmpty()) {
            onPrepareBatch(accepted, upgradedIds)
        }
        onPersistNetworkOrder(networkOrderSnapshot)
        onStateChanged()

        preemptedTrackId?.let { onCancelPreemptedWork(it) }

        for (cachedTrack in cacheFastLane) {
            onDispatchCachePromotion(cachedTrack)
        }

        reDispatchActiveEntry?.let { upgraded ->
            onDispatchNetworkDownload(upgraded.track, true)
        }

        if (toDispatchNetwork != null && toDispatchNetwork.track.id != reDispatchActiveEntry?.track?.id) {
            onDispatchNetworkDownload(toDispatchNetwork.track, toDispatchNetwork.allowMeteredNetwork)
        }

        return accepted.size + upgradedIds.size
    }

    fun onNetworkDownloadFinished(trackId: String, didUseNetwork: Boolean) {
        val nextImmediate: QueuedDownloadEntry?
        val preemptedId: String?
        val networkOrderSnapshot: List<QueuedDownloadEntry>
        val shouldScheduleCooldown: Boolean

        synchronized(lock) {
            networkQueue.removeAll { it.track.id == trackId }
            val wasActive = activeNetworkEntry?.track?.id == trackId
            if (!wasActive) {
                networkOrderSnapshot = snapshotNetworkOrderLocked()
            } else {
                activeNetworkEntry = null
                if (networkQueue.isEmpty()) {
                    nextImmediate = null
                    preemptedId = null
                    shouldScheduleCooldown = false
                } else if (!didUseNetwork) {
                    val dispatchResult = takeNextDispatchableNetworkLocked()
                    nextImmediate = dispatchResult.first
                    preemptedId = dispatchResult.second
                    shouldScheduleCooldown = false
                } else {
                    nextImmediate = null
                    preemptedId = null
                    shouldScheduleCooldown = true
                }
                networkOrderSnapshot = snapshotNetworkOrderLocked()
                onPersistNetworkOrder(networkOrderSnapshot)
                preemptedId?.let { onCancelPreemptedWork(it) }

                if (nextImmediate != null) {
                    onDispatchNetworkDownload(nextImmediate.track, nextImmediate.allowMeteredNetwork)
                    return
                }

                if (shouldScheduleCooldown) {
                    scheduleCooldownDispatch()
                }
                return
            }
        }

        onPersistNetworkOrder(networkOrderSnapshot)
    }

    fun cancelBatch(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        val targetSet = trackIds.toHashSet()
        val nextImmediate: QueuedDownloadEntry?
        val preemptedId: String?
        val networkOrderSnapshot: List<QueuedDownloadEntry>

        synchronized(lock) {
            networkQueue.removeAll { it.track.id in targetSet }
            if (activeNetworkEntry?.track?.id in targetSet) {
                activeNetworkEntry = null
                cooldownJob?.cancel()
                cooldownJob = null
            }
            val dispatchResult = takeNextDispatchableNetworkLocked()
            nextImmediate = dispatchResult.first
            preemptedId = dispatchResult.second
            networkOrderSnapshot = snapshotNetworkOrderLocked()
        }

        onCancelBatchState(targetSet)
        onPersistNetworkOrder(networkOrderSnapshot)
        onStateChanged()
        preemptedId?.let { onCancelPreemptedWork(it) }

        if (nextImmediate != null) {
            onDispatchNetworkDownload(nextImmediate.track, nextImmediate.allowMeteredNetwork)
        }
    }

    fun removeFromQueueSilently(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        val targetSet = trackIds.toHashSet()
        val nextImmediate: QueuedDownloadEntry?
        val preemptedId: String?
        val networkOrderSnapshot: List<QueuedDownloadEntry>

        synchronized(lock) {
            networkQueue.removeAll { it.track.id in targetSet }
            if (activeNetworkEntry?.track?.id in targetSet) {
                activeNetworkEntry = null
                cooldownJob?.cancel()
                cooldownJob = null
            }
            val dispatchResult = takeNextDispatchableNetworkLocked()
            nextImmediate = dispatchResult.first
            preemptedId = dispatchResult.second
            networkOrderSnapshot = snapshotNetworkOrderLocked()
        }

        onPersistNetworkOrder(networkOrderSnapshot)
        preemptedId?.let { onCancelPreemptedWork(it) }
        if (nextImmediate != null) {
            onDispatchNetworkDownload(nextImmediate.track, nextImmediate.allowMeteredNetwork)
        }
    }

    fun reconcileAndDispatchIfIdle(isTrackRunningOrEnqueued: (String) -> Boolean) {
        val current = synchronized(lock) { activeNetworkEntry }
        val isCurrentActiveRunning = if (current != null) isTrackRunningOrEnqueued(current.track.id) else true
        val toDispatch: QueuedDownloadEntry?
        val preemptedId: String?
        synchronized(lock) {
            if (current != null && activeNetworkEntry === current && !isCurrentActiveRunning) {
                // Re-insert interrupted track at front if it wasn't completed yet.
                if (!isDownloaded(current.track) && networkQueue.none { it.track.id == current.track.id }) {
                    networkQueue.add(0, current)
                }
                activeNetworkEntry = null
            }
            val dispatchResult = takeNextDispatchableNetworkLocked()
            toDispatch = dispatchResult.first
            preemptedId = dispatchResult.second
        }
        preemptedId?.let { onCancelPreemptedWork(it) }
        if (toDispatch != null) {
            onDispatchNetworkDownload(toDispatch.track, toDispatch.allowMeteredNetwork)
        }
    }

    fun activeNetworkTrackId(): String? = synchronized(lock) { activeNetworkEntry?.track?.id }

    fun queuedNetworkTrackIds(): List<String> = synchronized(lock) { networkQueue.map { it.track.id } }

    private fun scheduleCooldownDispatch() {
        val delayMs = computeCooldownDelayMs()
        synchronized(lock) {
            cooldownJob?.cancel()
            cooldownJob = scope.launch {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                val nextEntry: QueuedDownloadEntry?
                val preemptedId: String?
                val snapshot: List<QueuedDownloadEntry>
                synchronized(lock) {
                    val dispatchResult = takeNextDispatchableNetworkLocked()
                    nextEntry = dispatchResult.first
                    preemptedId = dispatchResult.second
                    snapshot = snapshotNetworkOrderLocked()
                }
                preemptedId?.let { onCancelPreemptedWork(it) }
                if (nextEntry != null) {
                    onPersistNetworkOrder(snapshot)
                    onDispatchNetworkDownload(nextEntry.track, nextEntry.allowMeteredNetwork)
                }
            }
        }
    }

    private fun computeCooldownDelayMs(): Long {
        val min = cooldownRangeMs.first.coerceAtLeast(0L)
        val max = cooldownRangeMs.last.coerceAtLeast(min)
        return if (min == max) min else (min..max).random()
    }

    private fun takeNextDispatchableNetworkLocked(): Pair<QueuedDownloadEntry?, String?> {
        if (activeNetworkEntry != null) {
            val active = activeNetworkEntry!!
            // If the active worker is blocked waiting for Wi-Fi while a metered-allowed entry is ready,
            // promote that ready entry ahead of it instead of starving user-confirmed mobile downloads.
            if (!isTrackEligibleNow(active)) {
                val eligibleIdx = networkQueue.indexOfFirst { isTrackEligibleNow(it) }
                if (eligibleIdx >= 0) {
                    val readyEntry = networkQueue.removeAt(eligibleIdx)
                    networkQueue.add(0, active)
                    activeNetworkEntry = readyEntry
                    return readyEntry to active.track.id
                }
            }
            return null to null
        }

        if (networkQueue.isEmpty()) return null to null
        cooldownJob?.cancel()
        cooldownJob = null

        val eligibleIdx = networkQueue.indexOfFirst { isTrackEligibleNow(it) }
        val next = if (eligibleIdx >= 0) {
            networkQueue.removeAt(eligibleIdx)
        } else {
            networkQueue.removeAt(0)
        }
        activeNetworkEntry = next
        return next to null
    }

    private fun snapshotNetworkOrderLocked(): List<QueuedDownloadEntry> {
        val list = ArrayList<QueuedDownloadEntry>(networkQueue.size + 1)
        activeNetworkEntry?.let { list.add(it) }
        list.addAll(networkQueue)
        return list
    }

    companion object {
        const val DEFAULT_COOLDOWN_MIN_MS = 1500L
        const val DEFAULT_COOLDOWN_MAX_MS = 2000L
    }
}
