/*
 * Copyright (c) 2023 Auxio Project
 * MusicPreferenceFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder.settings.categories

import android.os.Bundle
import android.view.View
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.nov0caina.sounder.R
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.music.locations.DeviceMusicScanLauncher
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager
import org.nov0caina.sounder.settings.BasePreferenceFragment
import org.nov0caina.sounder.settings.ui.WrappedDialogPreference
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.getPlural
import org.nov0caina.sounder.util.navigateSafe
import timber.log.Timber as L

/**
 * "Content" settings.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class MusicPreferenceFragment : BasePreferenceFragment(R.xml.preferences_music) {
    private val musicModel: MusicViewModel by activityViewModels()
    private val deviceScanLauncher = DeviceMusicScanLauncher(this) { musicModel }
    @Inject lateinit var imageLoader: ImageLoader
    @Inject lateinit var exclusionManager: RecommendationExclusionManager

    private var excludedContentPreference: Preference? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        deviceScanLauncher.observeMessages()
        collectImmediately(exclusionManager.count) { count ->
            updateExcludedContentSummary(count)
        }
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        when (preference.key) {
            getString(R.string.set_key_music_dirs) -> {
                L.d("Navigating to music folders dialog")
                findNavController()
                    .navigateSafe(MusicPreferenceFragmentDirections.musicLocationsSettings())
            }
            getString(R.string.set_key_separators) -> {
                L.d("Navigating to separator dialog")
                findNavController().navigateSafe(MusicPreferenceFragmentDirections.separatorsSettings())
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == getString(R.string.set_key_scan_device)) {
            deviceScanLauncher.launch()
            return true
        }
        if (preference.key == getString(R.string.set_key_excluded_content)) {
            findNavController()
                .navigateSafe(MusicPreferenceFragmentDirections.excludedContentSettings())
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    override fun onSetupPreference(preference: Preference) {
        if (preference.key == getString(R.string.set_key_excluded_content)) {
            excludedContentPreference = preference
            updateExcludedContentSummary(exclusionManager.count.value)
        }
        if (preference.key == getString(R.string.set_key_cover_mode)) {
            L.d("Configuring cover mode setting")
            preference.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
                L.d("Cover mode changed, reloading music")
                musicModel.refresh()
                true
            }
        }
        if (preference.key == getString(R.string.set_key_square_covers)) {
            L.d("Configuring square cover setting")
            preference.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
                L.d("Cover mode changed, resetting image memory cache")
                imageLoader.memoryCache?.clear()
                true
            }
        }
    }

    private fun updateExcludedContentSummary(count: Int) {
        val pref = excludedContentPreference ?: return
        pref.summary = if (count <= 0) {
            getString(R.string.set_excluded_content_empty)
        } else {
            requireContext().getPlural(R.plurals.fmt_excluded_count, count)
        }
    }
}
