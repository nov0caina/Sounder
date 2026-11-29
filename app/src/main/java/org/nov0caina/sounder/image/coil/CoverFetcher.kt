/*
 * Copyright (c) 2024 Auxio Project
 * CoverFetcher.kt is part of Auxio.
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
import javax.inject.Inject
import okio.FileSystem
import okio.buffer
import okio.source
import org.nov0caina.sounder.online.model.OnlineCover
import org.oxycblt.musikr.covers.Cover

class CoverFetcher private constructor(
    private val context: Context,
    private val cover: Cover,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val stream = cover.open() ?: openContentOnlineCoverFallback() ?: return null
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), FileSystem.SYSTEM, null),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }

    private fun openContentOnlineCoverFallback(): java.io.InputStream? {
        val onlineCover = cover as? OnlineCover ?: return null
        val url = onlineCover.artworkUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (!url.startsWith("content://", ignoreCase = true)) return null
        return try {
            context.contentResolver.openInputStream(Uri.parse(url))
        } catch (_: Exception) {
            null
        }
    }

    class Factory @Inject constructor(@ApplicationContext private val context: Context) :
        Fetcher.Factory<Cover> {
        override fun create(data: Cover, options: Options, imageLoader: ImageLoader) =
            CoverFetcher(context, data)
    }

    class Keyer @Inject constructor() : CoilKeyer<Cover> {
        override fun key(data: Cover, options: Options) = "${data.id}&${options.size}"
    }
}
