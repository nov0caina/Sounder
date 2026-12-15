/*
 * Copyright (c) 2026 Auxio Project
 * CarouselTransformer.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback.ui.swiper

import android.graphics.RectF
import android.view.View
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.carousel.MaskableFrameLayout
import kotlin.math.abs

class CarouselTransformer : ViewPager2.PageTransformer {
    private val maskRect = RectF()

    override fun transformPage(page: View, position: Float) {
        val maskable = page as MaskableFrameLayout
        val width = page.width.toFloat()
        val height = page.height.toFloat()

        if (width <= 0f || height <= 0f) {
            return
        }

        // Pin page in stack
        page.translationX = -position * width
        page.alpha = 1f

        if (abs(position) >= 1f) {
            if (position < 0f) {
                maskRect.set(0f, 0f, 0f, height)
            } else {
                maskRect.set(width, 0f, width, height)
            }
            maskable.setMaskRectF(maskRect)
            page.getChildAt(0)?.translationX = 0f
            return
        }

        val p =
            when {
                position < 0f -> -position
                position > 0f -> 1f - position
                else -> 0f
            }

        val gapEnterBreakpoint = GAP_BREAKPOINT
        val gapExitBreakpoint = 1f - GAP_BREAKPOINT
        val maxGap = width * 0.08f

        val gap =
            when {
                p < gapEnterBreakpoint -> maxGap * (p / gapEnterBreakpoint)
                p > gapExitBreakpoint -> maxGap * ((1f - p) / (1f - gapExitBreakpoint))
                else -> maxGap
            }

        val reveal =
            ((p - gapEnterBreakpoint) / (gapExitBreakpoint - gapEnterBreakpoint)).coerceIn(0f, 1f)

        val available = width - gap
        val incomingWidth = available * reveal
        val outgoingWidth = available - incomingWidth

        when {
            position < 0f -> maskRect.set(0f, 0f, outgoingWidth, height)
            position > 0f -> maskRect.set(width - incomingWidth, 0f, width, height)
            else -> maskRect.set(0f, 0f, width, height)
        }

        maskable.setMaskRectF(maskRect)

        val content = page.getChildAt(0) ?: return
        val maskCenter = (maskRect.left + maskRect.right) / 2f
        val pageCenter = width / 2f
        content.translationX = (maskCenter - pageCenter) * PARALLAX
    }

    private companion object {
        const val GAP_BREAKPOINT = 0.18f
        const val PARALLAX = 0.2f
    }
}
