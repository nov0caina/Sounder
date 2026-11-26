package org.nov0caina.sounder.ui

import android.view.View

/** Contract for fragments/tabs that can smoothly scroll back to top on pill/tab/toolbar actions. */
interface ScrollableToTop {
    fun scrollToTop()

    /** Optional active scrollable child view for shared pill attachment (e.g. ViewPager2 pages). */
    fun getScrollTargetView(): View? = null
}
