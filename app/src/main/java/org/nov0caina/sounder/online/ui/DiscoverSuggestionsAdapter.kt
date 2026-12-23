package org.nov0caina.sounder.online.ui

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import coil3.request.error
import coil3.request.placeholder
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemSuggestionDividerBinding
import org.nov0caina.sounder.databinding.ItemSuggestionEntityBinding
import org.nov0caina.sounder.databinding.ItemSuggestionQueryBinding
import org.nov0caina.sounder.databinding.ItemSuggestionRecentHeaderBinding
import org.nov0caina.sounder.image.coil.ThumbnailUrlQuantizer
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.SearchQuerySuggestion
import org.nov0caina.sounder.util.getAttrColorCompat

/**
 * RecyclerView adapter rendering hybrid Discover search suggestions:
 * recent search header, recent queries, bold-highlighted query predictions, and direct
 * artist/ATV-song/album entity shortcuts.
 */
class DiscoverSuggestionsAdapter(
    private val onQueryClick: (String) -> Unit,
    private val onFillQueryClick: (String) -> Unit,
    private val onRemoveRecentClick: (String) -> Unit,
    private val onClearRecentClick: () -> Unit,
    private val onArtistClick: (OnlineArtistSummary) -> Unit,
    private val onSongClick: (OnlineTrack) -> Unit,
    private val onAlbumClick: (OnlineAlbumSummary) -> Unit,
    private val isTrackLoading: (String) -> Boolean = { false },
    private val isTrackPlaying: (OnlineTrack) -> Boolean = { false },
    private val onArtistLongClick: ((OnlineArtistSummary) -> Unit)? = null,
    private val onSongLongClick: ((OnlineTrack) -> Unit)? = null,
    private val onAlbumLongClick: ((OnlineAlbumSummary) -> Unit)? = null,
) : ListAdapter<DiscoverSuggestionItem, RecyclerView.ViewHolder>(DiffCallback) {

    /**
     * Refreshes inline loading spinners on song entity rows without rebinding artwork or text.
     */
    fun refreshTrackStates() {
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_LOADING_STATE)
        }
    }

    override fun getItemViewType(position: Int): Int =
        when (getItem(position)) {
            DiscoverSuggestionItem.RecentHeader -> VIEW_TYPE_RECENT_HEADER
            is DiscoverSuggestionItem.RecentQuery -> VIEW_TYPE_RECENT_QUERY
            is DiscoverSuggestionItem.QueryPrediction -> VIEW_TYPE_QUERY_PREDICTION
            DiscoverSuggestionItem.EntityDivider -> VIEW_TYPE_DIVIDER
            is DiscoverSuggestionItem.DirectEntity -> VIEW_TYPE_ENTITY
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_RECENT_HEADER -> RecentHeaderViewHolder(
                ItemSuggestionRecentHeaderBinding.inflate(inflater, parent, false)
            )
            VIEW_TYPE_RECENT_QUERY, VIEW_TYPE_QUERY_PREDICTION -> QueryViewHolder(
                ItemSuggestionQueryBinding.inflate(inflater, parent, false)
            )
            VIEW_TYPE_DIVIDER -> DividerViewHolder(
                ItemSuggestionDividerBinding.inflate(inflater, parent, false)
            )
            VIEW_TYPE_ENTITY -> EntityViewHolder(
                ItemSuggestionEntityBinding.inflate(inflater, parent, false)
            )
            else -> error("Unsupported suggestion view type: $viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            DiscoverSuggestionItem.RecentHeader -> (holder as RecentHeaderViewHolder).bind()
            is DiscoverSuggestionItem.RecentQuery -> (holder as QueryViewHolder).bindRecent(item.query)
            is DiscoverSuggestionItem.QueryPrediction -> (holder as QueryViewHolder).bindPrediction(item.suggestion)
            DiscoverSuggestionItem.EntityDivider -> Unit
            is DiscoverSuggestionItem.DirectEntity -> (holder as EntityViewHolder).bind(item.entity)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        if (payloads.contains(PAYLOAD_LOADING_STATE)) {
            val item = getItem(position)
            if (holder is EntityViewHolder && item is DiscoverSuggestionItem.DirectEntity) {
                holder.bindLoadingState(item.entity)
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class RecentHeaderViewHolder(
        private val binding: ItemSuggestionRecentHeaderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind() {
            binding.suggestionRecentClearBtn.setOnClickListener {
                onClearRecentClick()
            }
        }
    }

    inner class QueryViewHolder(
        private val binding: ItemSuggestionQueryBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bindRecent(query: String) {
            binding.suggestionQueryIcon.setImageResource(R.drawable.ic_history_24)
            binding.suggestionQueryText.text = query
            binding.suggestionQueryActionBtn.setIconResource(R.drawable.ic_close_24)
            binding.suggestionQueryActionBtn.contentDescription =
                binding.root.context.getString(R.string.desc_remove_recent_search)
            binding.root.setOnClickListener { onQueryClick(query) }
            binding.suggestionQueryActionBtn.setOnClickListener { onRemoveRecentClick(query) }
        }

        fun bindPrediction(suggestion: SearchQuerySuggestion) {
            binding.suggestionQueryIcon.setImageResource(R.drawable.ic_search_24)
            binding.suggestionQueryText.text = formatRuns(suggestion)
            binding.suggestionQueryActionBtn.setIconResource(R.drawable.ic_north_west_24)
            binding.suggestionQueryActionBtn.contentDescription =
                binding.root.context.getString(R.string.desc_fill_search_query)
            binding.root.setOnClickListener { onQueryClick(suggestion.query) }
            binding.suggestionQueryActionBtn.setOnClickListener { onFillQueryClick(suggestion.query) }
        }

        private fun formatRuns(suggestion: SearchQuerySuggestion): CharSequence {
            if (suggestion.runs.isEmpty()) return suggestion.query
            val builder = SpannableStringBuilder()
            for (run in suggestion.runs) {
                val start = builder.length
                builder.append(run.text)
                if (run.isBold && run.text.isNotEmpty()) {
                    builder.setSpan(
                        StyleSpan(Typeface.BOLD),
                        start,
                        builder.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
            return builder
        }
    }

    class DividerViewHolder(binding: ItemSuggestionDividerBinding) : RecyclerView.ViewHolder(binding.root)

    inner class EntityViewHolder(
        private val binding: ItemSuggestionEntityBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        private val circleShape: ShapeAppearanceModel =
            ShapeAppearanceModel.builder()
                .setAllCornerSizes(RelativeCornerSize(0.5f))
                .build()
        private val roundedShape: ShapeAppearanceModel =
            ShapeAppearanceModel.builder()
                .setAllCornerSizes(binding.root.resources.displayMetrics.density * 8f)
                .build()
        private var boundArtworkKey: String? = null

        fun bind(entity: OnlineSearchSuggestionEntity) {
            val ctx = binding.root.context
            when (entity) {
                is OnlineSearchSuggestionEntity.Artist -> {
                    val artist = entity.artist
                    binding.suggestionEntityTitle.text = artist.name
                    val artistLabel = ctx.getString(R.string.lbl_artist)
                    val subtitle = if (!artist.subtitle.isNullOrBlank()) {
                        "$artistLabel • ${artist.subtitle}"
                    } else {
                        artistLabel
                    }
                    binding.suggestionEntitySubtitle.text = subtitle
                    binding.suggestionEntitySubtitle.isVisible = true
                    binding.suggestionEntityArtwork.shapeAppearanceModel = circleShape
                    bindArtwork(artist.avatarUrl, R.drawable.ic_artist_24)
                    binding.suggestionEntityTrailingIcon.setImageResource(R.drawable.ic_chevron_right_24)
                    binding.root.setOnClickListener { onArtistClick(artist) }
                    if (onArtistLongClick != null) {
                        binding.root.setOnLongClickListener {
                            onArtistLongClick.invoke(artist)
                            true
                        }
                    } else {
                        binding.root.setOnLongClickListener(null)
                    }
                }

                is OnlineSearchSuggestionEntity.Song -> {
                    val track = entity.track
                    binding.suggestionEntityTitle.text = track.title
                    val songLabel = ctx.getString(R.string.lbl_song)
                    val subtitle = if (track.artist.isNotBlank()) {
                        "$songLabel • ${track.artist}"
                    } else {
                        songLabel
                    }
                    binding.suggestionEntitySubtitle.text = subtitle
                    binding.suggestionEntitySubtitle.isVisible = true
                    binding.suggestionEntityArtwork.shapeAppearanceModel = roundedShape
                    bindArtwork(track.artworkUrl, R.drawable.ic_song_24)
                    binding.suggestionEntityTrailingIcon.setImageResource(R.drawable.ic_play_24)
                    binding.root.setOnClickListener { onSongClick(track) }
                    if (onSongLongClick != null) {
                        binding.root.setOnLongClickListener {
                            onSongLongClick.invoke(track)
                            true
                        }
                    } else {
                        binding.root.setOnLongClickListener(null)
                    }
                }

                is OnlineSearchSuggestionEntity.Album -> {
                    val album = entity.album
                    binding.suggestionEntityTitle.text = album.title
                    val albumLabel = ctx.getString(R.string.lbl_album)
                    val subtitleParts = buildList {
                        add(albumLabel)
                        album.artistName?.takeIf { it.isNotBlank() }?.let(::add)
                        album.year?.takeIf { it.isNotBlank() }?.let(::add)
                    }
                    binding.suggestionEntitySubtitle.text = subtitleParts.joinToString(" • ")
                    binding.suggestionEntitySubtitle.isVisible = true
                    binding.suggestionEntityArtwork.shapeAppearanceModel = roundedShape
                    bindArtwork(album.coverUrl, R.drawable.ic_album_24)
                    binding.suggestionEntityTrailingIcon.setImageResource(R.drawable.ic_chevron_right_24)
                    binding.root.setOnClickListener { onAlbumClick(album) }
                    if (onAlbumLongClick != null) {
                        binding.root.setOnLongClickListener {
                            onAlbumLongClick.invoke(album)
                            true
                        }
                    } else {
                        binding.root.setOnLongClickListener(null)
                    }
                }
            }
            bindLoadingState(entity)
        }

        fun bindLoadingState(entity: OnlineSearchSuggestionEntity) {
            val ctx = binding.root.context
            if (entity is OnlineSearchSuggestionEntity.Song) {
                val loading = isTrackLoading(entity.track.id)
                val playing = isTrackPlaying(entity.track)
                binding.suggestionEntityTitle.setTextColor(
                    ctx.getAttrColorCompat(
                        if (playing) androidx.appcompat.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOnSurface
                    )
                )
                binding.suggestionEntityTrailingIcon.setImageResource(
                    if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_24
                )
                ImageViewCompat.setImageTintList(
                    binding.suggestionEntityTrailingIcon,
                    ctx.getAttrColorCompat(
                        if (playing) androidx.appcompat.R.attr.colorPrimary
                        else com.google.android.material.R.attr.colorOutline
                    )
                )
                binding.suggestionEntityTrailingIcon.contentDescription =
                    ctx.getString(if (playing) R.string.btn_pause else R.string.btn_play)
                binding.suggestionEntityLoading.isVisible = loading
                binding.suggestionEntityTrailingIcon.isVisible = !loading
            } else {
                binding.suggestionEntityTitle.setTextColor(
                    ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurface)
                )
                ImageViewCompat.setImageTintList(
                    binding.suggestionEntityTrailingIcon,
                    ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOutline)
                )
                binding.suggestionEntityTrailingIcon.contentDescription = null
                binding.suggestionEntityLoading.isVisible = false
                binding.suggestionEntityTrailingIcon.isVisible = true
            }
        }

        private fun bindArtwork(url: String?, fallbackRes: Int) {
            val nextKey = "${url.orEmpty()}|$fallbackRes"
            if (boundArtworkKey == nextKey) return
            boundArtworkKey = nextKey
            val cleanUrl = url?.takeIf { it.isNotBlank() }
            if (cleanUrl != null) {
                val bucketPx = ThumbnailUrlQuantizer.BUCKET_SMALL_PX
                binding.suggestionEntityArtwork.load(cleanUrl) {
                    size(bucketPx, bucketPx)
                    crossfade(true)
                    placeholder(fallbackRes)
                    error(fallbackRes)
                }
            } else {
                binding.suggestionEntityArtwork.setImageResource(fallbackRes)
            }
        }
    }

    private companion object {
        const val PAYLOAD_LOADING_STATE = "payload_loading_state"
        const val VIEW_TYPE_RECENT_HEADER = 0
        const val VIEW_TYPE_RECENT_QUERY = 1
        const val VIEW_TYPE_QUERY_PREDICTION = 2
        const val VIEW_TYPE_DIVIDER = 3
        const val VIEW_TYPE_ENTITY = 4

        val DiffCallback = object : DiffUtil.ItemCallback<DiscoverSuggestionItem>() {
            override fun areItemsTheSame(
                oldItem: DiscoverSuggestionItem,
                newItem: DiscoverSuggestionItem,
            ): Boolean = oldItem.stableId == newItem.stableId

            override fun areContentsTheSame(
                oldItem: DiscoverSuggestionItem,
                newItem: DiscoverSuggestionItem,
            ): Boolean = oldItem == newItem
        }
    }
}
