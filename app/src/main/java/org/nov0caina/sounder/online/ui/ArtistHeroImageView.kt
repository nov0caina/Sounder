/*
 * Copyright (c) 2026 Auxio Project
 * ArtistHeroImageView.kt is part of Auxio / Sounder.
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

package org.nov0caina.sounder.online.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.ColorUtils
import com.google.android.material.R as MR
import org.nov0caina.sounder.util.getAttrColorCompat

/**
 * An [AppCompatImageView] for the artist hero banner that preserves crisp facial details in the center
 * while softly feathering the top and bottom perimeters into the surface background using cached
 * scrim shaders without offscreen saveLayer passes.
 */
class ArtistHeroImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {

    private val topScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bottomScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var surfaceColor: Int = context.getAttrColorCompat(MR.attr.colorSurface).defaultColor
    private var topFadeHeight = 0f
    private var bottomFadeStart = 0f
    private var lastWidth = 0
    private var lastHeight = 0

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        surfaceColor = context.getAttrColorCompat(MR.attr.colorSurface).defaultColor
        lastWidth = 0
        lastHeight = 0
        updateScrims(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateScrims(w, h)
    }

    private fun updateScrims(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        lastWidth = w
        lastHeight = h

        val hFloat = h.toFloat()
        val fadePx = 44f * resources.displayMetrics.density
        val clampedTop = fadePx.coerceIn(hFloat * 0.1f, hFloat * 0.35f)
        val clampedBottomStart = (hFloat - fadePx).coerceIn(hFloat * 0.55f, hFloat * 0.85f)
        topFadeHeight = clampedTop
        bottomFadeStart = clampedBottomStart

        val transparentSurface = ColorUtils.setAlphaComponent(surfaceColor, 0)
        topScrimPaint.shader =
            LinearGradient(
                0f,
                0f,
                0f,
                clampedTop,
                surfaceColor,
                transparentSurface,
                Shader.TileMode.CLAMP,
            )
        bottomScrimPaint.shader =
            LinearGradient(
                0f,
                clampedBottomStart,
                0f,
                hFloat,
                transparentSurface,
                surfaceColor,
                Shader.TileMode.CLAMP,
            )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (topScrimPaint.shader == null || lastWidth != width || lastHeight != height) {
            updateScrims(width, height)
        }

        canvas.drawRect(0f, 0f, w, topFadeHeight, topScrimPaint)
        canvas.drawRect(0f, bottomFadeStart, w, h, bottomScrimPaint)
    }
}
