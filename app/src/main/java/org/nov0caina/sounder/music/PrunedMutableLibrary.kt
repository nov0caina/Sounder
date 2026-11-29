/*
 * Copyright (c) 2026 Auxio Project
 * PrunedMutableLibrary.kt is part of Sounder.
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

package org.nov0caina.sounder.music

import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.tag.Date

/**
 * Optimistic in-memory [MutableLibrary] view that immediately excludes deleted [Song]s and any
 * empty parent groups until the next background indexing pass reconciles the full library.
 */
internal class PrunedMutableLibrary private constructor(
    private val delegate: MutableLibrary,
    private val prunedSongUids: Set<Music.UID>,
) : MutableLibrary {

    override val songs: Set<Song> =
        delegate.songs.filterNotTo(LinkedHashSet()) { it.uid in prunedSongUids }

    private val albumsByUid: Map<Music.UID, Album>
    private val artistsByUid: Map<Music.UID, Artist>
    private val genresByUid: Map<Music.UID, Genre>
    private val playlistsByUid: Map<Music.UID, Playlist>

    init {
        val albumMap = LinkedHashMap<Music.UID, Album>()
        lateinit var artistMapRef: Map<Music.UID, Artist>
        for (album in delegate.albums) {
            if (album.songs.none { it.uid in prunedSongUids }) {
                albumMap[album.uid] = album
            } else {
                val remainingSongs =
                    album.songs.filterNotTo(LinkedHashSet()) { it.uid in prunedSongUids }
                if (remainingSongs.isNotEmpty()) {
                    albumMap[album.uid] =
                        PrunedAlbum(album, remainingSongs) {
                            album.artists
                                .mapNotNull { artistMapRef[it.uid] }
                                .ifEmpty { album.artists }
                        }
                }
            }
        }
        albumsByUid = albumMap

        val artistMap = LinkedHashMap<Music.UID, Artist>()
        lateinit var genreMapRef: Map<Music.UID, Genre>
        for (artist in delegate.artists) {
            val songsAffected = artist.songs.any { it.uid in prunedSongUids }
            val explicitAffected =
                artist.explicitAlbums.any { albumMap[it.uid] !== it }
            val implicitAffected =
                artist.implicitAlbums.any { albumMap[it.uid] !== it }
            if (!songsAffected && !explicitAffected && !implicitAffected) {
                artistMap[artist.uid] = artist
            } else {
                val remainingSongs =
                    artist.songs.filterNotTo(LinkedHashSet()) { it.uid in prunedSongUids }
                val remainingExplicit =
                    artist.explicitAlbums.mapNotNullTo(LinkedHashSet()) { albumMap[it.uid] }
                val remainingImplicit =
                    artist.implicitAlbums.mapNotNullTo(LinkedHashSet()) { albumMap[it.uid] }
                if (
                    remainingSongs.isNotEmpty() ||
                        remainingExplicit.isNotEmpty() ||
                        remainingImplicit.isNotEmpty()
                ) {
                    artistMap[artist.uid] =
                        PrunedArtist(
                            artist,
                            remainingSongs,
                            remainingExplicit,
                            remainingImplicit,
                        ) {
                            artist.genres.mapNotNull { genreMapRef[it.uid] }
                        }
                }
            }
        }
        artistMapRef = artistMap
        artistsByUid = artistMap

        val genreMap = LinkedHashMap<Music.UID, Genre>()
        for (genre in delegate.genres) {
            val songsAffected = genre.songs.any { it.uid in prunedSongUids }
            val artistsAffected =
                genre.artists.any { artistMap[it.uid] !== it }
            if (!songsAffected && !artistsAffected) {
                genreMap[genre.uid] = genre
            } else {
                val remainingSongs =
                    genre.songs.filterNotTo(LinkedHashSet()) { it.uid in prunedSongUids }
                if (remainingSongs.isNotEmpty()) {
                    val remainingArtists =
                        genre.artists.mapNotNullTo(LinkedHashSet()) { artistMap[it.uid] }
                    genreMap[genre.uid] = PrunedGenre(genre, remainingSongs, remainingArtists)
                }
            }
        }
        genreMapRef = genreMap
        genresByUid = genreMap

        val playlistMap = LinkedHashMap<Music.UID, Playlist>()
        for (playlist in delegate.playlists) {
            if (playlist.songs.none { it.uid in prunedSongUids }) {
                playlistMap[playlist.uid] = playlist
            } else {
                val remainingSongs = playlist.songs.filterNot { it.uid in prunedSongUids }
                playlistMap[playlist.uid] = PrunedPlaylist(playlist, remainingSongs)
            }
        }
        playlistsByUid = playlistMap
    }

    override val albums: Set<Album> = LinkedHashSet(albumsByUid.values)
    override val artists: Set<Artist> = LinkedHashSet(artistsByUid.values)
    override val genres: Set<Genre> = LinkedHashSet(genresByUid.values)
    override val playlists: Set<Playlist> = LinkedHashSet(playlistsByUid.values)

    override fun empty() = songs.isEmpty()

    override fun findSong(uid: Music.UID): Song? {
        if (uid in prunedSongUids) return null
        return delegate.findSong(uid)?.takeIf { it.uid !in prunedSongUids }
    }

    override fun findSongByPath(path: Path): Song? =
        delegate.findSongByPath(path)?.takeIf { it.uid !in prunedSongUids }

    override fun findAlbum(uid: Music.UID): Album? = albumsByUid[uid]

    override fun findArtist(uid: Music.UID): Artist? = artistsByUid[uid]

    override fun findGenre(uid: Music.UID): Genre? = genresByUid[uid]

    override fun findPlaylist(uid: Music.UID): Playlist? = playlistsByUid[uid]

    override fun findPlaylistByName(name: String): Playlist? =
        playlists.find { it.name.raw == name }

    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary =
        PrunedMutableLibrary(delegate.createPlaylist(name, songs), prunedSongUids)

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary =
        PrunedMutableLibrary(delegate.renamePlaylist(unwrapPlaylist(playlist), name), prunedSongUids)

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary =
        PrunedMutableLibrary(delegate.addToPlaylist(unwrapPlaylist(playlist), songs), prunedSongUids)

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary =
        PrunedMutableLibrary(
            delegate.rewritePlaylist(unwrapPlaylist(playlist), songs),
            prunedSongUids,
        )

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary =
        PrunedMutableLibrary(delegate.deletePlaylist(unwrapPlaylist(playlist)), prunedSongUids)

    private fun unwrapPlaylist(playlist: Playlist): Playlist =
        (playlist as? PrunedPlaylist)?.original ?: playlist

    private class PrunedAlbum(
        private val original: Album,
        override val songs: Set<Song>,
        private val resolveArtists: () -> List<Artist>,
    ) : Album {
        override val uid = original.uid
        override val name = original.name
        override val releaseType = original.releaseType
        override val durationMs = songs.sumOf { it.durationMs }
        override val addedMs = songs.minOf { it.addedMs }
        override val covers = CoverCollection.from(songs.mapNotNull { it.cover })
        override val dates: Date.Range? =
            songs.mapNotNull { it.date }.ifEmpty { null }?.run { Date.Range(min(), max()) }
        override val artists: List<Artist>
            get() = resolveArtists()

        override fun equals(other: Any?) =
            this === other || (other is PrunedAlbum && uid == other.uid && songs == other.songs)

        override fun hashCode() = 31 * uid.hashCode() + songs.hashCode()

        override fun toString() = original.toString()
    }

    private class PrunedArtist(
        private val original: Artist,
        override val songs: Set<Song>,
        override val explicitAlbums: Set<Album>,
        override val implicitAlbums: Set<Album>,
        private val resolveGenres: () -> List<Genre>,
    ) : Artist {
        override val uid = original.uid
        override val name = original.name
        override val genres: List<Genre>
            get() = resolveGenres()

        override val durationMs: Long? =
            songs.sumOf { it.durationMs }.takeIf { songs.isNotEmpty() }
        override val covers =
            CoverCollection.from(
                songs.mapNotNull { it.cover }.ifEmpty { explicitAlbums.flatMap { it.covers.covers } }
            )

        override fun equals(other: Any?) =
            this === other ||
                (other is PrunedArtist &&
                    uid == other.uid &&
                    songs == other.songs &&
                    explicitAlbums == other.explicitAlbums &&
                    implicitAlbums == other.implicitAlbums)

        override fun hashCode(): Int {
            var result = uid.hashCode()
            result = 31 * result + songs.hashCode()
            result = 31 * result + explicitAlbums.hashCode()
            result = 31 * result + implicitAlbums.hashCode()
            return result
        }

        override fun toString() = original.toString()
    }

    private class PrunedGenre(
        private val original: Genre,
        override val songs: Set<Song>,
        override val artists: Set<Artist>,
    ) : Genre {
        override val uid = original.uid
        override val name = original.name
        override val durationMs = songs.sumOf { it.durationMs }
        override val covers = CoverCollection.from(songs.mapNotNull { it.cover })

        override fun equals(other: Any?) =
            this === other ||
                (other is PrunedGenre &&
                    uid == other.uid &&
                    songs == other.songs &&
                    artists == other.artists)

        override fun hashCode() = 31 * (31 * uid.hashCode() + songs.hashCode()) + artists.hashCode()

        override fun toString() = original.toString()
    }

    private class PrunedPlaylist(
        val original: Playlist,
        override val songs: List<Song>,
    ) : Playlist {
        override val uid = original.uid
        override val name = original.name
        override val durationMs = songs.sumOf { it.durationMs }
        override val covers = CoverCollection.from(songs.mapNotNull { it.cover })

        override fun equals(other: Any?) =
            this === other ||
                (other is PrunedPlaylist && uid == other.uid && songs == other.songs)

        override fun hashCode() = 31 * uid.hashCode() + songs.hashCode()

        override fun toString() = original.toString()
    }

    companion object {
        fun prune(library: MutableLibrary, songUids: Set<Music.UID>): PrunedMutableLibrary {
            val baseDelegate = (library as? PrunedMutableLibrary)?.delegate ?: library
            val combinedUids =
                (library as? PrunedMutableLibrary)?.prunedSongUids?.plus(songUids) ?: songUids
            return PrunedMutableLibrary(baseDelegate, combinedUids)
        }
    }
}
