package org.nov0caina.sounder.online.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.appcompat.view.SupportMenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.children
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogOnlineMenuBinding
import org.nov0caina.sounder.list.ClickableListListener
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.list.menu.MenuItemAdapter
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.ui.ViewBindingBottomSheetDialogFragment
import org.nov0caina.sounder.util.navigateSafe
import org.nov0caina.sounder.util.showToast

@Parcelize
data class OnlineArtistMenuArgs(
    val artistId: String,
    val name: String,
    val avatarUrl: String? = null,
    val subtitle: String? = null,
    val hideGoToArtist: Boolean = false,
    val showRemoveRecent: Boolean = false,
) : Parcelable

/**
 * Contextual bottom-sheet menu for online artists across Inicio, Discover search results,
 * Recent Artists, and online artist profiles.
 */
@AndroidEntryPoint
class OnlineArtistMenuDialogFragment :
    ViewBindingBottomSheetDialogFragment<DialogOnlineMenuBinding>(),
    ClickableListListener<MenuItem> {

    @Inject lateinit var exclusionManager: RecommendationExclusionManager
    @Inject lateinit var favoriteArtistDao: FavoriteArtistDao

    private val catalogActionModel: OnlineCatalogActionViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val args: OnlineArtistMenuDialogFragmentArgs by navArgs()
    private val menuAdapter = MenuItemAdapter(@Suppress("LeakingThis") this)

    private fun toSummary(artist: OnlineArtistMenuArgs) =
        OnlineArtistSummary(
            id = artist.artistId,
            name = artist.name,
            avatarUrl = artist.avatarUrl,
            subtitle = artist.subtitle,
        )

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogOnlineMenuBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogOnlineMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val artist = args.artist

        binding.menuName.isSelected = true
        binding.menuInfo.isSelected = true
        binding.menuType.setText(R.string.lbl_artist)
        binding.menuName.text = artist.name
        binding.menuInfo.text =
            artist.subtitle?.takeIf { it.isNotBlank() } ?: getString(R.string.lbl_artist)

        binding.menuCover.shapeAppearanceModel = ShapeAppearanceModel.builder()
            .setAllCornerSizes(RelativeCornerSize(0.5f))
            .build()
        if (!artist.avatarUrl.isNullOrBlank()) {
            binding.menuCover.load(artist.avatarUrl) { crossfade(true) }
        } else {
            binding.menuCover.setImageResource(R.drawable.ic_artist_24)
        }

        binding.menuOptionRecycler.apply {
            adapter = menuAdapter
            itemAnimator = null
        }

        populateMenu(isFavorite = false)
        viewLifecycleOwner.lifecycleScope.launch {
            val favs = favoriteArtistDao.getAll()
            val isFav = favs.any {
                (artist.artistId.isNotBlank() && it.id == artist.artistId) ||
                    it.name.equals(artist.name, ignoreCase = true)
            }
            if (isFav) {
                populateMenu(isFavorite = true)
            }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun populateMenu(isFavorite: Boolean) {
        val ctx = context ?: return
        val artist = args.artist
        val summary = toSummary(artist)

        val builder = MenuBuilder(ctx)
        SupportMenuInflater(ctx).inflate(R.menu.online_artist, builder)

        builder.findItem(R.id.action_artist_details)?.isVisible = !artist.hideGoToArtist
        builder.findItem(R.id.action_remove_recent)?.isVisible = artist.showRemoveRecent

        builder.findItem(R.id.action_favorite_artist)?.apply {
            setIcon(if (isFavorite) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24)
            setTitle(if (isFavorite) R.string.lbl_remove_favorite else R.string.lbl_add_favorite)
        }

        val isExcluded = exclusionManager.filter.value.findDirectArtistExclusion(summary) != null
        builder.findItem(R.id.action_exclude_recommendation)?.apply {
            setTitle(
                if (isExcluded) R.string.lbl_allow_in_recommendations else R.string.lbl_exclude_artist
            )
            setIcon(if (isExcluded) R.drawable.ic_restore_24 else R.drawable.ic_block_24)
        }

        val visible = builder.children.filter { it.isVisible }.toMutableList()
        menuAdapter.update(visible, UpdateInstructions.Diff)
    }

    override fun onDestroyBinding(binding: DialogOnlineMenuBinding) {
        super.onDestroyBinding(binding)
        binding.menuName.isSelected = false
        binding.menuInfo.isSelected = false
        binding.menuOptionRecycler.adapter = null
    }

    override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
        val artist = args.artist
        val summary = toSummary(artist)
        val act = activity
        val navController = findNavController()
        navController.navigateUp()

        when (item.itemId) {
            R.id.action_shuffle -> catalogActionModel.shuffleArtist(summary, playbackModel)
            R.id.action_play_next -> catalogActionModel.playArtistNext(summary, playbackModel)
            R.id.action_queue_add -> catalogActionModel.addArtistToQueue(summary, playbackModel)
            R.id.action_favorite_artist -> {
                catalogActionModel.toggleFavoriteArtist(summary) { isFav ->
                    act?.showToast(
                        if (isFav) R.string.lng_added_favorite else R.string.lng_removed_favorite
                    )
                }
            }
            R.id.action_artist_details -> {
                navController.navigateSafe(
                    InnerDirections.actionGlobalOnlineArtist(artist.artistId, artist.name)
                )
            }
            R.id.action_remove_recent -> {
                catalogActionModel.removeRecentArtist(summary) {
                    UndoSnackbarHelper.show(act, R.string.msg_recent_artist_removed) {
                        catalogActionModel.restoreRecentArtist(summary)
                    }
                }
            }
            R.id.action_exclude_recommendation -> {
                exclusionManager.toggleArtistExclusionAsync(summary) { isNowExcluded, entity ->
                    val msgRes = if (isNowExcluded) {
                        R.string.msg_artist_excluded
                    } else {
                        R.string.msg_recommendation_restored
                    }
                    UndoSnackbarHelper.show(act, msgRes) {
                        exclusionManager.revertToggleAsync(isNowExcluded, entity)
                    }
                }
            }
        }
    }
}
