/*
 * Copyright (c) 2026 Sounder Project
 * ThumbnailResizeInterceptor.kt is part of Sounder.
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

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.size.Dimension
import coil3.size.Size
import kotlin.math.max

/**
 * Quantizes YouTube Music / Googleusercontent CDN image dimension suffixes (`=w...-h...` and `=s...`)
 * into deterministic pixel buckets so lists, cards, detail headers, and glow views maximize Coil
 * memory and disk cache hits while avoiding oversized bitmap downloads.
 */
internal object ThumbnailUrlQuantizer {
    const val BUCKET_SMALL_PX = 180
    const val BUCKET_MEDIUM_PX = 360
    const val BUCKET_LARGE_PX = 544

    private val GOOGLE_W_H_REGEX = Regex("""=w\d+-h\d+([^&#?\s]*)""")
    private val GOOGLE_S_REGEX = Regex("""=s\d+([^&#?\s]*)""")

    fun isGoogleImageUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("googleusercontent.com") || lower.contains("ggpht.com")
    }

    fun quantizePx(targetMaxPx: Int): Int =
        when {
            targetMaxPx <= BUCKET_SMALL_PX -> BUCKET_SMALL_PX
            targetMaxPx <= BUCKET_MEDIUM_PX -> BUCKET_MEDIUM_PX
            else -> BUCKET_LARGE_PX
        }

    fun targetBucketOrNull(size: Size): Int? {
        if (size == Size.ORIGINAL) return null
        val w = (size.width as? Dimension.Pixels)?.px ?: 0
        val h = (size.height as? Dimension.Pixels)?.px ?: 0
        val maxPx = max(w, h)
        if (maxPx <= 0) return null
        return quantizePx(maxPx)
    }

    fun rewriteForBucket(url: String, bucketPx: Int): String {
        if (url.isBlank() || !isGoogleImageUrl(url)) return url
        GOOGLE_W_H_REGEX.find(url)?.let { match ->
            val suffix = match.groupValues[1]
            return url.replaceRange(match.range, "=w$bucketPx-h$bucketPx$suffix")
        }
        GOOGLE_S_REGEX.find(url)?.let { match ->
            val suffix = match.groupValues[1]
            return url.replaceRange(match.range, "=s$bucketPx$suffix")
        }
        return url
    }

    fun rewriteIfGoogleUrl(url: String, size: Size): String {
        val bucket = targetBucketOrNull(size) ?: return url
        return rewriteForBucket(url, bucket)
    }
}

class ThumbnailResizeInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val rawData = chain.request.data
        if (rawData is String) {
            val rewritten = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(rawData, chain.size)
            if (rewritten != rawData) {
                val updatedRequest =
                    chain.request.newBuilder().data(rewritten).build()
                return chain.withRequest(updatedRequest).proceed()
            }
        }
        return chain.proceed()
    }
}
