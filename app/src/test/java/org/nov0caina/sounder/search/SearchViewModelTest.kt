package org.nov0caina.sounder.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine

class SearchViewModelTest {

    @Test
    fun queryTracker_incrementsGenerationOnlyOnQueryOrFilterChange() {
        val tracker = SearchQueryTracker()
        val allFilters = emptySet<MusicType>()

        assertEquals(0L, tracker.queryGeneration.value)

        // New query advances generation
        assertTrue(tracker.onSearch("rock", allFilters))
        assertEquals(1L, tracker.queryGeneration.value)

        // Re-submitting identical query (view recreation / library refresh) does NOT increment
        assertFalse(tracker.onSearch("rock", allFilters))
        assertEquals(1L, tracker.queryGeneration.value)

        // Updating filters to same set does NOT increment
        assertFalse(tracker.onFiltersUpdated(emptySet()))
        assertEquals(1L, tracker.queryGeneration.value)

        // Changing filters advances generation once, and re-running lastQuery does not double increment
        val songOnly = setOf(MusicType.SONGS)
        assertTrue(tracker.onFiltersUpdated(songOnly))
        assertEquals(2L, tracker.queryGeneration.value)
        assertFalse(tracker.onSearch("rock", songOnly))
        assertEquals(2L, tracker.queryGeneration.value)

        // New query string advances generation
        assertTrue(tracker.onSearch("metal", songOnly))
        assertEquals(3L, tracker.queryGeneration.value)
    }

    @Test
    fun buildLocalAffinityWeights_computesBoundedTiersWhenEnabledAndEmptyWhenDisabled() {
        val nowMs = 100_000_000L
        val records = (1..12).map { idx ->
            PlaybackRecord(
                trackId = "vid_met_$idx",
                title = "One",
                artist = "Metallica",
                album = "...And Justice for All",
                durationMs = 400_000L,
                playedMs = 390_000L,
                timestamp = nowMs - idx * 1_000L,
                timeOfDay = PlaybackRecord.TIME_AFTERNOON,
                dayOfWeek = 2,
                sourceType = PlaybackRecord.SOURCE_STREAM,
            )
        }
        val favArtists = listOf(OnlineArtistSummary("UC_fav", "Dream Theater", null))
        val favTracks = listOf(OnlineTrack("vid_dt", "Pull Me Under", "Dream Theater", "Images and Words", 480_000L, null))

        val disabled = SearchViewModel.buildLocalAffinityWeights(
            records = records,
            favoriteArtists = favArtists,
            favoritedTracks = favTracks,
            insightsEnabled = false,
            nowMs = nowMs,
        )
        assertEquals(LocalAffinityWeights.EMPTY, disabled)

        val enabled = SearchViewModel.buildLocalAffinityWeights(
            records = records,
            favoriteArtists = favArtists,
            favoritedTracks = favTracks,
            insightsEnabled = true,
            nowMs = nowMs,
        )
        val songKey = OnDeviceAffinityEngine.trackAffinityKey("One", "Metallica")
        assertEquals(4, enabled.songBonusByKey[songKey])
        assertEquals(4, enabled.artistBonusByNormName["metallica"])
        assertEquals(3, enabled.artistBonusByNormName["dreamtheater"])
        assertTrue((enabled.albumBonusByNormKey["andjusticeforall|metallica"] ?: 0) >= 3)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun searchDispatchController_debouncesTypingCancelsStaleAndClearsBlankImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = SearchDispatchController(this, dispatcher = dispatcher, debounceMs = 120L)
        val executed = mutableListOf<String>()
        var clears = 0

        controller.submit("r", onClear = { clears++ }, onExecute = { executed.add(it) })
        advanceTimeBy(50)
        runCurrent()
        assertTrue(executed.isEmpty())

        controller.submit("ro", onClear = { clears++ }, onExecute = { executed.add(it) })
        advanceTimeBy(50)
        runCurrent()
        controller.submit("rock", onClear = { clears++ }, onExecute = { executed.add(it) })

        // Before 120ms since last keystroke, nothing executed
        advanceTimeBy(119)
        runCurrent()
        assertTrue(executed.isEmpty())

        // After 120ms, only final query executes
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("rock"), executed)

        // Blank query cancels pending debounce and clears immediately
        controller.submit("metal", onClear = { clears++ }, onExecute = { executed.add(it) })
        advanceTimeBy(60)
        controller.submit("   ", onClear = { clears++ }, onExecute = { executed.add(it) })
        assertEquals(1, clears)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(listOf("rock"), executed)

        // Immediate mode runs without waiting for debounce delay
        controller.submit("jazz", immediate = true, onClear = { clears++ }, onExecute = { executed.add(it) })
        runCurrent()
        assertEquals(listOf("rock", "jazz"), executed)
    }
}
