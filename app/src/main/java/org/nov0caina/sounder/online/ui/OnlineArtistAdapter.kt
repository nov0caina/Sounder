package org.nov0caina.sounder.online.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemOnlineArtistBinding
import org.nov0caina.sounder.databinding.ItemOnlineArtistGridBinding
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.playback.ui.AmbientGlowView
import org.nov0caina.sounder.playback.ui.loadWithPairedGlow

class OnlineArtistAdapter(
    private val onArtistClick: (OnlineArtistSummary) -> Unit,
    private val onArtistLongClick: ((OnlineArtistSummary) -> Unit)? = null,
) : ListAdapter<OnlineArtistSummary, OnlineArtistAdapter.ViewHolder>(DiffCallback) {

    var useGridLayout: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (itemCount > 0) {
                    notifyItemRangeChanged(0, itemCount)
                }
            }
        }

    override fun getItemViewType(position: Int): Int =
        if (useGridLayout) VIEW_TYPE_GRID else VIEW_TYPE_LIST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_GRID) {
            val binding = ItemOnlineArtistGridBinding.inflate(inflater, parent, false)
            ViewHolder(
                binding.root,
                binding.artistAvatar,
                binding.artistName,
                binding.artistSubtitle,
                binding.artistAmbientGlow,
            )
        } else {
            val binding = ItemOnlineArtistBinding.inflate(inflater, parent, false)
            ViewHolder(binding.root, binding.artistAvatar, binding.artistName, binding.artistSubtitle)
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        rootView: View,
        private val avatarView: ImageView,
        private val nameView: TextView,
        private val subtitleView: TextView,
        private val ambientGlowView: AmbientGlowView? = null,
    ) : RecyclerView.ViewHolder(rootView) {

        private var boundCoverKey: String? = null

        fun bind(artist: OnlineArtistSummary) {
            nameView.text = artist.name
            subtitleView.isVisible = !artist.subtitle.isNullOrBlank()
            subtitleView.text = artist.subtitle

            val nextCoverKey = "url:${artist.avatarUrl.orEmpty()}"
            if (boundCoverKey != nextCoverKey) {
                boundCoverKey = nextCoverKey
                avatarView.loadWithPairedGlow(
                    data = artist.avatarUrl,
                    glowView = ambientGlowView,
                    key = artist.avatarUrl,
                    crossfade = true,
                    fallbackRes = R.drawable.ic_artist_24,
                )
            }

            itemView.setOnClickListener {
                onArtistClick(artist)
            }
            if (onArtistLongClick != null) {
                itemView.setOnLongClickListener {
                    onArtistLongClick.invoke(artist)
                    true
                }
            } else {
                itemView.setOnLongClickListener(null)
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_LIST = 0
        private const val VIEW_TYPE_GRID = 1

        internal object DiffCallback : DiffUtil.ItemCallback<OnlineArtistSummary>() {
            override fun areItemsTheSame(
                oldItem: OnlineArtistSummary,
                newItem: OnlineArtistSummary,
            ): Boolean =
                if (oldItem.id.isNotBlank() && newItem.id.isNotBlank()) {
                    oldItem.id == newItem.id
                } else {
                    oldItem.name.equals(newItem.name, ignoreCase = true)
                }

            override fun areContentsTheSame(
                oldItem: OnlineArtistSummary,
                newItem: OnlineArtistSummary,
            ): Boolean = oldItem == newItem
        }
    }
}
