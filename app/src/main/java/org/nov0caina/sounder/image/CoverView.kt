/*
 * Copyright (c) 2023 Auxio Project
 * CoverView.kt is part of Auxio.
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
 
package org.nov0caina.sounder.image

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.Px
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.children
import androidx.core.view.isEmpty
import androidx.core.view.isVisible
import androidx.core.view.updateMarginsRelative
import androidx.core.widget.ImageViewCompat
import androidx.dynamicanimation.animation.SpringAnimation
import coil3.ImageLoader
import coil3.asImage
import coil3.request.ImageRequest
import coil3.request.target
import coil3.request.transformations
import coil3.util.CoilUtils
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlin.math.min
import org.nov0caina.sounder.R
import org.nov0caina.sounder.image.coil.CoverComposition
import org.nov0caina.sounder.image.coil.GalleryCoverCollection
import org.nov0caina.sounder.image.coil.GridCoverComposition
import org.nov0caina.sounder.image.coil.RoundedRectTransformation
import org.nov0caina.sounder.image.coil.SmatteringCoverComposition
import org.nov0caina.sounder.image.coil.extractOrderedDistinctCovers
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveName
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.model.OnlineCover
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.playback.ui.AmbientGlowView
import org.nov0caina.sounder.ui.Effect
import org.nov0caina.sounder.ui.Spatial
import org.nov0caina.sounder.ui.UISettings
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.getColorCompat
import org.nov0caina.sounder.util.getDimenPixels
import org.nov0caina.sounder.util.getDrawableCompat
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.tag.Name

/**
 * Auxio's extension of [ImageView] that enables cover art loading and playing indicator and
 * selection badge. In practice, it's three [ImageView]'s in a [FrameLayout] trenchcoat. By default,
 * all of this functionality is enabled. The playback indicator and selection badge selectively
 * disabled with the "playbackIndicatorEnabled" and "selectionBadgeEnabled" attributes, and image
 * itself can be overridden if populated like a normal [FrameLayout].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
open class CoverView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, @AttrRes defStyleAttr: Int = 0) :
    FrameLayout(context, attrs, defStyleAttr) {
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var imageSettings: ImageSettings

    private val image: ImageView

    private data class PlaybackIndicator(
        val view: ImageView,
        val playingDrawable: AnimationDrawable,
        val pausedDrawable: Drawable,
    )

    private val playbackIndicator: PlaybackIndicator?
    private val selectionBadge: ImageView?
    private val iconSize: Int?

    private val checkScaleSpring = Spatial.FAST
    private val checkAlphaSpring = Effect.FAST
    private var fadeAnimators: List<SpringAnimation>? = null
    private var isPlayingState: Boolean = false
    private val indicatorMatrix = Matrix()
    private val indicatorMatrixSrc = RectF()
    private val indicatorMatrixDst = RectF()
    private var lastIndicatorWidth: Int = -1
    private var lastIndicatorHeight: Int = -1
    private var lastIndicatorIconSize: Int = -1
    private var lastIndicatorDrawable: Drawable? = null

    private var pendingLayoutListener: View.OnLayoutChangeListener? = null
    private var boundRequestKey: Any? = null
    private var pairedGlowView: AmbientGlowView? = null
    private val styledDrawables = HashMap<Int, StyledDrawable>(2)

    fun setPairedGlow(glowView: AmbientGlowView?) {
        pairedGlowView = glowView
    }

    private val squareishShapeAppearance: ShapeAppearanceModel
    private val circularShapeAppearance: ShapeAppearanceModel
    private var currentShapeAppearance: ShapeAppearanceModel

    init {
        // Obtain some StyledImageView attributes to use later when theming the custom view.
        @SuppressLint("CustomViewStyleable")
        val styledAttrs = context.obtainStyledAttributes(attrs, R.styleable.CoverView)

        val shapeAppearanceRes =
            styledAttrs.getResourceId(
                R.styleable.CoverView_shapeAppearance,
                MR.style.ShapeAppearance_Material3_Corner_Medium,
            )
        squareishShapeAppearance =
            if (uiSettings.roundMode) {
                ShapeAppearanceModel.builder(context, shapeAppearanceRes, -1).build()
            } else {
                ShapeAppearanceModel.builder().build()
            }
        circularShapeAppearance =
            if (uiSettings.roundMode) {
                ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
            } else {
                ShapeAppearanceModel.builder().build()
            }
        // squarish is always the default for non-bound CoverViews (ex. track numbers)
        // this will get overriden if artists are bound
        currentShapeAppearance = squareishShapeAppearance
        iconSize =
            styledAttrs.getDimensionPixelSize(R.styleable.CoverView_iconSize, -1).takeIf {
                it != -1
            }

        val playbackIndicatorEnabled =
            styledAttrs.getBoolean(R.styleable.CoverView_enablePlaybackIndicator, true)
        val selectionBadgeEnabled =
            styledAttrs.getBoolean(R.styleable.CoverView_enableSelectionBadge, true)

        styledAttrs.recycle()

        image = ImageView(context, attrs)

        // Initialize the playback indicator if enabled.
        playbackIndicator =
            if (playbackIndicatorEnabled) {
                PlaybackIndicator(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.MATRIX
                        ImageViewCompat.setImageTintList(
                            this,
                            context.getColorCompat(R.color.sel_on_cover_bg),
                        )
                    },
                    context.getDrawableCompat(R.drawable.ic_playing_indicator_24)
                        as AnimationDrawable,
                    context.getDrawableCompat(R.drawable.ic_paused_indicator_24),
                )
            } else {
                null
            }

        // Initialize the selection badge if enabled.
        selectionBadge =
            if (selectionBadgeEnabled) {
                ImageView(context).apply {
                    imageTintList = context.getAttrColorCompat(MR.attr.colorOnPrimary)
                    setImageResource(R.drawable.ic_check_20)
                    setBackgroundResource(R.drawable.ui_selection_badge_bg)
                    alpha = 0f
                }
            } else {
                null
            }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()

        // The image isn't added if other children have populated the body. This is by design.
        if (isEmpty()) {
            addView(image)
        }

        playbackIndicator?.run { addView(view) }

        for (child in children) {
            if (child == selectionBadge) {
                continue
            }
            // configure child views to share the same exact background in all cases
            child.apply {
                clipToOutline = this != image
                background =
                    MaterialShapeDrawable().apply {
                        fillColor = context.getColorCompat(R.color.sel_cover_bg)
                        shapeAppearanceModel = squareishShapeAppearance
                    }
            }
        }

        // The selection badge has it's own background we don't want overridden, add it after
        // all other elements.
        selectionBadge?.let {
            addView(
                it,
                // Position the selection badge to the bottom right.
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    // Override the layout params of the indicator so that it's in the
                    // bottom left corner.
                    gravity = Gravity.BOTTOM or Gravity.END
                    val spacing = context.getDimenPixels(R.dimen.spacing_tiny)
                    updateMarginsRelative(bottom = spacing, end = spacing)
                },
            )
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (isSelected) {
            updatePlaybackIndicatorMatrix()
        }
    }

    private fun updatePlaybackIndicatorMatrix() {
        // AnimatedVectorDrawable cannot be placed in a StyledDrawable, we must replicate the
        // behavior with a matrix.
        val indicatorView = (playbackIndicator ?: return).view
        val iconSizePx = iconSize ?: (measuredWidth / 2)
        val drawable = indicatorView.drawable
        if (
            measuredWidth == lastIndicatorWidth &&
                measuredHeight == lastIndicatorHeight &&
                iconSizePx == lastIndicatorIconSize &&
                drawable === lastIndicatorDrawable
        ) {
            return
        }
        lastIndicatorWidth = measuredWidth
        lastIndicatorHeight = measuredHeight
        lastIndicatorIconSize = iconSizePx
        lastIndicatorDrawable = drawable
        indicatorView.imageMatrix = indicatorMatrix.apply {
            reset()
            drawable?.let { d ->
                indicatorMatrixSrc.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
                indicatorMatrixDst.set(0f, 0f, iconSizePx.toFloat(), iconSizePx.toFloat())
                indicatorMatrix.setRectToRect(
                    indicatorMatrixSrc,
                    indicatorMatrixDst,
                    Matrix.ScaleToFit.CENTER,
                )
                indicatorMatrix.postTranslate(
                    (measuredWidth - iconSizePx) / 2f,
                    (measuredHeight - iconSizePx) / 2f,
                )
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        invalidateRootAlpha()
        playbackIndicator?.let { invalidatePlaybackIndicatorAlpha(it) }
        syncPlaybackIndicatorDrawable()
        selectionBadge?.let { snapSelectionIndicatorAlpha(it) }
    }

    override fun onDetachedFromWindow() {
        pendingLayoutListener?.let {
            removeOnLayoutChangeListener(it)
            pendingLayoutListener = null
        }
        fadeAnimators?.forEach { it.cancel() }
        fadeAnimators = null
        playbackIndicator?.playingDrawable?.stop()
        super.onDetachedFromWindow()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidateRootAlpha()
    }

    override fun setSelected(selected: Boolean) {
        super.setSelected(selected)
        invalidateRootAlpha()
        if (selected && measuredWidth > 0 && measuredHeight > 0) {
            updatePlaybackIndicatorMatrix()
        }
        playbackIndicator?.let { invalidatePlaybackIndicatorAlpha(it) }
        syncPlaybackIndicatorDrawable()
    }

    override fun setActivated(activated: Boolean) {
        if (isActivated == activated) return
        super.setActivated(activated)
        val badge = selectionBadge ?: return
        if (isAttachedToWindow) {
            invalidateSelectionIndicatorAlpha(badge)
        } else {
            snapSelectionIndicatorAlpha(badge)
        }
    }

    /**
     * Set if the playback indicator should be indicated ongoing or paused playback.
     *
     * @param isPlaying Whether playback is ongoing or paused.
     */
    fun setPlaying(isPlaying: Boolean) {
        isPlayingState = isPlaying
        syncPlaybackIndicatorDrawable()
    }

    private fun syncPlaybackIndicatorDrawable() {
        playbackIndicator?.run {
            if (shouldAnimatePlaybackIndicator(isPlayingState, isSelected, isAttachedToWindow)) {
                if (view.drawable !== playingDrawable) {
                    view.setImageDrawable(playingDrawable)
                }
                if (!playingDrawable.isRunning) {
                    playingDrawable.start()
                }
            } else {
                if (playingDrawable.isRunning) {
                    playingDrawable.stop()
                }
                val targetDrawable = if (isPlayingState) playingDrawable else pausedDrawable
                if (view.drawable !== targetDrawable) {
                    view.setImageDrawable(targetDrawable)
                }
            }
        }
    }

    private fun invalidateRootAlpha() {
        alpha = if (isEnabled || isSelected) 1f else 0.5f
    }

    private fun invalidatePlaybackIndicatorAlpha(playbackIndicator: PlaybackIndicator) {
        // Occasionally content can bleed through the rounded corners and result in a seam
        // on the playing indicator, prevent that from occurring by disabling the visibility of
        // all views below the playback indicator.
        playbackIndicator.view.isVisible = isSelected
        for (child in children) {
            child.alpha =
                when (child) {
                    // Selection badge is above the playback indicator, do nothing
                    selectionBadge -> child.alpha
                    playbackIndicator.view -> if (isSelected) 1f else 0f
                    else -> if (isSelected) 0f else 1f
                }
        }
    }

    private fun snapSelectionIndicatorAlpha(selectionBadge: ImageView) {
        fadeAnimators?.forEach { it.cancel() }
        fadeAnimators = null
        val targetScale = if (isActivated) 1.0f else 0.9f
        val targetAlpha = if (isActivated) 1.0f else 0.0f
        selectionBadge.scaleX = targetScale
        selectionBadge.scaleY = targetScale
        selectionBadge.alpha = targetAlpha
    }

    private fun invalidateSelectionIndicatorAlpha(selectionBadge: ImageView) {
        fadeAnimators?.forEach { it.cancel() }
        val scaleAnim: SpringAnimation
        val alphaAnim: SpringAnimation
        if (isActivated) {
            scaleAnim = checkScaleSpring.scale(selectionBadge, 1.0f)
            alphaAnim = checkAlphaSpring.alpha(selectionBadge, 1.0f)
        } else {
            scaleAnim = checkScaleSpring.scale(selectionBadge, 0.9f)
            alphaAnim = checkAlphaSpring.alpha(selectionBadge, 0.0f)
        }
        fadeAnimators = listOf(scaleAnim, alphaAnim)
    }

    /**
     * Bind a [Song]'s image to this view.
     *
     * @param song The [Song] to bind to the view.
     */
    fun bind(song: Song) =
        bindImpl(
            {
                if (song is OnlineSong) {
                    resolveOnlineCoverData(
                        localCoverPath = song.onlineTrack.localCoverPath,
                        cachedCoverFile =
                            StreamingCacheManager.findCachedCoverFile(song.onlineTrack.id),
                        artworkUrl = song.onlineTrack.artworkUrl,
                    ) ?: song.cover
                } else {
                    song.cover
                }
            },
            context.getString(R.string.desc_album_cover, song.album.name.resolve(context)),
            R.drawable.ic_album_24,
            squareishShapeAppearance,
        )

    /**
     * Bind an [Album]'s image to this view.
     *
     * @param album The [Album] to bind to the view.
     */
    fun bind(album: Album) {
        bindImpl(
            {
                // CoverCollection.from() already deduplicates and sorts covers by frequency.
                album.covers.covers.firstOrNull()
            },
            context.getString(R.string.desc_album_cover, album.name.resolve(context)),
            R.drawable.ic_album_24,
            squareishShapeAppearance,
        )
    }

    /**
     * Bind an [Artist]'s image to this view.
     *
     * @param artist The [Artist] to bind to the view.
     */
    fun bind(artist: Artist) {
        // Prefer persisted official/custom artist portrait when present; otherwise fall back
        // to the messy vinyl stack of album covers.
        bindImpl(
            { size ->
                val rawName = (artist.name as? Name.Known)?.raw
                rawName?.let { ArtistCoverManager.getCoverFile(context, it) }
                    ?: SmatteringCoverComposition(
                        artist.covers,
                        responsiveCornerRatio(size),
                        artist.uid.toString().hashCode(),
                        backgroundColor(),
                    )
            },
            context.getString(R.string.desc_artist_image, artist.name),
            R.drawable.ic_artist_24,
            circularShapeAppearance,
        )
    }

    /**
     * Bind a [Genre]'s image to this view.
     *
     * @param genre The [Genre] to bind to the view.
     */
    fun bind(genre: Genre) =
        // Genres are organized like a "gallery" of various covers that overlap eachother,
        // as if they were framed on a wall.
        bindImpl(
            { size ->
                GalleryCoverCollection(
                    genre.covers,
                    genre.uid.toString().hashCode(),
                    responsiveCornerRatio(size),
                    backgroundColor(),
                )
            },
            context.getString(R.string.desc_genre_image, genre.name),
            R.drawable.ic_genre_24,
            squareishShapeAppearance,
        )

    /**
     * Bind a [Playlist]'s image to this view.
     *
     * @param playlist the [Playlist] to bind.
     * @param orderedSongs Optional ordered list of songs to source cover artwork from.
     */
    fun bind(playlist: Playlist, orderedSongs: List<Song> = playlist.songs) =
        bindImpl(
            { _ ->
                val resolvedName = playlist.resolveName(context)
                PlaylistCoverManager.getCoverFile(context, resolvedName)
                    ?: GridCoverComposition(
                        extractOrderedDistinctCovers(orderedSongs),
                        gridGapPx(),
                        backgroundColor(),
                    )
            },
            context.getString(R.string.desc_playlist_image, playlist.resolveName(context)),
            R.drawable.ic_playlist_24,
            squareishShapeAppearance,
        )

    /**
     * Bind the covers of a generic list of [Song]s.
     *
     * @param songs The [Song]s to bind.
     * @param desc The content description to describe the bound data.
     * @param errorRes The resource of the error drawable to use if the cover cannot be loaded.
     * @param uidSeed Unused legacy parameter preserved for binary/source compatibility.
     */
    fun bind(
        songs: List<Song>,
        desc: String,
        @DrawableRes errorRes: Int,
        uidSeed: Int = songs.hashCode(),
    ) =
        bindImpl(
            { _ ->
                GridCoverComposition(
                    extractOrderedDistinctCovers(songs),
                    gridGapPx(),
                    backgroundColor(),
                )
            },
            desc,
            errorRes,
            squareishShapeAppearance,
        )

    private fun bindImpl(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        // prep proper shape to use if necessary. be safe and do it now
        // idk if doing it at layout time will cause issues
        updateShapeAppearance(shapeAppearanceModel)
        bindWait(img, desc, errorRes, shapeAppearanceModel)
    }

    private fun bindWait(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        pendingLayoutListener?.let {
            removeOnLayoutChangeListener(it)
            pendingLayoutListener = null
        }
        // for some reason randomly corner radii started breaking on menus
        // fix this by waiting until we are laid out instead
        val size = resolveSize()
        if (size != null) {
            bindSized(img, desc, errorRes, size, shapeAppearanceModel)
        } else {
            val listener =
                object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        v: View,
                        left: Int,
                        top: Int,
                        right: Int,
                        bottom: Int,
                        oldLeft: Int,
                        oldTop: Int,
                        oldRight: Int,
                        oldBottom: Int,
                    ) {
                        removeOnLayoutChangeListener(this)
                        if (pendingLayoutListener === this) {
                            pendingLayoutListener = null
                        }
                        bindImpl(img, desc, errorRes, shapeAppearanceModel)
                    }
                }
            pendingLayoutListener = listener
            addOnLayoutChangeListener(listener)
        }
    }

    private fun dataKey(data: Any?): Any? =
        when (data) {
            is File -> "${data.absolutePath}_${data.lastModified()}"
            is Cover -> data.id
            is CoverComposition -> "${data::class.simpleName}:${data.seed}:${data.covers.hashCode()}"
            else -> data
        }

    private fun obtainStyledErrorDrawable(@DrawableRes errorRes: Int): StyledDrawable =
        styledDrawables.getOrPut(errorRes) {
            StyledDrawable(context, context.getDrawableCompat(errorRes), iconSize)
        }

    private fun bindSized(
        img: (Size) -> Any?,
        desc: String,
        @DrawableRes errorRes: Int,
        size: Size,
        shapeAppearanceModel: ShapeAppearanceModel,
    ) {
        val resolvedData = img(size)
        val bounds = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val cornerRadius = shapeAppearanceModel.topLeftCornerSize.getCornerSize(bounds)
        val circular = shapeAppearanceModel.topLeftCornerSize is RelativeCornerSize
        val isOnlineOrFile =
            resolvedData is File || resolvedData is String || resolvedData is OnlineCover
        val forceSquare = circular || imageSettings.forceSquareCovers || isOnlineOrFile
        val requestKey =
            CoverRequestKey(
                dataKey = dataKey(resolvedData),
                width = size.width,
                height = size.height,
                errorRes = errorRes,
                cornerRadius = cornerRadius,
                circular = circular,
                forceSquare = forceSquare,
            )

        contentDescription = desc
        if (boundRequestKey == requestKey) {
            return
        }
        boundRequestKey = requestKey

        val request =
            ImageRequest.Builder(context)
                .data(resolvedData)
                .size(size.width, size.height)
                .error(obtainStyledErrorDrawable(errorRes).asImage())
                .listener(
                    onSuccess = { _, result ->
                        pairedGlowView?.bindPairedImage(result.image, requestKey.dataKey)
                    },
                    onError = { _, _ ->
                        pairedGlowView?.clearGlow()
                    },
                    onCancel = {
                        if (boundRequestKey == requestKey) {
                            boundRequestKey = null
                        }
                    },
                )
                .target(image)

        if (resolvedData is File) {
            request.memoryCacheKey(
                "${resolvedData.absolutePath}_${resolvedData.lastModified()}_${size.width}x${size.height}"
            )
        }

        // GPU outline clipping avoids allocating full-size CPU rounded/square bitmap copies for
        // square, circular, online, file, and zero-radius covers.
        val useHardwareOutline = cornerRadius <= 0f || forceSquare
        if (useHardwareOutline) {
            image.clipToOutline = cornerRadius > 0f
            image.scaleType =
                if (forceSquare) ImageView.ScaleType.CENTER_CROP
                else ImageView.ScaleType.FIT_CENTER
        } else {
            image.clipToOutline = false
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            request.transformations(RoundedRectTransformation(cornerRadius))
        }

        // Dispose of any previous image request and load a new image.
        CoilUtils.dispose(image)
        imageLoader.enqueue(request.build())
    }

    private data class CoverRequestKey(
        val dataKey: Any?,
        val width: Int,
        val height: Int,
        val errorRes: Int,
        val cornerRadius: Float,
        val circular: Boolean,
        val forceSquare: Boolean,
    )

    private fun responsiveCornerRatio(size: Size): Float {
        if (!uiSettings.roundMode) {
            return 0f
        }

        val bounds = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val cornerRadius = squareishShapeAppearance.topLeftCornerSize.getCornerSize(bounds)
        if (cornerRadius <= 0f) {
            return 0f
        }
        val minSize = min(size.width, size.height)
        if (minSize <= 0f) {
            // edge case since i dont want to crash if insane android layout stuff happens
            // and somehow makes our sizes zeroable
            return 0f
        }
        return cornerRadius / minSize
    }

    private fun gridGapPx(): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            1.5f,
            resources.displayMetrics,
        ).coerceAtLeast(1f)

    private fun backgroundColor(): Int = context.getColorCompat(R.color.sel_cover_bg).defaultColor

    private fun resolveSize(): Size? {
        // just try all possible dimens, CoverView can be everywhere, even extremely annoying
        // layouts that behave odd
        val widthPx =
            listOf(width, measuredWidth, layoutParams?.width).firstOrNull { it != null && it > 0 }
        val heightPx =
            listOf(height, measuredHeight, layoutParams?.height).firstOrNull {
                it != null && it > 0
            }
        if (widthPx == null || heightPx == null) {
            return null
        }
        return Size(widthPx, heightPx)
    }

    private fun updateShapeAppearance(to: ShapeAppearanceModel) {
        if (currentShapeAppearance == to) {
            return
        }
        for (child in children) {
            if (child == selectionBadge) {
                continue
            }
            child.background =
                MaterialShapeDrawable().apply {
                    fillColor = context.getColorCompat(R.color.sel_cover_bg)
                    shapeAppearanceModel = to
                }
        }
        currentShapeAppearance = to
    }

    /**
     * Since the error drawable must also share a view with an image, any kind of transform or tint
     * must occur within a custom dialog, which is implemented here.
     */
    private class StyledDrawable(context: Context, inner: Drawable, @Px val iconSize: Int?) :
        Drawable() {
        // The icons we use might actually be shared and in that case we want to duplicate and
        // tint rather than tinting a global drawable
        private val inner: Drawable = (inner.constantState?.newDrawable() ?: inner).mutate()

        init {
            // Re-tint the drawable to use the analogous "on surface" color for
            // StyledImageView.
            DrawableCompat.setTintList(inner, context.getColorCompat(R.color.sel_on_cover_bg))
        }

        override fun draw(canvas: Canvas) {
            // Resize the drawable such that it's always 1/4 the size of the image and
            // centered in the middle of the canvas.
            val adj = iconSize?.let { (bounds.width() - it) / 2 } ?: (bounds.width() / 4)
            inner.bounds.set(adj, adj, bounds.width() - adj, bounds.height() - adj)
            inner.draw(canvas)
        }

        // Required drawable overrides. Just forward to the wrapped drawable.

        override fun setAlpha(alpha: Int) {
            inner.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            inner.colorFilter = colorFilter
        }

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        internal fun shouldAnimatePlaybackIndicator(
            isPlaying: Boolean,
            isSelected: Boolean,
            isAttached: Boolean,
        ): Boolean = isPlaying && isSelected && isAttached

        internal fun resolveOnlineCoverData(
            localCoverPath: String?,
            cachedCoverFile: File?,
            artworkUrl: String?,
        ): Any? {
            localCoverPath
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.length() > 0L }
                ?.let { return it }

            cachedCoverFile
                ?.takeIf { it.exists() && it.length() > 0L }
                ?.let { return it }

            return artworkUrl?.trim()?.takeIf { it.isNotBlank() }
        }
    }
}
