package org.nov0caina.sounder.playback

import java.util.Calendar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.StorageDestination
import org.nov0caina.sounder.online.db.ArtistPlayCount
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.db.PlaybackRecordDao
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.playback.state.Progression

class PlaybackPositionPollingTest {

    @Test
    fun progressionPositionFlow_emitsOnceAndCompletesWhenPaused() = runTest {
        val paused = Progression.from(isPlaying = false, isAdvancing = false, positionMs = 12_300L)
        val emitted = PlaybackViewModel.progressionPositionFlow(paused, tickDelayMs = 100L).toList()
        assertEquals(listOf(123L), emitted)
    }

    @Test
    fun progressionPositionFlow_emitsPeriodicallyOnlyWhileAdvancing() = runTest {
        val advancing = Progression.from(isPlaying = true, isAdvancing = true, positionMs = 5_000L)
        val emitted = PlaybackViewModel.progressionPositionFlow(advancing, tickDelayMs = 100L)
            .take(3)
            .toList()
        assertEquals(3, emitted.size)
        assertTrue(emitted.all { it >= 50L })
    }

    @Test
    fun historyTracker_autoTickRecordsInBackgroundWithoutUiPolling() = runTest {
        val inserted = MutableStateFlow<List<PlaybackRecord>>(emptyList())
        val dao = object : PlaybackRecordDao {
            override suspend fun insert(record: PlaybackRecord): Long {
                val assigned = record.copy(id = 1L)
                inserted.value = listOf(assigned)
                return 1L
            }
            override suspend fun updatePlayedMs(id: Long, playedMs: Long) {}
            override suspend fun getRecentRecords(limit: Int): List<PlaybackRecord> = inserted.value
            override fun observeRecentRecords(limit: Int): Flow<List<PlaybackRecord>> = inserted
            override fun observeAll(): Flow<List<PlaybackRecord>> = inserted
            override suspend fun getTopArtistsSince(sinceTimestampMs: Long, limit: Int): List<ArtistPlayCount> = emptyList()
            override fun observeTotalPlayedMsSince(sinceTimestampMs: Long): Flow<Long> = MutableStateFlow(0L)
            override suspend fun getTotalPlayedMsSince(sinceTimestampMs: Long): Long = 0L
            override suspend fun updateStaleArtworkUrl(title: String, artist: String, artworkUrl: String): Int = 0
            override suspend fun clearAll() { inserted.value = emptyList() }
        }
        val settings = object : OnlineSettings {
            override val audioQuality = AudioQuality.HIGH_QUALITY
            override val wifiOnlyDownloads = false
            override val autoDownloadFavorites = false
            override val showChristianGenre = true
            override val showKpopGenre = true
            override val enableLocalListeningInsights = true
            override val downloadStorage = StorageDestination.INTERNAL
            override fun setDownloadStorage(destination: StorageDestination) {}
            override val streamingCacheSizeMb = 300
            override fun setStreamingCacheSizeMb(sizeMb: Int) {}
            override fun registerListener(listener: OnlineSettings.Listener) {}
            override fun unregisterListener(listener: OnlineSettings.Listener) {}
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val tracker = PlaybackHistoryTracker(
            context = null,
            playbackRecordDao = dao,
            onlineSettings = settings,
            ioDispatcher = dispatcher,
            autoTickEnabled = true,
        )

        val shortTrack = PlaybackHistoryTracker.TrackSnapshot(
            sessionKey = "bg_short",
            trackId = "vid_short",
            title = "Short Interlude",
            artist = "Artist",
            album = null,
            genre = null,
            artworkUrl = null,
            durationMs = 6_000L, // 70% threshold = 4200ms -> crossed at 5s background tick!
            sourceType = PlaybackRecord.SOURCE_STREAM,
        )

        tracker.onTrackStateChanged(shortTrack, isPlaying = true, nowMs = System.currentTimeMillis() - 5_000L)
        advanceTimeBy(5_100L)
        runCurrent()
        tracker.onTrackStateChanged(null, isPlaying = false, nowMs = System.currentTimeMillis())
        runCurrent()

        assertEquals(1, inserted.value.size)
        assertEquals("vid_short", inserted.value.first().trackId)
    }
}
