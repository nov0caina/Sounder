package org.nov0caina.sounder.settings

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import coil3.util.CoilUtils
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemExcludedContentBinding
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.ExcludedRecommendationType

class ExcludedContentAdapter(
    private val onRestoreClick: (ExcludedRecommendationEntity) -> Unit,
) : ListAdapter<ExcludedRecommendationEntity, ExcludedContentAdapter.ViewHolder>(DiffCallback) {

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

    inner class ViewHolder(
        private val binding: ItemExcludedContentBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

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

            val shapeModel = if (entity.recommendationType == ExcludedRecommendationType.ARTIST) {
                ShapeAppearanceModel.builder()
                    .setAllCornerSizes(RelativeCornerSize(0.5f))
                    .build()
            } else {
                val radius = ctx.resources.getDimension(R.dimen.spacing_small)
                ShapeAppearanceModel.builder()
                    .setAllCorners(CornerFamily.ROUNDED, radius)
                    .build()
            }
            binding.excludedItemImage.shapeAppearanceModel = shapeModel

            val placeholderRes = when (entity.recommendationType) {
                ExcludedRecommendationType.SONG -> R.drawable.ic_song_24
                ExcludedRecommendationType.ALBUM -> R.drawable.ic_album_24
                ExcludedRecommendationType.ARTIST -> R.drawable.ic_artist_24
            }
            CoilUtils.dispose(binding.excludedItemImage)
            binding.excludedItemImage.setImageDrawable(null)
            if (!entity.artworkUrl.isNullOrBlank()) {
                binding.excludedItemImage.load(entity.artworkUrl) {
                    crossfade(true)
                }
            } else {
                binding.excludedItemImage.setImageResource(placeholderRes)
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
