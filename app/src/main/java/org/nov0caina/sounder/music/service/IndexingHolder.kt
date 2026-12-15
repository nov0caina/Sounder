/*
 * Copyright (c) 2024 Auxio Project
 * IndexingHolder.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.nov0caina.sounder.music.service

import android.content.Context
import android.os.PowerManager
import coil3.ImageLoader
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.nov0caina.sounder.BuildConfig
import org.nov0caina.sounder.ForegroundListener
import org.nov0caina.sounder.ForegroundServiceNotification
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicSettings
import org.nov0caina.sounder.music.PrunedMutableLibrary
import org.nov0caina.sounder.music.SounderCompositeFS
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.nov0caina.sounder.util.getSystemServiceCompat
import org.oxycblt.musikr.MusicParent
import timber.log.Timber as L

class IndexingHolder
private constructor(
    private val workerContext: Context,
    private val foregroundListener: ForegroundListener,
    private val playbackManager: PlaybackStateManager,
    private val musicRepository: MusicRepository,
    private val musicSettings: MusicSettings,
    private val imageLoader: ImageLoader,
) :
    MusicRepository.IndexingWorker,
    MusicRepository.IndexingListener,
    MusicRepository.UpdateListener,
    MusicSettings.Listener {
    class Factory
    @Inject
    constructor(
        private val playbackManager: PlaybackStateManager,
        private val musicRepository: MusicRepository,
        private val musicSettings: MusicSettings,
        private val imageLoader: ImageLoader,
    ) {
        fun create(context: Context, listener: ForegroundListener) =
            IndexingHolder(
                context,
                listener,
                playbackManager,
                musicRepository,
                musicSettings,
                imageLoader,
            )
    }

    private val indexJob = Job()
    private val indexScope = CoroutineScope(indexJob + Dispatchers.IO)
    private val jobLock = Any()
    private var currentIndexJob: Job? = null
    private var pendingDebouncedIndexJob: Job? = null
    private var pendingDebouncedWithCache: Boolean = true
    private var lastClearedRevision: UUID? = musicSettings.revision
    @Volatile private var forceClearRequested: Boolean = false
    private val indexingNotification = IndexingNotification(workerContext)
    private val observingNotification = ObservingNotification(workerContext)
    private val wakeLock =
        workerContext
            .getSystemServiceCompat(PowerManager::class)
            .newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                BuildConfig.APPLICATION_ID + ":IndexingComponent",
            )
    private var trackingJob: Job? = null

    fun attach() {
        musicSettings.registerListener(this)
        musicRepository.addUpdateListener(this)
        musicRepository.addIndexingListener(this)
        musicRepository.registerWorker(this)
        startTracking()
    }

    fun release() {
        stopTracking()
        musicRepository.unregisterWorker(this)
        musicRepository.removeIndexingListener(this)
        musicRepository.removeUpdateListener(this)
        musicSettings.unregisterListener(this)
    }

    fun start() {
        if (musicRepository.indexingState == null) {
            requestIndex(true)
        }
    }

    fun createNotification(post: (ForegroundServiceNotification?) -> Unit) {
        val state = musicRepository.indexingState
        if (state is IndexingState.Indexing) {
            // There are a few reasons why we stay in the foreground with automatic rescanning:
            // 1. Newer versions of Android have become more and more restrictive regarding
            // how a foreground service starts. Thus, it's best to go foreground now so that
            // we can go foreground later.
            // 2. If a non-foreground service is killed, the app will probably still be alive,
            // and thus the music library will not be updated at all.
            val changed = indexingNotification.updateIndexingState(state.progress)
            if (changed) {
                post(indexingNotification)
            }
        } else if (musicSettings.shouldBeObserving) {
            // Not observing and done loading, exit foreground.
            L.d("Exiting foreground")
            post(observingNotification)
        } else {
            post(null)
        }
    }

    override fun requestIndex(withCache: Boolean) {
        synchronized(jobLock) {
            pendingDebouncedIndexJob?.cancel()
            pendingDebouncedIndexJob = null
            pendingDebouncedWithCache = true
            if (!withCache) {
                forceClearRequested = true
            }
            L.d("Starting new indexing job (previous=${currentIndexJob?.hashCode()})")
            // Cancel the previous music loading job.
            currentIndexJob?.cancel()
            // Start a new music loading job on a co-routine.
            currentIndexJob = indexScope.launch {
                musicRepository.index(this@IndexingHolder, withCache)
            }
        }
    }

    override fun requestDebouncedIndex(withCache: Boolean) {
        synchronized(jobLock) {
            pendingDebouncedWithCache = pendingDebouncedWithCache && withCache
            val effectiveWithCache = pendingDebouncedWithCache
            pendingDebouncedIndexJob?.cancel()
            pendingDebouncedIndexJob = indexScope.launch {
                delay(FS_UPDATE_DEBOUNCE_MS)
                requestIndex(effectiveWithCache)
            }
        }
    }

    override fun onIndexingStateChanged() {
        indexScope.launch(Dispatchers.Main.immediate) {
            foregroundListener.updateForeground(ForegroundListener.Change.INDEXER)
            val state = musicRepository.indexingState
            if (state is IndexingState.Indexing) {
                wakeLock.acquireSafe()
            } else {
                wakeLock.releaseSafe()
            }
        }
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        val library = musicRepository.library ?: return
        L.d("Music changed, updating shared objects")
        val currentRevision = musicSettings.revision
        val shouldClear =
            shouldClearMemoryCache(
                deviceLibraryChanged = changes.deviceLibrary,
                isPrunedLibrary = library is PrunedMutableLibrary,
                currentRevision = currentRevision,
                lastClearedRevision = lastClearedRevision,
                forceClearRequested = forceClearRequested,
            )
        if (currentRevision != null) {
            lastClearedRevision = currentRevision
        }
        if (changes.deviceLibrary && library !is PrunedMutableLibrary) {
            forceClearRequested = false
        }
        if (shouldClear) {
            imageLoader.memoryCache?.clear()
        }
        // Clear invalid models from PlaybackStateManager. This is not connected
        // to a listener as it is bad practice for a shared object to attach to
        // the listener system of another.
        playbackManager.toSavedState()?.let { savedState ->
            val mappedHeap = savedState.heap.map { song ->
                if (song is OnlineSong) {
                    song
                } else {
                    song?.let { library.findSong(it.uid) }
                }
            }
            val mappedParent = savedState.parent?.let { parent ->
                (musicRepository.find(parent.uid) as? MusicParent?) ?: parent
            }

            // Only apply if models were invalidated or removed from storage.
            // If the queue is unchanged, applying saved state would unnecessarily disrupt active playback.
            if (mappedHeap != savedState.heap || mappedParent != savedState.parent) {
                playbackManager.applySavedState(
                    savedState.copy(
                        parent = mappedParent,
                        heap = mappedHeap,
                    ),
                    true,
                )
            }
        }
    }

    private fun startTracking() {
        stopTracking()
        val fs = SounderCompositeFS.from(workerContext, musicSettings)
        trackingJob = indexScope.launch { fs.track().collect { requestDebouncedIndex(true) } }
    }

    private fun stopTracking() {
        synchronized(jobLock) {
            pendingDebouncedIndexJob?.cancel()
            pendingDebouncedIndexJob = null
            pendingDebouncedWithCache = true
        }
        trackingJob?.cancel()
        trackingJob = null
    }

    override fun onMusicLocationsChanged() {
        super.onMusicLocationsChanged()
        startTracking()
        musicRepository.requestIndex(true)
    }

    override fun onIndexingSettingChanged() {
        super.onIndexingSettingChanged()
        musicRepository.requestIndex(true)
    }

    override fun onObservingChanged() {
        super.onObservingChanged()
        // Make sure we don't override the service state with the observing
        // notification if we were actively loading when the automatic rescanning
        // setting changed. In such a case, the state will still be updated when
        // the music loading process ends.
        if (musicRepository.indexingState == null) {
            L.d("Not loading, updating idle session")
            foregroundListener.updateForeground(ForegroundListener.Change.INDEXER)
        }
    }

    /** Utility to safely acquire a [PowerManager.WakeLock] without crashes/inefficiency. */
    private fun PowerManager.WakeLock.acquireSafe() {
        // Avoid unnecessary acquire calls.
        if (!wakeLock.isHeld) {
            L.d("Acquiring wake lock")
            // Time out after a minute, which is the average music loading time for a medium-sized
            // library. If this runs out, we will re-request the lock, and if music loading is
            // shorter than the timeout, it will be released early.
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    /** Utility to safely release a [PowerManager.WakeLock] without crashes/inefficiency. */
    private fun PowerManager.WakeLock.releaseSafe() {
        // Avoid unnecessary release calls.
        if (wakeLock.isHeld) {
            L.d("Releasing wake lock")
            release()
        }
    }

    companion object {
        const val WAKELOCK_TIMEOUT_MS = 60 * 1000L
        private const val FS_UPDATE_DEBOUNCE_MS = 1200L

        internal fun shouldClearMemoryCache(
            deviceLibraryChanged: Boolean,
            isPrunedLibrary: Boolean,
            currentRevision: UUID?,
            lastClearedRevision: UUID?,
            forceClearRequested: Boolean,
        ): Boolean {
            if (!deviceLibraryChanged || isPrunedLibrary) return false
            if (forceClearRequested) return true
            if (lastClearedRevision == null) return false
            return currentRevision != lastClearedRevision
        }
    }
}
