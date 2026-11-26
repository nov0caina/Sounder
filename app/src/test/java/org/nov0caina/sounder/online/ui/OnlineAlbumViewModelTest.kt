package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
