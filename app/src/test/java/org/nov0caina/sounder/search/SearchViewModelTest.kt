package org.nov0caina.sounder.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.music.MusicType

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
}
