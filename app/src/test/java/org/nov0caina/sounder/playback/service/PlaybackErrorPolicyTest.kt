package org.nov0caina.sounder.playback.service

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DataSpec
import android.net.TestUri
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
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

    @Test
    fun shouldRetryCurrentOnlineTrack_retriesTransientAndHttpErrorsWithinBudget() {
        val timeout = SocketTimeoutException("read timed out")
        assertTrue(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = timeout,
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )
        )
        assertTrue(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 1,
                error = timeout,
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )
        )
        assertFalse(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = PlaybackErrorPolicy.MAX_ONLINE_STREAM_RETRIES,
                error = timeout,
                errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )
        )

        val httpError = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(TestUri.parse("https://rr.googlevideo.com/videoplayback")),
            ByteArray(0),
        )
        assertTrue(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = httpError,
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            )
        )

        assertTrue(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = RuntimeException("malformed"),
                errorCode = PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            )
        )
    }

    @Test
    fun shouldRetryCurrentOnlineTrack_rejectsOfflineLocalMissingAndDecoderErrors() {
        val ioCause = IOException("reset")
        assertFalse(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = false,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = ioCause,
            )
        )
        assertFalse(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = false,
                retryAttemptSoFar = 0,
                error = ioCause,
            )
        )
        assertFalse(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = FileNotFoundException("gone"),
            )
        )
        assertFalse(
            PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                isOnlineStreamTrack = true,
                isNetworkConnected = true,
                retryAttemptSoFar = 0,
                error = RuntimeException("decoder"),
                errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            )
        )
    }

    @Test
    fun extractUpstreamHttpFailure_extractsResolvedUrlAndResponseCodeFromCauseChain() {
        val resolvedUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=VISIONOS&itag=140"
        val http403 = HttpDataSource.InvalidResponseCodeException(
            403,
            "Forbidden",
            null,
            emptyMap(),
            DataSpec(TestUri.parse(resolvedUrl)),
            ByteArray(0),
        )
        val wrapped = RuntimeException("source error", http403)

        val extracted = PlaybackErrorPolicy.extractUpstreamHttpFailure(wrapped)
        assertEquals(resolvedUrl, extracted.url)
        assertEquals(403, extracted.responseCode)

        val nonHttp = PlaybackErrorPolicy.extractUpstreamHttpFailure(IOException("plain io"))
        assertEquals(null, nonHttp.url)
        assertEquals(null, nonHttp.responseCode)
    }

    @Test
    fun resolveFailedStreamUrl_prefersResolvedUpstreamOrLastResolvedOverUnresolvedMediaItemUri() {
        val unresolvedWatch = "https://music.youtube.com/watch?v=1sFMPJHjWmI"
        val unresolvedScheme = "sounder://stream/1sFMPJHjWmI"
        val upstreamVisionOs = "https://rr1---sn.googlevideo.com/videoplayback?c=VISIONOS&itag=140"
        val lastResolvedProducer = "https://rr2---sn.googlevideo.com/videoplayback?c=IOS_PRODUCER&itag=140"

        assertEquals(
            upstreamVisionOs,
            PlaybackErrorPolicy.resolveFailedStreamUrl(
                upstreamUrl = upstreamVisionOs,
                lastResolvedUrl = lastResolvedProducer,
                mediaItemUrl = unresolvedWatch,
            ),
        )
        assertEquals(
            lastResolvedProducer,
            PlaybackErrorPolicy.resolveFailedStreamUrl(
                upstreamUrl = null,
                lastResolvedUrl = lastResolvedProducer,
                mediaItemUrl = unresolvedScheme,
            ),
        )
        assertEquals(
            lastResolvedProducer,
            PlaybackErrorPolicy.resolveFailedStreamUrl(
                upstreamUrl = unresolvedWatch,
                lastResolvedUrl = lastResolvedProducer,
                mediaItemUrl = unresolvedWatch,
            ),
        )
        assertEquals(
            unresolvedScheme,
            PlaybackErrorPolicy.resolveFailedStreamUrl(
                upstreamUrl = null,
                lastResolvedUrl = null,
                mediaItemUrl = unresolvedScheme,
            ),
        )
    }
}
