/*
 * Copyright (c) 2021 Auxio Project
 * QueueFragment.kt is part of Auxio.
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

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import androidx.core.view.isInvisible
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.min
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentQueueBinding
import org.nov0caina.sounder.list.EditClickListListener
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.ui.Effect
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ScrollToTopPillStyle
import org.nov0caina.sounder.ui.SmartScrollToTop
import org.nov0caina.sounder.ui.Spatial
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.ui.cancelScaleSpring
import org.nov0caina.sounder.util.collectImmediately
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] that displays an editable queue.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class QueueFragment : ViewBindingFragment<FragmentQueueBinding>(), EditClickListListener<Song> {
    private val queueModel: QueueViewModel by viewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val queueAdapter = QueueAdapter(this)
    private var dragCallback: QueueDragCallback? = null
    private var touchHelper: ItemTouchHelper? = null
    private var isDragging = false
    private var hasExternalQueueMutationDuringDrag = false
    private var pendingExternalUpdate: Triple<List<Song>, Int, Boolean>? = null
    private var pendingCommittedMove: Pair<Int, Int>? = null
    private var currentPillDirection = QueueJumpPillPolicy.Direction.HIDDEN
    private var pillScaleAnim: SpringAnimation? = null
    private var pillTranslateAnim: SpringAnimation? = null
    private var pillAlphaAnim: SpringAnimation? = null

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentQueueBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentQueueBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.queueRecycler.apply {
            adapter = queueAdapter
            val callback =
                QueueDragCallback(
                    queueModel = queueModel,
                    onDragStart = {
                        isDragging = true
                        hasExternalQueueMutationDuringDrag = false
                        pendingExternalUpdate = null
                    },
                    onLocalMove = { from, to -> queueAdapter.moveItemLocally(from, to) },
                    onDragEnd = { startPos, endPos -> handleQueueDragEnd(startPos, endPos) },
                )
            dragCallback = callback
            touchHelper = ItemTouchHelper(callback).also { it.attachToRecyclerView(this) }
        }

        // Sometimes the scroll can change without the listener being updated, so we also
        // check for relayout events.
        binding.queueRecycler.apply {
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateDivider()
                updateJumpPill()
            }
            addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        updateDivider()
                        updateJumpPill()
                    }
                }
            )
        }

        val hiddenTranslationY = -20f * binding.root.resources.displayMetrics.density
        binding.queueJumpPill.root.apply {
            ScrollToTopPillStyle.applyFrostedGlass(this)
            setText(R.string.lbl_playback)
            alpha = 0f
            scaleX = PILL_HIDDEN_SCALE
            scaleY = PILL_HIDDEN_SCALE
            translationY = hiddenTranslationY
            isInvisible = true
            isClickable = false
            attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
            setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val targetIndex = queueModel.index.value
                applyJumpPillDirection(binding, QueueJumpPillPolicy.Direction.HIDDEN, animate = true)
                SmartScrollToTop.scrollRecyclerToIndex(binding.queueRecycler, targetIndex)
            }
        }

        // --- VIEWMODEL SETUP ----
        collectImmediately(
            queueModel.queue,
            queueModel.index,
            playbackModel.isPlaying,
            ::updateQueue,
        )
    }

    override fun onDestroyBinding(binding: FragmentQueueBinding) {
        super.onDestroyBinding(binding)
        cancelPillAnimations()
        binding.queueJumpPill.root.apply {
            setOnClickListener(null)
            setOnTouchListener(null)
            cancelScaleSpring(resetScale = true)
        }
        currentPillDirection = QueueJumpPillPolicy.Direction.HIDDEN
        dragCallback?.clear()
        dragCallback = null
        isDragging = false
        hasExternalQueueMutationDuringDrag = false
        pendingExternalUpdate = null
        pendingCommittedMove = null
        touchHelper = null
        binding.queueRecycler.adapter = null
        // Avoid possible race conditions that could cause a bad instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        queueModel.queueInstructions.consume()
    }

    override fun onClick(item: Song, viewHolder: RecyclerView.ViewHolder) {
        queueModel.goto(viewHolder.bindingAdapterPosition)
    }

    override fun onPickUp(viewHolder: RecyclerView.ViewHolder) {
        requireNotNull(touchHelper) { "ItemTouchHelper was not available" }.startDrag(viewHolder)
    }

    private fun updateDivider() {
        val binding = requireBinding()
        binding.queueDivider.isInvisible =
            (binding.queueRecycler.layoutManager as LinearLayoutManager)
                .findFirstCompletelyVisibleItemPosition() < 1
    }

    private fun updateJumpPill() {
        val binding = binding ?: return
        val lmm = binding.queueRecycler.layoutManager as? LinearLayoutManager ?: return
        val direction =
            QueueJumpPillPolicy.resolveDirection(
                activeIndex = queueModel.index.value,
                firstVisible = lmm.findFirstVisibleItemPosition(),
                lastVisible = lmm.findLastVisibleItemPosition(),
                itemCount = queueAdapter.itemCount,
            )
        applyJumpPillDirection(binding, direction, animate = true)
    }

    private fun applyJumpPillDirection(
        binding: FragmentQueueBinding,
        direction: QueueJumpPillPolicy.Direction,
        animate: Boolean,
    ) {
        val pill = binding.queueJumpPill.root
        if (
            direction == currentPillDirection &&
                (direction != QueueJumpPillPolicy.Direction.HIDDEN || pill.isInvisible)
        ) {
            return
        }

        if (direction == QueueJumpPillPolicy.Direction.UP) {
            pill.setIconResource(R.drawable.ic_arrow_up_24)
        } else if (direction == QueueJumpPillPolicy.Direction.DOWN) {
            pill.setIconResource(R.drawable.ic_arrow_down_24)
        }

        val show = direction != QueueJumpPillPolicy.Direction.HIDDEN
        val wasShown = currentPillDirection != QueueJumpPillPolicy.Direction.HIDDEN
        currentPillDirection = direction
        pill.isClickable = show

        if (show == wasShown && (show || pill.isInvisible)) {
            return
        }

        cancelPillAnimations()
        val hiddenTranslationY = -20f * pill.resources.displayMetrics.density
        if (!animate) {
            pill.alpha = if (show) 1f else 0f
            pill.scaleX = if (show) 1f else PILL_HIDDEN_SCALE
            pill.scaleY = if (show) 1f else PILL_HIDDEN_SCALE
            pill.translationY = if (show) 0f else hiddenTranslationY
            pill.isInvisible = !show
            return
        }

        if (show && pill.isInvisible) {
            pill.isInvisible = false
        }
        pillScaleAnim =
            Spatial.DEFAULT.scale(pill, if (show) 1f else PILL_HIDDEN_SCALE, jumpOnCancellation = false)
        pillTranslateAnim =
            Spatial.DEFAULT.translateY(
                pill,
                if (show) 0f else hiddenTranslationY,
                jumpOnCancellation = false,
            )
        pillAlphaAnim =
            Effect.FAST.alpha(pill, if (show) 1f else 0f, jumpOnCancellation = false)
    }

    private fun cancelPillAnimations() {
        pillScaleAnim?.cancel()
        pillScaleAnim = null
        pillTranslateAnim?.cancel()
        pillTranslateAnim = null
        pillAlphaAnim?.cancel()
        pillAlphaAnim = null
    }

    private fun handleQueueDragEnd(startPos: Int, endPos: Int) {
        isDragging = false
        val deferred = pendingExternalUpdate
        pendingExternalUpdate = null

        if (hasExternalQueueMutationDuringDrag) {
            hasExternalQueueMutationDuringDrag = false
            pendingCommittedMove = null
            if (deferred != null && binding != null) {
                queueAdapter.update(deferred.first, UpdateInstructions.Diff)
                queueAdapter.setPosition(deferred.second, deferred.third)
                updateJumpPill()
            }
            return
        }
        hasExternalQueueMutationDuringDrag = false

        if (
            startPos != RecyclerView.NO_POSITION &&
                endPos != RecyclerView.NO_POSITION &&
                startPos != endPos
        ) {
            pendingCommittedMove = startPos to endPos
            queueModel.moveQueueDataItems(startPos, endPos)
        } else if (deferred != null && binding != null) {
            queueAdapter.setPosition(deferred.second, deferred.third)
            updateJumpPill()
        }
    }

    private fun updateQueue(queue: List<Song>, index: Int, isPlaying: Boolean) {
        val binding = requireBinding()
        if (isDragging) {
            val inst = queueModel.queueInstructions.consume()
            if (inst != null || queue !== queueAdapter.currentList) {
                hasExternalQueueMutationDuringDrag = true
            }
            pendingExternalUpdate = Triple(queue, index, isPlaying)
            return
        }

        val instructions = queueModel.queueInstructions.consume()
        val expectedMove = pendingCommittedMove
        if (
            expectedMove != null &&
                instructions is UpdateInstructions.Move &&
                instructions.from == expectedMove.first &&
                instructions.to == expectedMove.second
        ) {
            pendingCommittedMove = null
            val current = queueAdapter.currentList
            val listsMatch =
                queue.size == current.size &&
                    queue.indices.all { queue[it].uid == current[it].uid }
            queueAdapter.update(
                queue,
                if (listsMatch) UpdateInstructions.Silent else UpdateInstructions.Diff,
            )
        } else {
            pendingCommittedMove = null
            if (instructions != null || queue !== queueAdapter.currentList) {
                queueAdapter.update(queue, instructions)
            }
        }
        queueAdapter.setPosition(index, isPlaying)

        // If requested, scroll to a new item (occurs when the index moves)
        val scrollTo = queueModel.scrollTo.consume()
        if (scrollTo != null) {
            val lmm = binding.queueRecycler.layoutManager as LinearLayoutManager
            val start = lmm.findFirstCompletelyVisibleItemPosition()
            val end = lmm.findLastCompletelyVisibleItemPosition()
            val notInitialized =
                start == RecyclerView.NO_POSITION || end == RecyclerView.NO_POSITION
            // When we scroll, we want to scroll to the almost-top so the user can see
            // future songs instead of past songs. The way we have to do this however is
            // dependent on where we have to scroll to get to the currently playing song.
            if (notInitialized || scrollTo < start) {
                // We need to scroll upwards, or initialize the scroll, no need to offset
                L.d("Not scrolling downwards, no offset needed")
                binding.queueRecycler.scrollToPosition(scrollTo)
            } else if (scrollTo > end) {
                // We need to scroll downwards, we need to offset by a screen of songs.
                // This does have some error due to how many completely visible items on-screen
                // can vary. This is considered okay.
                val offset = scrollTo + (end - start)
                L.d("Scrolling downwards, offsetting by $offset")
                binding.queueRecycler.scrollToPosition(min(queue.lastIndex, offset))
            }
        }
        binding.queueRecycler.post {
            if (this.binding != null) {
                updateJumpPill()
            }
        }
    }

    private companion object {
        const val PILL_HIDDEN_SCALE = 0.90f
    }
}
