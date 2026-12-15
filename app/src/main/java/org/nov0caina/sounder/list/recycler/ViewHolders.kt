/*
 * Copyright (c) 2022 Auxio Project
 * ViewHolders.kt is part of Auxio.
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
 
package org.nov0caina.sounder.list.recycler

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.divider.MaterialDivider
import org.nov0caina.sounder.IntegerTable
import org.nov0caina.sounder.R
import org.nov0caina.sounder.databinding.ItemHeaderBinding
import org.nov0caina.sounder.databinding.ItemParentBinding
import org.nov0caina.sounder.databinding.ItemSongBinding
import org.nov0caina.sounder.list.BasicHeader
import org.nov0caina.sounder.list.PlainDivider
import org.nov0caina.sounder.list.SelectableListListener
import org.nov0caina.sounder.list.adapter.SelectionIndicatorAdapter
import org.nov0caina.sounder.list.adapter.SimpleDiffCallback
import org.nov0caina.sounder.music.areNamesTheSame
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveName
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.downloadCoverage
import org.nov0caina.sounder.online.model.isSavedFavorite
import org.nov0caina.sounder.util.context
import org.nov0caina.sounder.util.getAttrColorCompat
import org.nov0caina.sounder.util.getPlural
import org.nov0caina.sounder.util.inflater
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * A [RecyclerView.ViewHolder] that displays a [Song]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private inline fun <T> RecyclerView.ViewHolder.installSelectableListeners(
    bodyView: View,
    menuButton: View,
    crossinline itemProvider: () -> T?,
    crossinline listenerProvider: () -> SelectableListListener<T>?,
) {
    bodyView.setOnClickListener {
        val item = itemProvider() ?: return@setOnClickListener
        listenerProvider()?.onClick(item, this)
    }
    bodyView.setOnLongClickListener {
        val item = itemProvider() ?: return@setOnLongClickListener false
        val listener = listenerProvider() ?: return@setOnLongClickListener false
        if (!listener.onItemLongClick(item)) {
            listener.onSelect(item)
        }
        true
    }
    menuButton.setOnClickListener {
        val item = itemProvider() ?: return@setOnClickListener
        listenerProvider()?.onOpenMenu(item)
    }
}

class SongViewHolder private constructor(private val binding: ItemSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private var boundSong: Song? = null
    private var boundListener: SelectableListListener<Song>? = null

    init {
        installSelectableListeners(
            bodyView = binding.root,
            menuButton = binding.songMenu,
            itemProvider = { boundSong },
            listenerProvider = { boundListener },
        )
    }

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(song: Song, listener: SelectableListListener<Song>) {
        boundSong = song
        boundListener = listener
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)
        binding.songInfo.text = song.artists.resolveNames(binding.context)
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.songAlbumCover.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            SongViewHolder(ItemSongBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Song>() {
                override fun areContentsTheSame(oldItem: Song, newItem: Song) =
                    oldItem.name == newItem.name && oldItem.artists.areNamesTheSame(newItem.artists)
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Album]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class AlbumViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private val colorPrimary = binding.context.getAttrColorCompat(androidx.appcompat.R.attr.colorPrimary)
    private val colorOnSurfaceVariant =
        binding.context.getAttrColorCompat(com.google.android.material.R.attr.colorOnSurfaceVariant)
    private val descDownloaded = binding.context.getString(R.string.desc_album_status_downloaded)
    private val descPartial = binding.context.getString(R.string.desc_album_status_partial)
    private val descOnline = binding.context.getString(R.string.desc_album_status_online)
    private var boundAlbum: Album? = null
    private var boundListener: SelectableListListener<Album>? = null

    init {
        binding.parentStatusIcon.isVisible = true
        installSelectableListeners(
            bodyView = binding.root,
            menuButton = binding.parentMenu,
            itemProvider = { boundAlbum },
            listenerProvider = { boundListener },
        )
    }

    /**
     * Bind new data to this instance.
     *
     * @param album The new [Album] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(album: Album, listener: SelectableListListener<Album>) {
        boundAlbum = album
        boundListener = listener
        binding.parentImage.bind(album)
        binding.parentName.text = album.name.resolve(binding.context)
        binding.parentInfo.text = album.artists.resolveNames(binding.context)

        when (album.downloadCoverage) {
            AlbumDownloadCoverage.DOWNLOADED -> {
                binding.parentStatusIcon.setImageResource(R.drawable.ic_download_done_24)
                binding.parentStatusIcon.imageTintList = colorPrimary
                binding.parentStatusIcon.contentDescription = descDownloaded
            }
            AlbumDownloadCoverage.PARTIAL -> {
                binding.parentStatusIcon.setImageResource(R.drawable.ic_cloud_download_24)
                binding.parentStatusIcon.imageTintList = colorPrimary
                binding.parentStatusIcon.contentDescription = descPartial
            }
            AlbumDownloadCoverage.ONLINE_ONLY -> {
                binding.parentStatusIcon.setImageResource(R.drawable.ic_cloud_24)
                binding.parentStatusIcon.imageTintList = colorOnSurfaceVariant
                binding.parentStatusIcon.contentDescription = descOnline
            }
        }
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ALBUM

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            AlbumViewHolder(ItemParentBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Album>() {
                override fun areContentsTheSame(oldItem: Album, newItem: Album) =
                    oldItem.name == newItem.name &&
                        oldItem.artists.areNamesTheSame(newItem.artists) &&
                        oldItem.releaseType == newItem.releaseType &&
                        oldItem.downloadCoverage == newItem.downloadCoverage &&
                        oldItem.isSavedFavorite == newItem.isSavedFavorite
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Artist]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class ArtistViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private var boundArtist: Artist? = null
    private var boundListener: SelectableListListener<Artist>? = null

    init {
        installSelectableListeners(
            bodyView = binding.root,
            menuButton = binding.parentMenu,
            itemProvider = { boundArtist },
            listenerProvider = { boundListener },
        )
    }

    /**
     * Bind new data to this instance.
     *
     * @param artist The new [Artist] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(artist: Artist, listener: SelectableListListener<Artist>) {
        boundArtist = artist
        boundListener = listener
        binding.parentImage.bind(artist)
        binding.parentName.text = artist.name.resolve(binding.context)
        binding.parentInfo.text =
            binding.context.getString(
                R.string.fmt_two,
                if (artist.explicitAlbums.isNotEmpty()) {
                    binding.context.getPlural(R.plurals.fmt_album_count, artist.explicitAlbums.size)
                } else {
                    binding.context.getString(R.string.def_album_count)
                },
                if (artist.songs.isNotEmpty()) {
                    binding.context.getPlural(R.plurals.fmt_song_count, artist.songs.size)
                } else {
                    binding.context.getString(R.string.def_song_count)
                },
            )
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_ARTIST

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            ArtistViewHolder(ItemParentBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Artist>() {
                override fun areContentsTheSame(oldItem: Artist, newItem: Artist): Boolean {
                    val oldSig =
                        (oldItem.name as? org.oxycblt.musikr.tag.Name.Known)?.raw?.let {
                            org.nov0caina.sounder.image.ArtistCoverManager.getCoverSignature(it)
                        } ?: 0L
                    val newSig =
                        (newItem.name as? org.oxycblt.musikr.tag.Name.Known)?.raw?.let {
                            org.nov0caina.sounder.image.ArtistCoverManager.getCoverSignature(it)
                        } ?: 0L
                    return oldItem.name == newItem.name &&
                        oldItem.explicitAlbums.size == newItem.explicitAlbums.size &&
                        oldItem.songs.size == newItem.songs.size &&
                        oldSig == newSig
                }
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Genre]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class GenreViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private var boundGenre: Genre? = null
    private var boundListener: SelectableListListener<Genre>? = null

    init {
        installSelectableListeners(
            bodyView = binding.root,
            menuButton = binding.parentMenu,
            itemProvider = { boundGenre },
            listenerProvider = { boundListener },
        )
    }

    /**
     * Bind new data to this instance.
     *
     * @param genre The new [Genre] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(genre: Genre, listener: SelectableListListener<Genre>) {
        boundGenre = genre
        boundListener = listener
        binding.parentImage.bind(genre)
        binding.parentName.text = genre.name.resolve(binding.context)
        binding.parentInfo.text =
            binding.context.getString(
                R.string.fmt_two,
                binding.context.getPlural(R.plurals.fmt_artist_count, genre.artists.size),
                binding.context.getPlural(R.plurals.fmt_song_count, genre.songs.size),
            )
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_GENRE

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            GenreViewHolder(ItemParentBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Genre>() {
                override fun areContentsTheSame(oldItem: Genre, newItem: Genre) =
                    oldItem.name == newItem.name &&
                        oldItem.artists.size == newItem.artists.size &&
                        oldItem.songs.size == newItem.songs.size
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [Playlist]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaylistViewHolder private constructor(private val binding: ItemParentBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root) {
    private var boundPlaylist: Playlist? = null
    private var boundListener: SelectableListListener<Playlist>? = null

    init {
        installSelectableListeners(
            bodyView = binding.root,
            menuButton = binding.parentMenu,
            itemProvider = { boundPlaylist },
            listenerProvider = { boundListener },
        )
    }

    /**
     * Bind new data to this instance.
     *
     * @param playlist The new [Playlist] to bind.
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    fun bind(playlist: Playlist, listener: SelectableListListener<Playlist>) {
        boundPlaylist = playlist
        boundListener = listener
        binding.parentImage.bind(playlist)
        binding.parentName.text = playlist.resolveName(binding.context)
        binding.parentInfo.text =
            if (playlist.songs.isNotEmpty()) {
                binding.context.getPlural(R.plurals.fmt_song_count, playlist.songs.size)
            } else {
                binding.context.getString(R.string.def_song_count)
            }
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.root.isSelected = isActive
        binding.parentImage.setPlaying(isPlaying)
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.root.isActivated = isSelected
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_PLAYLIST

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            PlaylistViewHolder(ItemParentBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Playlist>() {
                override fun areContentsTheSame(oldItem: Playlist, newItem: Playlist) =
                    oldItem.name == newItem.name &&
                        oldItem.songs.size == newItem.songs.size &&
                        org.nov0caina.sounder.image.coil.extractOrderedDistinctCovers(oldItem.songs)
                            .map { it.id } ==
                            org.nov0caina.sounder.image.coil.extractOrderedDistinctCovers(newItem.songs)
                                .map { it.id } &&
                        org.nov0caina.sounder.image.PlaylistCoverManager.getCoverSignature(
                            oldItem.name.raw
                        ) ==
                            org.nov0caina.sounder.image.PlaylistCoverManager.getCoverSignature(
                                newItem.name.raw
                            )
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [BasicHeader]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class BasicHeaderViewHolder private constructor(private val binding: ItemHeaderBinding) :
    RecyclerView.ViewHolder(binding.root) {
    /**
     * Bind new data to this instance.
     *
     * @param basicHeader The new [BasicHeader] to bind.
     */
    fun bind(basicHeader: BasicHeader) {
        binding.title.text = binding.context.getString(basicHeader.titleRes)
    }

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_BASIC_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            BasicHeaderViewHolder(ItemHeaderBinding.inflate(parent.context.inflater, parent, false))

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<BasicHeader>() {
                override fun areContentsTheSame(oldItem: BasicHeader, newItem: BasicHeader) =
                    oldItem.titleRes == newItem.titleRes
            }
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays a [PlainDivider]. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class DividerViewHolder private constructor(divider: MaterialDivider) :
    RecyclerView.ViewHolder(divider) {

    companion object {
        /** Unique ID for this ViewHolder type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_DIVIDER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            DividerViewHolder(
                MaterialDivider(parent.context).apply {
                    layoutParams =
                        RecyclerView.LayoutParams(
                            RecyclerView.LayoutParams.MATCH_PARENT,
                            RecyclerView.LayoutParams.WRAP_CONTENT,
                        )
                }
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<PlainDivider>() {
                @SuppressLint("DiffUtilEquals")
                override fun areContentsTheSame(oldItem: PlainDivider, newItem: PlainDivider) =
                    oldItem.anchor == newItem.anchor
            }
    }
}
