package org.nov0caina.sounder.online.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.StreamInfo

@OptIn(ExperimentalCoroutinesApi::class)
class OnlineAlbumViewModelTest {

    @Test
    fun uiStateHolder_retainsScrollAndCollapseForSameAlbumAndResetsOnNewAlbum() {
        val holder = OnlineAlbumUiStateHolder()
        holder.onAlbumLoadStarted("MPREb_ALBUM_1")

        holder.saveScrollState(scrollY = 860, isAppBarCollapsed = true)
        assertEquals(860, holder.uiState.value.scrollY)
        assertTrue(holder.uiState.value.isAppBarCollapsed)

        // Reloading the same album keeps saved scroll & banner collapse state
        holder.onAlbumLoadStarted("MPREb_ALBUM_1")
        assertEquals(860, holder.uiState.value.scrollY)
        assertTrue(holder.uiState.value.isAppBarCollapsed)

        // Negative scroll values are clamped to 0
        holder.saveScrollState(scrollY = -20, isAppBarCollapsed = false)
        assertEquals(0, holder.uiState.value.scrollY)
        assertFalse(holder.uiState.value.isAppBarCollapsed)

        // Switching to another album resets state to defaults
        holder.saveScrollState(scrollY = 500, isAppBarCollapsed = true)
        holder.onAlbumLoadStarted("MPREb_ALBUM_2")
        assertEquals(OnlineAlbumUiState(), holder.uiState.value)
    }

    @Test
    fun playLoadingController_runAlbumPlay_setsAndResetsLoadingStatesOnCompletion() = runTest {
        val controller = OnlineAlbumPlayLoadingController()
        val gate = CompletableDeferred<Unit>()
        var started = false

        val job = launch {
            started = controller.runAlbumPlay("track_1") {
                gate.await()
            }
        }
        runCurrent()

        assertTrue(controller.isAlbumPlayLoading.value)
        assertEquals("track_1", controller.loadingTrackId.value)

        // Duplicate album play triggers are ignored while resolving
        val duplicateAccepted = controller.runAlbumPlay("track_1") {
            error("Should not execute duplicate runAlbumPlay")
        }
        assertFalse(duplicateAccepted)
        assertTrue(controller.isAlbumPlayLoading.value)

        gate.complete(Unit)
        job.join()

        assertTrue(started)
        assertFalse(controller.isAlbumPlayLoading.value)
        assertNull(controller.loadingTrackId.value)
    }

    @Test
    fun playLoadingController_runAlbumPlay_resetsLoadingStatesOnErrorAndCancellation() = runTest {
        val controller = OnlineAlbumPlayLoadingController()

        runCatching {
            controller.runAlbumPlay("track_err") {
                assertTrue(controller.isAlbumPlayLoading.value)
                assertEquals("track_err", controller.loadingTrackId.value)
                throw IllegalStateException("Stream resolution failed")
            }
        }
        assertFalse(controller.isAlbumPlayLoading.value)
        assertNull(controller.loadingTrackId.value)

        val cancelGate = CompletableDeferred<Unit>()
        val job = launch {
            controller.runAlbumPlay("track_cancel") {
                cancelGate.await()
            }
        }
        runCurrent()
        assertTrue(controller.isAlbumPlayLoading.value)
        assertEquals("track_cancel", controller.loadingTrackId.value)

        job.cancel(CancellationException("Aborted"))
        job.join()

        assertFalse(controller.isAlbumPlayLoading.value)
        assertNull(controller.loadingTrackId.value)
    }

    @Test
    fun playLoadingController_runTrackPlay_doesNotAffectAlbumLoadingAndPreservesNewerTrack() = runTest {
        val controller = OnlineAlbumPlayLoadingController()
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()

        val firstJob = launch {
            controller.runTrackPlay("track_a") {
                firstGate.await()
            }
        }
        runCurrent()
        assertFalse(controller.isAlbumPlayLoading.value)
        assertEquals("track_a", controller.loadingTrackId.value)

        val secondJob = launch {
            controller.runTrackPlay("track_b") {
                secondGate.await()
            }
        }
        runCurrent()
        assertEquals("track_b", controller.loadingTrackId.value)

        // Completing the older job must not clear the newer loadingTrackId
        firstGate.complete(Unit)
        firstJob.join()
        assertEquals("track_b", controller.loadingTrackId.value)

        secondGate.complete(Unit)
        secondJob.join()
        assertNull(controller.loadingTrackId.value)
    }

    @Test
    fun resolvePlayableTrackDurationMs_prefersHealedStreamDurationWhenVideoIdChanged() {
        val track = OnlineTrack(
            id = "omv_keine_lust",
            title = "Keine Lust",
            artist = "Rammstein",
            album = "Reise, Reise",
            durationMs = 359_000L,
            artworkUrl = null,
        )

        // When self-healed to a different ATV videoId, override inflated video duration with ATV duration
        val healedStream = StreamInfo(
            url = "https://atv/audio",
            durationMs = 223_000L,
            resolvedVideoId = "atv_keine_lust",
        )
        assertEquals(223_000L, resolvePlayableTrackDurationMs(track, healedStream))

        // When same videoId (already ATV), keep track duration
        val sameStream = StreamInfo(
            url = "https://atv/audio",
            durationMs = 220_000L,
            resolvedVideoId = "omv_keine_lust",
        )
        assertEquals(359_000L, resolvePlayableTrackDurationMs(track, sameStream))
    }

    @Test
    fun findBestCanonicalAlbumTrack_prefersStudioAlbumOverLiveRemixAndHomonymousSingle() {
        val candidates = listOf(
            OnlineTrack("t_live", "Keine Lust (Live)", "Rammstein", "Völkerball", 240_000L, null, albumId = "MPREb_live"),
            OnlineTrack("t_remix", "Keine Lust (Remix)", "Rammstein", "Keine Lust", 276_000L, null, albumId = "MPREb_single"),
            OnlineTrack("t_single", "Keine Lust", "Rammstein", "Keine Lust", 223_000L, null, albumId = "MPREb_single"),
            OnlineTrack("t_studio", "Keine Lust", "Rammstein", "Reise, Reise", 223_000L, null, albumId = "MPREb_reise"),
        )

        val picked = findBestCanonicalAlbumTrack(candidates, "Keine Lust", "Rammstein")
        assertEquals("MPREb_reise", picked?.albumId)
    }
}
