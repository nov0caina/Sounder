/*
 * Copyright (c) 2024 Auxio Project
 * LibraryImpl.kt is part of Auxio.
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
 
package org.oxycblt.musikr.model

import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.playlist.interpret.PlaylistInterpreter
import org.oxycblt.musikr.playlist.interpret.PrePlaylistInfo

internal class LibraryImpl(
    override val songs: Set<SongImpl>,
    override val albums: Set<AlbumImpl>,
    override val artists: Set<ArtistImpl>,
    override val genres: Set<GenreImpl>,
    override val playlists: Set<PlaylistImpl>,
    private val storedPlaylists: StoredPlaylists,
    private val playlistInterpreter: PlaylistInterpreter,
    internal val indices: CoreIndices = CoreIndices.from(songs, albums, artists, genres),
) : MutableLibrary {
    private val playlistUidMap = playlists.associateBy { it.uid }

    private fun withPlaylists(newPlaylists: Set<PlaylistImpl>) =
        LibraryImpl(
            songs = songs,
            albums = albums,
            artists = artists,
            genres = genres,
            playlists = newPlaylists,
            storedPlaylists = storedPlaylists,
            playlistInterpreter = playlistInterpreter,
            indices = indices,
        )

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is LibraryImpl &&
                songs == other.songs &&
                albums == other.albums &&
                artists == other.artists &&
                genres == other.genres &&
                playlists == other.playlists)

    override fun hashCode(): Int {
        var result = songs.hashCode()
        result = 31 * result + albums.hashCode()
        result = 31 * result + artists.hashCode()
        result = 31 * result + genres.hashCode()
        result = 31 * result + playlists.hashCode()
        return result
    }

    override fun empty() = songs.isEmpty()

    // Compat hack. See TagInterpreter for why this needs to be done
    override fun findSong(uid: Music.UID) =
        indices.songUidMap[uid] ?: indices.v400SongUidMap[uid] ?: indices.v401SongUidMap[uid]

    override fun findSongByPath(path: Path) = indices.songPathMap[path]

    override fun findAlbum(uid: Music.UID) = indices.albumUidMap[uid]

    override fun findArtist(uid: Music.UID) = indices.artistUidMap[uid]

    override fun findGenre(uid: Music.UID) = indices.genreUidMap[uid]

    override fun findPlaylist(uid: Music.UID) = playlistUidMap[uid]

    override fun findPlaylistByName(name: String) = playlists.find { it.name.raw == name }

    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary {
        val handle = storedPlaylists.new(name, songs)
        val postPlaylist = playlistInterpreter.interpret(name, handle)
        val core = NewPlaylistCore(postPlaylist, songs)
        val playlist = PlaylistImpl(core)
        return withPlaylists(playlists + playlist)
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to rename is not in this library"
            }
        val prePlaylist = playlistImpl.core.prePlaylist
        prePlaylist.handle.rename(name)
        val postPlaylist = playlistInterpreter.interpret(name, prePlaylist.handle)
        val core = NewPlaylistCore(postPlaylist, playlist.songs)
        val newPlaylist = PlaylistImpl(core)
        return withPlaylists(playlists - playlistImpl + newPlaylist)
    }

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to add to is not in this library"
            }
        playlistImpl.core.prePlaylist.handle.add(songs)
        val core = NewPlaylistCore(playlistImpl.core.prePlaylist, playlistImpl.songs + songs)
        val newPlaylist = PlaylistImpl(core)
        return withPlaylists(playlists - playlistImpl + newPlaylist)
    }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to rewrite is not in this library"
            }
        playlistImpl.core.prePlaylist.handle.rewrite(songs)
        val core = NewPlaylistCore(playlistImpl.core.prePlaylist, songs)
        val newPlaylist = PlaylistImpl(core)
        return withPlaylists(playlists - playlistImpl + newPlaylist)
    }

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to delete is not in this library"
            }
        playlistImpl.core.prePlaylist.handle.delete()
        return withPlaylists(playlists - playlistImpl)
    }

    private class NewPlaylistCore(
        override val prePlaylist: PrePlaylistInfo,
        override val songs: List<Song>,
    ) : PlaylistCore

    internal class CoreIndices(
        val songUidMap: Map<Music.UID, SongImpl>,
        val v400SongUidMap: Map<Music.UID, SongImpl>,
        val v401SongUidMap: Map<Music.UID, SongImpl>,
        val albumUidMap: Map<Music.UID, AlbumImpl>,
        val artistUidMap: Map<Music.UID, ArtistImpl>,
        val genreUidMap: Map<Music.UID, GenreImpl>,
        val songPathMap: Map<Path, SongImpl>,
    ) {
        companion object {
            fun from(
                songs: Set<SongImpl>,
                albums: Set<AlbumImpl>,
                artists: Set<ArtistImpl>,
                genres: Set<GenreImpl>,
            ): CoreIndices {
                val songUidMap = HashMap<Music.UID, SongImpl>(songs.size)
                val v400SongUidMap = HashMap<Music.UID, SongImpl>(songs.size)
                val v401SongUidMap = HashMap<Music.UID, SongImpl>(songs.size)
                val songPathMap = HashMap<Path, SongImpl>(songs.size)
                for (song in songs) {
                    songUidMap[song.uid] = song
                    v400SongUidMap[song.v400Uid] = song
                    v401SongUidMap[song.v401Uid] = song
                    songPathMap.putIfAbsent(song.path, song)
                }
                val albumUidMap = albums.associateByTo(HashMap(albums.size)) { it.uid }
                val artistUidMap = artists.associateByTo(HashMap(artists.size)) { it.uid }
                val genreUidMap = genres.associateByTo(HashMap(genres.size)) { it.uid }
                return CoreIndices(
                    songUidMap = songUidMap,
                    v400SongUidMap = v400SongUidMap,
                    v401SongUidMap = v401SongUidMap,
                    albumUidMap = albumUidMap,
                    artistUidMap = artistUidMap,
                    genreUidMap = genreUidMap,
                    songPathMap = songPathMap,
                )
            }
        }
    }
}
