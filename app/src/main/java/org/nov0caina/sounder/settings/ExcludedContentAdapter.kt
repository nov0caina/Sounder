package org.nov0caina.sounder.settings

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.error
import coil3.request.transitionFactory
import coil3.util.CoilUtils
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemExcludedContentBinding
import org.nov0caina.sounder.image.coil.NetworkOnlyCrossfadeTransitionFactory
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.ExcludedRecommendationType

internal class ExcludedContentShapeCache(
    private val circleFactory: () -> ShapeAppearanceModel = {
        ShapeAppearanceModel.builder()
            .setAllCornerSizes(RelativeCornerSize(0.5f))
            .build()
    },
    private val roundedFactory: (Float) -> ShapeAppearanceModel = { cornerRadiusPx ->
        ShapeAppearanceModel.builder()
            .setAllCorners(CornerFamily.ROUNDED, cornerRadiusPx)
            .build()
    },
) {
    private var cachedCircleShape: ShapeAppearanceModel? = null
    private var cachedRoundedSquareShape: ShapeAppearanceModel? = null
    private var cachedRoundedCornerRadiusPx: Float = -1f

    fun resolve(
        type: ExcludedRecommendationType,
        cornerRadiusPx: Float,
    ): ShapeAppearanceModel {
        if (type == ExcludedRecommendationType.ARTIST) {
            return cachedCircleShape ?: circleFactory().also { cachedCircleShape = it }
        }
        val existing = cachedRoundedSquareShape
        if (existing != null && cachedRoundedCornerRadiusPx == cornerRadiusPx) {
            return existing
        }
        return roundedFactory(cornerRadiusPx).also {
            cachedRoundedCornerRadiusPx = cornerRadiusPx
            cachedRoundedSquareShape = it
        }
    }
}

class ExcludedContentAdapter(
    private val onRestoreClick: (ExcludedRecommendationEntity) -> Unit,
) : ListAdapter<ExcludedRecommendationEntity, ExcludedContentAdapter.ViewHolder>(DiffCallback) {

    private val shapeCache = ExcludedContentShapeCache()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemExcludedContentBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    internal fun resolveShapeModel(
        type: ExcludedRecommendationType,
        cornerRadiusPx: Float,
    ): ShapeAppearanceModel = shapeCache.resolve(type, cornerRadiusPx)

    inner class ViewHolder(
        private val binding: ItemExcludedContentBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundCoverKey: String? = null

        fun bind(entity: ExcludedRecommendationEntity) {
            val ctx = binding.root.context
            binding.excludedItemTitle.text = entity.title

            val typeLabel = when (entity.recommendationType) {
                ExcludedRecommendationType.SONG -> ctx.getString(R.string.lbl_song)
                ExcludedRecommendationType.ALBUM -> ctx.getString(R.string.lbl_album)
                ExcludedRecommendationType.ARTIST -> ctx.getString(R.string.lbl_artist)
            }
            binding.excludedItemSubtitle.text = listOfNotNull(
                entity.subtitle?.takeIf { it.isNotBlank() },
                typeLabel,
            ).joinToString(" • ")

            val radius = ctx.resources.getDimension(R.dimen.spacing_small)
            binding.excludedItemImage.shapeAppearanceModel =
                resolveShapeModel(entity.recommendationType, radius)

            val placeholderRes = when (entity.recommendationType) {
                ExcludedRecommendationType.SONG -> R.drawable.ic_song_24
                ExcludedRecommendationType.ALBUM -> R.drawable.ic_album_24
                ExcludedRecommendationType.ARTIST -> R.drawable.ic_artist_24
            }
            val artworkUrl = entity.artworkUrl?.takeIf { it.isNotBlank() }
            val nextCoverKey = if (artworkUrl != null) "url:$artworkUrl" else "placeholder:$placeholderRes"
            if (boundCoverKey != nextCoverKey) {
                boundCoverKey = nextCoverKey
                if (artworkUrl != null) {
                    binding.excludedItemImage.load(artworkUrl) {
                        transitionFactory(NetworkOnlyCrossfadeTransitionFactory.INSTANCE)
                        error(placeholderRes)
                    }
                } else {
                    CoilUtils.dispose(binding.excludedItemImage)
                    binding.excludedItemImage.setImageResource(placeholderRes)
                }
            }

            binding.excludedItemRestoreBtn.setOnClickListener {
                onRestoreClick(entity)
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<ExcludedRecommendationEntity>() {
        override fun areItemsTheSame(
            oldItem: ExcludedRecommendationEntity,
            newItem: ExcludedRecommendationEntity,
        ): Boolean = oldItem.entryKey == newItem.entryKey

        override fun areContentsTheSame(
            oldItem: ExcludedRecommendationEntity,
            newItem: ExcludedRecommendationEntity,
        ): Boolean = oldItem == newItem
    }
}
