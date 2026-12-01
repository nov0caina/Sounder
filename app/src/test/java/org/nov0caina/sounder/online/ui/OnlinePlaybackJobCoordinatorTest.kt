package org.nov0caina.sounder.online.ui

import android.net.TestUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack

@OptIn(ExperimentalCoroutinesApi::class)
class OnlinePlaybackJobCoordinatorTest {

    private fun track(id: String) =
        OnlineTrack(id = id, title = "Title $id", artist = "Artist", album = "Album", durationMs = 180_000L, artworkUrl = null)

    @Test
    fun selectUpcomingTracksForPrefetch_boundsToNextThreeFollowingCurrentTrack() {
        val tracks = listOf(
            track("t1"),
            track("t2"),
            track("t3"),
            track("t4"),
            track("t5"),
            track("t6"),
        )

        val afterT2 = selectUpcomingTracksForPrefetch(tracks, currentTrackId = "t2")
        assertEquals(listOf("t3", "t4", "t5"), afterT2.map { it.id })

        val afterT5 = selectUpcomingTracksForPrefetch(tracks, currentTrackId = "t5")
        assertEquals(listOf("t6"), afterT5.map { it.id })

        val afterLast = selectUpcomingTracksForPrefetch(tracks, currentTrackId = "t6")
        assertTrue(afterLast.isEmpty())

        val unknownCurrent = selectUpcomingTracksForPrefetch(tracks, currentTrackId = "other")
        assertEquals(listOf("t1", "t2", "t3"), unknownCurrent.map { it.id })
    }

    @Test
    fun coordinator_cancelsPriorEnrichmentAndPrefetchWhenReplacedOrCancelled() = runTest {
        val coordinator = OnlinePlaybackJobCoordinator()
        val gate = CompletableDeferred<Unit>()

        val firstEnrich = coordinator.launchQueueEnrichment(this) { gate.await() }
        val firstPrefetch = coordinator.launchPrefetch(this, Dispatchers.Unconfined) {
            gate.await()
        }
        runCurrent()
        assertFalse(firstEnrich.isCancelled)
        assertFalse(firstPrefetch.isCancelled)

        val secondEnrich = coordinator.launchQueueEnrichment(this) {}
        val secondPrefetch = coordinator.launchPrefetch(this, kotlinx.coroutines.Dispatchers.Unconfined) {}
        assertTrue(firstEnrich.isCancelled)
        assertTrue(firstPrefetch.isCancelled)

        secondEnrich.join()
        secondPrefetch.join()

        val thirdEnrich = coordinator.launchQueueEnrichment(this) { gate.await() }
        val thirdPrefetch = coordinator.launchPrefetch(this, kotlinx.coroutines.Dispatchers.Unconfined) { gate.await() }
        coordinator.cancelBackgroundWork()
        assertTrue(thirdEnrich.isCancelled)
        assertTrue(thirdPrefetch.isCancelled)
    }

    @Test
    fun isSameActiveTrack_matchesActiveOnlineTrackAndRejectsDifferentSongs() {
        val t1 = track("t1")
        val t2 = track("t2")
        val song1 = OnlineSong(t1, TestUri.parse("https://example.com/t1"))
        val song2 = OnlineSong(t2, TestUri.parse("https://example.com/t2"))

        assertFalse(isSameActiveTrack(null, "t1", song1.uid.toString()))
        assertTrue(isSameActiveTrack(song1, "t1", song1.uid.toString()))
        assertTrue(isSameActiveTrack(OnlineSong(t1, TestUri.parse("sounder://stream/t1")), "t1", null))
        assertFalse(isSameActiveTrack(song2, "t1", song1.uid.toString()))
    }
}
