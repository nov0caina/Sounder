package org.nov0caina.sounder.list.recycler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastScrollStatePolicyTest {

    @Test
    fun computeFastScrollPossible_recoversAfterInitiallyEmptyListLoadsData() {
        // Initially empty on cold start
        assertFalse(
            FastScrollRecyclerView.computeFastScrollPossible(
                scrollRange = 0,
                viewHeight = 1920,
                isEmpty = true,
            )
        )
        // Too short to overflow viewport
        assertFalse(
            FastScrollRecyclerView.computeFastScrollPossible(
                scrollRange = 800,
                viewHeight = 1920,
                isEmpty = false,
            )
        )
        // Once library items load and overflow viewport, fast scrolling re-enables
        assertTrue(
            FastScrollRecyclerView.computeFastScrollPossible(
                scrollRange = 4200,
                viewHeight = 1920,
                isEmpty = false,
            )
        )
    }

    @Test
    fun shouldUpdatePopupInPreDraw_skipsWhenHidden() {
        assertFalse(
            FastScrollRecyclerView.shouldUpdatePopupInPreDraw(
                showingPopup = false,
                popupAlpha = 0f,
            )
        )
        assertTrue(
            FastScrollRecyclerView.shouldUpdatePopupInPreDraw(
                showingPopup = true,
                popupAlpha = 0f,
            )
        )
        assertTrue(
            FastScrollRecyclerView.shouldUpdatePopupInPreDraw(
                showingPopup = false,
                popupAlpha = 0.4f,
            )
        )
    }
}
