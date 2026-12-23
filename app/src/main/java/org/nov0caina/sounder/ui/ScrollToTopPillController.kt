package org.nov0caina.sounder.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.core.view.isInvisible
import androidx.core.widget.NestedScrollView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import org.nov0caina.sounder.R
import org.nov0caina.sounder.util.scale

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

    private val springForces =
        createPillSpringForces(
            spatialTemplate = Spatial.DEFAULT.resolve(pillView.context),
            alphaTemplate = Effect.FAST.resolve(pillView.context),
        )

    private val scaleAnim: SpringAnimation by lazy {
        SpringAnimation(FloatValueHolder(HIDDEN_SCALE)).apply {
            spring = springForces.scale
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE)
            addUpdateListener { _, value, _ -> pillView.scale = value }
            addEndListener { _, canceled, value, _ ->
                if (!canceled) pillView.scale = value
            }
        }
    }

    private val translateAnim: SpringAnimation by lazy {
        SpringAnimation(FloatValueHolder(hiddenTranslationYPx)).apply {
            spring = springForces.translation
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
            addUpdateListener { _, value, _ -> pillView.translationY = value }
        }
    }

    private val alphaAnim: SpringAnimation by lazy {
        SpringAnimation(FloatValueHolder(0f)).apply {
            spring = springForces.alpha
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA)
            addUpdateListener { _, value, _ ->
                pillView.alpha = value
                pillView.isInvisible = value <= 0.001f
            }
            addEndListener { _, canceled, value, _ ->
                if (!canceled) {
                    val finalAlpha = if (lastAnimatedVisibility) 1f else 0f
                    pillView.alpha = finalAlpha
                    pillView.isInvisible = !lastAnimatedVisibility
                } else {
                    pillView.isInvisible = value <= 0.001f
                }
            }
        }
    }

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
        (pillView.getTag(R.id.tag_spring_attach_listener) as? View.OnAttachStateChangeListener)?.let {
            pillView.removeOnAttachStateChangeListener(it)
            pillView.setTag(R.id.tag_spring_attach_listener, null)
        }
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

        val targetScale = if (visible) 1f else HIDDEN_SCALE
        val targetTranslateY = if (visible) 0f else hiddenTranslationYPx
        val targetAlpha = if (visible) 1f else 0f

        if (!animate) {
            cancelAnimations()
            pillView.alpha = targetAlpha
            pillView.scale = targetScale
            pillView.translationY = targetTranslateY
            pillView.isInvisible = !visible
            return
        }

        if (visible && pillView.isInvisible) {
            pillView.isInvisible = false
        }

        scaleAnim.apply {
            if (!isRunning) setStartValue(pillView.scale)
            animateToFinalPosition(targetScale)
        }
        translateAnim.apply {
            if (!isRunning) setStartValue(pillView.translationY)
            animateToFinalPosition(targetTranslateY)
        }
        alphaAnim.apply {
            if (!isRunning) setStartValue(pillView.alpha)
            animateToFinalPosition(targetAlpha)
        }
    }

    private fun cancelAnimations() {
        scaleAnim.cancel()
        translateAnim.cancel()
        alphaAnim.cancel()
    }

    private companion object {
        const val HIDDEN_SCALE = 0.90f
    }
}

internal data class PillSpringForces(
    val scale: SpringForce,
    val translation: SpringForce,
    val alpha: SpringForce,
)

internal fun createPillSpringForces(
    spatialTemplate: SpringForce,
    alphaTemplate: SpringForce,
): PillSpringForces {
    fun SpringForce.copyIsolated(): SpringForce =
        SpringForce().setStiffness(stiffness).setDampingRatio(dampingRatio)
    return PillSpringForces(
        scale = spatialTemplate.copyIsolated(),
        translation = spatialTemplate.copyIsolated(),
        alpha = alphaTemplate.copyIsolated(),
    )
}
