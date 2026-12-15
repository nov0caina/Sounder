package org.nov0caina.sounder.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackIndicatorStateTest {

    @Test
    fun shouldAnimatePlaybackIndicator_animatesOnlyWhenPlayingSelectedAndAttached() {
        assertTrue(
            CoverView.shouldAnimatePlaybackIndicator(
                isPlaying = true,
                isSelected = true,
                isAttached = true,
            )
        )
        assertFalse(
            CoverView.shouldAnimatePlaybackIndicator(
                isPlaying = true,
                isSelected = false,
                isAttached = true,
            )
        )
        assertFalse(
            CoverView.shouldAnimatePlaybackIndicator(
                isPlaying = false,
                isSelected = true,
                isAttached = true,
            )
        )
        assertFalse(
            CoverView.shouldAnimatePlaybackIndicator(
                isPlaying = true,
                isSelected = true,
                isAttached = false,
            )
        )
    }
}
