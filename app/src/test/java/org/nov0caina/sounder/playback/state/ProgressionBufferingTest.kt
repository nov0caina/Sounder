package org.nov0caina.sounder.playback.state

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.playback.service.ExoPlaybackStateHolder

class ProgressionBufferingTest {

    @Test
    fun computeIsBuffering_returnsTrueOnlyForPlayWhenReadyBufferingState() {
        assertTrue(
            ExoPlaybackStateHolder.computeIsBuffering(
                playWhenReady = true,
                playbackState = Player.STATE_BUFFERING,
            )
        )
        assertFalse(
            ExoPlaybackStateHolder.computeIsBuffering(
                playWhenReady = false,
                playbackState = Player.STATE_BUFFERING,
            )
        )
        // Transient audio focus pause keeps STATE_READY while isPlaying is false
        assertFalse(
            ExoPlaybackStateHolder.computeIsBuffering(
                playWhenReady = true,
                playbackState = Player.STATE_READY,
            )
        )
        assertFalse(
            ExoPlaybackStateHolder.computeIsBuffering(
                playWhenReady = true,
                playbackState = Player.STATE_IDLE,
            )
        )
        assertFalse(
            ExoPlaybackStateHolder.computeIsBuffering(
                playWhenReady = true,
                playbackState = Player.STATE_ENDED,
            )
        )
    }

    @Test
    fun progression_from_clampsBufferingAndIncludesItInEquality() {
        val buffering = Progression.from(
            isPlaying = true,
            isAdvancing = false,
            positionMs = 1_200L,
            isBuffering = true,
        )
        assertTrue(buffering.isPlaying)
        assertTrue(buffering.isBuffering)

        // When audio starts advancing, buffering must be cleared
        val readyPlaying = Progression.from(
            isPlaying = true,
            isAdvancing = true,
            positionMs = 1_200L,
            isBuffering = true,
        )
        assertFalse(readyPlaying.isBuffering)

        // When paused, buffering must be cleared
        val paused = Progression.from(
            isPlaying = false,
            isAdvancing = false,
            positionMs = 1_200L,
            isBuffering = true,
        )
        assertFalse(paused.isBuffering)

        // Transient audio focus pause (playWhenReady=true, isAdvancing=false, isBuffering=false)
        val focusPaused = Progression.from(
            isPlaying = true,
            isAdvancing = false,
            positionMs = 1_200L,
            isBuffering = false,
        )
        assertFalse(focusPaused.isBuffering)
        assertNotEquals(buffering, focusPaused)
        assertEquals(Progression.nil().isBuffering, false)
    }
}
