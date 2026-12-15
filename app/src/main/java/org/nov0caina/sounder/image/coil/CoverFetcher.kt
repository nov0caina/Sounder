/*
 * Copyright (c) 2024 Auxio Project
 * Copyright (c) 2026 Sounder Project
 * CoverFetcher.kt is part of Sounder.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.nov0caina.sounder.image.coil

import android.content.Context
import android.net.Uri
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer as CoilKeyer
import coil3.request.Options
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import okio.source
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.model.OnlineCover
import org.oxycblt.musikr.covers.Cover

class CoverFetcher private constructor(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val imageLoader: ImageLoader,
    private val options: Options,
    private val cover: Cover,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        if (cover is OnlineCover) {
            return fetchOnlineCover(cover)
        }
        val stream = cover.open() ?: return null
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), FileSystem.SYSTEM, null),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    private suspend fun fetchOnlineCover(onlineCover: OnlineCover): FetchResult? {
        val explicitFile = onlineCover.localCoverPath
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() > 0L }
        if (explicitFile != null) {
            return SourceFetchResult(
                source = ImageSource(explicitFile.toOkioPath(), FileSystem.SYSTEM),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }

        val cachedFile = onlineCover.trackId?.let { StreamingCacheManager.findCachedCoverFile(it) }
        if (cachedFile != null && cachedFile.exists() && cachedFile.length() > 0L) {
            return SourceFetchResult(
                source = ImageSource(cachedFile.toOkioPath(), FileSystem.SYSTEM),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }

        val rawUrl = onlineCover.artworkUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (rawUrl.startsWith("content://", ignoreCase = true)) {
            val stream = try {
                context.contentResolver.openInputStream(Uri.parse(rawUrl))
            } catch (_: Exception) {
                null
            } ?: return null
            return SourceFetchResult(
                source = ImageSource(stream.source().buffer(), FileSystem.SYSTEM, null),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }

        val effectiveUrl = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(rawUrl, options.size)
        val diskCache = imageLoader.diskCache
        diskCache?.openSnapshot(effectiveUrl)?.let { snapshot ->
            return SourceFetchResult(
                source = ImageSource(
                    file = snapshot.data,
                    fileSystem = FileSystem.SYSTEM,
                    diskCacheKey = effectiveUrl,
                    closeable = snapshot,
                ),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }

        val request = Request.Builder().url(effectiveUrl).build()
        httpClient.newCall(request).awaitResponse().use { response ->
            if (!response.isSuccessful) {
                return null
            }
            val body = response.body ?: return null
            val mimeType = response.header("Content-Type")?.substringBefore(';')?.trim()
            val editor = diskCache?.openEditor(effectiveUrl)
            if (editor != null) {
                var committed = false
                try {
                    FileSystem.SYSTEM.sink(editor.data).buffer().use { sink ->
                        sink.writeAll(body.source())
                    }
                    val snapshot = editor.commitAndOpenSnapshot()
                    committed = true
                    if (snapshot != null) {
                        return SourceFetchResult(
                            source = ImageSource(
                                file = snapshot.data,
                                fileSystem = FileSystem.SYSTEM,
                                diskCacheKey = effectiveUrl,
                                closeable = snapshot,
                            ),
                            mimeType = mimeType,
                            dataSource = DataSource.NETWORK,
                        )
                    }
                } finally {
                    if (!committed) {
                        runCatching { editor.abort() }
                    }
                }
            }

            val buffer = Buffer().apply {
                body.source().use { src -> writeAll(src) }
            }
            return SourceFetchResult(
                source = ImageSource(buffer, FileSystem.SYSTEM, null),
                mimeType = mimeType,
                dataSource = DataSource.NETWORK,
            )
        }
    }

    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!continuation.isCancelled) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isCancelled) {
                            response.close()
                        } else {
                            continuation.resume(response)
                        }
                    }
                }
            )
        }

    class Factory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val sharedOkHttpClient: OkHttpClient,
    ) : Fetcher.Factory<Cover> {
        override fun create(data: Cover, options: Options, imageLoader: ImageLoader) =
            CoverFetcher(context, sharedOkHttpClient, imageLoader, options, data)
    }

    class Keyer @Inject constructor() : CoilKeyer<Cover> {
        override fun key(data: Cover, options: Options): String {
            if (data is OnlineCover && data.localCoverPath.isNullOrBlank()) {
                val bucket = ThumbnailUrlQuantizer.targetBucketOrNull(options.size)
                if (bucket != null) {
                    return "${data.id}&b=$bucket"
                }
            }
            return "${data.id}&${options.size}"
        }
    }
}
