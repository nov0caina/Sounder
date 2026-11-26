package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFeedUiStateTest {

    @Test
    fun homeFeedUiStateHolder_retainsGridTogglesAndScrollAcrossViewRecreation() {
        val holder = HomeFeedUiStateHolder()
        assertEquals(HomeFeedUiState(), holder.uiState.value)

        holder.toggleFavoriteArtistsGridMode()
        holder.toggleFavoriteArtistsGridExpanded()
        holder.saveScrollY(940)

        assertTrue(holder.uiState.value.isFavoriteArtistsGridMode)
        assertTrue(holder.uiState.value.isFavoriteArtistsGridExpanded)
        assertEquals(940, holder.uiState.value.savedScrollY)

        // Switching back to carousel resets grid expansion while preserving scrollY
        holder.toggleFavoriteArtistsGridMode()
        assertFalse(holder.uiState.value.isFavoriteArtistsGridMode)
        assertFalse(holder.uiState.value.isFavoriteArtistsGridExpanded)
        assertEquals(940, holder.uiState.value.savedScrollY)

        holder.saveScrollY(-50)
        assertEquals(0, holder.uiState.value.savedScrollY)
    }
}
