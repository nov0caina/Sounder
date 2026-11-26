package org.nov0caina.sounder.ui

/**
 * Pure-JVM state machine governing scroll-up-reveal visibility for the top-centered Back-to-Top
 * pill. Reveals only after scrolling past [revealOffsetMultiplier] * viewportHeight and showing
 * deliberate upward scroll intent, hiding on downward scroll, near the top, tap, or suppression.
 */
class ScrollToTopVisibilityPolicy(
    private val revealOffsetMultiplier: Float = 1.5f,
    private val topHideOffsetMultiplier: Float = 0.5f,
    private val upwardRevealSlopPx: Int = 72,
    private val downwardHideSlopPx: Int = 48,
) {
    var isVisible: Boolean = false
        private set

    var isSuppressed: Boolean = false
        private set

    private var upwardAccumulatedPx: Int = 0
    private var downwardAccumulatedPx: Int = 0

    fun onScroll(offsetPx: Int, dy: Int, viewportHeightPx: Int): Boolean {
        if (viewportHeightPx <= 0) {
            return isVisible
        }
        val topHideThreshold = (viewportHeightPx * topHideOffsetMultiplier).toInt()
        if (isSuppressed || offsetPx < topHideThreshold) {
            upwardAccumulatedPx = 0
            downwardAccumulatedPx = 0
            isVisible = false
            return false
        }

        if (dy < 0) {
            upwardAccumulatedPx += -dy
            downwardAccumulatedPx = 0
            val revealThreshold = (viewportHeightPx * revealOffsetMultiplier).toInt()
            if (!isVisible && offsetPx >= revealThreshold && upwardAccumulatedPx >= upwardRevealSlopPx) {
                isVisible = true
            }
        } else if (dy > 0) {
            downwardAccumulatedPx += dy
            upwardAccumulatedPx = 0
            if (isVisible && downwardAccumulatedPx >= downwardHideSlopPx) {
                isVisible = false
            }
        }
        return isVisible
    }

    fun setSuppressed(suppressed: Boolean): Boolean {
        isSuppressed = suppressed
        if (suppressed) {
            upwardAccumulatedPx = 0
            downwardAccumulatedPx = 0
            isVisible = false
        }
        return isVisible
    }

    fun onPillTapped(): Boolean {
        upwardAccumulatedPx = 0
        downwardAccumulatedPx = 0
        isVisible = false
        return false
    }

    fun reset(): Boolean {
        upwardAccumulatedPx = 0
        downwardAccumulatedPx = 0
        isVisible = false
        return false
    }
}
