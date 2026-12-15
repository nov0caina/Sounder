/*
 * Copyright (c) 2022 Auxio Project
 * SelectionIndicatorAdapter.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.nov0caina.sounder.list.adapter

import android.view.View
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.musikr.Music
import timber.log.Timber as L

/**
 * A [PlayingIndicatorAdapter] that also supports indicating the selection status of a group of
 * items.
 *
 * @param diffCallback A [DiffUtil.ItemCallback] to compare list updates with.
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class SelectionIndicatorAdapter<T, VH : RecyclerView.ViewHolder>(
    diffCallback: DiffUtil.ItemCallback<T>
) : PlayingIndicatorAdapter<T, VH>(diffCallback) {
    private var selectedUids: Set<Music.UID> = emptySet()
    private var selectedNonMusic: Set<Any> = emptySet()

    override fun onBindViewHolder(holder: VH, position: Int, payloads: List<Any>) {
        super.onBindViewHolder(holder, position, payloads)
        if (holder is ViewHolder) {
            val item = currentList[position]
            val isSelected =
                if (item is Music) {
                    item.uid in selectedUids
                } else {
                    item != null && item in selectedNonMusic
                }
            holder.updateSelectionIndicator(isSelected)
        }
    }

    /**
     * Update the list of selected items.
     *
     * @param items A set of selected [T] items.
     */
    fun setSelected(items: Set<T>) {
        if (items.isEmpty() && selectedUids.isEmpty() && selectedNonMusic.isEmpty()) {
            return
        }
        val oldSelectedUids = selectedUids
        val oldNonMusic = selectedNonMusic
        val (newSelectedUids, newNonMusic) = IndicatorDiffHelper.buildSelectionKeys(items)
        if (newSelectedUids == oldSelectedUids && newNonMusic == oldNonMusic) {
            // Nothing to do.
            return
        }
        L.d("Updating selection [old=${oldSelectedUids.size} new=${newSelectedUids.size}]")

        selectedUids = newSelectedUids
        selectedNonMusic = newNonMusic
        val toggled = IndicatorDiffHelper.findToggledSelectionPositions(
            currentList,
            oldSelectedUids,
            newSelectedUids,
        )
        for (pos in toggled) {
            notifyItemChanged(pos, PAYLOAD_SELECTION_INDICATOR_CHANGED)
        }
    }

    /** A [PlayingIndicatorAdapter.ViewHolder] that can display a selection indicator. */
    abstract class ViewHolder(root: View) : PlayingIndicatorAdapter.ViewHolder(root) {
        /**
         * Update the selection indicator within this [PlayingIndicatorAdapter.ViewHolder].
         *
         * @param isSelected Whether this [PlayingIndicatorAdapter.ViewHolder] is selected.
         */
        abstract fun updateSelectionIndicator(isSelected: Boolean)
    }

    private companion object {
        val PAYLOAD_SELECTION_INDICATOR_CHANGED = Any()
    }
}
