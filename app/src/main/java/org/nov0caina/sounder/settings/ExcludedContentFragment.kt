package org.nov0caina.sounder.settings

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentExcludedContentBinding
import org.nov0caina.sounder.online.ui.UndoSnackbarHelper
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.showToast
import org.nov0caina.sounder.util.systemBarInsetsCompat

@AndroidEntryPoint
class ExcludedContentFragment : ViewBindingFragment<FragmentExcludedContentBinding>() {

    private val viewModel: ExcludedContentViewModel by viewModels()
    private var contentAdapter: ExcludedContentAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentExcludedContentBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentExcludedContentBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.excludedAppbar.liftOnScrollTargetViewId = R.id.excluded_recycler
        binding.excludedToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        binding.excludedToolbar.inflateMenu(R.menu.toolbar_excluded_content)
        binding.excludedToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_restore_all) {
                confirmRestoreAll()
                true
            } else {
                false
            }
        }

        binding.excludedRecycler.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
            insets
        }

        contentAdapter = ExcludedContentAdapter { entity ->
            viewModel.restoreItem(entity)
            UndoSnackbarHelper.show(activity, R.string.msg_recommendation_restored) {
                viewModel.reExcludeItem(entity)
            }
        }
        binding.excludedRecycler.apply {
            adapter = contentAdapter
        }

        binding.excludedChipAll.setOnClickListener {
            viewModel.setFilter(ExcludedContentFilter.ALL)
        }
        binding.excludedChipSongs.setOnClickListener {
            viewModel.setFilter(ExcludedContentFilter.SONG)
        }
        binding.excludedChipAlbums.setOnClickListener {
            viewModel.setFilter(ExcludedContentFilter.ALBUM)
        }
        binding.excludedChipArtists.setOnClickListener {
            viewModel.setFilter(ExcludedContentFilter.ARTIST)
        }

        collectImmediately(viewModel.state, ::renderState)
    }

    private fun renderState(state: ExcludedContentState) {
        val b = binding ?: return
        b.excludedToolbar.menu.findItem(R.id.action_restore_all)?.isVisible = state.allCount > 0

        updateChip(
            button = b.excludedChipAll,
            label = getString(R.string.filter_chip_all),
            count = state.allCount,
            selected = state.activeFilter == ExcludedContentFilter.ALL,
        )
        updateChip(
            button = b.excludedChipSongs,
            label = getString(R.string.lbl_songs),
            count = state.songCount,
            selected = state.activeFilter == ExcludedContentFilter.SONG,
        )
        updateChip(
            button = b.excludedChipAlbums,
            label = getString(R.string.filter_chip_albums),
            count = state.albumCount,
            selected = state.activeFilter == ExcludedContentFilter.ALBUM,
        )
        updateChip(
            button = b.excludedChipArtists,
            label = getString(R.string.filter_chip_artists),
            count = state.artistCount,
            selected = state.activeFilter == ExcludedContentFilter.ARTIST,
        )

        contentAdapter?.submitList(state.filteredItems)

        val isEmpty = state.filteredItems.isEmpty()
        b.excludedEmptyContainer.isVisible = isEmpty
        b.excludedRecycler.isVisible = !isEmpty
        if (isEmpty) {
            if (state.allCount == 0) {
                b.excludedEmptyTitle.setText(R.string.lbl_excluded_empty_title)
                b.excludedEmptyDesc.isVisible = true
            } else {
                b.excludedEmptyTitle.setText(R.string.lbl_excluded_filter_empty)
                b.excludedEmptyDesc.isVisible = false
            }
        }
    }

    private fun updateChip(
        button: MaterialButton,
        label: String,
        count: Int,
        selected: Boolean,
    ) {
        val ctx = button.context
        val activeBg = ctx.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
        val activeText = ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnPrimary)
        val inactiveBg =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val inactiveText =
            ctx.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)

        button.text = if (count > 0) getString(R.string.fmt_chip_with_count, label, count) else label
        button.backgroundTintList = if (selected) activeBg else inactiveBg
        button.setTextColor(if (selected) activeText else inactiveText)
    }

    private fun confirmRestoreAll() {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.lbl_restore_all)
            .setMessage(R.string.msg_confirm_restore_all)
            .setPositiveButton(R.string.lbl_restore_all) { _, _ ->
                viewModel.restoreAll()
                ctx.showToast(R.string.msg_all_recommendations_restored)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    override fun onDestroyBinding(binding: FragmentExcludedContentBinding) {
        super.onDestroyBinding(binding)
        binding.excludedRecycler.adapter = null
        contentAdapter = null
    }
}
