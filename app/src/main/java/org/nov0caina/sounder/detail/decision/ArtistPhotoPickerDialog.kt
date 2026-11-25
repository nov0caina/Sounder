package org.nov0caina.sounder.detail.decision

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import coil3.load
import coil3.request.crossfade
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogArtistPhotoPickerBinding
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.image.ArtistCoverNetworkPolicy
import org.nov0caina.sounder.image.ArtistCoverResetResult
import org.nov0caina.sounder.image.ArtistCoverSource
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.online.artist.ArtistCoverResolver
import org.nov0caina.sounder.online.artist.ArtistOfficialPhoto
import org.nov0caina.sounder.online.artist.ArtistOfficialPhotoFetcher
import org.nov0caina.sounder.ui.ViewBindingMaterialDialogFragment
import org.nov0caina.sounder.util.showToast
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.tag.Name

/**
 * Minimalist manual photo picker for a local [Artist], offering up to 3 distinct official photos
 * alongside "Choose from gallery" and "Reset".
 */
@AndroidEntryPoint
class ArtistPhotoPickerDialog :
    ViewBindingMaterialDialogFragment<DialogArtistPhotoPickerBinding>() {

    @Inject lateinit var musicRepository: MusicRepository
    @Inject lateinit var officialPhotoFetcher: ArtistOfficialPhotoFetcher
    @Inject lateinit var artistCoverResolver: ArtistCoverResolver
    @Inject lateinit var networkPolicy: ArtistCoverNetworkPolicy

    private val args: ArtistPhotoPickerDialogArgs by navArgs()
    private var getCoverLauncher: ActivityResultLauncher<String>? = null
    private var targetArtist: Artist? = null
    private var targetArtistName: String? = null
    private var isSaving: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getCoverLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
                val artistName = targetArtistName ?: return@registerForActivityResult
                if (uri == null) return@registerForActivityResult
                val appContext = context?.applicationContext ?: return@registerForActivityResult
                setActionsEnabled(false)
                lifecycleScope.launch {
                    val saved = ArtistCoverManager.saveManualCoverFromUri(appContext, artistName, uri)
                    if (!isAdded) return@launch
                    if (saved != null) {
                        requireContext().showToast(R.string.msg_artist_photo_updated)
                        findNavController().navigateUp()
                    } else {
                        setActionsEnabled(true)
                        requireContext().showToast(R.string.err_artist_photo_save_failed)
                    }
                }
            }
    }

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder.setNegativeButton(R.string.lbl_cancel, null)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogArtistPhotoPickerBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: DialogArtistPhotoPickerBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)

        val artist = musicRepository.library?.findArtist(args.artistUid)
        val rawName = (artist?.name as? Name.Known)?.raw
        if (artist == null || rawName.isNullOrBlank() || ArtistCoverManager.isPlaceholderArtistName(rawName)) {
            findNavController().navigateUp()
            return
        }

        targetArtist = artist
        targetArtistName = rawName
        binding.artistPhotoDialogSubtitle.text = rawName

        val ctx = requireContext()
        val metadata = ArtistCoverManager.getMetadata(ctx, rawName)
        val hasExistingCover = ArtistCoverManager.getCoverFile(ctx, rawName) != null
        val canReset =
            hasExistingCover ||
                metadata?.source == ArtistCoverSource.MANUAL ||
                metadata?.source == ArtistCoverSource.LOCAL_FALLBACK

        binding.artistPhotoGalleryBtn.setOnClickListener {
            if (!isSaving) {
                getCoverLauncher?.launch("image/*")
            }
        }

        binding.artistPhotoResetBtn.isVisible = canReset
        binding.artistPhotoResetBtn.setOnClickListener {
            if (isSaving) return@setOnClickListener
            val result = ArtistCoverManager.resetCover(ctx, rawName)
            if (result == ArtistCoverResetResult.REVERTED_TO_AUTO) {
                artistCoverResolver.scheduleResolve(artist)
            }
            ctx.showToast(R.string.msg_artist_photo_reset)
            findNavController().navigateUp()
        }

        if (!networkPolicy.canFetchRemoteArtistCovers(ctx)) {
            binding.artistPhotoLoadingContainer.isVisible = false
            binding.artistPhotoCandidatesRow.isVisible = false
            binding.artistPhotoEmptyMsg.isVisible = true
            binding.artistPhotoEmptyMsg.setText(R.string.msg_artist_photos_offline)
            return
        }

        val songTitles = artist.songs.map { it.name.raw }.distinct().take(6)
        viewLifecycleOwner.lifecycleScope.launch {
            val photos =
                officialPhotoFetcher.fetchOfficialPhotos(
                    artistName = rawName,
                    localSongTitles = songTitles,
                    knownYtmArtistId = metadata?.ytmArtistId,
                    maxPhotos = ArtistOfficialPhotoFetcher.DEFAULT_MAX_PHOTOS,
                )
            val b = this@ArtistPhotoPickerDialog.binding ?: return@launch
            b.artistPhotoLoadingContainer.isVisible = false
            if (photos.isEmpty()) {
                b.artistPhotoCandidatesRow.isVisible = false
                b.artistPhotoEmptyMsg.isVisible = true
                b.artistPhotoEmptyMsg.setText(R.string.msg_no_official_artist_photos)
                return@launch
            }

            b.artistPhotoEmptyMsg.isVisible = false
            b.artistPhotoCandidatesRow.isVisible = true
            val slots =
                listOf(
                    b.artistPhotoCandidate1,
                    b.artistPhotoCandidate2,
                    b.artistPhotoCandidate3,
                )
            slots.forEachIndexed { index, imageView ->
                val photo = photos.getOrNull(index)
                if (photo == null) {
                    imageView.isVisible = false
                    imageView.setOnClickListener(null)
                } else {
                    imageView.isVisible = true
                    imageView.load(photo.url) { crossfade(true) }
                    imageView.setOnClickListener { onOfficialPhotoSelected(rawName, photo) }
                }
            }
        }
    }

    private fun onOfficialPhotoSelected(artistName: String, photo: ArtistOfficialPhoto) {
        if (isSaving) return
        val appContext = context?.applicationContext ?: return
        setActionsEnabled(false)

        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = artistCoverResolver.downloadImageBytes(photo.url)
            val saved =
                if (bytes != null) {
                    withContext(Dispatchers.IO) {
                        ArtistCoverManager.saveManualCoverBytes(
                            context = appContext,
                            artistName = artistName,
                            bytes = bytes,
                            ytmArtistId = photo.ytmArtistId,
                        )
                    }
                } else {
                    null
                }

            if (!isAdded) return@launch
            if (saved != null) {
                requireContext().showToast(R.string.msg_artist_photo_updated)
                findNavController().navigateUp()
            } else {
                setActionsEnabled(true)
                requireContext().showToast(R.string.err_artist_photo_save_failed)
            }
        }
    }

    private fun setActionsEnabled(enabled: Boolean) {
        isSaving = !enabled
        val b = binding ?: return
        b.artistPhotoGalleryBtn.isEnabled = enabled
        b.artistPhotoResetBtn.isEnabled = enabled
        val candidateAlpha = if (enabled) 1f else 0.5f
        listOf(
                b.artistPhotoCandidate1,
                b.artistPhotoCandidate2,
                b.artistPhotoCandidate3,
            )
            .forEach { slot ->
                slot.isEnabled = enabled
                slot.alpha = candidateAlpha
            }
    }

    override fun onDestroyBinding(binding: DialogArtistPhotoPickerBinding) {
        super.onDestroyBinding(binding)
        binding.artistPhotoCandidate1.setOnClickListener(null)
        binding.artistPhotoCandidate2.setOnClickListener(null)
        binding.artistPhotoCandidate3.setOnClickListener(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        getCoverLauncher = null
    }
}
