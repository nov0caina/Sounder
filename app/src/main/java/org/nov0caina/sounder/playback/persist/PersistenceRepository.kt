/*
 * Copyright (c) 2023 Auxio Project
 * PersistenceRepository.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback.persist

import androidx.room.withTransaction
import javax.inject.Inject
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import timber.log.Timber as L

/**
 * Manages the persisted playback state in a structured manner.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
interface PersistenceRepository {
    /** Read the previously persisted [PlaybackStateManager.SavedState]. */
    suspend fun readState(): PlaybackStateManager.SavedState?

    /**
     * Persist a new [PlaybackStateManager.SavedState].
     *
     * @param state The [PlaybackStateManager.SavedState] to persist.
     */
    suspend fun saveState(state: PlaybackStateManager.SavedState?): Boolean
}

class PersistenceRepositoryImpl internal constructor(
    private val playbackStateDao: PlaybackStateDao,
    private val queueDao: QueueDao,
    private val musicRepository: MusicRepository,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
) : PersistenceRepository {

    @Inject
    constructor(
        database: PersistenceDatabase,
        playbackStateDao: PlaybackStateDao,
        queueDao: QueueDao,
        musicRepository: MusicRepository,
    ) : this(
        playbackStateDao = playbackStateDao,
        queueDao = queueDao,
        musicRepository = musicRepository,
        runInTransaction = { block -> database.withTransaction { block() } },
    )

    private var lastSavedHeapUids: List<Music.UID>? = null
    private var lastSavedMapping: List<Int>? = null

    override suspend fun readState(): PlaybackStateManager.SavedState? {
        val library = musicRepository.library?.takeIf { !it.empty() } ?: return null
        val playbackState: PlaybackState
        val heapItems: List<QueueHeapItem>
        val mappingItems: List<QueueShuffledMappingItem>
        try {
            playbackState = playbackStateDao.getState() ?: return null
            heapItems = queueDao.getHeap()
            mappingItems = queueDao.getShuffledMapping()
        } catch (e: Exception) {
            L.e("Unable read playback state")
            L.e(e.stackTraceToString())
            return null
        }

        val heap = heapItems.map { library.findSong(it.uid) }
        val shuffledMapping = mappingItems.map { it.index }
        val parent = playbackState.parentUid?.let { musicRepository.find(it) as? MusicParent }

        lastSavedHeapUids = heapItems.map { it.uid }
        lastSavedMapping = shuffledMapping

        return PlaybackStateManager.SavedState(
            positionMs = playbackState.positionMs,
            repeatMode = playbackState.repeatMode,
            parent = parent,
            heap = heap,
            shuffledMapping = shuffledMapping,
            index = playbackState.index,
            songUid = playbackState.songUid,
        )
    }

    override suspend fun saveState(state: PlaybackStateManager.SavedState?): Boolean {
        return try {
            runInTransaction {
                if (state == null) {
                    playbackStateDao.nukeState()
                    queueDao.nukeHeap()
                    queueDao.nukeShuffledMapping()
                    lastSavedHeapUids = null
                    lastSavedMapping = null
                } else {
                    val playbackState =
                        PlaybackState(
                            id = 0,
                            index = state.index,
                            positionMs = state.positionMs,
                            repeatMode = state.repeatMode,
                            songUid = state.songUid,
                            parentUid = state.parent?.uid,
                        )
                    playbackStateDao.insertState(playbackState)

                    val heapUids = state.heap.map { requireNotNull(it).uid }
                    if (heapUids != lastSavedHeapUids) {
                        val heap = heapUids.mapIndexed { i, uid -> QueueHeapItem(i, uid) }
                        queueDao.nukeHeap()
                        queueDao.insertHeap(heap)
                    }

                    if (state.shuffledMapping != lastSavedMapping) {
                        val shuffledMapping =
                            state.shuffledMapping.mapIndexed { i, index ->
                                QueueShuffledMappingItem(i, index)
                            }
                        queueDao.nukeShuffledMapping()
                        queueDao.insertShuffledMapping(shuffledMapping)
                    }

                    lastSavedHeapUids = heapUids
                    lastSavedMapping = state.shuffledMapping.toList()
                }
            }
            L.d("Successfully wrote playback state")
            true
        } catch (e: Exception) {
            lastSavedHeapUids = null
            lastSavedMapping = null
            L.e("Unable to persist playback state")
            L.e(e.stackTraceToString())
            false
        }
    }
}
