/*
 * Copyright (c) 2026 Auxio Project
 * LibraryImplIndicesTest.kt is part of Auxio.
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

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.playlist.PlaylistHandle
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.playlist.interpret.PlaylistInterpreter
import org.oxycblt.musikr.playlist.interpret.PostPlaylist

class LibraryImplIndicesTest {
    @Test
    fun playlistMutations_reuseCoreIndicesAndSupportO1PathLookup() = runTest {
        val volume = mockk<Volume>(relaxed = true)
        val songPath = Path(volume, Components.parseUnix("Music/Album/song.mp3"))
        val otherPath = Path(volume, Components.parseUnix("Music/Album/missing.mp3"))
        val v363Uid = Music.UID.auxio(Music.UID.Item.SONG) {}
        val v400Uid = Music.UID.auxio(Music.UID.Item.SONG) {}
        val v401Uid = Music.UID.auxio(Music.UID.Item.SONG) {}

        val song =
            mockk<SongImpl>(relaxed = true) {
                every { uid } returns v363Uid
                every { this@mockk.v400Uid } returns v400Uid
                every { this@mockk.v401Uid } returns v401Uid
                every { path } returns songPath
            }
        val albumUid = Music.UID.auxio(Music.UID.Item.ALBUM) {}
        val album = mockk<AlbumImpl>(relaxed = true) { every { uid } returns albumUid }

        val storedPlaylists = mockk<StoredPlaylists>(relaxed = true)
        val playlistUid = Music.UID.auxio(Music.UID.Item.PLAYLIST) {}
        val handle =
            mockk<PlaylistHandle>(relaxed = true) { every { uid } returns playlistUid }
        val postPlaylist = PostPlaylist(name = mockk(relaxed = true), rawName = "Mix", handle = handle)
        coEvery { storedPlaylists.new(any(), any()) } returns handle
        val playlistInterpreter = mockk<PlaylistInterpreter>(relaxed = true)
        every { playlistInterpreter.interpret(any(), any()) } returns postPlaylist

        val library =
            LibraryImpl(
                songs = setOf(song),
                albums = setOf(album),
                artists = emptySet(),
                genres = emptySet(),
                playlists = emptySet(),
                storedPlaylists = storedPlaylists,
                playlistInterpreter = playlistInterpreter,
            )

        assertSame(song, library.findSongByPath(songPath))
        assertNull(library.findSongByPath(otherPath))
        assertSame(album, library.findAlbum(albumUid))

        val afterCreate = library.createPlaylist("Mix", listOf(song)) as LibraryImpl
        assertSame(library.indices, afterCreate.indices)
        assertNotNull(afterCreate.findPlaylist(playlistUid))
        assertSame(song, afterCreate.findSongByPath(songPath))

        val createdPlaylist = afterCreate.findPlaylist(playlistUid)!!
        val afterDelete = afterCreate.deletePlaylist(createdPlaylist) as LibraryImpl
        assertSame(library.indices, afterDelete.indices)
        assertNull(afterDelete.findPlaylist(playlistUid))
    }
}
