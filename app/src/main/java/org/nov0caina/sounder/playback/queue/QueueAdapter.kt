/*
 * Copyright (c) 2021 Auxio Project
 * QueueAdapter.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import kotlin.math.max
import kotlin.math.min
import org.nov0caina.sounder.databinding.ItemEditableSongBinding
import org.nov0caina.sounder.list.EditClickListListener
import org.nov0caina.sounder.list.adapter.FlexibleListAdapter
import org.nov0caina.sounder.list.adapter.PlayingIndicatorAdapter
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.list.recycler.MaterialDragCallback
import org.nov0caina.sounder.list.recycler.SongViewHolder
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.util.context
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.inflater
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Pure-JVM helper for active-index tracking during local queue drags and narrow invalidation
 * bounds in [QueueAdapter].
 */
internal object QueuePositionPolicy {
    fun remapActiveIndexOnMove(activeIndex: Int, from: Int, to: Int): Int =
        when {
            activeIndex == from -> to
            from < activeIndex && to >= activeIndex -> activeIndex - 1
            from > activeIndex && to <= activeIndex -> activeIndex + 1
            else -> activeIndex
        }

    fun computeInvalidationRange(
        lastIndex: Int,
        newIndex: Int,
        wasPlaying: Boolean,
        isPlaying: Boolean,
        itemCount: Int,
    ): IntRange? {
        if (itemCount <= 0) return null
        if (lastIndex == newIndex && wasPlaying == isPlaying) return null
        if (lastIndex == newIndex) {
            return if (newIndex in 0 until itemCount) newIndex..newIndex else null
        }
        val clampedOld = lastIndex.coerceIn(0, itemCount - 1)
        val clampedNew = newIndex.coerceIn(0, itemCount - 1)
        return min(clampedOld, clampedNew)..max(clampedOld, clampedNew)
    }
}

/**
 * A [RecyclerView.Adapter] that shows an editable list of queue items.
 *
 * @param listener A [EditClickListListener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class QueueAdapter(private val listener: EditClickListListener<Song>) :
    FlexibleListAdapter<Song, QueueSongViewHolder>(QueueSongViewHolder.DIFF_CALLBACK) {
    // Since PlayingIndicator adapter relies on an item value, we cannot use it for this
    // adapter, as one item can appear at several points in the UI. Use a similar implementation
    // with an index value instead.
    private var currentIndex = 0
    private var isPlaying = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        QueueSongViewHolder.from(parent)

    override fun onBindViewHolder(holder: QueueSongViewHolder, position: Int) =
        throw IllegalStateException()

    override fun onBindViewHolder(
        viewHolder: QueueSongViewHolder,
        position: Int,
        payload: List<Any>,
    ) {
        if (payload.isEmpty()) {
            viewHolder.bind(getItem(position), listener)
        }

        viewHolder.isFuture = position > currentIndex
        viewHolder.updatePlayingIndicator(position == currentIndex, isPlaying)
    }

    /**
     * Perform an immediate local reorder during active drag-and-drop while keeping [currentIndex]
     * and past/future styling synchronized until drop commit.
     */
    fun moveItemLocally(from: Int, to: Int): Boolean {
        if (from == to || from !in currentList.indices || to !in currentList.indices) {
            return false
        }
        val reordered = currentList.toMutableList()
        val moved = reordered.removeAt(from)
        reordered.add(to, moved)

        val oldActive = currentIndex
        val newActive = QueuePositionPolicy.remapActiveIndexOnMove(oldActive, from, to)
        currentIndex = newActive

        update(reordered, UpdateInstructions.Move(from, to))

        if (itemCount > 0 && (oldActive != newActive || (from > oldActive) != (to > oldActive))) {
            val minAffected = minOf(from, to, oldActive, newActive).coerceIn(0, itemCount - 1)
            val maxAffected = maxOf(from, to, oldActive, newActive).coerceIn(0, itemCount - 1)
            notifyItemRangeChanged(minAffected, maxAffected - minAffected + 1, PAYLOAD_UPDATE_POSITION)
        }
        return true
    }

    /**
     * Set the position of the currently playing item in the queue. This will mark the item as
     * playing and any previous items as played.
     *
     * @param index The position of the currently playing item in the queue.
     * @param isPlaying Whether playback is ongoing or paused.
     */
    fun setPosition(index: Int, isPlaying: Boolean) {
        val lastIndex = currentIndex
        val wasPlaying = this.isPlaying
        val range =
            QueuePositionPolicy.computeInvalidationRange(
                lastIndex = lastIndex,
                newIndex = index,
                wasPlaying = wasPlaying,
                isPlaying = isPlaying,
                itemCount = itemCount,
            )

        currentIndex = index
        this.isPlaying = isPlaying

        if (range == null) return

        L.d("Updating queue position range $range (index=$index, isPlaying=$isPlaying)")
        if (range.first == range.last) {
            notifyItemChanged(range.first, PAYLOAD_UPDATE_POSITION)
        } else {
            notifyItemRangeChanged(range.first, range.last - range.first + 1, PAYLOAD_UPDATE_POSITION)
        }
    }

    private companion object {
        val PAYLOAD_UPDATE_POSITION = Any()
    }
}

/**
 * A [PlayingIndicatorAdapter.ViewHolder] that displays an queue [Song] which can be re-ordered and
 * removed. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class QueueSongViewHolder private constructor(private val binding: ItemEditableSongBinding) :
    PlayingIndicatorAdapter.ViewHolder(binding.root), MaterialDragCallback.ViewHolder {
    override val enabled = true
    override val root = binding.root
    override val body = binding.body
    override val delete = binding.background
    override val liftableBackground =
        MaterialShapeDrawable.createWithElevationOverlay(binding.root.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHighest)
            alpha = 0
        }

    override val roundableBackground: Drawable =
        MaterialShapeDrawable.createWithElevationOverlay(binding.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
        }

    /**
     * Whether this ViewHolder should be full-opacity to represent a future item, or greyed out to
     * represent a past item. True if former, false if latter.
     */
    var isFuture: Boolean
        get() = binding.songAlbumCover.isEnabled
        set(value) {
            binding.songAlbumCover.isEnabled = value
            binding.songName.isEnabled = value
            binding.songInfo.isEnabled = value
        }

    init {
        binding.body.background = LayerDrawable(arrayOf(roundableBackground, liftableBackground))
    }

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener A [EditClickListListener] to bind interactions to.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun bind(song: Song, listener: EditClickListListener<Song>) {
        listener.bind(song, this, body, binding.songDragHandle)
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)
        binding.songInfo.text = song.artists.resolveNames(binding.context)
        // Not swiping this ViewHolder if it's being re-bound, ensure that the background is
        // not visible. See QueueDragCallback for why this is done.
        binding.background.isInvisible = true
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.interactBody.isSelected = isActive
        binding.songAlbumCover.setPlaying(isPlaying)
    }

    companion object {
        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            QueueSongViewHolder(
                ItemEditableSongBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK = SongViewHolder.DIFF_CALLBACK
    }
}
