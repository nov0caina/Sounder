package org.nov0caina.sounder.ui

import android.content.res.Configuration
import android.content.res.Resources
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Computes responsive layout tiers and adaptive sizing from both available viewport width
 * and active system font scale (`effectiveWidthDp = screenWidthDp / max(1.0f, fontScale)`).
 */
data class ResponsiveLayoutMetrics(
    val screenWidthDp: Int,
    val fontScale: Float,
) {
    enum class Tier {
        REGULAR,
        TIGHT,
        COMPACT,
    }

    enum class QuickAccessLayoutMode {
        REGULAR_TWO_COLUMN,
        COMPACT_TWO_COLUMN,
        SINGLE_COLUMN,
    }

    val effectiveWidthDp: Float =
        screenWidthDp.coerceAtLeast(0).toFloat() / fontScale.coerceAtLeast(1.0f)

    val tier: Tier =
        when {
            effectiveWidthDp >= REGULAR_MIN_DP -> Tier.REGULAR
            effectiveWidthDp >= TIGHT_MIN_DP -> Tier.TIGHT
            else -> Tier.COMPACT
        }

    val isHeroActionsStacked: Boolean = effectiveWidthDp < REGULAR_MIN_DP

    val shouldStackDualButtons: Boolean = effectiveWidthDp < DUAL_BUTTON_STACK_THRESHOLD_DP

    val quickAccessMode: QuickAccessLayoutMode =
        when {
            effectiveWidthDp >= QUICK_ACCESS_TRAILING_PLAY_MIN_DP ->
                QuickAccessLayoutMode.REGULAR_TWO_COLUMN
            effectiveWidthDp >= TIGHT_MIN_DP -> QuickAccessLayoutMode.COMPACT_TWO_COLUMN
            else -> QuickAccessLayoutMode.SINGLE_COLUMN
        }

    val quickAccessSpanCount: Int =
        if (quickAccessMode == QuickAccessLayoutMode.SINGLE_COLUMN) 1 else 2

    val mediaGridSpanCount: Int = if (tier == Tier.REGULAR) 3 else 2

    val compactTwoColumnSpanCount: Int = if (tier == Tier.COMPACT) 1 else 2

    fun adaptiveSpanCount(minItemWidthDp: Int, maxSpans: Int): Int {
        val safeMax = maxSpans.coerceAtLeast(1)
        val safeMinItem = minItemWidthDp.coerceAtLeast(1)
        return floor(effectiveWidthDp / safeMinItem).toInt().coerceIn(1, safeMax)
    }

    fun quickPicksColumnWidthPx(parentWidthPx: Int, density: Float): Int {
        val safeDensity = density.coerceAtLeast(0.5f)
        val maxPx = (QUICK_PICKS_MAX_WIDTH_DP * safeDensity).roundToInt()
        val baseWidthPx =
            if (parentWidthPx > 0) {
                parentWidthPx
            } else {
                (screenWidthDp.coerceAtLeast(1) * safeDensity).roundToInt()
            }
        val proportionalPx = (baseWidthPx * QUICK_PICKS_VIEWPORT_FRACTION).roundToInt()
        return minOf(maxPx, proportionalPx).coerceAtLeast(1)
    }

    companion object {
        const val REGULAR_MIN_DP = 340f
        const val TIGHT_MIN_DP = 300f
        const val DUAL_BUTTON_STACK_THRESHOLD_DP = 320f
        const val QUICK_ACCESS_TRAILING_PLAY_MIN_DP = 460f
        const val QUICK_PICKS_MAX_WIDTH_DP = 320f
        const val QUICK_PICKS_VIEWPORT_FRACTION = 0.86f

        fun from(screenWidthDp: Int, fontScale: Float): ResponsiveLayoutMetrics =
            ResponsiveLayoutMetrics(screenWidthDp = screenWidthDp, fontScale = fontScale)

        fun from(resources: Resources): ResponsiveLayoutMetrics {
            val config = resources.configuration
            val metrics = resources.displayMetrics
            val rawWidthDp = config.screenWidthDp
            val resolvedWidthDp =
                if (rawWidthDp > 0 && rawWidthDp != Configuration.SCREEN_WIDTH_DP_UNDEFINED) {
                    rawWidthDp
                } else {
                    val density = metrics.density.coerceAtLeast(0.5f)
                    (metrics.widthPixels / density).roundToInt()
                }
            return from(screenWidthDp = resolvedWidthDp, fontScale = config.fontScale)
        }
    }
}
