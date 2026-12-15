/*
 * Copyright (c) 2026 Auxio Project
 * Copyright (c) 2026 Sounder Project
 * CoverCompositionFetcher.kt is part of Auxio.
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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.drawable.toDrawable
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size
import coil3.size.pxOrElse
import coil3.toBitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.random.nextInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.online.model.OnlineCover
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection

interface CoverComposition {
    val covers: CoverCollection
    val seed: Int
}

internal data class DecodedCoverBitmap(
    val bitmap: Bitmap,
    val ownsBitmap: Boolean,
)

internal object CompositionBitmapDecoder {
    suspend fun decodeUpTo(
        context: Context,
        imageLoader: ImageLoader,
        covers: List<Cover>,
        targetCellPx: Int,
        maxCount: Int = 4,
    ): List<DecodedCoverBitmap> {
        if (covers.isEmpty() || maxCount <= 0) return emptyList()
        val safeTargetPx = targetCellPx.coerceAtLeast(1)
        val result = ArrayList<DecodedCoverBitmap>(min(maxCount, covers.size))
        var offset = 0
        while (offset < covers.size && result.size < maxCount) {
            val remaining = maxCount - result.size
            val end = min(covers.size, offset + remaining)
            val batch = covers.subList(offset, end)
            offset = end

            val decodedBatch = coroutineScope {
                batch
                    .map { cover ->
                        async(Dispatchers.IO) {
                            decodeSingle(context, imageLoader, cover, safeTargetPx)
                        }
                    }
                    .awaitAll()
            }
            for (item in decodedBatch) {
                if (item != null) {
                    if (result.size < maxCount) {
                        result.add(item)
                    } else if (item.ownsBitmap) {
                        item.bitmap.recycle()
                    }
                }
            }
        }
        return result
    }

    private suspend fun decodeSingle(
        context: Context,
        imageLoader: ImageLoader,
        cover: Cover,
        targetPx: Int,
    ): DecodedCoverBitmap? {
        if (cover is OnlineCover) {
            val request =
                ImageRequest.Builder(context)
                    .data(cover)
                    .size(targetPx, targetPx)
                    .allowHardware(false)
                    .build()
            val image = runCatching { imageLoader.execute(request).image }.getOrNull() ?: return null
            return DecodedCoverBitmap(image.toBitmap(), ownsBitmap = false)
        }

        val stream = cover.open() ?: return null
        val bytes = stream.use { it.readBytes() }
        if (bytes.isEmpty()) return null
        val bitmap = decodeDownsampledByteArray(bytes, targetPx) ?: return null
        return DecodedCoverBitmap(bitmap, ownsBitmap = true)
    }

    private fun decodeDownsampledByteArray(bytes: ByteArray, targetPx: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val outW = boundsOpts.outWidth
        val outH = boundsOpts.outHeight
        if (outW <= 0 || outH <= 0) return null

        var sampleSize = 1
        while (outW / (sampleSize * 2) >= targetPx && outH / (sampleSize * 2) >= targetPx) {
            sampleSize *= 2
        }

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        return downscaleIfNeeded(decoded, targetPx)
    }

    internal fun downscaleIfNeeded(bitmap: Bitmap, targetPx: Int): Bitmap {
        val maxEdge = max(bitmap.width, bitmap.height)
        val ceiling = (targetPx * 2).coerceAtLeast(targetPx)
        if (maxEdge <= ceiling) {
            return bitmap
        }
        val scale = targetPx.toFloat() / maxEdge.toFloat()
        val dstW = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val dstH = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, dstW, dstH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }
}

abstract class CoverCompositionFetcher(
    private val context: Context,
    private val imageLoader: ImageLoader,
    private val data: CoverComposition,
    private val size: Size,
) : Fetcher {
    final override suspend fun fetch(): FetchResult? {
        val squareSize =
            min(size.width.pxOrElse { 512 }, size.height.pxOrElse { 512 }).coerceAtLeast(1)
        val cellTargetPx = (squareSize * ComposeCoverDefaults.COVER_SIZE_PERCENT).toInt().coerceAtLeast(1)
        val decoded =
            CompositionBitmapDecoder.decodeUpTo(
                context = context,
                imageLoader = imageLoader,
                covers = data.covers.covers,
                targetCellPx = cellTargetPx,
                maxCount = 4,
            )
        if (decoded.isEmpty()) return null

        if (decoded.size < 4) {
            val firstEntry = decoded.first()
            for (i in 1 until decoded.size) {
                if (decoded[i].ownsBitmap) {
                    decoded[i].bitmap.recycle()
                }
            }
            val bounded =
                if (firstEntry.ownsBitmap) {
                    CompositionBitmapDecoder.downscaleIfNeeded(firstEntry.bitmap, squareSize)
                } else {
                    firstEntry.bitmap
                }
            return ImageFetchResult(
                image = bounded.toDrawable(context.resources).asImage(),
                isSampled = true,
                dataSource = DataSource.DISK,
            )
        }

        val bitmaps = decoded.map { it.bitmap }
        val composed =
            try {
                withContext(Dispatchers.Default) {
                    val random = Random(data.seed)
                    for (i in 0..10) {
                        random.nextLong()
                    }
                    for (i in 0..random.nextInt(1..30)) {
                        random.nextLong()
                    }
                    compose(bitmaps, squareSize, random)
                }
            } finally {
                for (entry in decoded) {
                    if (entry.ownsBitmap && !entry.bitmap.isRecycled) {
                        entry.bitmap.recycle()
                    }
                }
            }
        return ImageFetchResult(
            image = composed.toDrawable(context.resources).asImage(),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    /**
     * Compose the given input cover data into a single FetchResult containing a composed cover
     * bitmap.
     *
     * @param bitmaps The bitmaps to use.
     * @param size The size of the square bitmap you should create.
     */
    protected abstract fun compose(bitmaps: List<Bitmap>, size: Int, random: Random): Bitmap

    protected fun drawBitmapPath(
        canvas: Canvas,
        bitmap: Bitmap,
        dest: RectF,
        maskPath: Path,
        paint: Paint,
        matrix: Matrix,
    ) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        val dw = dest.width()
        val dh = dest.height()
        if (bw <= 0f || bh <= 0f || dw <= 0f || dh <= 0f) return

        val scale = max(dw / bw, dh / bh)
        val dx = dest.left + (dw - bw * scale) / 2f
        val dy = dest.top + (dh - bh * scale) / 2f
        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)

        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        canvas.drawPath(maskPath, paint)
        paint.shader = null
    }

    protected fun seededZOrder(n: Int, random: Random): List<Int> =
        (0 until n).toList().shuffled(random)
}
