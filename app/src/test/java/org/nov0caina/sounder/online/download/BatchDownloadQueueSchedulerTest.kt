package org.nov0caina.sounder.online.download

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineTrack

@OptIn(ExperimentalCoroutinesApi::class)
class BatchDownloadQueueSchedulerTest {

    private fun track(id: String, title: String = "Track $id") = OnlineTrack(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album",
        durationMs = 180_000L,
        artworkUrl = null,
    )

    @Test
    fun `enqueueBatch deduplicates, emits state once, and separates cache fast-lane from concurrency-1 network queue`() = runTest {
        val preparedBatches = mutableListOf<List<String>>()
        val stateEmissions = mutableListOf<Int>()
        val cacheDispatched = mutableListOf<String>()
        val networkDispatched = mutableListOf<Pair<String, Boolean>>()
        val downloadedIds = mutableSetOf("done_1")
        val cachedIds = setOf("cached_1", "cached_2")

        val scheduler = BatchDownloadQueueScheduler(
            scope = this,
            cooldownRangeMs = 1500L..1500L,
            isDownloaded = { it.id in downloadedIds },
            isEnqueuedOrDownloading = { false },
            isFullyCached = { it in cachedIds },
            onPrepareBatch = { accepted, _ ->
                preparedBatches.add(accepted.map { it.track.id })
            },
            onDispatchCachePromotion = { cacheDispatched.add(it.id) },
            onDispatchNetworkDownload = { track, allowMetered ->
                networkDispatched.add(track.id to allowMetered)
            },
            onCancelBatchState = {},
            onPersistNetworkOrder = {},
            onStateChanged = { stateEmissions.add(1) },
        )

        val count = scheduler.enqueueBatch(
            listOf(
                track("done_1"),
                track("cached_1"),
                track("net_1"),
                track("net_1"), // duplicate
                track("cached_2"),
                track("net_2"),
                track("net_3"),
            ),
            allowMeteredNetwork = false,
        )

        assertEquals(5, count)
        assertEquals(1, preparedBatches.size)
        assertEquals(listOf("cached_1", "net_1", "cached_2", "net_2", "net_3"), preparedBatches.single())
        assertEquals(1, stateEmissions.size)
        assertEquals(listOf("cached_1", "cached_2"), cacheDispatched)
        // Only the first network track is dispatched immediately (concurrency = 1)
        assertEquals(listOf("net_1" to false), networkDispatched)
        assertEquals("net_1", scheduler.activeNetworkTrackId())
        assertEquals(listOf("net_2", "net_3"), scheduler.queuedNetworkTrackIds())
    }

    @Test
    fun `onNetworkDownloadFinished enforces cooldown after network download and isolates failures`() = runTest {
        val networkDispatched = mutableListOf<String>()

        val scheduler = BatchDownloadQueueScheduler(
            scope = this,
            cooldownRangeMs = 1600L..1600L,
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            isFullyCached = { false },
            onPrepareBatch = { _, _ -> },
            onDispatchCachePromotion = {},
            onDispatchNetworkDownload = { track, _ -> networkDispatched.add(track.id) },
            onCancelBatchState = {},
            onPersistNetworkOrder = {},
            onStateChanged = {},
        )

        scheduler.enqueueBatch(listOf(track("n1"), track("n2"), track("n3")))
        assertEquals(listOf("n1"), networkDispatched)

        // n1 finishes using network -> cooldown starts
        scheduler.onNetworkDownloadFinished("n1", didUseNetwork = true)
        runCurrent()
        assertEquals(listOf("n1"), networkDispatched)

        advanceTimeBy(1500L)
        runCurrent()
        assertEquals(listOf("n1"), networkDispatched)

        advanceTimeBy(100L)
        runCurrent()
        assertEquals(listOf("n1", "n2"), networkDispatched)

        // n2 permanently fails (didUseNetwork = true) -> n3 still dispatches after cooldown
        scheduler.onNetworkDownloadFinished("n2", didUseNetwork = true)
        advanceTimeBy(1600L)
        runCurrent()
        assertEquals(listOf("n1", "n2", "n3"), networkDispatched)
    }

    @Test
    fun `cancelBatch cancels only targeted tracks and advances remaining non-cancelled tracks immediately`() = runTest {
        val networkDispatched = mutableListOf<String>()
        val cancelledBatches = mutableListOf<Set<String>>()

        val scheduler = BatchDownloadQueueScheduler(
            scope = this,
            cooldownRangeMs = 1500L..1500L,
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            isFullyCached = { false },
            onPrepareBatch = { _, _ -> },
            onDispatchCachePromotion = {},
            onDispatchNetworkDownload = { track, _ -> networkDispatched.add(track.id) },
            onCancelBatchState = { cancelledBatches.add(it) },
            onPersistNetworkOrder = {},
            onStateChanged = {},
        )

        // Playlist A: a1, a2; Playlist B: b1
        scheduler.enqueueBatch(listOf(track("a1"), track("a2"), track("b1")))
        assertEquals(listOf("a1"), networkDispatched)

        // Cancel Playlist A only
        scheduler.cancelBatch(listOf("a1", "a2"))
        assertEquals(listOf(setOf("a1", "a2")), cancelledBatches)
        assertEquals(listOf("a1", "b1"), networkDispatched)
        assertEquals("b1", scheduler.activeNetworkTrackId())
        assertTrue(scheduler.queuedNetworkTrackIds().isEmpty())
    }

    @Test
    fun `TrackedDownloadMatcher matches Sounder downloads by path or Sounder-dir metadata and ignores user local files`() {
        val trackedItem = DownloadItem(
            trackId = "vid_sounder_1",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up",
            artworkUrl = null,
            durationMs = 240_000L,
            progress = 100,
            status = DownloadStatus.COMPLETED,
            localFilePath = "/storage/emulated/0/Music/Sounder/M83/Hurry Up/01 - Midnight City.opus",
        )

        val matchedByPath = TrackedDownloadMatcher.findMatch(
            candidatePaths = listOf("/storage/emulated/0/Music/Sounder/M83/Hurry Up/01 - Midnight City.opus"),
            isInSounderDir = true,
            songTitle = "Midnight City",
            songArtist = "M83",
            items = listOf(trackedItem),
        )
        assertNotNull(matchedByPath)
        assertEquals("vid_sounder_1", matchedByPath!!.trackId)

        // User-owned local file with identical title/artist outside Music/Sounder must NEVER match
        val userOwnedLocal = TrackedDownloadMatcher.findMatch(
            candidatePaths = listOf("/storage/emulated/0/Music/MyMP3s/M83 - Midnight City.mp3"),
            isInSounderDir = false,
            songTitle = "Midnight City",
            songArtist = "M83",
            items = listOf(trackedItem),
        )
        assertNull(userOwnedLocal)
    }

    @Test
    fun `reconcileAndDispatchIfIdle does not hold scheduler lock across WorkManager status checks`() = runTest {
        val networkDispatched = mutableListOf<String>()
        val scheduler = BatchDownloadQueueScheduler(
            scope = this,
            cooldownRangeMs = 1500L..1500L,
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            isFullyCached = { false },
            onPrepareBatch = { _, _ -> },
            onDispatchCachePromotion = {},
            onDispatchNetworkDownload = { track, _ -> networkDispatched.add(track.id) },
            onCancelBatchState = {},
            onPersistNetworkOrder = {},
            onStateChanged = {},
        )

        scheduler.enqueueBatch(listOf(track("n1"), track("n2")))
        assertEquals("n1", scheduler.activeNetworkTrackId())

        var lockAcquiredFromOtherThread = false
        scheduler.reconcileAndDispatchIfIdle {
            val worker = Thread {
                scheduler.queuedNetworkTrackIds()
                lockAcquiredFromOtherThread = true
            }
            worker.start()
            worker.join(1500L)
            false
        }

        assertTrue(
            "Scheduler lock must not be held while checking external WorkManager status",
            lockAcquiredFromOtherThread,
        )
        // Interrupted n1 was re-queued and immediately re-dispatched as active
        assertEquals("n1", scheduler.activeNetworkTrackId())
        assertEquals(listOf("n1", "n1"), networkDispatched)
    }
}
