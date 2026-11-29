package org.nov0caina.sounder.playback.service

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.FileDataSource
import java.io.FileNotFoundException
import java.io.IOException

enum class PlaybackErrorAction {
    SKIP_NEXT,
    HALT,
}

/**
 * Pure decision policy for bounding consecutive playback error recovery in ExoPlaybackStateHolder.
 */
object PlaybackErrorPolicy {
    private const val MAX_CAUSE_DEPTH = 16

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
