package org.nov0caina.sounder.online.ui

import android.graphics.Rect
import android.view.LayoutInflater
import android.view.TouchDelegate
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.transitionFactory
import coil3.util.CoilUtils
import kotlin.math.roundToInt
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemHomeQuickAccessBinding
import org.nov0caina.sounder.image.coil.NetworkOnlyCrossfadeTransitionFactory
import org.nov0caina.sounder.online.model.QuickAccessItem
import org.nov0caina.sounder.ui.MotionPhysics
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics.QuickAccessLayoutMode
import org.nov0caina.sounder.ui.attachSpringTouchFeedback
import org.nov0caina.sounder.util.getAttrColorCompat

class HomeQuickAccessAdapter(
    private val onItemClick: (QuickAccessItem) -> Unit,
    private val onPlayClick: (QuickAccessItem) -> Unit,
    private val isItemPlaying: (QuickAccessItem) -> Boolean,
    private val isItemLoading: (QuickAccessItem) -> Boolean = { false },
    private val onItemLongClick: ((QuickAccessItem) -> Unit)? = null
) : ListAdapter<QuickAccessItem, HomeQuickAccessAdapter.ViewHolder>(DiffCallback) {

    private var layoutMode: QuickAccessLayoutMode = QuickAccessLayoutMode.REGULAR_TWO_COLUMN

    fun setLayoutMode(mode: QuickAccessLayoutMode) {
        if (layoutMode != mode) {
            layoutMode = mode
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount, PAYLOAD_LAYOUT_MODE_CHANGED)
            }
        }
    }

    fun refreshItemStates() {
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHomeQuickAccessBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
            return
        }
        val item = getItem(position)
        when {
            payloads.contains(PAYLOAD_LAYOUT_MODE_CHANGED) -> {
                holder.applyLayoutMode(layoutMode)
                holder.bindInteractiveState(item)
            }
            payloads.contains(PAYLOAD_STATE_CHANGED) -> {
                holder.bindInteractiveState(item)
            }
            else -> super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class ViewHolder(
        private val binding: ItemHomeQuickAccessBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var appliedMode: QuickAccessLayoutMode? = null
        private var boundCoverKey: String? = null

        init {
            binding.root.attachSpringTouchFeedback(MotionPhysics.DEFAULT_SQUISH_SCALE)
        }

        private fun dpToPx(dp: Int): Int =
            (dp * binding.root.resources.displayMetrics.density).roundToInt()

        fun applyLayoutMode(mode: QuickAccessLayoutMode) {
            if (appliedMode == mode) return
            appliedMode = mode

            val coverContainer = binding.quickAccessCoverContainer
            val coverParams = coverContainer.layoutParams
            val textContainer = binding.quickAccessTextContainer
            val playBtn = binding.quickAccessPlayBtn
            val playBtnParams = playBtn.layoutParams
            val loadingView = binding.quickAccessLoading
            val loadingParams = loadingView.layoutParams

            when (mode) {
                QuickAccessLayoutMode.REGULAR_TWO_COLUMN -> {
                    val coverPx = dpToPx(58)
                    coverParams.width = coverPx
                    coverParams.height = coverPx
                    coverContainer.layoutParams = coverParams
                    coverContainer.touchDelegate = null

                    textContainer.setPaddingRelative(dpToPx(10), dpToPx(4), dpToPx(4), dpToPx(4))
                    binding.quickAccessSubtitle.maxLines = 1

                    val btnPx = dpToPx(32)
                    playBtnParams.width = btnPx
                    playBtnParams.height = btnPx
                    playBtn.layoutParams = playBtnParams
                    loadingParams.width = btnPx
                    loadingParams.height = btnPx
                    loadingView.layoutParams = loadingParams
                }

                QuickAccessLayoutMode.COMPACT_TWO_COLUMN -> {
                    val coverPx = dpToPx(52)
                    coverParams.width = coverPx
                    coverParams.height = coverPx
                    coverContainer.layoutParams = coverParams

                    textContainer.setPaddingRelative(dpToPx(8), dpToPx(4), dpToPx(6), dpToPx(4))
                    binding.quickAccessSubtitle.maxLines = 1

                    coverContainer.post {
                        if (!coverContainer.isAttachedToWindow ||
                            appliedMode != QuickAccessLayoutMode.COMPACT_TWO_COLUMN
                        ) {
                            coverContainer.touchDelegate = null
                            return@post
                        }
                        val hitSize = dpToPx(40)
                        val w = coverContainer.width
                        val h = coverContainer.height
                        if (w > 0 && h > 0) {
                            val hitRect = Rect(
                                (w - hitSize).coerceAtLeast(0),
                                (h - hitSize).coerceAtLeast(0),
                                w,
                                h,
                            )
                            coverContainer.touchDelegate =
                                TouchDelegate(hitRect, binding.quickAccessCoverPlayBadge)
                        }
                    }
                }

                QuickAccessLayoutMode.SINGLE_COLUMN -> {
                    val coverPx = dpToPx(56)
                    coverParams.width = coverPx
                    coverParams.height = coverPx
                    coverContainer.layoutParams = coverParams
                    coverContainer.touchDelegate = null

                    textContainer.setPaddingRelative(dpToPx(12), dpToPx(6), dpToPx(6), dpToPx(6))
                    binding.quickAccessSubtitle.maxLines = 2

                    val btnPx = dpToPx(36)
                    playBtnParams.width = btnPx
                    playBtnParams.height = btnPx
                    playBtn.layoutParams = playBtnParams
                    loadingParams.width = btnPx
                    loadingParams.height = btnPx
                    loadingView.layoutParams = loadingParams
                }
            }
        }

        fun bindInteractiveState(item: QuickAccessItem) {
            val context = binding.root.context
            val isLoading = isItemLoading(item)
            val isPlaying = isItemPlaying(item)
            val isCompactBadgeMode = layoutMode == QuickAccessLayoutMode.COMPACT_TWO_COLUMN

            binding.quickAccessPlayBtn.isVisible = !isCompactBadgeMode && !isLoading
            binding.quickAccessLoading.isVisible = !isCompactBadgeMode && isLoading
            binding.quickAccessCoverPlayBadge.isVisible = isCompactBadgeMode && !isLoading
            binding.quickAccessCoverLoading.isVisible = isCompactBadgeMode && isLoading

            val playIconRes = if (isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_24
            val playDesc = context.getString(
                when {
                    isLoading -> R.string.desc_loading_playback
                    isPlaying -> R.string.btn_pause
                    else -> R.string.btn_play
                }
            )
            binding.quickAccessPlayBtn.setImageResource(playIconRes)
            binding.quickAccessPlayBtn.contentDescription = playDesc
            binding.quickAccessPlayBtn.isClickable = !isLoading
            binding.quickAccessCoverPlayBadge.setImageResource(playIconRes)
            binding.quickAccessCoverPlayBadge.contentDescription = playDesc
            binding.quickAccessCoverPlayBadge.isClickable = !isLoading

            if (isPlaying || isLoading) {
                binding.quickAccessCard.strokeColor = context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary).defaultColor
                binding.quickAccessCard.strokeWidth = (2 * context.resources.displayMetrics.density).toInt().coerceAtLeast(2)
                binding.quickAccessTitle.setTextColor(context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary))
            } else {
                binding.quickAccessCard.strokeColor = context.getAttrColorCompat(com.google.android.material.R.attr.colorOutlineVariant).defaultColor
                binding.quickAccessCard.strokeWidth = (1 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                binding.quickAccessTitle.setTextColor(context.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurface))
            }
        }

        fun bind(item: QuickAccessItem) {
            applyLayoutMode(layoutMode)

            binding.quickAccessTitle.text = item.title
            binding.quickAccessSubtitle.isVisible = !item.subtitle.isNullOrBlank()
            binding.quickAccessSubtitle.text = item.subtitle

            val localCoverFile = item.track?.localCoverPath?.let { java.io.File(it) }
                ?.takeIf { it.exists() && it.length() > 0L }
                ?: item.track?.id?.let {
                    org.nov0caina.sounder.online.cache.StreamingCacheManager.findCachedCoverFile(it)
                }

            val fallbackIconRes = item.iconRes ?: if (item.isFavorites) R.drawable.ic_favorite_24 else R.drawable.ic_song_24
            val nextCoverKey = when {
                item.isFavorites -> "favorites:$fallbackIconRes"
                localCoverFile != null -> "file:${localCoverFile.absolutePath}:${localCoverFile.lastModified()}"
                !item.imageUrl.isNullOrBlank() -> "url:${item.imageUrl}"
                else -> "placeholder:$fallbackIconRes"
            }

            if (boundCoverKey != nextCoverKey) {
                boundCoverKey = nextCoverKey
                if (item.isFavorites) {
                    CoilUtils.dispose(binding.quickAccessImage)
                    binding.quickAccessImage.setImageDrawable(null)
                    binding.quickAccessImage.isVisible = false
                    binding.quickAccessIcon.isVisible = true
                    binding.quickAccessIcon.setImageResource(fallbackIconRes)
                } else if (localCoverFile != null) {
                    binding.quickAccessIcon.isVisible = false
                    binding.quickAccessImage.isVisible = true
                    binding.quickAccessImage.load(localCoverFile) {
                        transitionFactory(NetworkOnlyCrossfadeTransitionFactory.INSTANCE)
                        listener(
                            onError = { _, _ ->
                                binding.quickAccessImage.isVisible = false
                                binding.quickAccessIcon.isVisible = true
                                binding.quickAccessIcon.setImageResource(fallbackIconRes)
                            }
                        )
                    }
                } else if (!item.imageUrl.isNullOrBlank()) {
                    binding.quickAccessIcon.isVisible = false
                    binding.quickAccessImage.isVisible = true
                    binding.quickAccessImage.load(item.imageUrl) {
                        transitionFactory(NetworkOnlyCrossfadeTransitionFactory.INSTANCE)
                        listener(
                            onError = { _, _ ->
                                binding.quickAccessImage.isVisible = false
                                binding.quickAccessIcon.isVisible = true
                                binding.quickAccessIcon.setImageResource(fallbackIconRes)
                            }
                        )
                    }
                } else {
                    CoilUtils.dispose(binding.quickAccessImage)
                    binding.quickAccessImage.setImageDrawable(null)
                    binding.quickAccessImage.isVisible = false
                    binding.quickAccessIcon.isVisible = true
                    binding.quickAccessIcon.setImageResource(fallbackIconRes)
                }
            }

            bindInteractiveState(item)

            binding.root.setOnClickListener {
                if (!isItemLoading(item)) {
                    onItemClick(item)
                }
            }

            binding.root.setOnLongClickListener {
                if (onItemLongClick != null) {
                    onItemLongClick.invoke(item)
                    true
                } else {
                    false
                }
            }

            binding.quickAccessPlayBtn.setOnClickListener {
                if (!isItemLoading(item)) {
                    onPlayClick(item)
                }
            }
            binding.quickAccessCoverPlayBadge.setOnClickListener {
                if (!isItemLoading(item)) {
                    onPlayClick(item)
                }
            }
        }
    }

    private companion object {
        const val PAYLOAD_LAYOUT_MODE_CHANGED = "layout_mode_changed"
        const val PAYLOAD_STATE_CHANGED = "state_changed"
    }

    private object DiffCallback : DiffUtil.ItemCallback<QuickAccessItem>() {
        override fun areItemsTheSame(oldItem: QuickAccessItem, newItem: QuickAccessItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: QuickAccessItem, newItem: QuickAccessItem): Boolean =
            oldItem == newItem
    }
}
