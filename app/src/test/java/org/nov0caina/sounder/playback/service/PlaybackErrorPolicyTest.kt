package org.nov0caina.sounder.playback.service

import androidx.media3.common.PlaybackException
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackErrorPolicyTest {

    @Test
    fun evaluate_emptyQueue_haltsImmediately() {
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 0,
                hasNextMediaItem = false,
                repeatModeAll = false,
            ),
        )
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 0,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
    }

    @Test
    fun evaluate_singleTrackQueue_haltsRegardlessOfRepeatMode() {
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 1,
                hasNextMediaItem = false,
                repeatModeAll = false,
            ),
        )
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 1,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
    }

    @Test
    fun evaluate_multiTrackQueue_repeatOff_skipsUntilLastAndDoesNotWrap() {
        assertEquals(
            PlaybackErrorAction.SKIP_NEXT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = false,
            ),
        )
        assertEquals(
            PlaybackErrorAction.SKIP_NEXT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 2,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = false,
            ),
        )
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 3,
                queueSize = 3,
                hasNextMediaItem = false,
                repeatModeAll = false,
            ),
        )
        // First error occurring directly on the final track must halt instead of wrapping to index 0
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 3,
                hasNextMediaItem = false,
                repeatModeAll = false,
            ),
        )
    }

    @Test
    fun evaluate_multiTrackQueue_repeatAll_haltsOnceAllTracksFail() {
        assertEquals(
            PlaybackErrorAction.SKIP_NEXT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
        assertEquals(
            PlaybackErrorAction.SKIP_NEXT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 2,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 3,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
    }

    @Test
    fun evaluate_afterReset_recoversAndAllowsSkippingAgain() {
        assertEquals(
            PlaybackErrorAction.HALT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 3,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = true,
            ),
        )
        assertEquals(
            PlaybackErrorAction.SKIP_NEXT,
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = 1,
                queueSize = 3,
                hasNextMediaItem = true,
                repeatModeAll = false,
            ),
        )
    }

    @Test
    fun isMissingLocalFileError_detectsLocalFileMissingCauses() {
        assertTrue(PlaybackErrorPolicy.isMissingLocalFileError(FileNotFoundException("missing")))
        assertTrue(
            PlaybackErrorPolicy.isMissingLocalFileError(
                RuntimeException("wrapper", FileNotFoundException("gone"))
            )
        )
        assertTrue(
            PlaybackErrorPolicy.isMissingLocalFileError(
                RuntimeException("missing file"),
                errorCode = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            )
        )
        assertTrue(
            PlaybackErrorPolicy.isMissingLocalFileError(
                IOException("open failed: ENOENT (No such file or directory)")
            )
        )
        assertFalse(
            PlaybackErrorPolicy.isMissingLocalFileError(
                RuntimeException("unexpected codec failure")
            )
        )
        assertFalse(PlaybackErrorPolicy.isMissingLocalFileError(null))
    }
}
