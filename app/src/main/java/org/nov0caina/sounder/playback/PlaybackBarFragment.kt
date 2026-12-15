/*
 * Copyright (c) 2022 Auxio Project
 * PlaybackBarFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback

import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.activityViewModels
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import dagger.hilt.android.AndroidEntryPoint
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentPlaybackBarBinding
import org.nov0caina.sounder.detail.DetailViewModel
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.playback.state.RepeatMode
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.ui.createButtonLoadingDrawable
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.getAttrColorCompat
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] that shows the current playback state in a compact manner.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class PlaybackBarFragment : ViewBindingFragment<FragmentPlaybackBarBinding>() {
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private var playPauseLoadingDrawable: IndeterminateDrawable<CircularProgressIndicatorSpec>? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackBarBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackBarBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.root.apply {
            setOnClickListener { playbackModel.openPlayback() }
            setOnLongClickListener {
                playbackModel.song.value?.let(detailModel::showAlbum)
                true
            }
        }

        // Set up marquee on song information (active only while started)
        binding.playbackSong.isSelected = false
        binding.playbackInfo.isSelected = false

        // Set up actions
        binding.playbackPlayPause.apply {
            attachSpringTouchFeedback(MotionPhysics.ICON_SQUISH_SCALE)
            setOnClickListener { playbackModel.togglePlaying() }
        }
        binding.playbackSecondaryAction.attachSpringTouchFeedback(MotionPhysics.ICON_SQUISH_SCALE)

        // -- VIEWMODEL SETUP ---
        collectImmediately(playbackModel.song, ::updateSong)
        collectImmediately(playbackModel.isPlaying, playbackModel.isBuffering, ::updatePlaying)
        collectImmediately(playbackModel.positionDs, ::updatePosition)
        collectImmediately(
            playbackModel.currentBarAction,
            playbackModel.repeatMode,
            playbackModel.isShuffled,
            ::updateBarAction,
        )
    }

    override fun onStart() {
        super.onStart()
        binding?.apply {
            playbackSong.isSelected = true
            playbackInfo.isSelected = true
        }
    }

    override fun onStop() {
        binding?.apply {
            playbackSong.isSelected = false
            playbackInfo.isSelected = false
        }
        super.onStop()
    }

    override fun onDestroyBinding(binding: FragmentPlaybackBarBinding) {
        super.onDestroyBinding(binding)
        binding.playbackPlayPause.icon = null
        playPauseLoadingDrawable = null
        binding.playbackSecondaryAction.clearPendingIcon()
        // Marquee elements leak if they are not disabled when the views are destroyed.
        binding.playbackSong.isSelected = false
        binding.playbackInfo.isSelected = false
    }

    private fun updateSong(song: Song?) {
        if (song == null) {
            // Nothing to do.
            return
        }

        val context = requireContext()
        val binding = requireBinding()
        binding.playbackCover.bind(song)
        binding.playbackSong.text = song.name.resolve(context)
        binding.playbackInfo.text = song.artists.resolveNames(context)
        binding.playbackProgressBar.max = song.durationMs.msToDs().toInt()
    }

    private fun updatePlaying(isPlaying: Boolean, isBuffering: Boolean) {
        val playPauseButton = requireBinding().playbackPlayPause
        playPauseButton.isChecked = isPlaying
        playPauseButton.isClickable = true
        if (isBuffering) {
            val drawable =
                playPauseLoadingDrawable
                    ?: createButtonLoadingDrawable(
                        context = requireContext(),
                        sizeDp = 22,
                        indicatorColor =
                            requireContext()
                                .getAttrColorCompat(
                                    com.google.android.material.R.attr.colorOnPrimary
                                )
                                .defaultColor,
                    ).also { playPauseLoadingDrawable = it }
            playPauseButton.icon = drawable
            playPauseButton.contentDescription = getString(R.string.desc_loading_playback)
        } else {
            playPauseButton.setIconResource(
                if (isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_24
            )
            playPauseButton.contentDescription = getString(R.string.desc_play_pause)
        }
    }

    private fun updatePosition(positionDs: Long) {
        val currentBinding = binding ?: return
        if (!currentBinding.root.isShown && playbackModel.isPlaying.value) {
            return
        }
        val currentSong = playbackModel.song.value
        if (currentSong != null && currentSong.durationMs > 0) {
            val maxDs = currentSong.durationMs.msToDs().toInt()
            if (currentBinding.playbackProgressBar.max != maxDs) {
                currentBinding.playbackProgressBar.max = maxDs
            }
        }
        currentBinding.playbackProgressBar.progress = positionDs.toInt()
    }

    private fun updateBarAction(
        actionMode: ActionMode,
        repeatMode: RepeatMode,
        isShuffled: Boolean,
    ) {
        val binding = requireBinding()
        when (actionMode) {
            ActionMode.NEXT -> {
                L.d("Using skip next action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        setIconResource(R.drawable.ic_skip_next_24)
                        contentDescription = getString(R.string.desc_skip_next)
                        setOnClickListener { playbackModel.next() }
                        isChecked = false
                        tag = actionMode
                    }
                }
            }
            ActionMode.REPEAT -> {
                L.d("Using repeat mode action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        contentDescription = getString(R.string.desc_change_repeat)
                        setOnClickListener { playbackModel.toggleRepeatMode() }
                        tag = actionMode
                    }
                    setIconResource(repeatMode.icon)
                    isChecked = repeatMode != RepeatMode.NONE
                }
            }
            ActionMode.SHUFFLE -> {
                L.d("Using shuffle action")
                binding.playbackSecondaryAction.apply {
                    if (tag != actionMode) {
                        setIconResource(R.drawable.sel_shuffle_state_24)
                        contentDescription = getString(R.string.desc_shuffle)
                        setOnClickListener { playbackModel.toggleShuffled() }
                        tag = actionMode
                    }
                    isChecked = isShuffled
                }
            }
        }
    }
}
