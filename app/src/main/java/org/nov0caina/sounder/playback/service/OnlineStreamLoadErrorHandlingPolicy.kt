package org.nov0caina.sounder.playback.service

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.Loader
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Tailored [LoadErrorHandlingPolicy] for online streaming sources.
 *
 * Instead of stalling ~15-30s retrying dead edge URLs, timeouts, or 403/404/410 responses inside
 * ExoPlayer's loader, fails fast back to [ExoPlaybackStateHolder] so it can evict stale URLs,
 * rotate InnerTube clients, and re-prepare the active track immediately without skipping it.
 */
@OptIn(UnstableApi::class)
class OnlineStreamLoadErrorHandlingPolicy :
    DefaultLoadErrorHandlingPolicy(MINIMUM_LOADABLE_RETRY_COUNT) {

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        return retryDelayMsFor(loadErrorInfo.exception, loadErrorInfo.errorCount)
    }

    companion object {
        const val MINIMUM_LOADABLE_RETRY_COUNT = 2
        internal const val TRANSIENT_RETRY_DELAY_MS = 500L
        private const val MAX_CAUSE_DEPTH = 16

        internal fun retryDelayMsFor(exception: IOException, errorCount: Int): Long {
            var current: Throwable? = exception
            var depth = 0
            while (current != null && depth < MAX_CAUSE_DEPTH) {
                when (current) {
                    is HttpDataSource.InvalidResponseCodeException -> {
                        return when (current.responseCode) {
                            403, 404, 410 -> C.TIME_UNSET
                            429, 500, 502, 503, 504 ->
                                if (errorCount <= 1) TRANSIENT_RETRY_DELAY_MS else C.TIME_UNSET
                            else -> C.TIME_UNSET
                        }
                    }
                    is SocketTimeoutException,
                    is ConnectException,
                    is UnknownHostException,
                    is FileNotFoundException,
                    is ParserException,
                    is Loader.UnexpectedLoaderException -> return C.TIME_UNSET
                }
                current = current.cause
                depth++
            }
            return if (errorCount <= 1) TRANSIENT_RETRY_DELAY_MS else C.TIME_UNSET
        }
    }
}
