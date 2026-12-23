package org.nov0caina.sounder.ui

import android.net.TestUri
import androidx.navigation.NavDirections
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.R
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.music.PlaylistDecision
import org.nov0caina.sounder.music.PlaylistMessage
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackDecision
import org.nov0caina.sounder.util.MutableEvent
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.interpret.Naming

class MainEventDispatchPolicyTest {

    private fun uid(prefix: String, key: String): Music.UID =
        Music.UID.fromString("$prefix${UUID.nameUUIDFromBytes(key.toByteArray())}")!!

    private fun fakeSong(id: String = "track-1"): Song =
        OnlineSong(
            onlineTrack = OnlineTrack(id, "Song $id", "Artist", "Album", 180_000L, null),
            uri = TestUri.parse("https://music.youtube.com/watch?v=$id"),
        )

    private fun fakeAlbum(): Album = object : Album {
        override val uid = uid("uaa", "album-1")
        override val name = Naming.simple().name("Album", null)
        override val songs: Collection<Song> = emptyList()
        override val dates: Date.Range? = null
        override val releaseType = ReleaseType.Album(null)
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = 0L
        override val addedMs = 0L
        override val artists: List<Artist> = emptyList()
    }

    private fun fakeArtist(): Artist = object : Artist {
        override val uid = uid("uar", "artist-1")
        override val name = Naming.simple().name("Artist", null)
        override val songs: Collection<Song> = emptyList()
        override val explicitAlbums: Collection<Album> = emptyList()
        override val implicitAlbums: Collection<Album> = emptyList()
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = 0L
        override val genres: List<Genre> = emptyList()
    }

    private fun fakeGenre(): Genre = object : Genre {
        override val uid = uid("uag", "genre-1")
        override val name = Naming.simple().name("Genre", null)
        override val songs: Collection<Song> = emptyList()
        override val artists: Collection<Artist> = emptyList()
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = 0L
    }

    private fun fakePlaylist(key: String = "playlist-1"): Playlist = object : Playlist {
        override val uid = uid("uap", key)
        override val name = Naming.simple().name("Playlist", null)
        override val songs: List<Song> = emptyList()
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = 0L
    }

    @Test
    fun directionsForMenu_mapsEveryMenuSubtypeToGlobalAction() {
        val song = fakeSong()
        assertEquals(
            R.id.action_global_song_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForSong(R.menu.song, song, PlaySong.ByItself)).actionId,
        )
        assertEquals(
            R.id.action_global_album_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForAlbum(R.menu.album, fakeAlbum())).actionId,
        )
        assertEquals(
            R.id.action_global_artist_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForArtist(R.menu.parent, fakeArtist())).actionId,
        )
        assertEquals(
            R.id.action_global_genre_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForGenre(R.menu.parent, fakeGenre())).actionId,
        )
        assertEquals(
            R.id.action_global_playlist_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForPlaylist(R.menu.playlist, fakePlaylist())).actionId,
        )
        assertEquals(
            R.id.action_global_selection_menu,
            MainEventDispatchPolicy.directionsForMenu(Menu.ForSelection(R.menu.selection, listOf(song))).actionId,
        )
    }

    @Test
    fun dispatchMenu_preservesEventWhenNavNotReady_andConsumesOnceWhenDispatched() {
        val event = MutableEvent<Menu>()
        val menu = Menu.ForSong(R.menu.song, fakeSong(), PlaySong.ByItself)
        event.put(menu)

        val steps = mutableListOf<String>()
        val navigated = mutableListOf<NavDirections>()

        // NavController not attached yet -> do not consume or navigate
        val beforeReady = MainEventDispatchPolicy.dispatchMenu(
            event = event,
            isNavReady = false,
            onBeforeNavigate = { steps.add("hideKeyboard") },
            navigate = { navigated.add(it) },
        )
        assertFalse(beforeReady)
        assertNotNull(event.flow.value)
        assertTrue(steps.isEmpty())
        assertTrue(navigated.isEmpty())

        // NavController ready -> hide keyboard, consume synchronously, navigate once
        val dispatched = MainEventDispatchPolicy.dispatchMenu(
            event = event,
            isNavReady = true,
            onBeforeNavigate = { steps.add("hideKeyboard") },
            navigate = {
                steps.add("navigate")
                navigated.add(it)
            },
        )
        assertTrue(dispatched)
        assertNull(event.flow.value)
        assertEquals(listOf("hideKeyboard", "navigate"), steps)
        assertEquals(1, navigated.size)
        assertEquals(R.id.action_global_song_menu, navigated.single().actionId)

        // Repeated call (e.g. lifecycle resume/replay) is a no-op
        val replayed = MainEventDispatchPolicy.dispatchMenu(
            event = event,
            isNavReady = true,
            onBeforeNavigate = { steps.add("hideKeyboard") },
            navigate = { navigated.add(it) },
        )
        assertFalse(replayed)
        assertEquals(1, navigated.size)
    }

    @Test
    fun dispatchPlaylistDecision_routesDialogsAndImportOnce() {
        val song = fakeSong()
        val playlist = fakePlaylist()

        assertNull(MainEventDispatchPolicy.directionsForPlaylistDecision(PlaylistDecision.Import(playlist)))
        assertEquals(
            R.id.action_global_add_to_playlist,
            MainEventDispatchPolicy.directionsForPlaylistDecision(PlaylistDecision.Add(listOf(song)))?.actionId,
        )
        assertEquals(
            R.id.action_global_new_playlist,
            MainEventDispatchPolicy.directionsForPlaylistDecision(
                PlaylistDecision.New(listOf(song), "Mix", PlaylistDecision.New.Reason.NEW)
            )?.actionId,
        )
        assertEquals(
            R.id.action_global_rename_playlist,
            MainEventDispatchPolicy.directionsForPlaylistDecision(
                PlaylistDecision.Rename(playlist, "Mix 2", listOf(song), PlaylistDecision.Rename.Reason.ACTION)
            )?.actionId,
        )
        assertEquals(
            R.id.action_global_export_playlist,
            MainEventDispatchPolicy.directionsForPlaylistDecision(PlaylistDecision.Export(playlist))?.actionId,
        )
        assertEquals(
            R.id.action_global_delete_playlist,
            MainEventDispatchPolicy.directionsForPlaylistDecision(PlaylistDecision.Delete(playlist))?.actionId,
        )

        // Dialog decision waits when nav is not ready, then dispatches exactly once
        val addEvent = MutableEvent<PlaylistDecision>()
        addEvent.put(PlaylistDecision.Add(listOf(song)))
        val navigated = mutableListOf<NavDirections>()
        assertFalse(
            MainEventDispatchPolicy.dispatchPlaylistDecision(
                event = addEvent,
                isNavReady = false,
                onImport = { error("Unexpected import") },
                navigate = { navigated.add(it) },
            )
        )
        assertNotNull(addEvent.flow.value)

        assertTrue(
            MainEventDispatchPolicy.dispatchPlaylistDecision(
                event = addEvent,
                isNavReady = true,
                onImport = { error("Unexpected import") },
                navigate = { navigated.add(it) },
            )
        )
        assertNull(addEvent.flow.value)
        assertEquals(1, navigated.size)
        assertEquals(R.id.action_global_add_to_playlist, navigated.single().actionId)

        // Import decision dispatches via file picker even without active NavController, and consumes once
        val importEvent = MutableEvent<PlaylistDecision>()
        importEvent.put(PlaylistDecision.Import(playlist))
        val importedTargets = mutableListOf<Playlist?>()
        assertTrue(
            MainEventDispatchPolicy.dispatchPlaylistDecision(
                event = importEvent,
                isNavReady = false,
                onImport = { importedTargets.add(it) },
                navigate = { error("Unexpected navigate") },
            )
        )
        assertNull(importEvent.flow.value)
        assertEquals(listOf<Playlist?>(playlist), importedTargets)
        assertFalse(
            MainEventDispatchPolicy.dispatchPlaylistDecision(
                event = importEvent,
                isNavReady = true,
                onImport = { importedTargets.add(it) },
                navigate = { error("Unexpected navigate") },
            )
        )
    }

    @Test
    fun dispatchPlaylistMessage_andPlaybackDecision_consumeExactlyOnce() {
        val messageEvent = MutableEvent<PlaylistMessage>()
        messageEvent.put(PlaylistMessage.NewPlaylistSuccess)
        val shownToasts = mutableListOf<Int>()

        assertTrue(MainEventDispatchPolicy.dispatchPlaylistMessage(messageEvent) { shownToasts.add(it) })
        assertNull(messageEvent.flow.value)
        assertEquals(listOf(PlaylistMessage.NewPlaylistSuccess.stringRes), shownToasts)
        assertFalse(MainEventDispatchPolicy.dispatchPlaylistMessage(messageEvent) { shownToasts.add(it) })

        val playbackEvent = MutableEvent<PlaybackDecision>()
        val song = fakeSong()
        playbackEvent.put(PlaybackDecision.PlayFromArtist(song))
        val navigated = mutableListOf<NavDirections>()

        assertFalse(
            MainEventDispatchPolicy.dispatchPlaybackDecision(playbackEvent, isNavReady = false) {
                navigated.add(it)
            }
        )
        assertNotNull(playbackEvent.flow.value)

        assertTrue(
            MainEventDispatchPolicy.dispatchPlaybackDecision(playbackEvent, isNavReady = true) {
                navigated.add(it)
            }
        )
        assertNull(playbackEvent.flow.value)
        assertEquals(listOf(R.id.action_global_play_from_artist), navigated.map { it.actionId })
        assertFalse(
            MainEventDispatchPolicy.dispatchPlaybackDecision(playbackEvent, isNavReady = true) {
                navigated.add(it)
            }
        )

        assertEquals(
            R.id.action_global_play_from_genre,
            MainEventDispatchPolicy.directionsForPlaybackDecision(PlaybackDecision.PlayFromGenre(song)).actionId,
        )
    }
}
