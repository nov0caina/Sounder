package org.nov0caina.sounder.playback.persist

import android.net.TestUri
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.nov0caina.sounder.playback.state.RepeatMode
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.tag.interpret.Naming

class PersistenceRepositoryTest {

    private class RecordingPlaybackStateDao : PlaybackStateDao {
        var state: PlaybackState? = null
        var nukeCount = 0
        var insertCount = 0

        override suspend fun getState(): PlaybackState? = state

        override suspend fun nukeState() {
            nukeCount++
            state = null
        }

        override suspend fun insertState(state: PlaybackState) {
            insertCount++
            this.state = state
        }
    }

    private class RecordingQueueDao : QueueDao {
        var heap: List<QueueHeapItem> = emptyList()
        var mapping: List<QueueShuffledMappingItem> = emptyList()
        var nukeHeapCount = 0
        var insertHeapCount = 0
        var nukeMappingCount = 0
        var insertMappingCount = 0

        override suspend fun getHeap(): List<QueueHeapItem> = heap

        override suspend fun getShuffledMapping(): List<QueueShuffledMappingItem> = mapping

        override suspend fun nukeHeap() {
            nukeHeapCount++
            heap = emptyList()
        }

        override suspend fun nukeShuffledMapping() {
            nukeMappingCount++
            mapping = emptyList()
        }

        override suspend fun insertHeap(heap: List<QueueHeapItem>) {
            insertHeapCount++
            this.heap = heap
        }

        override suspend fun insertShuffledMapping(mapping: List<QueueShuffledMappingItem>) {
            insertMappingCount++
            this.mapping = mapping
        }
    }

    private class NoOpMusicRepository : MusicRepository {
        override val library: Library? = null
        override val indexingState = null
        override fun addUpdateListener(listener: MusicRepository.UpdateListener) {}
        override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {}
        override fun addIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun registerWorker(worker: MusicRepository.IndexingWorker) {}
        override fun unregisterWorker(worker: MusicRepository.IndexingWorker) {}
        override fun find(uid: Music.UID): Music? = null
        override suspend fun createPlaylist(name: String, songs: List<Song>) {}
        override suspend fun renamePlaylist(playlist: Playlist, name: String) {}
        override suspend fun deletePlaylist(playlist: Playlist) {}
        override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {}
        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {}
        override fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong> = emptyList()
        override fun pruneDeletedSongs(songUids: Set<Music.UID>) {}
        override fun requestIndex(withCache: Boolean) {}
        override suspend fun index(worker: MusicRepository.IndexingWorker, withCache: Boolean) {}
    }

    private fun onlineSong(id: String): OnlineSong = OnlineSong(
        OnlineTrack(id = id, title = "Song $id", artist = "Artist", album = null, durationMs = 180_000L, artworkUrl = null),
        TestUri.parse("sounder://stream/$id"),
    )

    @Test
    fun saveState_runsInTransactionAndSkipsUnchangedHeapAndMappingOnPositionUpdates() = runTest {
        val stateDao = RecordingPlaybackStateDao()
        val queueDao = RecordingQueueDao()
        var transactionCount = 0
        val repo = PersistenceRepositoryImpl(
            playbackStateDao = stateDao,
            queueDao = queueDao,
            musicRepository = NoOpMusicRepository(),
            runInTransaction = { block ->
                transactionCount++
                block()
            },
        )

        val s1 = onlineSong("v1")
        val s2 = onlineSong("v2")
        val initial = PlaybackStateManager.SavedState(
            positionMs = 1_000L,
            repeatMode = RepeatMode.NONE,
            parent = null,
            heap = listOf(s1, s2),
            shuffledMapping = listOf(0, 1),
            index = 0,
            songUid = s1.uid,
        )

        assertTrue(repo.saveState(initial))
        assertEquals(1, transactionCount)
        assertEquals(1, stateDao.insertCount)
        assertEquals(0, stateDao.nukeCount)
        assertEquals(1, queueDao.nukeHeapCount)
        assertEquals(1, queueDao.insertHeapCount)
        assertEquals(1, queueDao.nukeMappingCount)
        assertEquals(1, queueDao.insertMappingCount)

        // Updating only position, index, repeat mode must skip rewriting unchanged queue rows
        assertTrue(
            repo.saveState(
                initial.copy(
                    positionMs = 45_000L,
                    repeatMode = RepeatMode.ALL,
                    index = 1,
                    songUid = s2.uid,
                )
            )
        )
        assertEquals(2, transactionCount)
        assertEquals(2, stateDao.insertCount)
        assertEquals(45_000L, stateDao.state?.positionMs)
        assertEquals(1, queueDao.nukeHeapCount)
        assertEquals(1, queueDao.insertHeapCount)
        assertEquals(1, queueDao.nukeMappingCount)
        assertEquals(1, queueDao.insertMappingCount)

        // Changing shuffledMapping rewrites only mapping, still skipping heap
        assertTrue(repo.saveState(initial.copy(shuffledMapping = listOf(1, 0))))
        assertEquals(1, queueDao.nukeHeapCount)
        assertEquals(1, queueDao.insertHeapCount)
        assertEquals(2, queueDao.nukeMappingCount)
        assertEquals(2, queueDao.insertMappingCount)

        // Changing heap rewrites heap while preserving unchanged mapping
        val s3 = onlineSong("v3")
        assertTrue(repo.saveState(initial.copy(heap = listOf(s1, s2, s3), shuffledMapping = listOf(1, 0))))
        assertEquals(2, queueDao.nukeHeapCount)
        assertEquals(2, queueDao.insertHeapCount)
        assertEquals(2, queueDao.nukeMappingCount)
        assertEquals(2, queueDao.insertMappingCount)

        // Clearing state resets everything cleanly
        assertTrue(repo.saveState(null))
        assertEquals(1, stateDao.nukeCount)
        assertEquals(3, queueDao.nukeHeapCount)
        assertEquals(3, queueDao.nukeMappingCount)
    }
}
