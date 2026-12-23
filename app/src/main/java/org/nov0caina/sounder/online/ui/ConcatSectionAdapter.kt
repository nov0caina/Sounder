package org.nov0caina.sounder.online.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView

/**
 * Pure lifecycle state machine governing ownership of a single reusable section [content] across
 * distinct per-[RecyclerView.ViewHolder] wrapper containers [C].
 *
 * Guarantees that:
 * - Every `onCreateViewHolder` allocates a distinct container [C] without mutating [RecyclerView]
 *   child attachment behind `LayoutManager`'s back.
 * - `onBindViewHolder` transfers [content] strictly between adapter-owned containers [C].
 * - `onViewRecycled` / `onDetachedFromRecyclerView` cleanly release [content] from recycled slots.
 */
internal class ConcatSectionSlotController<C : Any, V : Any>(
    private val content: V,
    initiallyVisible: Boolean,
    private val getParent: (V) -> C?,
    private val detachFromParent: (V, C) -> Unit,
    private val attachToContainer: (V, C) -> Unit,
    private val setContentVisible: (V, Boolean) -> Unit,
) {
    var visible: Boolean = initiallyVisible
        private set

    var activeContainer: C? = null
        private set

    init {
        setContentVisible(content, initiallyVisible)
    }

    fun setVisible(
        isVisible: Boolean,
        onInserted: () -> Unit,
        onRemoved: () -> Unit,
    ) {
        setContentVisible(content, isVisible)
        if (visible == isVisible) return
        visible = isVisible
        if (isVisible) {
            onInserted()
        } else {
            onRemoved()
        }
    }

    fun bind(container: C) {
        val currentParent = getParent(content)
        if (currentParent != null && currentParent !== container) {
            detachFromParent(content, currentParent)
        }
        if (getParent(content) !== container) {
            attachToContainer(content, container)
        }
        activeContainer = container
        setContentVisible(content, visible)
    }

    fun recycle(container: C) {
        if (getParent(content) === container) {
            detachFromParent(content, container)
        }
        if (activeContainer === container) {
            activeContainer = null
        }
    }

    fun onFailedRecycle(container: C) {
        if (activeContainer === container) {
            activeContainer = null
        }
    }

    fun detachAll() {
        val currentParent = getParent(content)
        if (currentParent != null) {
            detachFromParent(content, currentParent)
        }
        activeContainer = null
    }
}

/**
 * Wraps a single section header, hero card, or nested horizontal carousel [view] as an atomic
 * item inside a vertical [androidx.recyclerview.widget.ConcatAdapter], taking zero slots and zero
 * space whenever hidden.
 *
 * Each [Holder] owns a distinct [FrameLayout] wrapper as its `itemView` so [RecyclerView] never
 * observes two `ViewHolder`s referencing the same attached `View` across scrap/cache transitions.
 */
internal class ConcatSectionAdapter(
    val view: View,
    initiallyVisible: Boolean = true,
    private val customViewType: Int = view.id.takeIf { it != View.NO_ID } ?: System.identityHashCode(view),
) : RecyclerView.Adapter<ConcatSectionAdapter.Holder>() {

    private val controller: ConcatSectionSlotController<ViewGroup, View>

    val visible: Boolean
        get() = controller.visible

    init {
        // Detach once from the off-screen XML inflation parent (never a RecyclerView) and normalize
        // layoutParams to FrameLayout.LayoutParams while preserving original margins (and allowing
        // callers such as HomeFeedFragment to update MarginLayoutParams dynamically at runtime).
        (view.parent as? ViewGroup)?.removeView(view)
        view.layoutParams = toFrameLayoutParams(view.layoutParams)

        controller = ConcatSectionSlotController(
            content = view,
            initiallyVisible = initiallyVisible,
            getParent = { v -> v.parent as? ViewGroup },
            detachFromParent = { v, parent -> parent.removeView(v) },
            attachToContainer = { v, container -> container.addView(v) },
            setContentVisible = { v, isVis -> v.isVisible = isVis },
        )
    }

    fun setVisible(isVisible: Boolean) {
        controller.setVisible(
            isVisible = isVisible,
            onInserted = { notifyItemInserted(0) },
            onRemoved = { notifyItemRemoved(0) },
        )
    }

    override fun getItemCount(): Int = if (visible) 1 else 0

    override fun getItemViewType(position: Int): Int = customViewType

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val container = FrameLayout(parent.context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        return Holder(container)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        controller.bind(holder.container)
    }

    override fun onViewRecycled(holder: Holder) {
        super.onViewRecycled(holder)
        controller.recycle(holder.container)
    }

    override fun onFailedToRecycleView(holder: Holder): Boolean {
        // Mark the holder non-recyclable AND avoid detaching `view` synchronously here:
        // 1) AndroidX ConcatAdapterController.onFailedToRecycleView() removes `holder` from
        //    mBinderLookup unconditionally before returning.
        // 2) Immediately afterward, RecyclerView$Recycler.recycleViewHolderInternal() checks
        //    `if (forceRecycle || holder.isRecyclable())`. Detaching an animated `view` here would
        //    clear `holder.container.hasTransientState()` back to false, flipping
        //    `holder.isRecyclable()` to true and caching an unbound holder in `mCachedViews`
        //    (which crashes later in ConcatAdapterController.onViewRecycled() or
        //    onViewAttachedToWindow() with "Cannot find wrapper for Holder...").
        // Setting `setIsRecyclable(false)` guarantees RecyclerView discards this wrapper holder;
        // the next `onBindViewHolder()` or `onDetachedFromRecyclerView()` cleanly transfers or
        // detaches `view` from the discarded container.
        holder.setIsRecyclable(false)
        controller.onFailedRecycle(holder.container)
        return false
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        controller.detachAll()
    }

    class Holder(val container: FrameLayout) : RecyclerView.ViewHolder(container)

    private companion object {
        fun toFrameLayoutParams(existing: ViewGroup.LayoutParams?): FrameLayout.LayoutParams {
            val width = existing?.width ?: ViewGroup.LayoutParams.MATCH_PARENT
            val height = existing?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
            val lp = FrameLayout.LayoutParams(width, height)
            val marginLp = existing as? ViewGroup.MarginLayoutParams
            if (marginLp != null) {
                lp.setMargins(
                    marginLp.leftMargin,
                    marginLp.topMargin,
                    marginLp.rightMargin,
                    marginLp.bottomMargin,
                )
                if (marginLp.isMarginRelative) {
                    lp.marginStart = marginLp.marginStart
                    lp.marginEnd = marginLp.marginEnd
                }
            }
            return lp
        }
    }
}
