/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistDetailListAdapter.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import org.nov0caina.sounder.IntegerTable
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemEditHeaderBinding
import org.nov0caina.sounder.databinding.ItemEditableSongBinding
import org.nov0caina.sounder.list.EditableListListener
import org.nov0caina.sounder.list.Item
import org.nov0caina.sounder.list.PlainHeader
import org.nov0caina.sounder.list.adapter.PlayingIndicatorAdapter
import org.nov0caina.sounder.list.adapter.SelectionIndicatorAdapter
import org.nov0caina.sounder.list.adapter.SimpleDiffCallback
import org.nov0caina.sounder.list.recycler.MaterialDragCallback
import org.nov0caina.sounder.list.recycler.SongViewHolder
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.download.PlaylistDownloadStatus
import org.nov0caina.sounder.online.download.PlaylistDownloadSummary
import org.nov0caina.sounder.util.context
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.inflater
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [DetailListAdapter] implementing the header, sub-items, and editing state for the [Playlist]
 * detail view.
 *
 * @param listener A [DetailListAdapter.Listener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaylistDetailListAdapter(private val listener: Listener) :
    DetailListAdapter(listener, DIFF_CALLBACK) {
    private var isEditing = false
    private var downloadSummary: PlaylistDownloadSummary = PlaylistDownloadSummary.HIDDEN

    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            is EditHeader -> EditHeaderViewHolder.VIEW_TYPE
            is Song -> PlaylistSongViewHolder.VIEW_TYPE
            else -> super.getItemViewType(position)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        when (viewType) {
            EditHeaderViewHolder.VIEW_TYPE -> EditHeaderViewHolder.from(parent)
            PlaylistSongViewHolder.VIEW_TYPE -> PlaylistSongViewHolder.from(parent)
            else -> super.onCreateViewHolder(parent, viewType)
        }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: List<Any>,
    ) {
        super.onBindViewHolder(holder, position, payloads)

        if (payloads.isEmpty()) {
            when (val item = getItem(position)) {
                is EditHeader -> {
                    (holder as EditHeaderViewHolder).bind(item, listener, downloadSummary, isEditing)
                }
                is Song -> (holder as PlaylistSongViewHolder).bind(item, listener, isEditing)
            }
            return
        }

        if (holder is EditHeaderViewHolder) {
            if (PAYLOAD_DOWNLOAD_STATE_CHANGED in payloads) {
                holder.updateDownloadSummary(downloadSummary, isEditing)
            }
            if (PAYLOAD_EDITING_CHANGED in payloads) {
                holder.updateEditing(isEditing)
                holder.updateDownloadSummary(downloadSummary, isEditing)
            }
        } else if (holder is PlaylistSongViewHolder) {
            if (PAYLOAD_EDITING_CHANGED in payloads) {
                holder.updateEditing(isEditing)
            }
            if (PAYLOAD_OFFLINE_STATE_CHANGED in payloads) {
                val song = getItem(position) as? Song ?: return
                holder.updateOfflineState(song, listener)
            }
        } else if (holder is ViewHolder && PAYLOAD_EDITING_CHANGED in payloads) {
            holder.updateEditing(isEditing)
        }
    }

    fun setEditing(editing: Boolean) {
        if (editing == isEditing) {
            // Nothing to do.
            return
        }
        L.d("Updating editing state [old: $isEditing new: $editing]")
        this.isEditing = editing
        notifyItemRangeChanged(0, currentList.size, PAYLOAD_EDITING_CHANGED)
    }

    fun setDownloadSummary(summary: PlaylistDownloadSummary) {
        if (downloadSummary.hasSameHeaderVisuals(summary)) {
            downloadSummary = summary
            return
        }
        downloadSummary = summary
        if (currentList.firstOrNull() is EditHeader) {
            notifyItemChanged(0, PAYLOAD_DOWNLOAD_STATE_CHANGED)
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

    /** An extended [DetailListAdapter.Listener] for [PlaylistDetailListAdapter]. */
    interface Listener : DetailListAdapter.Listener<Song>, EditableListListener {
        /** Called when the "edit" option is selected in the edit header. */
        fun onStartEdit()

        /** Called when the playlist batch download/cancel/delete button in the edit header is clicked. */
        fun onPlaylistDownloadClick() {}

        /** Whether the song is unavailable offline and should appear dimmed and disabled. */
        fun isSongDisabledOffline(song: Song): Boolean = false

        /** Called when a song that is disabled offline is clicked. */
        fun onDisabledOfflineSongClick(song: Song) {}
    }

    /**
     * A [RecyclerView.ViewHolder] extension required to respond to changes in the editing state.
     */
    interface ViewHolder {
        /**
         * Called when the editing state changes. Implementations should update UI options as needed
         * to reflect the new state.
         *
         * @param editing Whether the data is currently being edited or not.
         */
        fun updateEditing(editing: Boolean)
    }

    private companion object {
        val PAYLOAD_EDITING_CHANGED = Any()
        val PAYLOAD_DOWNLOAD_STATE_CHANGED = Any()
        val PAYLOAD_OFFLINE_STATE_CHANGED = Any()

        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Item>() {
                override fun areContentsTheSame(oldItem: Item, newItem: Item) =
                    when (oldItem) {
                        is Song if newItem is Song ->
                            PlaylistSongViewHolder.DIFF_CALLBACK.areContentsTheSame(
                                oldItem,
                                newItem,
                            )

                        is EditHeader if newItem is EditHeader ->
                            EditHeaderViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        else -> DetailListAdapter.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                    }
            }
    }
}

/**
 * A [PlainHeader] variant that displays an edit button.
 *
 * @param titleRes The string resource to use as the header title
 * @author Alexander Capehart (OxygenCobalt)
 */
data class EditHeader(@StringRes override val titleRes: Int) : PlainHeader

/**
 * Displays an [EditHeader] and it's actions. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class EditHeaderViewHolder private constructor(private val binding: ItemEditHeaderBinding) :
    RecyclerView.ViewHolder(binding.root), PlaylistDetailListAdapter.ViewHolder {
    private var boundListener: PlaylistDetailListAdapter.Listener? = null

    init {
        // Add a Tooltip based on the content description so that the purpose of this
        // button can be clear.
        binding.headerEdit.apply {
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { boundListener?.onStartEdit() }
        }
        binding.headerSort.apply {
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { boundListener?.onOpenSortMenu() }
        }
        binding.headerDownload.setOnClickListener { boundListener?.onPlaylistDownloadClick() }
        binding.headerDownloadProgress.setOnClickListener { boundListener?.onPlaylistDownloadClick() }
    }

    /**
     * Bind new data to this instance.
     *
     * @param editHeader The new [EditHeader] to bind.
     * @param listener An [PlaylistDetailListAdapter.Listener] to bind interactions to.
     */
    fun bind(
        editHeader: EditHeader,
        listener: PlaylistDetailListAdapter.Listener,
        downloadSummary: PlaylistDownloadSummary,
        editing: Boolean,
    ) {
        boundListener = listener
        binding.headerTitle.text = binding.context.getString(editHeader.titleRes)
        updateEditing(editing)
        updateDownloadSummary(downloadSummary, editing)
    }

    fun updateDownloadSummary(summary: PlaylistDownloadSummary, editing: Boolean) {
        if (editing || summary.status == PlaylistDownloadStatus.HIDDEN) {
            binding.headerDownload.isVisible = false
            binding.headerDownloadProgress.isVisible = false
            return
        }

        val ctx = binding.context
        when (summary.status) {
            PlaylistDownloadStatus.HIDDEN -> {
                binding.headerDownload.isVisible = false
                binding.headerDownloadProgress.isVisible = false
            }
            PlaylistDownloadStatus.AVAILABLE -> {
                binding.headerDownloadProgress.isVisible = false
                binding.headerDownload.apply {
                    isVisible = true
                    setIconResource(R.drawable.ic_download_24)
                    iconTint = ctx.getAttrColorCompat(MR.attr.colorOnSurfaceVariant)
                    val desc = if (summary.downloadedCount > 0) {
                        ctx.getString(R.string.lbl_download_playlist_remaining, summary.pendingTracks.size)
                    } else {
                        ctx.getString(R.string.lbl_download_playlist)
                    }
                    contentDescription = desc
                    TooltipCompat.setTooltipText(this, desc)
                }
            }
            PlaylistDownloadStatus.DOWNLOADING -> {
                binding.headerDownload.isVisible = false
                binding.headerDownloadProgress.apply {
                    isVisible = true
                    val desc = ctx.getString(
                        R.string.desc_playlist_downloading_progress,
                        summary.downloadedCount,
                        summary.totalOnlineCount,
                    )
                    contentDescription = desc
                    TooltipCompat.setTooltipText(this, desc)
                }
                binding.headerDownloadProgressText.text =
                    "${summary.downloadedCount}/${summary.totalOnlineCount}"
            }
            PlaylistDownloadStatus.COMPLETED -> {
                binding.headerDownloadProgress.isVisible = false
                binding.headerDownload.apply {
                    isVisible = true
                    setIconResource(R.drawable.ic_check_24)
                    val primaryTint = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
                    iconTint = primaryTint
                    val desc = ctx.getString(R.string.lbl_delete_playlist_downloads)
                    contentDescription = desc
                    TooltipCompat.setTooltipText(this, desc)
                }
            }
        }
    }

    override fun updateEditing(editing: Boolean) {
        binding.headerEdit.apply {
            isVisible = !editing
            isClickable = !editing
            isFocusable = !editing
            jumpDrawablesToCurrentState()
        }
        binding.headerSort.apply {
            isVisible = editing
            isClickable = editing
            isFocusable = editing
            jumpDrawablesToCurrentState()
        }
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_EDIT_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            EditHeaderViewHolder(
                ItemEditHeaderBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<EditHeader>() {
                override fun areContentsTheSame(oldItem: EditHeader, newItem: EditHeader) =
                    oldItem.titleRes == newItem.titleRes
            }
    }
}

/**
 * A [PlayingIndicatorAdapter.ViewHolder] that displays a queue [Song] which can be re-ordered and
 * removed. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class PlaylistSongViewHolder
private constructor(private val binding: ItemEditableSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root),
    MaterialDragCallback.ViewHolder,
    PlaylistDetailListAdapter.ViewHolder {
    override val enabled: Boolean
        get() = binding.songDragHandle.isVisible

    override val root = binding.root
    override val body = binding.body
    override val delete = binding.background
    override val liftableBackground =
        MaterialShapeDrawable.createWithElevationOverlay(binding.root.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
            alpha = 0
        }

    override val roundableBackground: Drawable =
        MaterialShapeDrawable.createWithElevationOverlay(binding.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurface)
        }

    private var boundSong: Song? = null
    private var boundListener: PlaylistDetailListAdapter.Listener? = null
    private var isDisabledOffline = false

    init {
        binding.body.background = LayerDrawable(arrayOf(roundableBackground, liftableBackground))
        binding.interactBody.setOnClickListener {
            val song = boundSong ?: return@setOnClickListener
            val listener = boundListener ?: return@setOnClickListener
            if (isDisabledOffline) {
                listener.onDisabledOfflineSongClick(song)
            } else {
                listener.onClick(song, this)
            }
        }
        binding.interactBody.setOnLongClickListener {
            if (isDisabledOffline) return@setOnLongClickListener false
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
        binding.songDragHandle.setOnTouchListener { view, motionEvent ->
            view.performClick()
            if (motionEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                boundListener?.onPickUp(this)
                true
            } else {
                false
            }
        }
    }

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener A [PlaylistDetailListAdapter.Listener] to bind interactions to.
     * @param editing Whether the playlist is currently in edit mode.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun bind(song: Song, listener: PlaylistDetailListAdapter.Listener, editing: Boolean) {
        boundSong = song
        boundListener = listener
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)
        binding.songInfo.text = song.artists.resolveNames(binding.context)
        // Not swiping this ViewHolder if it's being re-bound, ensure that the background is
        // not visible. See MaterialDragCallback for why this is done.
        binding.background.isInvisible = true
        updateOfflineState(song, listener)
        updateEditing(editing)
    }

    fun updateOfflineState(song: Song, listener: PlaylistDetailListAdapter.Listener) {
        boundSong = song
        boundListener = listener
        val disabled = listener.isSongDisabledOffline(song)
        isDisabledOffline = disabled
        binding.body.alpha = if (disabled) 0.38f else 1.0f
        binding.interactBody.isLongClickable = !disabled
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.interactBody.isActivated = isSelected
        binding.songAlbumCover.isActivated = isSelected
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.interactBody.isSelected = isActive
        binding.songAlbumCover.setPlaying(isPlaying)
    }

    override fun updateEditing(editing: Boolean) {
        binding.songDragHandle.isInvisible = !editing
        binding.songMenu.isInvisible = editing
        binding.interactBody.isEnabled = !editing
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_PLAYLIST_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            PlaylistSongViewHolder(
                ItemEditableSongBinding.inflate(parent.context.inflater, parent, false)
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK = SongViewHolder.DIFF_CALLBACK
    }
}
