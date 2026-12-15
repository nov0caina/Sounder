package org.nov0caina.sounder.online.download

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.util.SongMatcher

class DownloadManagerHydrationTest {

    @Test
    fun asyncHydrationReadinessGate_waitsCleanlyAndPreservesInFlightEnqueues() = runTest {
        val hydrationComplete = CompletableDeferred<Unit>()
        val itemsMap = ConcurrentHashMap<String, String>()

        // Simulate an in-memory enqueue happening before background hydration finishes.
        itemsMap["track_new"] = "QUEUED"

        val waiter = async {
            hydrationComplete.await()
            itemsMap.toMap()
        }

        assertFalse(waiter.isCompleted)

        // Simulate background IO hydration finishing using putIfAbsent.
        delay(20)
        itemsMap.putIfAbsent("track_new", "COMPLETED_FROM_DISK")
        itemsMap.putIfAbsent("track_old", "COMPLETED_FROM_DISK")
        hydrationComplete.complete(Unit)

        val resolved = waiter.await()
        assertTrue(hydrationComplete.isCompleted)
        assertEquals("QUEUED", resolved["track_new"])
        assertEquals("COMPLETED_FROM_DISK", resolved["track_old"])
    }

    @Test
    fun computeDownloadIndices_isolatesProgressTicksFromStatusAndTracksActiveQueue() {
        val snap1 = DownloadManager.computeDownloadIndices(
            listOf(
                DownloadItem("t1", "Song One", "Artist A", null, null, 180_000L, progress = 10, status = DownloadStatus.DOWNLOADING),
                DownloadItem("t2", "Song Two", "Artist B", null, null, 200_000L, progress = 100, status = DownloadStatus.COMPLETED),
            )
        )
        val snap2 = DownloadManager.computeDownloadIndices(
            listOf(
                DownloadItem("t1", "Song One", "Artist A", null, null, 180_000L, progress = 65, status = DownloadStatus.DOWNLOADING),
                DownloadItem("t2", "Song Two", "Artist B", null, null, 200_000L, progress = 100, status = DownloadStatus.COMPLETED),
            )
        )

        assertEquals(snap1.statuses, snap2.statuses)
        assertEquals(setOf("t2"), snap1.downloadedTrackIds)
        val expectedActiveKey = "${SongMatcher.normalizeTitle("Song One")}|${SongMatcher.normalizeArtist("Artist A")}"
        assertTrue(snap1.activeQueueKeys.contains(expectedActiveKey))
        assertEquals(1, snap1.activeCount)
    }

    @Test
    fun terminalTransformWhile_stopsWorkCollectionAfterTerminalState() = runTest {
        val flow = MutableStateFlow("ENQUEUED")
        val observed = mutableListOf<String>()

        val collector = async {
            flow.transformWhile { state ->
                emit(state)
                state != "SUCCEEDED"
            }.collect { observed.add(it) }
        }

        delay(10)
        flow.value = "RUNNING"
        delay(10)
        flow.value = "SUCCEEDED"
        delay(10)
        flow.value = "STRAY_AFTER_COMPLETE"
        collector.await()

        assertEquals(listOf("ENQUEUED", "RUNNING", "SUCCEEDED"), observed)
    }
}
