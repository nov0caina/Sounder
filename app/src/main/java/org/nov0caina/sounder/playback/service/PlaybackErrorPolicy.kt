package org.nov0caina.sounder.playback.service

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import java.io.FileNotFoundException
import java.io.IOException

enum class PlaybackErrorAction {
    SKIP_NEXT,
    HALT,
}

data class UpstreamHttpFailure(
    val url: String? = null,
    val responseCode: Int? = null,
)

/**
 * Pure decision policy for bounding consecutive playback error recovery in ExoPlaybackStateHolder.
 */
object PlaybackErrorPolicy {
    private const val MAX_CAUSE_DEPTH = 16
    const val MAX_ONLINE_STREAM_RETRIES = 2

    @OptIn(UnstableApi::class)
    fun shouldRetryCurrentOnlineTrack(
        isOnlineStreamTrack: Boolean,
        isNetworkConnected: Boolean,
        retryAttemptSoFar: Int,
        error: Throwable?,
        errorCode: Int? = null,
    ): Boolean {
        if (!isOnlineStreamTrack || !isNetworkConnected) return false
        if (retryAttemptSoFar >= MAX_ONLINE_STREAM_RETRIES) return false
        if (isMissingLocalFileError(error, errorCode)) return false

        val resolvedCode = errorCode ?: (error as? PlaybackException)?.errorCode
        when (resolvedCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> return true

            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> return false
        }

        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            when (current) {
                is FileNotFoundException -> return false
                is HttpDataSource.HttpDataSourceException -> return true
                is IOException -> return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    @OptIn(UnstableApi::class)
    fun extractUpstreamHttpFailure(error: Throwable?): UpstreamHttpFailure {
        var current: Throwable? = error
        var depth = 0
        var bestUrl: String? = null
        var bestCode: Int? = null
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            when (current) {
                is HttpDataSource.InvalidResponseCodeException -> {
                    if (bestCode == null) {
                        bestCode = current.responseCode
                    }
                    val candidate = current.dataSpec.uri.toString().takeIf { it.isNotBlank() }
                    if (bestUrl == null && candidate != null) {
                        bestUrl = candidate
                    }
                }
                is HttpDataSource.HttpDataSourceException -> {
                    val candidate = current.dataSpec.uri.toString().takeIf { it.isNotBlank() }
                    if (bestUrl == null && candidate != null) {
                        bestUrl = candidate
                    }
                }
            }
            current = current.cause
            depth++
        }
        return UpstreamHttpFailure(url = bestUrl, responseCode = bestCode)
    }

    fun resolveFailedStreamUrl(
        upstreamUrl: String?,
        lastResolvedUrl: String?,
        mediaItemUrl: String?,
    ): String? {
        fun hasStreamClientHint(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            return url.contains("googlevideo.com", ignoreCase = true) ||
                url.contains("?c=", ignoreCase = true) ||
                url.contains("&c=", ignoreCase = true)
        }
        return when {
            hasStreamClientHint(upstreamUrl) -> upstreamUrl
            hasStreamClientHint(lastResolvedUrl) -> lastResolvedUrl
            hasStreamClientHint(mediaItemUrl) -> mediaItemUrl
            !upstreamUrl.isNullOrBlank() -> upstreamUrl
            !lastResolvedUrl.isNullOrBlank() -> lastResolvedUrl
            else -> mediaItemUrl?.takeIf { it.isNotBlank() }
        }
    }

    fun evaluate(
        consecutiveErrors: Int,
        queueSize: Int,
        hasNextMediaItem: Boolean,
        repeatModeAll: Boolean,
    ): PlaybackErrorAction {
        if (queueSize <= 0 || consecutiveErrors >= queueSize) {
            return PlaybackErrorAction.HALT
        }
        if (!repeatModeAll && !hasNextMediaItem) {
            return PlaybackErrorAction.HALT
        }
        return PlaybackErrorAction.SKIP_NEXT
    }

    @OptIn(UnstableApi::class)
    fun isMissingLocalFileError(error: Throwable?, errorCode: Int? = null): Boolean {
        val resolvedCode = errorCode ?: (error as? PlaybackException)?.errorCode
        if (resolvedCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) {
            return true
        }
        if (error == null) return false
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            when (current) {
                is FileNotFoundException -> return true
                is FileDataSource.FileDataSourceException -> {
                    val msg = current.message.orEmpty()
                    if (
                        current.cause is FileNotFoundException ||
                            msg.contains("ENOENT", ignoreCase = true) ||
                            msg.contains("No such file", ignoreCase = true) ||
                            msg.contains("FileNotFound", ignoreCase = true)
                    ) {
                        return true
                    }
                }
                is ContentDataSource.ContentDataSourceException -> {
                    val msg = current.message.orEmpty()
                    if (
                        current.cause is FileNotFoundException ||
                            msg.contains("ENOENT", ignoreCase = true) ||
                            msg.contains("No such file", ignoreCase = true) ||
                            msg.contains("FileNotFound", ignoreCase = true)
                    ) {
                        return true
                    }
                }
                is IOException -> {
                    val msg = current.message.orEmpty()
                    if (
                        msg.contains("ENOENT", ignoreCase = true) ||
                            msg.contains("No such file", ignoreCase = true)
                    ) {
                        return true
                    }
                }
            }
            current = current.cause
            depth++
        }
        return false
    }
}
