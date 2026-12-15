/*
 * Copyright (c) 2024 Auxio Project
 * WidgetBitmapTransformation.kt is part of Auxio.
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
 
package org.nov0caina.sounder.widgets

import android.content.res.Resources
import android.graphics.Bitmap
import androidx.core.graphics.scale
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.sqrt

class WidgetBitmapTransformation(reduce: Float) : Transformation() {
    private val metrics = Resources.getSystem().displayMetrics
    private val sw = metrics.widthPixels
    private val sh = metrics.heightPixels
    // Cap memory usage at 1.5 times the size of the display
    // 1.5 * 4 bytes/pixel * w * h ==> 6 * w * h
    // https://cs.android.com/android/platform/superproject/main/+/main:frameworks/base/services/appwidget/java/com/android/server/appwidget/AppWidgetServiceImpl.java
    // Of course since OEMs randomly patch this check, we give a lot of slack.
    private val maxBitmapArea = (1.5 * sw * sh / reduce).toInt()

    override val cacheKey: String
        get() = "WidgetBitmapTransformation:${maxBitmapArea}"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val target = computeTargetDimensions(input.width, input.height, maxBitmapArea) ?: return input
        return input.scale(target.first, target.second)
    }

    internal companion object {
        fun computeTargetDimensions(
            width: Int,
            height: Int,
            maxArea: Int,
        ): Pair<Int, Int>? {
            if (width <= 0 || height <= 0 || maxArea <= 0) return null
            val inputArea = width.toLong() * height.toLong()
            if (inputArea <= maxArea.toLong()) return null
            val scale = sqrt(maxArea.toDouble() / inputArea.toDouble())
            val newWidth = (width * scale).toInt().coerceAtLeast(1)
            val newHeight = (height * scale).toInt().coerceAtLeast(1)
            return newWidth to newHeight
        }
    }
}
