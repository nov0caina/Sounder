/*
 * Copyright (c) 2023 Auxio Project
 * Sort.kt is part of Auxio.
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
 
package org.nov0caina.sounder.list.sort

import org.nov0caina.sounder.IntegerTable
import org.nov0caina.sounder.R
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song

/**
 * A sorting method.
 *
 * This can be used not only to sort items, but also represent a sorting mode within the UI.
 *
 * @param mode A [Mode] dictating how to sort the list.
 * @param direction The [Direction] to sort in.
 * @author Alexander Capehart (OxygenCobalt)
 */
data class Sort(val mode: Mode, val direction: Direction) {
    /**
     * Sort a list of [Song]s.
     *
     * @param songs The list of [Song]s.
     * @return A new list of [Song]s sorted by this [Sort]'s configuration.
     */
    fun songs(songs: Collection<Song>): List<Song> {
        val mutable = songs.toMutableList()
        mode.sortSongs(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Album]s.
     *
     * @param albums The list of [Album]s.
     * @return A new list of [Album]s sorted by this [Sort]'s configuration.
     */
    fun albums(albums: Collection<Album>): List<Album> {
        val mutable = albums.toMutableList()
        mode.sortAlbums(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Artist]s.
     *
     * @param artists The list of [Artist]s.
     * @return A new list of [Artist]s sorted by this [Sort]'s configuration.
     */
    fun artists(artists: Collection<Artist>): List<Artist> {
        val mutable = artists.toMutableList()
        mode.sortArtists(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Genre]s.
     *
     * @param genres The list of [Genre]s.
     * @return A new list of [Genre]s sorted by this [Sort]'s configuration.
     */
    fun genres(genres: Collection<Genre>): List<Genre> {
        val mutable = genres.toMutableList()
        mode.sortGenres(mutable, direction)
        return mutable
    }

    /**
     * Sort a list of [Playlist]s.
     *
     * @param playlists The list of [Playlist]s.
     * @return A new list of [Playlist]s sorted by this [Sort]'s configuration
     */
    fun playlists(playlists: Collection<Playlist>): List<Playlist> {
        val mutable = playlists.toMutableList()
        mode.sortPlaylists(mutable, direction)
        return mutable
    }

    /**
     * The integer representation of this instance.
     *
     * @see fromIntCode
     */
    val intCode: Int
        // Sort's integer representation is formatted as AMMMM, where A is a bitflag
        // representing if the sort is in ascending or descending order, and M is the
        // integer representation of the sort mode.
        get() =
            mode.intCode.shl(1) or
                when (direction) {
                    Direction.ASCENDING -> 1
                    Direction.DESCENDING -> 0
                }

    sealed interface Mode {
        val intCode: Int
        val stringRes: Int

        fun sortSongs(songs: MutableList<Song>, direction: Direction) {
            throw NotImplementedError("Sorting songs is not supported for this mode")
        }

        fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
            throw NotImplementedError("Sorting albums is not supported for this mode")
        }

        fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
            throw NotImplementedError("Sorting artists is not supported for this mode")
        }

        fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
            throw NotImplementedError("Sorting genres is not supported for this mode")
        }

        fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
            throw NotImplementedError("Sorting playlists is not supported for this mode")
        }

        data object ByName : Mode {
            override val intCode = IntegerTable.SORT_BY_NAME
            override val stringRes = R.string.lbl_name

            private val songAsc = Comparator<Song> { a, b -> compareValues(a.name, b.name) }
            private val songDesc = Comparator<Song> { a, b -> compareValues(b.name, a.name) }
            private val albumAsc = Comparator<Album> { a, b -> compareValues(a.name, b.name) }
            private val albumDesc = Comparator<Album> { a, b -> compareValues(b.name, a.name) }
            private val artistAsc = Comparator<Artist> { a, b -> compareValues(a.name, b.name) }
            private val artistDesc = Comparator<Artist> { a, b -> compareValues(b.name, a.name) }
            private val genreAsc = Comparator<Genre> { a, b -> compareValues(a.name, b.name) }
            private val genreDesc = Comparator<Genre> { a, b -> compareValues(b.name, a.name) }
            private val playlistAsc =
                Comparator<Playlist> { a, b -> compareValues(a.name, b.name) }
            private val playlistDesc =
                Comparator<Playlist> { a, b -> compareValues(b.name, a.name) }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortWith(if (direction == Direction.ASCENDING) artistAsc else artistDesc)
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortWith(if (direction == Direction.ASCENDING) genreAsc else genreDesc)
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortWith(
                    if (direction == Direction.ASCENDING) playlistAsc else playlistDesc
                )
            }
        }

        data object ByAlbum : Mode {
            override val intCode = IntegerTable.SORT_BY_ALBUM
            override val stringRes = R.string.lbl_album

            private val songAsc = Comparator<Song> { a, b ->
                var cmp = compareValues(a.album.name, b.album.name)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            private val songDesc = Comparator<Song> { a, b ->
                var cmp = compareValues(b.album.name, a.album.name)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }
        }

        data object ByArtist : Mode {
            override val intCode = IntegerTable.SORT_BY_ARTIST
            override val stringRes = R.string.lbl_artist

            private fun compareSongRest(a: Song, b: Song): Int {
                var cmp = compareValues(b.album.dates, a.album.dates)
                if (cmp != 0) return cmp
                cmp = compareValues(a.album.name, b.album.name)
                if (cmp != 0) return cmp
                cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return cmp
                return compareValues(a.name, b.name)
            }

            private val songAsc = Comparator<Song> { a, b ->
                val cmp = compareValues(a.artists.firstOrNull()?.name, b.artists.firstOrNull()?.name)
                if (cmp != 0) cmp else compareSongRest(a, b)
            }

            private val songDesc = Comparator<Song> { a, b ->
                val cmp = compareValues(b.artists.firstOrNull()?.name, a.artists.firstOrNull()?.name)
                if (cmp != 0) cmp else compareSongRest(a, b)
            }

            private val albumAsc = Comparator<Album> { a, b ->
                var cmp =
                    compareValues(a.artists.firstOrNull()?.name, b.artists.firstOrNull()?.name)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(b.dates, a.dates)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            private val albumDesc = Comparator<Album> { a, b ->
                var cmp =
                    compareValues(b.artists.firstOrNull()?.name, a.artists.firstOrNull()?.name)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(b.dates, a.dates)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }
        }

        data object ByDate : Mode {
            override val intCode = IntegerTable.SORT_BY_YEAR
            override val stringRes = R.string.lbl_date

            private fun compareSongRest(a: Song, b: Song): Int {
                var cmp = compareValues(b.album.name, a.album.name)
                if (cmp != 0) return cmp
                cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return cmp
                return compareValues(a.name, b.name)
            }

            private val songAsc = Comparator<Song> { a, b ->
                val cmp = compareValues(a.album.dates, b.album.dates)
                if (cmp != 0) cmp else compareSongRest(a, b)
            }

            private val songDesc = Comparator<Song> { a, b ->
                val cmp = compareValues(b.album.dates, a.album.dates)
                if (cmp != 0) cmp else compareSongRest(a, b)
            }

            private val albumAsc = Comparator<Album> { a, b ->
                val cmp = compareValues(a.dates, b.dates)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }

            private val albumDesc = Comparator<Album> { a, b ->
                val cmp = compareValues(b.dates, a.dates)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }
        }

        data object ByDuration : Mode {
            override val intCode = IntegerTable.SORT_BY_DURATION
            override val stringRes = R.string.lbl_duration

            private val songAsc = Comparator<Song> { a, b ->
                val cmp = a.durationMs.compareTo(b.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val songDesc = Comparator<Song> { a, b ->
                val cmp = b.durationMs.compareTo(a.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val albumAsc = Comparator<Album> { a, b ->
                val cmp = a.durationMs.compareTo(b.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val albumDesc = Comparator<Album> { a, b ->
                val cmp = b.durationMs.compareTo(a.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val artistAsc = Comparator<Artist> { a, b ->
                val cmp = compareValues(a.durationMs, b.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val artistDesc = Comparator<Artist> { a, b ->
                val cmp = compareValues(b.durationMs, a.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val genreAsc = Comparator<Genre> { a, b ->
                val cmp = a.durationMs.compareTo(b.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val genreDesc = Comparator<Genre> { a, b ->
                val cmp = b.durationMs.compareTo(a.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val playlistAsc = Comparator<Playlist> { a, b ->
                val cmp = a.durationMs.compareTo(b.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val playlistDesc = Comparator<Playlist> { a, b ->
                val cmp = b.durationMs.compareTo(a.durationMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortWith(if (direction == Direction.ASCENDING) artistAsc else artistDesc)
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortWith(if (direction == Direction.ASCENDING) genreAsc else genreDesc)
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortWith(
                    if (direction == Direction.ASCENDING) playlistAsc else playlistDesc
                )
            }
        }

        data object ByCount : Mode {
            override val intCode = IntegerTable.SORT_BY_COUNT
            override val stringRes = R.string.lbl_song_count

            private val albumAsc = Comparator<Album> { a, b ->
                val cmp = a.songs.size.compareTo(b.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val albumDesc = Comparator<Album> { a, b ->
                val cmp = b.songs.size.compareTo(a.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val artistAsc = Comparator<Artist> { a, b ->
                val cmp = a.songs.size.compareTo(b.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val artistDesc = Comparator<Artist> { a, b ->
                val cmp = b.songs.size.compareTo(a.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val genreAsc = Comparator<Genre> { a, b ->
                val cmp = a.songs.size.compareTo(b.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val genreDesc = Comparator<Genre> { a, b ->
                val cmp = b.songs.size.compareTo(a.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val playlistAsc = Comparator<Playlist> { a, b ->
                val cmp = a.songs.size.compareTo(b.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val playlistDesc = Comparator<Playlist> { a, b ->
                val cmp = b.songs.size.compareTo(a.songs.size)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }

            override fun sortArtists(artists: MutableList<Artist>, direction: Direction) {
                artists.sortWith(if (direction == Direction.ASCENDING) artistAsc else artistDesc)
            }

            override fun sortGenres(genres: MutableList<Genre>, direction: Direction) {
                genres.sortWith(if (direction == Direction.ASCENDING) genreAsc else genreDesc)
            }

            override fun sortPlaylists(playlists: MutableList<Playlist>, direction: Direction) {
                playlists.sortWith(
                    if (direction == Direction.ASCENDING) playlistAsc else playlistDesc
                )
            }
        }

        data object ByDisc : Mode {
            override val intCode = IntegerTable.SORT_BY_DISC
            override val stringRes = R.string.lbl_disc

            private val songAsc = Comparator<Song> { a, b ->
                var cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            private val songDesc = Comparator<Song> { a, b ->
                var cmp = compareValues(b.disc, a.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }
        }

        data object ByTrack : Mode {
            override val intCode = IntegerTable.SORT_BY_TRACK
            override val stringRes = R.string.lbl_track

            private val songAsc = Comparator<Song> { a, b ->
                var cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(a.track, b.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            private val songDesc = Comparator<Song> { a, b ->
                var cmp = compareValues(a.disc, b.disc)
                if (cmp != 0) return@Comparator cmp
                cmp = compareValues(b.track, a.track)
                if (cmp != 0) return@Comparator cmp
                compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }
        }

        data object ByDateAdded : Mode {
            override val intCode = IntegerTable.SORT_BY_DATE_ADDED
            override val stringRes = R.string.lbl_date_added

            private val songAsc = Comparator<Song> { a, b ->
                val cmp = a.addedMs.compareTo(b.addedMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val songDesc = Comparator<Song> { a, b ->
                val cmp = b.addedMs.compareTo(a.addedMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val albumAsc = Comparator<Album> { a, b ->
                val cmp = a.addedMs.compareTo(b.addedMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }
            private val albumDesc = Comparator<Album> { a, b ->
                val cmp = b.addedMs.compareTo(a.addedMs)
                if (cmp != 0) cmp else compareValues(a.name, b.name)
            }

            override fun sortSongs(songs: MutableList<Song>, direction: Direction) {
                songs.sortWith(if (direction == Direction.ASCENDING) songAsc else songDesc)
            }

            override fun sortAlbums(albums: MutableList<Album>, direction: Direction) {
                albums.sortWith(if (direction == Direction.ASCENDING) albumAsc else albumDesc)
            }
        }

        companion object {
            fun fromIntCode(intCode: Int): Mode? =
                when (intCode) {
                    ByName.intCode -> ByName
                    ByArtist.intCode -> ByArtist
                    ByAlbum.intCode -> ByAlbum
                    ByDate.intCode -> ByDate
                    ByDuration.intCode -> ByDuration
                    ByCount.intCode -> ByCount
                    ByDisc.intCode -> ByDisc
                    ByTrack.intCode -> ByTrack
                    ByDateAdded.intCode -> ByDateAdded
                    else -> null
                }
        }
    }

    /** The direction to sort items in. */
    enum class Direction {
        ASCENDING,
        DESCENDING,
    }

    companion object {
        /**
         * Convert a [Sort] integer representation into an instance.
         *
         * @param intCode An integer representation of a [Sort]
         * @return The corresponding [Sort], or null if the [Sort] is invalid.
         * @see intCode
         */
        fun fromIntCode(intCode: Int): Sort? {
            // Sort's integer representation is formatted as AMMMM, where A is a bitflag
            // representing on if the mode is ascending or descending, and M is the integer
            // representation of the sort mode.
            val direction = if ((intCode and 1) == 1) Direction.ASCENDING else Direction.DESCENDING
            val mode = Mode.fromIntCode(intCode.shr(1)) ?: return null
            return Sort(mode, direction)
        }
    }
}
