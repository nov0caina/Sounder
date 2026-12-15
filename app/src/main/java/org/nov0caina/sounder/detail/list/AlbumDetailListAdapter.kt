/*
 * Copyright (c) 2021 Auxio Project
 * AlbumDetailListAdapter.kt is part of Auxio.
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
 
package org.nov0caina.sounder.detail.list

import android.util.TypedValue
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.divider.MaterialDivider
import org.nov0caina.sounder.IntegerTable
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemAlbumSongBinding
import org.nov0caina.sounder.databinding.ItemDiscHeaderBinding
import org.nov0caina.sounder.list.Divider
import org.nov0caina.sounder.list.Header
import org.nov0caina.sounder.list.Item
import org.nov0caina.sounder.list.SelectableListListener
import org.nov0caina.sounder.list.adapter.SelectionIndicatorAdapter
import org.nov0caina.sounder.list.adapter.SimpleDiffCallback
import org.nov0caina.sounder.music.areNamesTheSame
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.playback.formatDurationMs
import org.nov0caina.sounder.util.context
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.inflater
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Disc

/**
 * An [DetailListAdapter] implementing the header and sub-items for the [Album] detail view.
 *
 * @param listener A [DetailListAdapter.Listener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class AlbumDetailListAdapter(private val listener: Listener) :
    DetailListAdapter(listener, DIFF_CALLBACK) {
    interface Listener : DetailListAdapter.Listener<Song> {
        fun isSongDisabledOffline(song: Song): Boolean = false
        fun onDisabledOfflineSongClick(song: Song) {}
    }
    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            // Support sub-headers for each disc, and special album songs.
            is DiscHeader -> DiscHeaderViewHolder.VIEW_TYPE
            is DiscDivider -> DiscDividerViewHolder.VIEW_TYPE
            is Song -> AlbumSongViewHolder.VIEW_TYPE
            else -> super.getItemViewType(position)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        when (viewType) {
            DiscHeaderViewHolder.VIEW_TYPE -> DiscHeaderViewHolder.from(parent)
            DiscDividerViewHolder.VIEW_TYPE -> DiscDividerViewHolder.from(parent)
            AlbumSongViewHolder.VIEW_TYPE -> AlbumSongViewHolder.from(parent)
            else -> super.onCreateViewHolder(parent, viewType)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        when (val item = getItem(position)) {
            is DiscHeader -> (holder as DiscHeaderViewHolder).bind(item)
            is Song -> (holder as AlbumSongViewHolder).bind(item, listener)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: List<Any>,
    ) {
        super.onBindViewHolder(holder, position, payloads)
        if (holder is AlbumSongViewHolder && PAYLOAD_OFFLINE_STATE_CHANGED in payloads) {
            val song = getItem(position) as? Song ?: return
            holder.updateOfflineState(song, listener)
        }
    }

    fun notifyOfflineStateChanged() {
        val list = currentList
        for (i in list.indices) {
            if (list[i] is Song) {
                notifyItemChanged(i, PAYLOAD_OFFLINE_STATE_CHANGED)
            }
        }
    }

    internal companion object {
        val PAYLOAD_OFFLINE_STATE_CHANGED = Any()

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Item>() {
                override fun areContentsTheSame(oldItem: Item, newItem: Item) =
                    when (oldItem) {
                        is DiscHeader if newItem is DiscHeader ->
                            DiscHeaderViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        is DiscDivider if newItem is DiscDivider ->
                            DiscDividerViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        is Song if newItem is Song ->
                            AlbumSongViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        // Fall back to DetailAdapter's differ to handle other headers.
                        else -> DetailListAdapter.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                    }
            }
    }
}

/**
 * A wrapper around [Disc] signifying that a header should be shown for a disc group.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
data class DiscHeader(val inner: Disc?) : Header

data class DiscDivider(override val anchor: DiscHeader?) : Divider<DiscHeader>

/**
 * A [RecyclerView.ViewHolder] that displays a [DiscHeader] to delimit different disc groups. Use
 * [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class DiscHeaderViewHolder(private val binding: ItemDiscHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param discHeader The new [DiscHeader] to bind.
     */
    fun bind(discHeader: DiscHeader) {
        val disc = discHeader.inner
        binding.discNumber.text = disc.resolve(binding.context)
        binding.discName.apply {
            text = disc?.name
            isGone = disc?.name == null
        }
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DISC_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            DiscHeaderViewHolder(
                // TODO: Get all viewholders to inflate anchored to parent
                ItemDiscHeaderBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<DiscHeader>() {
                override fun areContentsTheSame(oldItem: DiscHeader, newItem: DiscHeader) =
                    oldItem.inner?.number == newItem.inner?.number &&
                        oldItem.inner?.name == newItem.inner?.name
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [DiscHeader]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class DiscDividerViewHolder private constructor(divider: MaterialDivider) :
    RecyclerView.ViewHolder(divider) {

    init {
        divider.dividerColor =
            divider.context
                .getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant)
                .defaultColor
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DISC_DIVIDER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            DiscDividerViewHolder(
                MaterialDivider(parent.context).apply {
                    layoutParams =
                        RecyclerView.LayoutParams(
                            RecyclerView.LayoutParams.MATCH_PARENT,
                            RecyclerView.LayoutParams.WRAP_CONTENT,
                        )
                }
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<DiscDivider>() {
                override fun areContentsTheSame(oldItem: DiscDivider, newItem: DiscDivider) =
                    oldItem.anchor == newItem.anchor
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Song] in the context of an [Album]. Use [from] to
 * create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class AlbumSongViewHolder private constructor(private val binding: ItemAlbumSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val minTrackTextSizePx =
        binding.root.resources.getDimension(R.dimen.text_size_track_number_min)
    private val maxTrackTextSizePx =
        binding.root.resources.getDimension(R.dimen.text_size_track_number_max)
    private var boundSong: Song? = null
    private var boundListener: AlbumDetailListAdapter.Listener? = null
    private var isDisabledOffline = false
    private var isCompactTrackText = false

    init {
        binding.root.setOnClickListener {
            val song = boundSong ?: return@setOnClickListener
            val listener = boundListener ?: return@setOnClickListener
            if (isDisabledOffline) {
                listener.onDisabledOfflineSongClick(song)
            } else {
                listener.onClick(song, this)
            }
        }
        binding.root.setOnLongClickListener {
            val song = boundSong ?: return@setOnLongClickListener false
            val listener = boundListener ?: return@setOnLongClickListener false
            if (!listener.onItemLongClick(song)) {
                listener.onSelect(song)
            }
            true
        }
        binding.songMenu.setOnClickListener {
            val song = boundSong ?: return@setOnClickListener
            boundListener?.onOpenMenu(song)
        }
    }

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener A [SelectableListListener] to bind interactions to.
     */
    fun bind(song: Song, listener: AlbumDetailListAdapter.Listener) {
        boundSong = song
        boundListener = listener
        updateOfflineState(song, listener)

        val track = song.track
        if (track != null) {
            binding.songTrackCover.contentDescription =
                binding.context.getString(R.string.desc_track_number, track)
            val compact = track >= 100
            if (compact != isCompactTrackText) {
                isCompactTrackText = compact
                binding.songTrackText.setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    if (compact) minTrackTextSizePx else maxTrackTextSizePx,
                )
            }
            binding.songTrackText.apply {
                isVisible = true
                text = context.getString(R.string.fmt_number, song.track)
            }
            binding.songTrackPlaceholder.isInvisible = true
        } else {
            binding.songTrackCover.contentDescription =
                binding.context.getString(R.string.def_track)
            binding.songTrackText.apply {
                isInvisible = true
                text = null
            }
            binding.songTrackPlaceholder.isVisible = true
        }

        binding.songName.text = song.name.resolve(binding.context)
        // Show duration, and include featured artists when they differ from the album artists.
        val duration = song.durationMs.formatDurationMs(false)
        val albumArtists = song.album.artists
        val featuredArtists =
            song.artists.filterNot { songArtist ->
                albumArtists.any { albumArtist -> albumArtist.uid == songArtist.uid }
            }
        binding.songDuration.text =
            if (featuredArtists.isNotEmpty()) {
                binding.context.getString(
                    R.string.fmt_two,
                    duration,
                    featuredArtists.resolveNames(binding.context),
                )
            } else {
                duration
            }
    }

    fun updateOfflineState(song: Song, listener: AlbumDetailListAdapter.Listener) {
        boundSong = song
        boundListener = listener
        isDisabledOffline = listener.isSongDisabledOffline(song)
        binding.root.alpha = if (isDisabledOffline) 0.4f else 1.0f
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.songTrackCover.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            AlbumSongViewHolder(
                ItemAlbumSongBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.name == newItem.name &&
                        oldItem.durationMs == newItem.durationMs &&
                        oldItem.artists.areNamesTheSame(newItem.artists) &&
                        oldItem.album.artists.areNamesTheSame(newItem.album.artists)
            }
    }
}
