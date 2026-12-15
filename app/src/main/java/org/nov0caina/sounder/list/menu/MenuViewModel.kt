/*
 * Copyright (c) 2023 Auxio Project
 * MenuViewModel.kt is part of Auxio.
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
 
package org.nov0caina.sounder.list.menu

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.online.repository.SavedAlbumRepository
import org.nov0caina.sounder.playback.PlaySong
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * Manages the state information for [MenuDialogFragment] implementations.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class MenuViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val savedAlbumRepository: SavedAlbumRepository,
) :
    ViewModel(), MusicRepository.UpdateListener, SavedAlbumRepository.Listener {
    private val _currentMenu = MutableStateFlow<Menu?>(null)
    /** The current [Menu] information being shown in a dialog. */
    val currentMenu: StateFlow<Menu?> = _currentMenu

    companion object {
        @Volatile
        var pendingSong: Song? = null

        @Volatile
        var pendingSelectionSongs: List<Song>? = null

        fun resolveSelectionSongs(
            library: Library?,
            pendingSongs: List<Song>?,
            songUids: List<Music.UID>,
        ): List<Song> =
            songUids.mapNotNull { uid ->
                library?.findSong(uid) ?: pendingSongs?.firstOrNull { it.uid == uid }
            }
    }

    init {
        musicRepository.addUpdateListener(this)
        savedAlbumRepository.addListener(this)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        _currentMenu.value = _currentMenu.value?.let { unpackParcel(it.parcel) }
    }

    override fun onSavedAlbumsChanged() {
        _currentMenu.value = _currentMenu.value?.let { unpackParcel(it.parcel) }
    }

    override fun onCleared() {
        savedAlbumRepository.removeListener(this)
        musicRepository.removeUpdateListener(this)
    }

    fun setMenu(parcel: Menu.Parcel) {
        _currentMenu.value = unpackParcel(parcel)
        if (_currentMenu.value == null) {
            L.w("Given menu parcel $parcel was invalid")
        }
    }

    private fun unpackParcel(parcel: Menu.Parcel) =
        when (parcel) {
            is Menu.ForSong.Parcel -> unpackSongParcel(parcel)
            is Menu.ForAlbum.Parcel -> unpackAlbumParcel(parcel)
            is Menu.ForArtist.Parcel -> unpackArtistParcel(parcel)
            is Menu.ForGenre.Parcel -> unpackGenreParcel(parcel)
            is Menu.ForPlaylist.Parcel -> unpackPlaylistParcel(parcel)
            is Menu.ForSelection.Parcel -> unpackSelectionParcel(parcel)
        }

    private fun unpackSongParcel(parcel: Menu.ForSong.Parcel): Menu.ForSong? {
        val song = musicRepository.library?.findSong(parcel.songUid)
            ?: pendingSong?.takeIf { it.uid == parcel.songUid }
            ?: return null
        val parent = parcel.playWithUid?.let { uid ->
            savedAlbumRepository.findAlbum(uid) ?: musicRepository.find(uid)
        } as MusicParent?
        val playWith = PlaySong.fromIntCode(parcel.playWithCode, parent) ?: PlaySong.ByItself
        return Menu.ForSong(parcel.res, song, playWith)
    }

    private fun unpackAlbumParcel(parcel: Menu.ForAlbum.Parcel): Menu.ForAlbum? {
        val album =
            savedAlbumRepository.findAlbum(parcel.albumUid)
                ?: musicRepository.library?.findAlbum(parcel.albumUid)
                ?: return null
        return Menu.ForAlbum(parcel.res, album)
    }

    private fun unpackArtistParcel(parcel: Menu.ForArtist.Parcel): Menu.ForArtist? {
        val artist = musicRepository.library?.findArtist(parcel.artistUid) ?: return null
        return Menu.ForArtist(parcel.res, artist)
    }

    private fun unpackGenreParcel(parcel: Menu.ForGenre.Parcel): Menu.ForGenre? {
        val genre = musicRepository.library?.findGenre(parcel.genreUid) ?: return null
        return Menu.ForGenre(parcel.res, genre)
    }

    private fun unpackPlaylistParcel(parcel: Menu.ForPlaylist.Parcel): Menu.ForPlaylist? {
        val playlist = musicRepository.library?.findPlaylist(parcel.playlistUid) ?: return null
        return Menu.ForPlaylist(parcel.res, playlist)
    }

    private fun unpackSelectionParcel(parcel: Menu.ForSelection.Parcel): Menu.ForSelection? {
        val songs = resolveSelectionSongs(musicRepository.library, pendingSelectionSongs, parcel.songUids)
        if (songs.isEmpty()) return null
        return Menu.ForSelection(parcel.res, songs)
    }
}
