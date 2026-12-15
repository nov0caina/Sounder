/*
 * Copyright (c) 2021 Auxio Project
 * MaterialDragCallback.kt is part of Auxio.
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
 
package org.nov0caina.sounder.list.recycler

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.view.isInvisible
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import org.nov0caina.sounder.R
import org.nov0caina.sounder.ui.Effect
import org.nov0caina.sounder.ui.Spatial
import org.nov0caina.sounder.util.getDimen
import org.nov0caina.sounder.util.getDimenPixels
import timber.log.Timber as L

/**
 * A highly customized [ItemTouchHelper.Callback] that enables some extra eye candy in editable UIs,
 * such as an animation when lifting items. Note that this requires a [ViewHolder] implementation in
 * order to function.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class MaterialDragCallback : ItemTouchHelper.Callback() {
    data class AnimBundle(
        val cornerAnim: SpringAnimation,
        val elevationAnim: SpringAnimation,
        val translateZAnim: SpringAnimation,
        val alphaAnim: SpringAnimation,
        val causedBy: CausedBy,
    ) {
        fun cancel() {
            cornerAnim.cancel()
            elevationAnim.cancel()
            translateZAnim.cancel()
            alphaAnim.cancel()
        }
    }

    enum class CausedBy {
        CLICK,
        RELEASE,
    }

    private val itemCornerSpring = Spatial.DEFAULT
    private val itemAlphaSpring = Effect.DEFAULT
    private val itemTranslateZString = Spatial.DEFAULT
    private val itemAnims = mutableMapOf<View, AnimBundle>()
    private var cachedElevation = Float.NaN
    private var cachedCornerSize = Float.NaN
    private var cachedThreshold = 0

    private fun ensureDimens(recyclerView: RecyclerView) {
        if (cachedElevation.isNaN()) {
            cachedElevation = recyclerView.context.getDimen(MR.dimen.m3_sys_elevation_level4)
            cachedCornerSize = recyclerView.context.getDimen(R.dimen.spacing_mid_large)
            cachedThreshold = recyclerView.context.getDimenPixels(R.dimen.size_touchable_large).coerceAtLeast(1)
        }
    }

    open override fun getMovementFlags(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
    ) =
        if (viewHolder is ViewHolder && viewHolder.enabled) {
            makeFlag(
                ItemTouchHelper.ACTION_STATE_DRAG,
                ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ) or makeFlag(ItemTouchHelper.ACTION_STATE_SWIPE, ItemTouchHelper.START)
        } else {
            0
        }

    override fun interpolateOutOfBoundsScroll(
        recyclerView: RecyclerView,
        viewSize: Int,
        viewSizeOutOfBounds: Int,
        totalSize: Int,
        msSinceStartScroll: Long,
    ): Int {
        // Clamp the scroll speed to prevent the lists from freaking out
        // Adapted from NewPipe: https://github.com/TeamNewPipe/NewPipe
        val standardSpeed =
            super.interpolateOutOfBoundsScroll(
                recyclerView,
                viewSize,
                viewSizeOutOfBounds,
                totalSize,
                msSinceStartScroll,
            )

        val clampedAbsVelocity =
            max(
                MINIMUM_INITIAL_DRAG_VELOCITY,
                min(abs(standardSpeed), MAXIMUM_INITIAL_DRAG_VELOCITY),
            )

        return clampedAbsVelocity * sign(viewSizeOutOfBounds.toDouble()).toInt()
    }

    @SuppressLint("PrivateResource")
    open override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
    ) {
        val holder = viewHolder as ViewHolder
        ensureDimens(recyclerView)

        // Hook drag events to "lifting" the item (i.e raising it's elevation). Make sure
        // this is only done once when the item is initially picked up.
        if (isCurrentlyActive && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
            val bg = holder.liftableBackground as MaterialShapeDrawable
            val itemAnim = itemAnims[holder.root]
            if (itemAnim?.causedBy != CausedBy.CLICK) {
                L.d("Lifting ViewHolder")
                itemAnim?.cancel()
                itemAnims[holder.root] =
                    AnimBundle(
                        cornerAnim = itemCornerSpring.corners(holder.root.context, bg, cachedCornerSize),
                        elevationAnim =
                            itemCornerSpring.elevation(holder.root.context, bg, cachedElevation),
                        translateZAnim = itemTranslateZString.translateZ(holder.root, cachedElevation),
                        alphaAnim = itemAlphaSpring.alpha(holder.root.context, bg, 255),
                        causedBy = CausedBy.CLICK,
                    )
            }
        }

        // We show a background with a delete icon behind the item each time one is swiped
        // away. To avoid working with canvas, this is simply placed behind the body.
        // That comes with a couple of problems, however. For one, the background view will always
        // lag behind the body view, resulting in a noticeable pixel offset when dragging. To fix
        // this, we make this a separate view and make this view invisible whenever the item is
        // not being swiped. This issue is also the reason why the background is not merged with
        // the FrameLayout within the item.
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
            holder.delete.isInvisible = dX >= 0f
        }

        // Update other translations. We do not call the default implementation, so we must do
        // this ourselves.
        holder.body.translationX = dX
        holder.root.translationY = dY
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE || abs(dX) > 0f) {
            val bg = holder.roundableBackground as MaterialShapeDrawable
            val progressiveCornerSize =
                (cachedCornerSize * abs(dX) / cachedThreshold).coerceAtMost(cachedCornerSize)
            bg.setCornerSize(progressiveCornerSize)
        }
    }

    open override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        // When an elevated item is cleared, we reset the elevation using another animation.
        val holder = viewHolder as ViewHolder
        (holder.roundableBackground as? MaterialShapeDrawable)?.setCornerSize(0f)

        // This function can be called multiple times, so only start the animation when the view's
        // translationZ is already non-zero.
        if (holder.root.translationZ != 0f) {
            val bg = holder.liftableBackground as MaterialShapeDrawable
            val itemAnim = itemAnims[holder.root]
            if (itemAnim?.causedBy != CausedBy.RELEASE) {
                L.d("Releasing ViewHolder")
                itemAnim?.cancel()
                val releaseBundle =
                    AnimBundle(
                        cornerAnim = itemCornerSpring.corners(holder.root.context, bg, 0f),
                        elevationAnim = itemCornerSpring.elevation(holder.root.context, bg, 0f),
                        translateZAnim = itemTranslateZString.translateZ(holder.root, 0f),
                        alphaAnim = itemAlphaSpring.alpha(holder.root.context, bg, 0),
                        causedBy = CausedBy.RELEASE,
                    )
                itemAnims[holder.root] = releaseBundle
                releaseBundle.translateZAnim.addEndListener { _, _, _, _ ->
                    if (itemAnims[holder.root] === releaseBundle) {
                        itemAnims.remove(holder.root)
                    }
                }
            }
        }

        // Reset translations. We do not call the default implementation, so we must do
        // this ourselves.
        holder.body.translationX = 0f
        holder.root.translationY = 0f
    }

    fun clear() {
        itemAnims.values.forEach { it.cancel() }
        itemAnims.clear()
    }

    // Long-press events are too buggy, only allow dragging with the handle.
    final override fun isLongPressDragEnabled() = false

    /** Required [RecyclerView.ViewHolder] implementation that exposes required fields */
    interface ViewHolder {
        /** Whether this [ViewHolder] can be moved right now. */
        val enabled: Boolean
        /** The root view containing the delete scrim and information. */
        val root: View
        /** The body view containing music information. */
        val body: View
        /** The scrim view showing the delete icon. Should be behind [body]. */
        val delete: View
        /** The drawable of the [body] background that can be elevated. */
        val liftableBackground: Drawable
        /** The drawable of the [body] background that can be rounded when dragging. */
        val roundableBackground: Drawable
    }

    companion object {
        const val MINIMUM_INITIAL_DRAG_VELOCITY = 10
        const val MAXIMUM_INITIAL_DRAG_VELOCITY = 25
    }
}
