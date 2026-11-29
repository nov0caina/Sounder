package org.nov0caina.sounder.online.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import coil3.util.CoilUtils
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemRecentArtistBinding
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.attachSpringTouchFeedback

class RecentArtistsAdapter(
    private val onArtistClick: (OnlineArtistSummary) -> Unit,
    private val onArtistLongClick: ((OnlineArtistSummary) -> Unit)? = null,
) : ListAdapter<OnlineArtistSummary, RecentArtistsAdapter.ViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecentArtistBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemRecentArtistBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
        }

        fun bind(artist: OnlineArtistSummary) {
            binding.recentArtistName.text = artist.name

            CoilUtils.dispose(binding.recentArtistAvatar)
            binding.recentArtistAvatar.setImageDrawable(null)
            if (!artist.avatarUrl.isNullOrBlank()) {
                binding.recentArtistAvatar.load(artist.avatarUrl) {
                    crossfade(true)
                }
                binding.recentArtistAmbientGlow.bindData(artist.avatarUrl, artist.avatarUrl)
            } else {
                binding.recentArtistAvatar.setImageResource(R.drawable.ic_artist_24)
                binding.recentArtistAmbientGlow.clearGlow()
            }

            binding.root.setOnClickListener {
                onArtistClick(artist)
            }
            if (onArtistLongClick != null) {
                binding.root.setOnLongClickListener {
                    onArtistLongClick.invoke(artist)
                    true
                }
            } else {
                binding.root.setOnLongClickListener(null)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<OnlineArtistSummary>() {
        override fun areItemsTheSame(oldItem: OnlineArtistSummary, newItem: OnlineArtistSummary): Boolean =
            if (oldItem.id.isNotBlank() && newItem.id.isNotBlank()) {
                oldItem.id == newItem.id
            } else {
                oldItem.name.equals(newItem.name, ignoreCase = true)
            }

        override fun areContentsTheSame(oldItem: OnlineArtistSummary, newItem: OnlineArtistSummary): Boolean =
            oldItem == newItem
    }
}

