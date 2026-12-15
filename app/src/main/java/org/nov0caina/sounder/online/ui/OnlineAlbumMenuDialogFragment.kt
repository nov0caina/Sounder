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
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import coil3.request.crossfade
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.ShapeAppearanceModel
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.parcelize.Parcelize
import org.nov0caina.sounder.InnerDirections
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogOnlineMenuBinding
import org.nov0caina.sounder.list.ClickableListListener
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.list.menu.MenuItemAdapter
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.repository.SavedAlbumRepository
import org.nov0caina.sounder.playback.PlaybackViewModel
import org.nov0caina.sounder.ui.ViewBindingBottomSheetDialogFragment
import org.nov0caina.sounder.util.navigateSafe

@Parcelize
data class OnlineAlbumMenuArgs(
    val albumId: String,
    val title: String,
    val year: String? = null,
    val coverUrl: String? = null,
    val artistName: String? = null,
    val artistId: String? = null,
    val hideViewAlbum: Boolean = false,
    val hideGoToArtist: Boolean = false,
    val trackCount: Int = -1,
    val totalDurationMs: Long = -1L,
) : Parcelable

/**
 * Contextual bottom-sheet menu for online albums across Inicio recommendations and online
 * catalog screens.
 */
@AndroidEntryPoint
class OnlineAlbumMenuDialogFragment :
    ViewBindingBottomSheetDialogFragment<DialogOnlineMenuBinding>(),
    ClickableListListener<MenuItem> {

    @Inject lateinit var exclusionManager: RecommendationExclusionManager
    @Inject lateinit var savedAlbumRepository: SavedAlbumRepository

    private val catalogActionModel: OnlineCatalogActionViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val args: OnlineAlbumMenuDialogFragmentArgs by navArgs()
    private val menuAdapter = MenuItemAdapter(@Suppress("LeakingThis") this)

    private fun toSummary(album: OnlineAlbumMenuArgs) =
        OnlineAlbumSummary(
            id = album.albumId,
            title = album.title,
            year = album.year,
            coverUrl = album.coverUrl,
            artistName = album.artistName,
            artistId = album.artistId,
        )

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogOnlineMenuBinding.inflate(inflater)

    @SuppressLint("RestrictedApi")
    override fun onBindingCreated(binding: DialogOnlineMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val album = args.album
        val summary = toSummary(album)

        binding.menuName.isSelected = true
        binding.menuInfo.isSelected = true
        binding.menuType.setText(R.string.lbl_album)
        binding.menuName.text = album.title
        binding.menuInfo.text = listOfNotNull(
            album.artistName?.takeIf { it.isNotBlank() },
            album.year?.takeIf { it.isNotBlank() },
        ).joinToString(" • ").ifBlank { getString(R.string.lbl_album) }

        val cornerRadius = resources.getDimension(R.dimen.spacing_small)
        binding.menuCover.shapeAppearanceModel = ShapeAppearanceModel.builder()
            .setAllCorners(CornerFamily.ROUNDED, cornerRadius)
            .build()
        if (!album.coverUrl.isNullOrBlank()) {
            binding.menuCover.load(album.coverUrl) { crossfade(true) }
        } else {
            binding.menuCover.setImageResource(R.drawable.ic_album_24)
        }

        binding.menuOptionRecycler.apply {
            adapter = menuAdapter
            itemAnimator = null
        }

        val builder = MenuBuilder(requireContext())
        SupportMenuInflater(requireContext()).inflate(R.menu.online_album, builder)

        builder.findItem(R.id.action_view_album)?.isVisible = !album.hideViewAlbum
        val hasArtistTarget =
            !album.artistName.isNullOrBlank() || !album.artistId.isNullOrBlank()
        builder.findItem(R.id.action_artist_details)?.isVisible =
            !album.hideGoToArtist && hasArtistTarget

        val isSaved = savedAlbumRepository.isSavedCached(album.albumId)
        builder.findItem(R.id.action_toggle_save_album)?.apply {
            setTitle(
                if (isSaved) R.string.lbl_remove_from_library else R.string.lbl_save_to_library
            )
            setIcon(if (isSaved) R.drawable.ic_favorite_24 else R.drawable.ic_favorite_border_24)
        }

        val isExcluded = exclusionManager.filter.value.findDirectAlbumExclusion(summary) != null
        builder.findItem(R.id.action_exclude_recommendation)?.apply {
            setTitle(
                if (isExcluded) R.string.lbl_allow_in_recommendations else R.string.lbl_exclude_album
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
        val album = args.album
        val summary = toSummary(album)
        val act = activity
        val navController = findNavController()
        navController.navigateUp()

        when (item.itemId) {
            R.id.action_play -> catalogActionModel.playAlbum(summary, playbackModel, shuffle = false)
            R.id.action_shuffle -> catalogActionModel.playAlbum(summary, playbackModel, shuffle = true)
            R.id.action_play_next -> catalogActionModel.playAlbumNext(summary, playbackModel)
            R.id.action_queue_add -> catalogActionModel.addAlbumToQueue(summary, playbackModel)
            R.id.action_playlist_add -> catalogActionModel.addAlbumToPlaylist(summary, musicModel)
            R.id.action_download_album -> catalogActionModel.downloadAlbum(summary)
            R.id.action_toggle_save_album -> catalogActionModel.toggleSaveAlbum(summary)
            R.id.action_view_album -> {
                navController.navigateSafe(
                    InnerDirections.actionGlobalOnlineAlbum(
                        album.albumId,
                        album.title,
                        album.artistName.orEmpty(),
                        album.artistId.orEmpty(),
                    )
                )
            }
            R.id.action_detail -> {
                navController.navigateSafe(
                    InnerDirections.actionGlobalOnlineAlbumDetail(
                        OnlineAlbumDetailArgs(
                            albumId = album.albumId,
                            title = album.title,
                            artistName = album.artistName,
                            year = album.year,
                            trackCount = album.trackCount,
                            totalDurationMs = album.totalDurationMs,
                        )
                    )
                )
            }
            R.id.action_artist_details -> {
                navController.navigateSafe(
                    InnerDirections.actionGlobalOnlineArtist(
                        album.artistId.orEmpty(),
                        album.artistName.orEmpty(),
                    )
                )
            }
            R.id.action_exclude_recommendation -> {
                exclusionManager.toggleAlbumExclusionAsync(summary) { isNowExcluded, entity ->
                    val msgRes = if (isNowExcluded) {
                        R.string.msg_album_excluded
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
