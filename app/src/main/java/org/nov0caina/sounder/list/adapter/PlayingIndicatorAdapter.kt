/*
 * Copyright (c) 2021 Auxio Project
 * PlayingIndicatorAdapter.kt is part of Auxio.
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

/** Pure-Kotlin UID/position helper shared by indicator adapters and JVM unit tests. */
internal object IndicatorDiffHelper {
    val EMPTY_POSITIONS = IntArray(0)

    fun itemKey(item: Any?): Any? = (item as? Music)?.uid ?: item

    fun areSameItem(a: Any?, b: Any?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return if (a is Music && b is Music) a.uid == b.uid else a == b
    }

    fun findMatchingPositions(list: List<*>, key: Any?): IntArray {
        if (key == null || list.isEmpty()) return EMPTY_POSITIONS
        var first = -1
        var extra: MutableList<Int>? = null
        for (i in list.indices) {
            if (itemKey(list[i]) == key) {
                if (first < 0) {
                    first = i
                } else {
                    if (extra == null) {
                        extra = ArrayList<Int>(4).apply { add(first) }
                    }
                    extra.add(i)
                }
            }
        }
        return when {
            extra != null -> extra.toIntArray()
            first >= 0 -> intArrayOf(first)
            else -> EMPTY_POSITIONS
        }
    }

    fun positionsStillMatchKey(list: List<*>, positions: IntArray, key: Any?): Boolean {
        if (key == null || positions.isEmpty()) return false
        for (pos in positions) {
            if (pos !in list.indices || itemKey(list[pos]) != key) {
                return false
            }
        }
        return true
    }

    fun buildSelectionKeys(items: Collection<*>): Pair<Set<Music.UID>, Set<Any>> {
        if (items.isEmpty()) return emptySet<Music.UID>() to emptySet()
        val uids = HashSet<Music.UID>(items.size * 2)
        var nonMusic: HashSet<Any>? = null
        for (item in items) {
            if (item == null) continue
            if (item is Music) {
                uids.add(item.uid)
            } else {
                if (nonMusic == null) nonMusic = HashSet()
                nonMusic.add(item)
            }
        }
        return uids to (nonMusic ?: emptySet())
    }

    fun findToggledSelectionPositions(
        list: List<*>,
        oldUids: Set<Music.UID>,
        newUids: Set<Music.UID>,
    ): List<Int> {
        if (list.isEmpty() || (oldUids.isEmpty() && newUids.isEmpty())) return emptyList()
        if (oldUids == newUids) return emptyList()

        // Zero-allocation fast path when only one UID changed (common single-tap selection)
        val singleUid: Music.UID? = when {
            oldUids.isEmpty() && newUids.size == 1 -> newUids.first()
            newUids.isEmpty() && oldUids.size == 1 -> oldUids.first()
            else -> null
        }

        val changed = ArrayList<Int>(maxOf(1, kotlin.math.abs(oldUids.size - newUids.size)))
        if (singleUid != null) {
            for (i in list.indices) {
                val music = list[i] as? Music ?: continue
                if (music.uid == singleUid) {
                    changed.add(i)
                }
            }
            return changed
        }

        for (i in list.indices) {
            val music = list[i] as? Music ?: continue
            val uid = music.uid
            if ((uid in oldUids) xor (uid in newUids)) {
                changed.add(i)
            }
        }
        return changed
    }
}

/**
 * A [RecyclerView.Adapter] that supports indicating the playback status of a particular item.
 *
 * @param diffCallback A [DiffUtil.ItemCallback] to compare list updates with.
 * @author Alexander Capehart (OxygenCobalt)
 */
abstract class PlayingIndicatorAdapter<T, VH : RecyclerView.ViewHolder>(
    diffCallback: DiffUtil.ItemCallback<T>
) : FlexibleListAdapter<T, VH>(diffCallback) {
    // There are actually two states for this adapter:
    // - The currently playing item, which is usually marked as "selected" and becomes accented.
    // - Whether playback is ongoing, which corresponds to whether the item's ImageGroup is
    // marked as "playing" or not.
    private var currentItem: T? = null
    private var currentItemKey: Any? = null
    private var isPlaying = false
    private var lastListRef: List<T>? = null
    private var currentPositions: IntArray = IndicatorDiffHelper.EMPTY_POSITIONS

    override fun onBindViewHolder(holder: VH, position: Int, payloads: List<Any>) {
        // Only try to update the playing indicator if the ViewHolder supports it
        if (holder is ViewHolder) {
            val isActive = IndicatorDiffHelper.itemKey(getItem(position)) == currentItemKey && currentItemKey != null
            holder.updatePlayingIndicator(isActive, isActive && isPlaying)
        }

        if (payloads.isEmpty()) {
            // Not updating any indicator-specific attributes, so delegate to the concrete
            // adapter (actually bind the item)
            onBindViewHolder(holder, position)
        }
    }

    /**
     * Update the currently playing item in the list.
     *
     * @param item The [T] currently being played, or null if it is not being played.
     * @param isPlaying Whether playback is ongoing or paused.
     */
    fun setPlaying(item: T?, isPlaying: Boolean) {
        val list = currentList
        val newKey = IndicatorDiffHelper.itemKey(item)
        val sameItem = currentItemKey == newKey &&
            (currentItemKey != null || currentItem == item)
        if (sameItem && this.isPlaying == isPlaying) {
            return
        }

        L.d("Updating playing item [old: $currentItem new: $item]")

        var updatedItem = false
        if (!sameItem) {
            val oldKey = currentItemKey
            val oldPositions =
                if (lastListRef === list && IndicatorDiffHelper.positionsStillMatchKey(list, currentPositions, oldKey)) {
                    currentPositions
                } else {
                    IndicatorDiffHelper.findMatchingPositions(list, oldKey)
                }

            currentItem = item
            currentItemKey = newKey

            // Remove the playing indicator from the old item(s)
            for (pos in oldPositions) {
                notifyItemChanged(pos, PAYLOAD_PLAYING_INDICATOR_CHANGED)
            }

            // Enable the playing indicator on the new item(s)
            val newPositions = IndicatorDiffHelper.findMatchingPositions(list, newKey)
            lastListRef = list
            currentPositions = newPositions
            for (pos in newPositions) {
                notifyItemChanged(pos, PAYLOAD_PLAYING_INDICATOR_CHANGED)
            }

            updatedItem = true
        }

        if (this.isPlaying != isPlaying) {
            this.isPlaying = isPlaying

            // We may have already called notifyItemChanged before when checking
            // if the item was being played, so in that case we don't need to
            // update again here.
            if (!updatedItem && newKey != null) {
                val positions =
                    if (lastListRef === list && IndicatorDiffHelper.positionsStillMatchKey(list, currentPositions, newKey)) {
                        currentPositions
                    } else {
                        IndicatorDiffHelper.findMatchingPositions(list, newKey).also {
                            lastListRef = list
                            currentPositions = it
                        }
                    }
                for (pos in positions) {
                    notifyItemChanged(pos, PAYLOAD_PLAYING_INDICATOR_CHANGED)
                }
            }
        }
    }

    /** A [RecyclerView.ViewHolder] that can display a playing indicator. */
    abstract class ViewHolder(root: View) : RecyclerView.ViewHolder(root) {
        /**
         * Update the playing indicator within this [RecyclerView.ViewHolder].
         *
         * @param isActive True if this item is playing, false otherwise.
         * @param isPlaying True if playback is ongoing, false if paused. If this is true,
         *   [isActive] will also be true.
         */
        abstract fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean)
    }

    private companion object {
        val PAYLOAD_PLAYING_INDICATOR_CHANGED = Any()
    }
}
