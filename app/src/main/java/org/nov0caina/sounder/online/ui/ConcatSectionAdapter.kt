package org.nov0caina.sounder.online.ui

import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView

/**
 * Wraps a single section header, hero card, or nested horizontal carousel [view] as an atomic
 * item inside a vertical [androidx.recyclerview.widget.ConcatAdapter], taking zero slots and zero
 * space whenever hidden.
 */
internal class ConcatSectionAdapter(
    val view: View,
    initiallyVisible: Boolean = true,
    private val customViewType: Int = view.id.takeIf { it != View.NO_ID } ?: System.identityHashCode(view),
) : RecyclerView.Adapter<ConcatSectionAdapter.Holder>() {

    var visible: Boolean = initiallyVisible
        private set

    init {
        view.isVisible = initiallyVisible
    }

    fun setVisible(isVisible: Boolean) {
        view.isVisible = isVisible
        if (visible == isVisible) return
        visible = isVisible
        if (isVisible) {
            notifyItemInserted(0)
        } else {
            notifyItemRemoved(0)
        }
    }

    override fun getItemCount(): Int = if (visible) 1 else 0

    override fun getItemViewType(position: Int): Int = customViewType

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        (view.parent as? ViewGroup)?.removeView(view)
        val lp = view.layoutParams
        if (lp !is RecyclerView.LayoutParams) {
            val marginLp = lp as? ViewGroup.MarginLayoutParams
            view.layoutParams = RecyclerView.LayoutParams(
                lp?.width ?: ViewGroup.LayoutParams.MATCH_PARENT,
                lp?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (marginLp != null) {
                    setMargins(
                        marginLp.leftMargin,
                        marginLp.topMargin,
                        marginLp.rightMargin,
                        marginLp.bottomMargin,
                    )
                }
            }
        }
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = Unit

    class Holder(itemView: View) : RecyclerView.ViewHolder(itemView)
}
