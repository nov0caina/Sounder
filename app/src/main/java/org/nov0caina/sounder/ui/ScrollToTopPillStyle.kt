package org.nov0caina.sounder.ui

import android.content.res.ColorStateList
import android.os.Build
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/**
 * Pure-JVM and runtime styling helper for the floating translucent frosted-glass capsule used by
 * the Back-to-Top pill and the Queue "Now playing" jump pill.
 */
object ScrollToTopPillStyle {
    internal data class FrostedPillColors(
        val backgroundColor: Int,
        val strokeColor: Int,
        val rippleColor: Int,
        val spotShadowColor: Int,
        val ambientShadowColor: Int,
    )

    internal fun computeFrostedPillColors(
        surfaceColor: Int,
        onSurfaceColor: Int,
        primaryColor: Int,
    ): FrostedPillColors {
        val isLight = isLightSurface(surfaceColor)
        return if (isLight) {
            FrostedPillColors(
                backgroundColor = withAlpha(surfaceColor, 224),
                strokeColor = withAlpha(onSurfaceColor, 34),
                rippleColor = withAlpha(primaryColor, 36),
                spotShadowColor = withAlpha(onSurfaceColor, 56),
                ambientShadowColor = withAlpha(onSurfaceColor, 24),
            )
        } else {
            val liftedGlass = blendRgb(surfaceColor, onSurfaceColor, 0.08f)
            FrostedPillColors(
                backgroundColor = withAlpha(liftedGlass, 214),
                strokeColor = withAlpha(onSurfaceColor, 48),
                rippleColor = withAlpha(primaryColor, 46),
                spotShadowColor = withAlpha(0xFF000000.toInt(), 160),
                ambientShadowColor = withAlpha(0xFF000000.toInt(), 96),
            )
        }
    }

    fun applyFrostedGlass(button: MaterialButton) {
        val surfaceColor =
            MaterialColors.getColor(
                button,
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                0xFFFFFFFF.toInt(),
            )
        val onSurfaceColor =
            MaterialColors.getColor(
                button,
                com.google.android.material.R.attr.colorOnSurface,
                0xFF0F172A.toInt(),
            )
        val primaryColor =
            MaterialColors.getColor(
                button,
                androidx.appcompat.R.attr.colorPrimary,
                0xFF0D9488.toInt(),
            )

        val colors = computeFrostedPillColors(surfaceColor, onSurfaceColor, primaryColor)
        val strokePx = (1f * button.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

        button.backgroundTintList = ColorStateList.valueOf(colors.backgroundColor)
        button.strokeColor = ColorStateList.valueOf(colors.strokeColor)
        button.strokeWidth = strokePx
        button.rippleColor = ColorStateList.valueOf(colors.rippleColor)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            button.outlineSpotShadowColor = colors.spotShadowColor
            button.outlineAmbientShadowColor = colors.ambientShadowColor
        }
    }

    private fun isLightSurface(color: Int): Boolean {
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luma > 128.0
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        val clamped = alpha.coerceIn(0, 255)
        return (clamped shl 24) or (color and 0x00FFFFFF)
    }

    private fun blendRgb(baseColor: Int, overlayColor: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val inv = 1f - t
        val r = (((baseColor ushr 16) and 0xFF) * inv + ((overlayColor ushr 16) and 0xFF) * t).roundToInt().coerceIn(0, 255)
        val g = (((baseColor ushr 8) and 0xFF) * inv + ((overlayColor ushr 8) and 0xFF) * t).roundToInt().coerceIn(0, 255)
        val b = ((baseColor and 0xFF) * inv + (overlayColor and 0xFF) * t).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
