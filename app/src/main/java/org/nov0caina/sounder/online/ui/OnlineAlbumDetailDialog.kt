package org.nov0caina.sounder.online.ui

import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.DialogOnlineAlbumDetailBinding
import org.nov0caina.sounder.databinding.ItemSongPropertyBinding
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.playback.formatDurationMs
import org.nov0caina.sounder.ui.ViewBindingMaterialDialogFragment
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.getPlural
import org.nov0caina.sounder.util.inflater

@Parcelize
data class OnlineAlbumDetailArgs(
    val albumId: String,
    val title: String,
    val artistName: String? = null,
    val year: String? = null,
    val trackCount: Int = -1,
    val totalDurationMs: Long = -1L,
) : Parcelable

/**
 * Displays online album metadata properties (title, artist, release year, track count,
 * and total formatted duration), resolving full track metadata asynchronously when opened
 * from a summary card.
 */
@AndroidEntryPoint
class OnlineAlbumDetailDialog :
    ViewBindingMaterialDialogFragment<DialogOnlineAlbumDetailBinding>() {

    @Inject lateinit var repository: OnlineMusicRepository

    private val catalogActionModel: OnlineCatalogActionViewModel by activityViewModels()
    private val args: OnlineAlbumDetailDialogArgs by navArgs()
    private val propertyAdapter = OnlineAlbumPropertyAdapter()

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogOnlineAlbumDetailBinding.inflate(inflater)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        super.onConfigDialog(builder)
        builder.setTitle(R.string.lbl_album_details_title).setPositiveButton(R.string.lbl_ok, null)
    }

    override fun onBindingCreated(
        binding: DialogOnlineAlbumDetailBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        val albumArgs = args.album
        binding.albumDetailProperties.adapter = propertyAdapter

        val cached = catalogActionModel.getPreloadedAlbum(
            albumId = albumArgs.albumId,
            title = albumArgs.title,
            artistName = albumArgs.artistName,
        )
        if (cached != null && cached.tracks.isNotEmpty()) {
            renderProperties(
                title = cached.title.ifBlank { albumArgs.title },
                artist = cached.artist.ifBlank { albumArgs.artistName.orEmpty() },
                year = cached.year ?: albumArgs.year,
                trackCount = cached.tracks.size,
                totalDurationMs = cached.tracks.sumOf { it.durationMs },
            )
            return
        }

        if (albumArgs.trackCount >= 0) {
            renderProperties(
                title = albumArgs.title,
                artist = albumArgs.artistName.orEmpty(),
                year = albumArgs.year,
                trackCount = albumArgs.trackCount,
                totalDurationMs = albumArgs.totalDurationMs,
            )
            return
        }

        renderProperties(
            title = albumArgs.title,
            artist = albumArgs.artistName.orEmpty(),
            year = albumArgs.year,
            trackCount = -1,
            totalDurationMs = -1L,
        )

        if (!NetworkUtil.isConnected(requireContext())) {
            return
        }

        binding.albumDetailLoading.isVisible = true
        viewLifecycleOwner.lifecycleScope.launch {
            val resolved = resolveOnlineAlbumDetail(
                repository = repository,
                browseId = albumArgs.albumId,
                albumTitle = albumArgs.title,
                artistName = albumArgs.artistName,
            )
            val b = this@OnlineAlbumDetailDialog.binding ?: return@launch
            b.albumDetailLoading.isVisible = false
            if (resolved != null) {
                catalogActionModel.cachePreloadedAlbum(resolved)
                renderProperties(
                    title = resolved.title.ifBlank { albumArgs.title },
                    artist = resolved.artist.ifBlank { albumArgs.artistName.orEmpty() },
                    year = resolved.year ?: albumArgs.year,
                    trackCount = resolved.tracks.size,
                    totalDurationMs = resolved.tracks.sumOf { it.durationMs },
                )
            }
        }
    }

    private fun renderProperties(
        title: String,
        artist: String,
        year: String?,
        trackCount: Int,
        totalDurationMs: Long,
    ) {
        val ctx = requireContext()
        val unknown = ctx.getString(R.string.lbl_unknown)
        val rows = buildList {
            add(PropertyRow(R.string.lbl_name, title.ifBlank { unknown }))
            add(PropertyRow(R.string.lbl_artist, artist.ifBlank { unknown }))
            add(PropertyRow(R.string.lbl_year, year?.takeIf { it.isNotBlank() } ?: unknown))
            add(
                PropertyRow(
                    R.string.lbl_track_count,
                    if (trackCount >= 0) ctx.getPlural(R.plurals.fmt_song_count, trackCount) else "…",
                )
            )
            add(
                PropertyRow(
                    R.string.lbl_duration,
                    when {
                        totalDurationMs > 0L -> totalDurationMs.formatDurationMs(false)
                        trackCount >= 0 -> unknown
                        else -> "…"
                    },
                )
            )
        }
        propertyAdapter.submit(rows)
    }

    private data class PropertyRow(@StringRes val nameRes: Int, val value: String)

    private class OnlineAlbumPropertyAdapter :
        RecyclerView.Adapter<OnlineAlbumPropertyAdapter.ViewHolder>() {
        private var items: List<PropertyRow> = emptyList()

        fun submit(rows: List<PropertyRow>) {
            items = rows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemSongPropertyBinding.inflate(parent.context.inflater, parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        class ViewHolder(
            private val binding: ItemSongPropertyBinding,
        ) : RecyclerView.ViewHolder(binding.root) {
            fun bind(row: PropertyRow) {
                binding.propertyName.hint = binding.root.context.getString(row.nameRes)
                binding.propertyValue.setText(row.value)
            }
        }
    }
}
