/*
 * Copyright (c) 2021 Auxio Project
 * AboutFragment.kt is part of Auxio.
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
 
package org.nov0caina.sounder.settings

import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.transition.MaterialFadeThrough
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.nov0caina.sounder.BuildConfig
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.FragmentAboutBinding
import org.nov0caina.sounder.music.MusicViewModel
import org.nov0caina.sounder.playback.formatDurationMs
import org.nov0caina.sounder.support.SupportLinks
import org.nov0caina.sounder.ui.ViewBindingFragment
import org.nov0caina.sounder.update.UpdateDialogHelper
import org.nov0caina.sounder.update.UpdateManager
import org.nov0caina.sounder.update.UpdateResult
import org.nov0caina.sounder.util.collectImmediately
import org.nov0caina.sounder.util.openInBrowser
import org.nov0caina.sounder.util.systemBarInsetsCompat

/**
 * A [ViewBindingFragment] that displays information about the app and the current music library.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AboutFragment : ViewBindingFragment<FragmentAboutBinding>() {
    private val musicModel: MusicViewModel by activityViewModels()
    @Inject lateinit var updateManager: UpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentAboutBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentAboutBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.aboutToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.aboutContents.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
            insets
        }
        binding.aboutVersion.text = BuildConfig.VERSION_NAME
        binding.aboutCheckUpdates.setOnClickListener { performManualUpdateCheck() }
        binding.aboutCode.setOnClickListener { requireContext().openInBrowser(LINK_SOURCE) }
        binding.aboutWiki.setOnClickListener { requireContext().openInBrowser(LINK_WIKI) }
        binding.aboutLicenses.setOnClickListener { requireContext().openInBrowser(LINK_LICENSES) }
        binding.aboutProfile.setOnClickListener { requireContext().openInBrowser(LINK_PROFILE) }
        binding.aboutInstagram.setOnClickListener { requireContext().openInBrowser(LINK_INSTAGRAM) }
        binding.aboutFeedbackGithub.setOnClickListener {
            requireContext().openInBrowser(LINK_NEW_ISSUE)
        }

        binding.aboutDonateKofi.setOnClickListener {
            SupportLinks.openKofi(requireContext())
        }
        binding.aboutDonatePaypal.setOnClickListener {
            SupportLinks.openPayPal(requireContext())
        }
        binding.aboutSupportAmbientGlow.bindData(
            R.drawable.ic_sounder_logo,
            "sounder_about_support_glow",
        )

        // VIEWMODEL SETUP
        collectImmediately(musicModel.statistics, ::updateStatistics)
    }

    override fun onDestroyBinding(binding: FragmentAboutBinding) {
        super.onDestroyBinding(binding)
        binding.aboutSupportAmbientGlow.clearGlow()
    }

    private fun updateStatistics(statistics: MusicViewModel.Statistics?) {
        val binding = requireBinding()
        binding.aboutSongCount.text = getString(R.string.fmt_lib_song_count, statistics?.songs ?: 0)
        requireBinding().aboutAlbumCount.text =
            getString(R.string.fmt_lib_album_count, statistics?.albums ?: 0)
        requireBinding().aboutArtistCount.text =
            getString(R.string.fmt_lib_artist_count, statistics?.artists ?: 0)
        requireBinding().aboutGenreCount.text =
            getString(R.string.fmt_lib_genre_count, statistics?.genres ?: 0)
        binding.aboutTotalDuration.text =
            getString(
                R.string.fmt_lib_total_duration,
                (statistics?.durationMs ?: 0).formatDurationMs(false),
            )

        binding.aboutTotalSize.text =
            getString(
                R.string.fmt_lib_total_size,
                Formatter.formatFileSize(context, statistics?.totalSizeBytes ?: 0L),
            )
    }

    private fun performManualUpdateCheck() {
        val act = activity ?: return
        UpdateDialogHelper.showCheckingToast(requireContext())
        viewLifecycleOwner.lifecycleScope.launch {
            when (val result = updateManager.checkForUpdate(isManual = true)) {
                is UpdateResult.NewUpdate -> {
                    UpdateDialogHelper.showUpdateAvailableDialog(
                        activity = act,
                        updateInfo = result.updateInfo,
                        onIgnore = {
                            updateManager.setIgnoredVersion(result.updateInfo.tagName)
                        }
                    )
                }
                is UpdateResult.ManagedByFDroid -> {
                    UpdateDialogHelper.showFDroidInfoDialog(act)
                }
                is UpdateResult.UpToDate -> {
                    UpdateDialogHelper.showUpToDateToast(requireContext())
                }
                is UpdateResult.Error -> {
                    UpdateDialogHelper.showErrorToast(requireContext())
                }
            }
        }
    }

    private companion object {
        const val LINK_SOURCE = "https://github.com/nov0caina/Sounder"
        const val LINK_WIKI = "$LINK_SOURCE/wiki"
        const val LINK_LICENSES = "$LINK_WIKI/Licenses"
        const val LINK_NEW_ISSUE = "$LINK_SOURCE/issues/new"
        const val LINK_PROFILE = "https://github.com/nov0caina"
        const val LINK_INSTAGRAM = "https://instagram.com/nov0caina"
    }
}
