package org.nov0caina.sounder.ui

import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import kotlin.math.abs

/**
 * Smart smooth scroll helpers that keep return-to-top animations bounded and fluid even on
 * 500+ item lists while cancelling active flings and re-expanding collapsing headers.
 */
object SmartScrollToTop {
    const val DEEP_LIST_THRESHOLD = 18
    const val JUMP_NEAR_TOP_INDEX = 15

    internal fun resolveJumpPositionForTop(firstVisiblePosition: Int): Int? =
        if (firstVisiblePosition > DEEP_LIST_THRESHOLD) JUMP_NEAR_TOP_INDEX else null

    internal fun resolveJumpPositionForIndex(
        firstVisiblePosition: Int,
        targetIndex: Int,
        itemCount: Int,
    ): Int? {
        if (itemCount <= 0 || targetIndex !in 0 until itemCount || firstVisiblePosition < 0) {
            return null
        }
        if (abs(firstVisiblePosition - targetIndex) <= DEEP_LIST_THRESHOLD) {
            return null
        }
        return if (firstVisiblePosition > targetIndex) {
            (targetIndex + JUMP_NEAR_TOP_INDEX).coerceAtMost(itemCount - 1)
        } else {
            (targetIndex - JUMP_NEAR_TOP_INDEX).coerceAtLeast(0)
        }
    }

    fun scrollRecyclerToTop(
        recyclerView: RecyclerView,
        appBarLayout: AppBarLayout? = null,
    ) {
        recyclerView.stopScroll()
        val firstVisible =
            (recyclerView.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()
                ?: RecyclerView.NO_POSITION
        val jumpPos = resolveJumpPositionForTop(firstVisible)
        if (jumpPos != null) {
            recyclerView.scrollToPosition(jumpPos)
            recyclerView.post { recyclerView.smoothScrollToPosition(0) }
        } else {
            recyclerView.smoothScrollToPosition(0)
        }
        appBarLayout?.setExpanded(true, true)
    }

    fun scrollNestedToTop(
        nestedScrollView: NestedScrollView,
        appBarLayout: AppBarLayout? = null,
    ) {
        nestedScrollView.stopNestedScroll()
        nestedScrollView.smoothScrollTo(0, 0)
        appBarLayout?.setExpanded(true, true)
    }

    fun scrollRecyclerToIndex(
        recyclerView: RecyclerView,
        targetIndex: Int,
    ) {
        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (targetIndex !in 0 until itemCount) return
        recyclerView.stopScroll()
        val firstVisible =
            (recyclerView.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()
                ?: RecyclerView.NO_POSITION
        val jumpPos = resolveJumpPositionForIndex(firstVisible, targetIndex, itemCount)
        if (jumpPos != null) {
            recyclerView.scrollToPosition(jumpPos)
            recyclerView.post { recyclerView.smoothScrollToPosition(targetIndex) }
        } else {
            recyclerView.smoothScrollToPosition(targetIndex)
        }
    }
}
