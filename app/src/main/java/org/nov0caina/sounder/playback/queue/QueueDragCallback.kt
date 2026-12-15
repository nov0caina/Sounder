/*
 * Copyright (c) 2021 Auxio Project
 * QueueDragCallback.kt is part of Auxio.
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

package org.nov0caina.sounder.playback.queue

import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.nov0caina.sounder.list.recycler.MaterialDragCallback

/**
 * A highly customized [ItemTouchHelper.Callback] that enables reordering and swipe-to-dismiss
 * in the queue UI. Only upcoming tracks (`position > currentIndex`) can be swiped to dismiss,
 * keeping the currently playing track securely locked in place. Reorders update locally during drag
 * and commit once on drop in [clearView].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class QueueDragCallback(
    private val queueModel: QueueViewModel,
    private val onDragStart: () -> Unit = {},
    private val onLocalMove: (from: Int, to: Int) -> Boolean = { _, _ -> false },
    private val onDragEnd: (startPos: Int, endPos: Int) -> Unit = { _, _ -> },
) : MaterialDragCallback() {

    private var dragStartPos = RecyclerView.NO_POSITION
    private var dragCurrentPos = RecyclerView.NO_POSITION

    override fun getMovementFlags(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
    ): Int {
        if (viewHolder !is ViewHolder || !viewHolder.enabled) {
            return 0
        }
        val dragFlags = ItemTouchHelper.UP or ItemTouchHelper.DOWN
        val position = viewHolder.bindingAdapterPosition
        val currentIndex = queueModel.index.value
        // Only upcoming tracks (position > currentIndex) can be swiped to dismiss.
        // The currently playing track (position == currentIndex) and past tracks cannot be dismissed.
        val swipeFlags = if (position != RecyclerView.NO_POSITION && position > currentIndex) {
            ItemTouchHelper.START
        } else {
            0
        }
        return makeMovementFlags(dragFlags, swipeFlags)
    }

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        super.onSelectedChanged(viewHolder, actionState)
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
            val pos = viewHolder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                dragStartPos = pos
                dragCurrentPos = pos
                onDragStart()
            }
        }
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean {
        val from = viewHolder.bindingAdapterPosition
        val to = target.bindingAdapterPosition
        if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) {
            return false
        }
        if (dragStartPos == RecyclerView.NO_POSITION) {
            dragStartPos = from
            dragCurrentPos = from
            onDragStart()
        }
        return if (onLocalMove(from, to)) {
            dragCurrentPos = to
            true
        } else {
            false
        }
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        val start = dragStartPos
        val end = dragCurrentPos
        dragStartPos = RecyclerView.NO_POSITION
        dragCurrentPos = RecyclerView.NO_POSITION
        if (start != RecyclerView.NO_POSITION) {
            onDragEnd(start, end)
        }
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        queueModel.removeQueueDataItem(viewHolder.bindingAdapterPosition)
    }
}
