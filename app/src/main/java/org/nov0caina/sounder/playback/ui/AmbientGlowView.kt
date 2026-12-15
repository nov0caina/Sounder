/*
 * Copyright (c) 2026 Auxio Project
 * AmbientGlowView.kt is part of Auxio / Sounder.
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

package org.nov0caina.sounder.playback.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.core.graphics.ColorUtils
import coil3.Image
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.error
import coil3.request.target
import coil3.request.transitionFactory
import coil3.size.Scale
import coil3.toBitmap
import coil3.transition.Transition
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.image.CoverView
import org.nov0caina.sounder.image.coil.NetworkOnlyCrossfadeTransitionFactory
import org.nov0caina.sounder.image.coil.ThumbnailUrlQuantizer
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.getDrawableCompat
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Pure-JVM image math and radial falloff baking for [AmbientGlowView].
 */
internal object AmbientGlowProcessor {
    const val BAKE_SIZE = 64
    const val DEFAULT_FALLBACK_LUMINANCE = 0.35f

    fun computeAverageLuminance(pixels: IntArray, width: Int, height: Int): Float {
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            return DEFAULT_FALLBACK_LUMINANCE
        }
        var sum = 0.0
        var count = 0
        val steps = 4
        for (ix in 0 until steps) {
            val px = ((ix + 0.5f) / steps * width).toInt().coerceIn(0, width - 1)
            for (iy in 0 until steps) {
                val py = ((iy + 0.5f) / steps * height).toInt().coerceIn(0, height - 1)
                sum += relativeLuminance(pixels[py * width + px])
                count++
            }
        }
        return if (count > 0) (sum / count).toFloat() else DEFAULT_FALLBACK_LUMINANCE
    }

    fun computeBaseAlpha(isDarkTheme: Boolean, glowLuminance: Float): Float =
        if (isDarkTheme) {
            val excessLuminance = ((glowLuminance - 0.45f) / 0.55f).coerceIn(0f, 1f)
            0.85f - excessLuminance * 0.38f
        } else {
            0.40f
        }

    fun computeRadialMaskAlpha(x: Int, y: Int, size: Int, edgeRatio: Float = 0.55f): Float {
        if (size <= 1) return 0f
        val half = (size - 1) / 2f
        val dx = (x - half) / half
        val dy = (y - half) / half
        val dist = hypot(dx, dy)
        if (dist >= 1f) return 0f

        val clampedEdge = edgeRatio.coerceIn(0.45f, 0.85f)
        val stop1 = clampedEdge * 0.8f
        val stop2 = clampedEdge + (1f - clampedEdge) * 0.35f
        val stop3 = clampedEdge + (1f - clampedEdge) * 0.75f

        return when {
            dist <= stop1 -> 1f
            dist <= stop2 -> lerp(1f, 210f / 255f, (dist - stop1) / (stop2 - stop1))
            dist <= stop3 -> lerp(210f / 255f, 70f / 255f, (dist - stop2) / (stop3 - stop2))
            else -> lerp(70f / 255f, 0f, (dist - stop3) / (1f - stop3))
        }
    }

    fun boxBlurArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        passes: Int = 2,
    ): IntArray {
        if (width <= 0 || height <= 0 || pixels.size < width * height || radius <= 0 || passes <= 0) {
            return pixels.copyOf()
        }
        var current = pixels.copyOf()
        val temp = IntArray(width * height)
        val dst = IntArray(width * height)
        val window = radius * 2 + 1

        repeat(passes) {
            // Horizontal pass
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    var sumA = 0
                    var sumR = 0
                    var sumG = 0
                    var sumB = 0
                    for (kx in -radius..radius) {
                        val sx = (x + kx).coerceIn(0, width - 1)
                        val c = current[rowOffset + sx]
                        sumA += (c ushr 24) and 0xFF
                        sumR += (c ushr 16) and 0xFF
                        sumG += (c ushr 8) and 0xFF
                        sumB += c and 0xFF
                    }
                    temp[rowOffset + x] =
                        ((sumA / window) shl 24) or
                            ((sumR / window) shl 16) or
                            ((sumG / window) shl 8) or
                            (sumB / window)
                }
            }

            // Vertical pass
            for (x in 0 until width) {
                for (y in 0 until height) {
                    var sumA = 0
                    var sumR = 0
                    var sumG = 0
                    var sumB = 0
                    for (ky in -radius..radius) {
                        val sy = (y + ky).coerceIn(0, height - 1)
                        val c = temp[sy * width + x]
                        sumA += (c ushr 24) and 0xFF
                        sumR += (c ushr 16) and 0xFF
                        sumG += (c ushr 8) and 0xFF
                        sumB += c and 0xFF
                    }
                    dst[y * width + x] =
                        ((sumA / window) shl 24) or
                            ((sumR / window) shl 16) or
                            ((sumG / window) shl 8) or
                            (sumB / window)
                }
            }
            current = dst.copyOf()
        }
        return current
    }

    fun bakeGlowPixels(
        srcPixels: IntArray,
        size: Int = BAKE_SIZE,
        blurRadiusPx: Int = 5,
        edgeRatio: Float = 0.55f,
    ): Pair<IntArray, Float> {
        val luminance = computeAverageLuminance(srcPixels, size, size)
        val blurred = boxBlurArgb(srcPixels, size, size, radius = blurRadiusPx, passes = 2)
        val out = IntArray(size * size)
        for (y in 0 until size) {
            val rowOffset = y * size
            for (x in 0 until size) {
                val mask = computeRadialMaskAlpha(x, y, size, edgeRatio)
                val argb = blurred[rowOffset + x]
                val a = (((argb ushr 24) and 0xFF) * mask).roundToInt().coerceIn(0, 255)
                out[rowOffset + x] = (a shl 24) or (argb and 0x00FFFFFF)
            }
        }
        return out to luminance
    }

    fun bakeFallbackAuraPixels(primaryColor: Int, size: Int = BAKE_SIZE): IntArray {
        val out = IntArray(size * size)
        if (size <= 1) return out
        val rgb = primaryColor and 0x00FFFFFF
        val half = (size - 1) / 2f
        for (y in 0 until size) {
            val dy = (y - half) / half
            val rowOffset = y * size
            for (x in 0 until size) {
                val dx = (x - half) / half
                val dist = hypot(dx, dy)
                val alpha =
                    when {
                        dist >= 1f -> 0
                        dist <= 0.55f -> lerp(95f, 45f, dist / 0.55f).roundToInt()
                        else -> lerp(45f, 0f, (dist - 0.55f) / 0.45f).roundToInt()
                    }.coerceIn(0, 255)
                out[rowOffset + x] = (alpha shl 24) or rgb
            }
        }
        return out
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    private fun relativeLuminance(argb: Int): Double {
        val r = linearize(((argb ushr 16) and 0xFF) / 255.0)
        val g = linearize(((argb ushr 8) and 0xFF) / 255.0)
        val b = linearize((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
}

/**
 * Renders an ambient artwork glow behind album covers, artist portraits, and media thumbnails
 * from an off-thread pre-baked 64x64 software bitmap with a bounded radial alpha mask, avoiding
 * runtime RenderEffect blurs, canvas saveLayer passes, and per-frame shader allocations.
 */
class AmbientGlowView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {

    @IdRes
    var anchorViewId: Int = NO_ID
        set(value) {
            if (field != value) {
                field = value
                cachedAnchorRef = null
                cachedAnchorParentRef = null
                invalidate()
            }
        }

    var glowSpreadPx: Float = -1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var glowBlurRadius: Float = DEFAULT_BLUR_RADIUS
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var animateTransitions: Boolean = true

    var glowShape: Int = SHAPE_CIRCLE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var currentKey: Any? = null
    private var glowBitmap: Bitmap? = null
    private var oldBitmap: Bitmap? = null
    private var fallbackAuraBitmap: Bitmap? = null
    private var glowLuminance: Float = AmbientGlowProcessor.DEFAULT_FALLBACK_LUMINANCE
    private var transitionProgress: Float = 1f
    private var activeDisposable: Disposable? = null

    private val glowScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bakeJob: Job? = null

    private var cachedPrimaryColor: Int = Color.WHITE
    private var cachedIsDarkTheme: Boolean = true
    private var cachedAnchorParentRef: WeakReference<ViewGroup>? = null
    private var cachedAnchorRef: WeakReference<View>? = null

    var showFallbackAura: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val lightColorFilter =
        ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    1.1f, 0f, 0f, 0f, 40f,
                    0f, 1.1f, 0f, 0f, 40f,
                    0f, 0f, 1.1f, 0f, 40f,
                    0f, 0f, 0f, 1f, 0f,
                )
            )
        )

    private val srcRect = Rect()
    private val dstRect = RectF()
    private var animator: ValueAnimator? = null

    init {
        if (attrs != null) {
            val ta = context.obtainStyledAttributes(attrs, R.styleable.AmbientGlowView)
            anchorViewId = ta.getResourceId(R.styleable.AmbientGlowView_glowAnchorView, NO_ID)
            glowSpreadPx = ta.getDimension(R.styleable.AmbientGlowView_glowSpread, -1f)
            glowBlurRadius =
                ta.getFloat(R.styleable.AmbientGlowView_glowBlurRadius, DEFAULT_BLUR_RADIUS)
            animateTransitions =
                ta.getBoolean(R.styleable.AmbientGlowView_glowAnimateTransitions, true)
            glowShape = ta.getInt(R.styleable.AmbientGlowView_glowShape, SHAPE_CIRCLE)
            ta.recycle()
        }
        refreshThemeCache()
    }

    private fun refreshThemeCache() {
        val primary = context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
        val surfaceColor =
            context.getAttrColorCompat(com.google.android.material.R.attr.colorSurface).defaultColor
        if (primary != cachedPrimaryColor) {
            cachedPrimaryColor = primary
            fallbackAuraBitmap = null
        }
        cachedIsDarkTheme = ColorUtils.calculateLuminance(surfaceColor) < 0.5f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshThemeCache()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshThemeCache()
        invalidate()
    }

    /** Binds the current song's album art to this ambient glow view using Coil. */
    fun bind(song: Song?, imageLoader: ImageLoader) {
        if (song == null) {
            clear()
            return
        }
        val resolvedData =
            if (song is OnlineSong) {
                CoverView.resolveOnlineCoverData(
                    localCoverPath = song.onlineTrack.localCoverPath,
                    cachedCoverFile =
                        StreamingCacheManager.findCachedCoverFile(song.onlineTrack.id),
                    artworkUrl = song.onlineTrack.artworkUrl,
                ) ?: song.cover
            } else {
                song.cover
            }
        val pairedBucket = if (song is OnlineSong && resolvedData is String) {
            ThumbnailUrlQuantizer.BUCKET_LARGE_PX
        } else {
            null
        }
        bindData(resolvedData, song.uid, imageLoader, pairedBucketPx = pairedBucket)
    }

    /**
     * Binds an already-decoded Coil [Image] from a sibling cover view, eliminating duplicate
     * Coil/network requests for paired card and header glows.
     */
    fun bindPairedImage(image: Image, key: Any?) {
        if (key != null && key == currentKey && glowBitmap != null) return
        activeDisposable?.dispose()
        activeDisposable = null
        bakeJob?.cancel()
        bakeJob = null
        animator?.cancel()
        currentKey = key
        if (!animateTransitions && glowBitmap != null) {
            glowBitmap = null
            oldBitmap = null
            transitionProgress = 1f
            invalidate()
        }
        launchGlowBake(image.toBitmap(), key, key)
    }

    /**
     * Binds arbitrary image data (such as a Cover, URL, Uri, File, or CoverComposition) to this
     * ambient glow view.
     */
    fun bindData(
        data: Any?,
        key: Any? = data,
        imageLoader: ImageLoader = SingletonImageLoader.get(context),
        pairedBucketPx: Int? = null,
    ) {
        if (data == null) {
            clear()
            return
        }

        if (key != null && key == currentKey && glowBitmap != null) return

        activeDisposable?.dispose()
        activeDisposable = null
        bakeJob?.cancel()
        bakeJob = null
        animator?.cancel()
        currentKey = key

        if (!animateTransitions && glowBitmap != null) {
            // Avoid showing a previous recycled item's glow while the new bitmap loads asynchronously
            glowBitmap = null
            oldBitmap = null
            transitionProgress = 1f
            invalidate()
        }

        val decodeSize = pairedBucketPx ?: AmbientGlowProcessor.BAKE_SIZE
        val request =
            ImageRequest.Builder(context)
                .data(data)
                .size(decodeSize, decodeSize)
                .scale(Scale.FILL)
                .allowHardware(false)
                .target(
                    onSuccess = { image ->
                        if (currentKey != key) return@target
                        launchGlowBake(image.toBitmap(), key, data)
                    },
                    onError = {
                        if (currentKey != key) return@target
                        L.w("AmbientGlowView: failed to load cover bitmap for $data")
                        clear()
                    },
                )
                .build()

        activeDisposable = imageLoader.enqueue(request)
    }

    private fun launchGlowBake(rawBitmap: Bitmap, key: Any?, logLabel: Any?) {
        val radiusPx = (glowBlurRadius / 16f).roundToInt().coerceIn(2, 8)
        bakeJob?.cancel()
        bakeJob =
            glowScope.launch {
                try {
                    val (bakedBitmap, luminance) =
                        withContext(Dispatchers.Default) {
                            bakeBitmapOffThread(rawBitmap, radiusPx)
                        }
                    if (currentKey != key) return@launch
                    L.d("AmbientGlowView: baked glow ${bakedBitmap.width}x${bakedBitmap.height}")
                    setGlowBitmap(bakedBitmap, luminance)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    L.w(e, "AmbientGlowView: failed baking cover bitmap for $logLabel")
                }
            }
    }

    fun clearGlow() {
        clear()
    }

    private fun bakeBitmapOffThread(src: Bitmap, blurRadiusPx: Int): Pair<Bitmap, Float> {
        val size = AmbientGlowProcessor.BAKE_SIZE
        val soft =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.config == Bitmap.Config.HARDWARE) {
                src.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                src
            }
        val normalized =
            if (soft.width == size && soft.height == size) {
                if (soft.config == Bitmap.Config.ARGB_8888) soft
                else soft.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(soft, size, size, true).let { scaled ->
                    if (scaled.config == Bitmap.Config.ARGB_8888) scaled
                    else scaled.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        val pixels = IntArray(size * size)
        normalized.getPixels(pixels, 0, size, 0, 0, size, size)
        val (bakedPixels, luminance) =
            AmbientGlowProcessor.bakeGlowPixels(pixels, size = size, blurRadiusPx = blurRadiusPx)
        val outBmp = Bitmap.createBitmap(bakedPixels, size, size, Bitmap.Config.ARGB_8888)
        return outBmp to luminance
    }

    private fun setGlowBitmap(newBmp: Bitmap, luminance: Float) {
        animator?.cancel()
        glowLuminance = luminance
        if (!animateTransitions) {
            oldBitmap = null
            glowBitmap = newBmp
            transitionProgress = 1f
            invalidate()
            return
        }

        oldBitmap = glowBitmap
        glowBitmap = newBmp
        transitionProgress = 0f

        animator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 350
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    transitionProgress = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    private fun clear() {
        activeDisposable?.dispose()
        activeDisposable = null
        bakeJob?.cancel()
        bakeJob = null
        animator?.cancel()
        currentKey = null
        glowBitmap = null
        oldBitmap = null
        glowLuminance = AmbientGlowProcessor.DEFAULT_FALLBACK_LUMINANCE
        transitionProgress = 1f
        invalidate()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun resolveAnchor(parentGroup: ViewGroup?): View? {
        if (parentGroup == null) return null
        val cachedParent = cachedAnchorParentRef?.get()
        val cachedView = cachedAnchorRef?.get()
        if (cachedParent === parentGroup && cachedView != null && cachedView.isAttachedToWindow) {
            return cachedView
        }
        val resolved: View? =
            if (anchorViewId != NO_ID) {
                parentGroup.findViewById<View>(anchorViewId)
            } else {
                parentGroup.findViewById<View>(R.id.playback_pager)
                    ?: parentGroup.findViewById<View>(R.id.playlist_cover_card)
            }
        if (resolved != null) {
            cachedAnchorParentRef = WeakReference(parentGroup)
            cachedAnchorRef = WeakReference(resolved)
        }
        return resolved
    }

    private fun getOrCreateFallbackAuraBitmap(): Bitmap {
        val existing = fallbackAuraBitmap
        if (existing != null) return existing
        val size = AmbientGlowProcessor.BAKE_SIZE
        val pixels = AmbientGlowProcessor.bakeFallbackAuraPixels(cachedPrimaryColor, size)
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).also {
            fallbackAuraBitmap = it
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val parentGroup = parent as? ViewGroup
        val anchor = resolveAnchor(parentGroup)
        var cx = w / 2f
        var cy = h * 0.38f
        var coverW = w - dp(48f)
        var coverH = coverW

        if (anchor != null) {
            if (anchor.width <= 0 || anchor.height <= 0) return
            var offsetX = anchor.x
            var offsetY = anchor.y
            var p = anchor.parent
            while (p is View && p !== parentGroup) {
                offsetX += p.x
                offsetY += p.y
                p = p.parent
            }
            // Adjust for this view's own offset within parentGroup
            offsetX -= x
            offsetY -= y
            cx = offsetX + anchor.width / 2f
            cy = offsetY + anchor.height / 2f
            coverW = anchor.width.toFloat().coerceAtLeast(1f)
            coverH = anchor.height.toFloat().coerceAtLeast(1f)
        }

        val isDialogAnchor = anchor?.id == R.id.playlist_cover_card
        val spread =
            if (glowSpreadPx >= 0f) {
                glowSpreadPx
            } else {
                dp(if (isDialogAnchor) 52f else 64f)
            }

        val isElliptical = glowShape == SHAPE_RECT && abs(coverW - coverH) > 1f
        val coverRx = if (isElliptical) coverW / 2f else max(coverW, coverH) / 2f
        val coverRy = if (isElliptical) coverH / 2f else coverRx
        val glowRx = coverRx + spread
        val glowRy = coverRy + spread
        if (glowRx <= 0f || glowRy <= 0f) return

        val glowLeft = cx - glowRx
        val glowTop = cy - glowRy
        val glowRight = cx + glowRx
        val glowBottom = cy + glowRy

        val current = glowBitmap
        if (current == null) {
            if (!showFallbackAura) return
            val aura = getOrCreateFallbackAuraBitmap()
            bitmapPaint.colorFilter = null
            bitmapPaint.alpha = 255
            srcRect.set(0, 0, aura.width, aura.height)
            dstRect.set(glowLeft, glowTop, glowRight, glowBottom)
            canvas.drawBitmap(aura, srcRect, dstRect, bitmapPaint)
            return
        }

        val baseAlpha = AmbientGlowProcessor.computeBaseAlpha(cachedIsDarkTheme, glowLuminance)

        // In light theme, lift shadows so dark album art never creates dirty soot/smudges
        bitmapPaint.colorFilter = if (!cachedIsDarkTheme) lightColorFilter else null

        // Draw old bitmap during crossfade if present
        val old = oldBitmap
        if (old != null && transitionProgress < 1f) {
            val oldAlpha = ((1f - transitionProgress) * baseAlpha * 255f).roundToInt().coerceIn(0, 255)
            if (oldAlpha > 0) {
                bitmapPaint.alpha = oldAlpha
                srcRect.set(0, 0, old.width, old.height)
                dstRect.set(glowLeft, glowTop, glowRight, glowBottom)
                canvas.drawBitmap(old, srcRect, dstRect, bitmapPaint)
            }
        }

        // Draw current baked glow bitmap directly (zero saveLayer / RadialGradient allocations)
        val currentAlpha = (transitionProgress * baseAlpha * 255f).roundToInt().coerceIn(0, 255)
        if (currentAlpha > 0) {
            bitmapPaint.alpha = currentAlpha
            srcRect.set(0, 0, current.width, current.height)
            dstRect.set(glowLeft, glowTop, glowRight, glowBottom)
            canvas.drawBitmap(current, srcRect, dstRect, bitmapPaint)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        bakeJob?.cancel()
        bakeJob = null
        activeDisposable?.dispose()
        activeDisposable = null
        cachedAnchorRef = null
        cachedAnchorParentRef = null
        if (glowBitmap == null) {
            currentKey = null
        }
    }

    companion object {
        const val SHAPE_CIRCLE = 0
        const val SHAPE_RECT = 1
        private const val DEFAULT_BLUR_RADIUS = 80f
    }
}

/**
 * Loads [data] into this [ImageView] via Coil and forwards the decoded bitmap to [glowView] so
 * paired cover/glow views never issue duplicate image downloads or disk reads.
 */
fun ImageView.loadWithPairedGlow(
    data: Any?,
    glowView: AmbientGlowView?,
    key: Any? = data,
    crossfade: Boolean = true,
    @DrawableRes fallbackRes: Int? = null,
    imageLoader: ImageLoader = SingletonImageLoader.get(context),
) {
    val isMissing = data == null || (data is String && data.isBlank())
    if (isMissing) {
        if (fallbackRes != null) {
            setImageResource(fallbackRes)
        } else {
            setImageDrawable(null)
        }
        glowView?.clearGlow()
        return
    }

    val builder = ImageRequest.Builder(context)
        .data(data)
        .transitionFactory(
            if (crossfade) NetworkOnlyCrossfadeTransitionFactory.INSTANCE else Transition.Factory.NONE
        )
        .target(this)
        .listener(
            onSuccess = { _, result ->
                glowView?.bindPairedImage(result.image, key)
            },
            onError = { _, _ ->
                glowView?.clearGlow()
            },
        )
    if (fallbackRes != null) {
        builder.error(context.getDrawableCompat(fallbackRes).asImage())
    }
    imageLoader.enqueue(builder.build())
}
