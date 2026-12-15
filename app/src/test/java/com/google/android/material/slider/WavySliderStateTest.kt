package com.google.android.material.slider

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WavySliderStateTest {

    @Test
    fun shouldSchedulePhaseTicker_haltsWhenPausedOrHiddenOrDetached() {
        // Active visible playback ticks
        assertTrue(
            WavySlider.shouldSchedulePhaseTicker(
                shouldTickPhase = true,
                hasActiveTransition = false,
                isVisibleAndAttached = true,
            )
        )

        // Transition animation while visible ticks until completion
        assertTrue(
            WavySlider.shouldSchedulePhaseTicker(
                shouldTickPhase = false,
                hasActiveTransition = true,
                isVisibleAndAttached = true,
            )
        )

        // Paused with transition completed must NOT tick
        assertFalse(
            WavySlider.shouldSchedulePhaseTicker(
                shouldTickPhase = false,
                hasActiveTransition = false,
                isVisibleAndAttached = true,
            )
        )

        // Detached or hidden/backgrounded must NOT tick even if waveEnabled/transitioning
        assertFalse(
            WavySlider.shouldSchedulePhaseTicker(
                shouldTickPhase = true,
                hasActiveTransition = true,
                isVisibleAndAttached = false,
            )
        )
    }
}
