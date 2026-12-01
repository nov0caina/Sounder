package org.nov0caina.sounder.ui

import android.content.Context
import android.graphics.Color
import androidx.annotation.ColorInt
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import kotlin.math.roundToInt

/**
 * Creates an animated Material 3 circular indeterminate progress drawable sized and tinted for
 * direct use as a [com.google.android.material.button.MaterialButton] icon.
 */
fun createButtonLoadingDrawable(
    context: Context,
    sizeDp: Int,
    @ColorInt indicatorColor: Int,
): IndeterminateDrawable<CircularProgressIndicatorSpec> {
    val density = context.resources.displayMetrics.density
    val spec =
        CircularProgressIndicatorSpec(
            context,
            null,
            0,
            com.google.android.material.R.style.Widget_Material3_CircularProgressIndicator_ExtraSmall,
        ).apply {
            indicatorSize = (sizeDp * density).roundToInt().coerceAtLeast(1)
            trackThickness = (2f * density).roundToInt().coerceAtLeast(2)
            indicatorInset = 0
            indicatorColors = intArrayOf(indicatorColor)
            trackColor = Color.TRANSPARENT
        }
    return IndeterminateDrawable.createCircularDrawable(context, spec).apply {
        setVisible(true, true)
    }
}
