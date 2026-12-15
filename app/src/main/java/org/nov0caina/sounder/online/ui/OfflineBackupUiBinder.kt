package org.nov0caina.sounder.online.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import kotlin.math.roundToInt
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemHomeMoodChipBinding
import org.nov0caina.sounder.databinding.LayoutOfflineBackupHeaderBinding
import org.nov0caina.sounder.online.cache.OfflineBackupFilter
import org.nov0caina.sounder.online.cache.OfflineBackupFilterMode
import org.nov0caina.sounder.online.cache.OfflineBackupFilterState
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.ui.ResponsiveLayoutMetrics

/**
 * Shared UI binding helper for the "Respaldo Musical" (Offline Backup) filter chips and header,
 * reused across both HomeFeedFragment (offline takeover) and OfflineBackupListFragment (Tu Biblioteca).
 */
object OfflineBackupUiBinder {

    fun applyResponsiveLayout(binding: LayoutOfflineBackupHeaderBinding) {
        val resources = binding.root.resources
        val metrics = ResponsiveLayoutMetrics.from(resources)
        val stackButtons = metrics.shouldStackDualButtons
        val container = binding.offlineBackupActionsContainer
        val playParams = binding.offlineBackupPlayAllBtn.layoutParams as LinearLayout.LayoutParams
        val shuffleParams = binding.offlineBackupShuffleBtn.layoutParams as LinearLayout.LayoutParams
        val gapPx = (8 * resources.displayMetrics.density).roundToInt()
        val halfGapPx = (6 * resources.displayMetrics.density).roundToInt()

        if (stackButtons) {
            container.orientation = LinearLayout.VERTICAL
            playParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            playParams.weight = 0f
            playParams.marginEnd = 0
            shuffleParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            shuffleParams.weight = 0f
            shuffleParams.marginStart = 0
            shuffleParams.topMargin = gapPx
        } else {
            container.orientation = LinearLayout.HORIZONTAL
            playParams.width = 0
            playParams.weight = 1f
            playParams.marginEnd = halfGapPx
            shuffleParams.width = 0
            shuffleParams.weight = 1f
            shuffleParams.marginStart = halfGapPx
            shuffleParams.topMargin = 0
        }
        binding.offlineBackupPlayAllBtn.layoutParams = playParams
        binding.offlineBackupShuffleBtn.layoutParams = shuffleParams
    }

    fun bindFilterChips(
        binding: LayoutOfflineBackupHeaderBinding,
        onModeSelected: (OfflineBackupFilterMode) -> Unit,
    ) {
        applyResponsiveLayout(binding)
        binding.chipBackupAll.setOnClickListener {
            onModeSelected(OfflineBackupFilterMode.ALL)
        }
        binding.chipBackupArtists.setOnClickListener {
            onModeSelected(OfflineBackupFilterMode.ARTISTS)
        }
        binding.chipBackupAlbums.setOnClickListener {
            onModeSelected(OfflineBackupFilterMode.ALBUMS)
        }
    }

    fun renderFilterState(
        binding: LayoutOfflineBackupHeaderBinding,
        allTracks: List<OnlineTrack>,
        state: OfflineBackupFilterState,
        onValueSelected: (String?) -> Unit,
    ) {
        val targetChipId = when (state.mode) {
            OfflineBackupFilterMode.ALL -> R.id.chip_backup_all
            OfflineBackupFilterMode.ARTISTS -> R.id.chip_backup_artists
            OfflineBackupFilterMode.ALBUMS -> R.id.chip_backup_albums
        }
        if (binding.offlineBackupFilterChips.checkedChipId != targetChipId) {
            binding.offlineBackupFilterChips.check(targetChipId)
        }

        val values = OfflineBackupFilter.availableValues(allTracks, state.mode)
        if (state.mode == OfflineBackupFilterMode.ALL || values.isEmpty()) {
            binding.offlineBackupSubChipsScroll.isVisible = false
            binding.offlineBackupSubChips.removeAllViews()
            return
        }

        binding.offlineBackupSubChipsScroll.isVisible = true
        val chipGroup = binding.offlineBackupSubChips
        val inflater = LayoutInflater.from(chipGroup.context)
        chipGroup.removeAllViews()

        for (value in values) {
            val chipBinding = ItemHomeMoodChipBinding.inflate(inflater, chipGroup, false)
            val chip: Chip = chipBinding.moodChip
            chip.id = android.view.View.generateViewId()
            chip.text = value
            chip.isCheckable = true
            chip.isChecked = state.selectedValue.equals(value, ignoreCase = true)
            chip.setOnClickListener {
                onValueSelected(value)
            }
            chipGroup.addView(chip)
        }
    }
}
