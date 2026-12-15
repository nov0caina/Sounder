package org.nov0caina.sounder.online.lyrics

import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.R as AR
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import org.nov0caina.sounder.databinding.ItemLyricLineBinding
import org.nov0caina.sounder.online.model.LrcLine
import org.nov0caina.sounder.util.getAttrColorCompat

class LyricLineAdapter(
    private val onLineClick: (Int, LrcLine) -> Unit
) : RecyclerView.Adapter<LyricLineAdapter.ViewHolder>() {

    private var lines: List<LrcLine> = emptyList()
    private var activeTextColor: ColorStateList? = null
    private var inactiveTextColor: ColorStateList? = null

    var activeIndex: Int = -1
        private set

    fun submitList(newLines: List<LrcLine>) {
        lines = newLines
        activeIndex = -1
        notifyDataSetChanged()
    }

    fun setActiveLine(index: Int): Boolean {
        if (index == activeIndex || index !in lines.indices) return false
        val oldIndex = activeIndex
        activeIndex = index
        if (oldIndex in lines.indices) {
            notifyItemChanged(oldIndex, PAYLOAD_ACTIVE_STATE)
        }
        notifyItemChanged(activeIndex, PAYLOAD_ACTIVE_STATE)
        return true
    }

    fun getLine(position: Int): LrcLine? = lines.getOrNull(position)

    override fun getItemCount(): Int = lines.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        if (activeTextColor == null || inactiveTextColor == null) {
            val ctx = parent.context
            activeTextColor = ctx.getAttrColorCompat(AR.attr.colorPrimary)
            inactiveTextColor = ctx.getAttrColorCompat(MR.attr.colorOnSurface)
        }
        val binding =
            ItemLyricLineBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(lines[position], position == activeIndex)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty()) {
            holder.applyActiveVisuals(isActive = position == activeIndex, animate = true)
        } else {
            holder.bind(lines[position], isActive = position == activeIndex)
        }
    }

    inner class ViewHolder(
        private val binding: ItemLyricLineBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            // Keep constant font size to avoid multi-line TextView reflow when active line changes;
            // emphasis uses GPU scaleX/scaleY anchored to the reading start edge.
            binding.lyricLineText.setTextSize(TypedValue.COMPLEX_UNIT_SP, BASE_TEXT_SIZE_SP)
            binding.lyricLineText.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                v.pivotX =
                    if (v.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                        v.width.toFloat()
                    } else {
                        0f
                    }
                v.pivotY = v.height * 0.5f
            }
            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION && pos in lines.indices) {
                    onLineClick(pos, lines[pos])
                }
            }
        }

        fun bind(line: LrcLine, isActive: Boolean) {
            binding.lyricLineText.text = line.text
            applyActiveVisuals(isActive = isActive, animate = false)
        }

        fun applyActiveVisuals(isActive: Boolean, animate: Boolean) {
            val textView = binding.lyricLineText
            val color = if (isActive) activeTextColor else inactiveTextColor
            if (color != null) {
                textView.setTextColor(color)
            }

            val targetScale = if (isActive) ACTIVE_SCALE else INACTIVE_SCALE
            val targetAlpha = if (isActive) 1.0f else INACTIVE_ALPHA

            textView.animate().cancel()
            if (animate) {
                textView
                    .animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .alpha(targetAlpha)
                    .setDuration(SCALE_ANIM_MS)
                    .start()
            } else {
                textView.scaleX = targetScale
                textView.scaleY = targetScale
                textView.alpha = targetAlpha
            }
        }
    }

    private companion object {
        const val BASE_TEXT_SIZE_SP = 18f
        const val ACTIVE_SCALE = 1.08f
        const val INACTIVE_SCALE = 0.90f
        const val INACTIVE_ALPHA = 0.45f
        const val SCALE_ANIM_MS = 160L
        val PAYLOAD_ACTIVE_STATE = Any()
    }
}

