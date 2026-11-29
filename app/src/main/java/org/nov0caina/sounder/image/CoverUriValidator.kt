package org.nov0caina.sounder.image

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.URI
import java.net.URLDecoder
import org.nov0caina.sounder.BuildConfig

/**
 * Validates whether a track's local cover reference (`file://`, `localCoverPath`, or
 * [CoverProvider] `content://` URI) still points to an existing readable image.
 */
object CoverUriValidator {

    internal const val DEFAULT_COVER_PROVIDER_PREFIX =
        "content://${BuildConfig.APPLICATION_ID}.image.CoverProvider/covers/"
    private const val STORED_COVER_PREFIX = "mcs:"
    private const val FOLDER_COVER_PREFIX = "mcf:"

    fun isLocalCoverPathAvailable(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val file = File(path.trim())
        return file.exists() && file.isFile && file.length() > 0L
    }

    fun isRemoteUrl(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        val trimmed = uriString.trim()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    fun isArtworkUriAvailable(context: Context, uriString: String?): Boolean {
        val coversDir = File(context.filesDir, "covers")
        return isArtworkUriAvailable(
            uriString = uriString,
            coverProviderPrefix = DEFAULT_COVER_PROVIDER_PREFIX,
            coversDir = coversDir,
            isContentUriReadable = { contentUri ->
                try {
                    context.contentResolver.openFileDescriptor(Uri.parse(contentUri), "r")?.use {
                        true
                    } ?: false
                } catch (_: Exception) {
                    false
                }
            },
        )
    }

    internal fun isArtworkUriAvailable(
        uriString: String?,
        coverProviderPrefix: String = DEFAULT_COVER_PROVIDER_PREFIX,
        coversDir: File,
        isContentUriReadable: (String) -> Boolean,
    ): Boolean {
        if (uriString.isNullOrBlank()) return false
        val trimmed = uriString.trim()

        if (isRemoteUrl(trimmed)) {
            return true
        }

        if (trimmed.startsWith("file:", ignoreCase = true)) {
            val filePath = parseFileUriPath(trimmed) ?: return false
            return isLocalCoverPathAvailable(filePath)
        }

        if (trimmed.startsWith(coverProviderPrefix, ignoreCase = true)) {
            val rawSegment = trimmed.substring(coverProviderPrefix.length)
                .substringBefore('?')
                .substringBefore('#')
            if (rawSegment.isBlank()) return false

            val coverId = decodeSegment(rawSegment) ?: return false
            return when {
                coverId.startsWith(STORED_COVER_PREFIX) -> {
                    val fileName = coverId.removePrefix(STORED_COVER_PREFIX)
                    if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
                        false
                    } else {
                        val file = File(coversDir, fileName)
                        file.exists() && file.isFile && file.length() > 0L
                    }
                }
                coverId.startsWith(FOLDER_COVER_PREFIX) -> {
                    val innerUri = coverId.removePrefix(FOLDER_COVER_PREFIX)
                    innerUri.isNotBlank() && isContentUriReadable(innerUri)
                }
                else -> false
            }
        }

        if (trimmed.startsWith("content://", ignoreCase = true)) {
            return isContentUriReadable(trimmed)
        }

        return false
    }

    private fun parseFileUriPath(fileUri: String): String? {
        return try {
            URI(fileUri).path?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            val withoutScheme = fileUri.removePrefix("file://").removePrefix("file:")
            decodeSegment(withoutScheme)?.takeIf { it.isNotBlank() } ?: withoutScheme.takeIf { it.isNotBlank() }
        }
    }

    private fun decodeSegment(segment: String): String? {
        return try {
            URLDecoder.decode(segment, Charsets.UTF_8.name())
        } catch (_: Exception) {
            null
        }
    }
}
