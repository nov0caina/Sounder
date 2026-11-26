package org.nov0caina.sounder.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.core.view.isInvisible
import androidx.core.widget.NestedScrollView
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

/**
 * Spring-animated controller for the top-centered Back-to-Top floating pill. Supports attaching
 * cleanly to either [RecyclerView] or [NestedScrollView] and swapping targets dynamically across
 * tabs or filters.
 */
class ScrollToTopPillController(
    private val pillView: View,
    private val onScrollToTop: () -> Unit,
) {
    private val density = pillView.resources.displayMetrics.density
    private val hiddenTranslationYPx = -20f * density
    private val policy =
        ScrollToTopVisibilityPolicy(
            upwardRevealSlopPx = (24f * density).toInt().coerceAtLeast(1),
            downwardHideSlopPx = (16f * density).toInt().coerceAtLeast(1),
        )

    private var attachedRecycler: RecyclerView? = null
    private var attachedNested: NestedScrollView? = null
    private var manageNestedListener: Boolean = false
    private var lastAnimatedVisibility: Boolean = false

    private var scaleAnim: SpringAnimation? = null
    private var translateAnim: SpringAnimation? = null
    private var alphaAnim: SpringAnimation? = null

    private val recyclerScrollListener =
        object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val offset = recyclerView.computeVerticalScrollOffset()
                val visible = policy.onScroll(offset, dy, recyclerView.height)
                updatePillVisibility(visible, animate = true)
            }
        }

    init {
        (pillView as? MaterialButton)?.let { ScrollToTopPillStyle.applyFrostedGlass(it) }
        pillView.apply {
            alpha = 0f
            scaleX = HIDDEN_SCALE
            scaleY = HIDDEN_SCALE
            translationY = hiddenTranslationYPx
            isInvisible = true
            isClickable = false
            attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
            setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val visible = policy.onPillTapped()
                updatePillVisibility(visible, animate = true)
                onScrollToTop()
            }
        }
    }

    fun attachScrollTarget(
        view: View?,
        extraNestedListener: NestedScrollView.OnScrollChangeListener? = null,
    ) {
        when (view) {
            is RecyclerView -> attachRecyclerView(view)
            is NestedScrollView -> attachNestedScrollView(view, extraNestedListener)
            else -> {
                detachCurrentTarget()
                reset()
            }
        }
    }

    fun attachRecyclerView(recyclerView: RecyclerView) {
        if (attachedRecycler === recyclerView) return
        detachCurrentTarget()
        attachedRecycler = recyclerView
        recyclerView.addOnScrollListener(recyclerScrollListener)
        reset()
    }

    fun attachNestedScrollView(
        nestedScrollView: NestedScrollView,
        extraListener: NestedScrollView.OnScrollChangeListener? = null,
    ) {
        if (attachedNested === nestedScrollView && extraListener == null) return
        detachCurrentTarget()
        attachedNested = nestedScrollView
        manageNestedListener = true
        nestedScrollView.setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { v, scrollX, scrollY, oldScrollX, oldScrollY ->
                onNestedScrollChanged(scrollY, oldScrollY, v.height)
                extraListener?.onScrollChange(v, scrollX, scrollY, oldScrollX, oldScrollY)
            }
        )
        reset()
    }

    fun onNestedScrollChanged(scrollY: Int, oldScrollY: Int, viewportHeight: Int) {
        val visible = policy.onScroll(scrollY, scrollY - oldScrollY, viewportHeight)
        updatePillVisibility(visible, animate = true)
    }

    fun setSuppressed(suppressed: Boolean) {
        val visible = policy.setSuppressed(suppressed)
        updatePillVisibility(visible, animate = !suppressed)
    }

    fun reset() {
        val visible = policy.reset()
        updatePillVisibility(visible, animate = false)
    }

    fun detach() {
        detachCurrentTarget()
        cancelAnimations()
        pillView.setOnClickListener(null)
        pillView.setOnTouchListener(null)
        pillView.cancelScaleSpring(resetScale = true)
    }

    private fun detachCurrentTarget() {
        attachedRecycler?.removeOnScrollListener(recyclerScrollListener)
        attachedRecycler = null
        if (manageNestedListener) {
            attachedNested?.setOnScrollChangeListener(
                null as NestedScrollView.OnScrollChangeListener?
            )
        }
        attachedNested = null
        manageNestedListener = false
    }

    private fun updatePillVisibility(visible: Boolean, animate: Boolean) {
        if (visible == lastAnimatedVisibility && (visible || pillView.isInvisible)) {
            pillView.isClickable = visible
            return
        }
        lastAnimatedVisibility = visible
        pillView.isClickable = visible
        cancelAnimations()

        if (!animate) {
            pillView.alpha = if (visible) 1f else 0f
            pillView.scaleX = if (visible) 1f else HIDDEN_SCALE
            pillView.scaleY = if (visible) 1f else HIDDEN_SCALE
            pillView.translationY = if (visible) 0f else hiddenTranslationYPx
            pillView.isInvisible = !visible
            return
        }

        if (visible && pillView.isInvisible) {
            pillView.isInvisible = false
        }
        scaleAnim =
            Spatial.DEFAULT.scale(
                pillView,
                if (visible) 1f else HIDDEN_SCALE,
                jumpOnCancellation = false,
            )
        translateAnim =
            Spatial.DEFAULT.translateY(
                pillView,
                if (visible) 0f else hiddenTranslationYPx,
                jumpOnCancellation = false,
            )
        alphaAnim =
            Effect.FAST.alpha(
                pillView,
                if (visible) 1f else 0f,
                jumpOnCancellation = false,
            )
    }

    private fun cancelAnimations() {
        scaleAnim?.cancel()
        scaleAnim = null
        translateAnim?.cancel()
        translateAnim = null
        alphaAnim?.cancel()
        alphaAnim = null
    }

    private companion object {
        const val HIDDEN_SCALE = 0.90f
    }
}
