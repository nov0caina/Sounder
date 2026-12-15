package org.nov0caina.sounder.list

import android.content.Context
import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.R
import org.nov0caina.sounder.list.menu.Menu
import org.nov0caina.sounder.list.menu.MenuViewModel
import org.nov0caina.sounder.list.menu.SelectionDownloadPolicy
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class SelectionOnlineSupportTest {

    private val fakeVolume = object : Volume.Internal {
        override val mediaStoreName: String = "external_primary"
        override val components: Components = Components.root()
        override fun resolveName(context: Context): String = "Internal"
    }

    private fun fakeUid(seed: String, micro: Char): Music.UID {
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray())
        return Music.UID.fromString("us$micro$uuid")!!
    }

    private fun fakeLocalSong(seed: String): Song {
        val albumUid = fakeUid("alb-$seed", 'a')
        val album = object : Album {
            override val uid = albumUid
            override val name = Naming.simple().name("Album", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = emptyList()
        }
        return object : Song {
            override val uid = fakeUid("song-$seed", 's')
            override val name: Name.Known = Naming.simple().name("Local $seed", null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri: Uri = TestUri.parse("file:///music/$seed.mp3")
            override val path = Path(fakeVolume, Components.parseUnix("Music/$seed.mp3"))
            override val format = Format.Opus
            override val size = 100L
            override val durationMs = 180_000L
            override val bitrateKbps = 160
            override val sampleRateHz = 48000
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 0L
            override val addedMs = 0L
            override val cover: Cover? = null
            override val album = album
            override val artists: List<Artist> = emptyList()
            override val genres: List<Genre> = emptyList()
        }
    }

    private fun fakeOnlineSong(id: String): OnlineSong =
        OnlineSong(
            onlineTrack = OnlineTrack(id, "Online $id", "Artist", "Album", 200_000L, null),
            uri = TestUri.parse("https://music.youtube.com/watch?v=$id"),
        )

    private fun fakePlaylist(name: String, localSongs: List<Song>): Playlist = object : Playlist {
        override val uid = fakeUid("pl-$name", 'p')
        override val name: Name.Known = Naming.simple().name(name, null)
        override val songs: List<Song> = localSongs
        override val covers: CoverCollection = CoverCollection.from(emptyList())
        override val durationMs: Long = localSongs.sumOf { it.durationMs }
    }

    private class FakeListSettings : ListSettings {
        private val defaultSort = Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        override var songSort = defaultSort
        override var albumSort = defaultSort
        override var artistSort = defaultSort
        override var genreSort = defaultSort
        override var playlistSort = defaultSort
        override var albumSongSort = defaultSort
        override var artistSongSort = defaultSort
        override var genreSongSort = defaultSort
        override fun registerListener(listener: ListSettings.Listener) {}
        override fun unregisterListener(listener: ListSettings.Listener) {}
    }

    private class FakeLibrary(
        override val songs: Set<Song>,
        override val playlists: Set<Playlist>,
    ) : MutableLibrary {
        override val albums: Set<Album> = emptySet()
        override val artists: Set<Artist> = emptySet()
        override val genres: Set<Genre> = emptySet()
        override fun empty() = songs.isEmpty() && playlists.isEmpty()
        override fun findSong(uid: Music.UID) = songs.find { it.uid == uid }
        override fun findSongByPath(path: Path) = songs.find { it.path == path }
        override fun findAlbum(uid: Music.UID) = null
        override fun findArtist(uid: Music.UID) = null
        override fun findGenre(uid: Music.UID) = null
        override fun findPlaylist(uid: Music.UID) = playlists.find { it.uid == uid }
        override fun findPlaylistByName(name: String) = playlists.find { it.name.raw == name }
        override suspend fun createPlaylist(name: String, songs: List<Song>) = this
        override suspend fun renamePlaylist(playlist: Playlist, name: String) = this
        override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) = this
        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) = this
        override suspend fun deletePlaylist(playlist: Playlist) = this
    }

    private class FakeMusicRepository(
        override var library: Library?,
        private val playlistOnlineMap: Map<Music.UID, List<OnlineSong>> = emptyMap(),
    ) : MusicRepository {
        private val listeners = mutableListOf<MusicRepository.UpdateListener>()
        override val indexingState: IndexingState? = null
        override fun addUpdateListener(listener: MusicRepository.UpdateListener) { listeners.add(listener) }
        override fun removeUpdateListener(listener: MusicRepository.UpdateListener) { listeners.remove(listener) }
        override fun addIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun registerWorker(worker: MusicRepository.IndexingWorker) {}
        override fun unregisterWorker(worker: MusicRepository.IndexingWorker) {}
        override fun find(uid: Music.UID) = library?.findSong(uid) ?: library?.findPlaylist(uid)
        override suspend fun createPlaylist(name: String, songs: List<Song>) {}
        override suspend fun renamePlaylist(playlist: Playlist, name: String) {}
        override suspend fun deletePlaylist(playlist: Playlist) {}
        override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {}
        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {}
        override fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong> = emptyList()
        override fun getOnlineTracksForPlaylist(playlist: Playlist): List<OnlineSong> =
            playlistOnlineMap[playlist.uid].orEmpty()
        override fun pruneDeletedSongs(songUids: Set<Music.UID>) {}
        override fun requestIndex(withCache: Boolean) {}
        override suspend fun index(worker: MusicRepository.IndexingWorker, withCache: Boolean) {}
        fun notifyLibraryChanged() {
            listeners.forEach {
                it.onMusicChanges(MusicRepository.Changes(deviceLibrary = true, userLibrary = true))
            }
        }
    }

    @Test
    fun `ListViewModel preserves OnlineSongs across library updates and selects online playlists`() {
        val local = fakeLocalSong("local_1")
        val online = fakeOnlineSong("vid_1")
        val onlinePlaylist = fakePlaylist("Online Mix", emptyList())
        val onlinePlaylistTrack = fakeOnlineSong("vid_2")

        val repo = FakeMusicRepository(
            library = FakeLibrary(setOf(local), setOf(onlinePlaylist)),
            playlistOnlineMap = mapOf(onlinePlaylist.uid to listOf(onlinePlaylistTrack)),
        )
        val listModel = ListViewModel(FakeListSettings(), repo)

        listModel.select(local)
        listModel.select(online)
        assertEquals(2, listModel.selected.value.size)

        // OnlineSong must remain selected when library refreshes
        repo.notifyLibraryChanged()
        assertEquals(listOf(local.uid, online.uid), listModel.selected.value.map { it.uid })

        // Online-only playlist can be selected and peekSelection includes its online tracks
        listModel.select(onlinePlaylist)
        assertEquals(3, listModel.selected.value.size)
        val peeked = listModel.peekSelection()
        assertEquals(listOf(local.uid, online.uid, onlinePlaylistTrack.uid), peeked.map { it.uid })
    }

    @Test
    fun `MenuViewModel unpackSelectionParcel preserves OnlineSongs alongside local songs`() {
        val local = fakeLocalSong("local_2")
        val online = fakeOnlineSong("vid_10")
        val library = FakeLibrary(setOf(local), emptySet())
        val repo = FakeMusicRepository(library = library)
        val listModel = ListViewModel(FakeListSettings(), repo)

        listModel.openMenu(R.menu.selection, listOf(local, online))
        val parcel = listModel.menu.flow.value!!.parcel as Menu.ForSelection.Parcel
        val resolvedSongs = MenuViewModel.resolveSelectionSongs(
            library = library,
            pendingSongs = MenuViewModel.pendingSelectionSongs,
            songUids = parcel.songUids,
        )

        assertEquals(listOf(local.uid, online.uid), resolvedSongs.map { it.uid })
    }

    @Test
    fun `SelectionDownloadPolicy filters local songs, skips downloaded tracks, and deduplicates`() {
        val local = fakeLocalSong("local_3")
        val downloadedOnline = fakeOnlineSong("vid_done")
        val pending1 = fakeOnlineSong("vid_a")
        val pending2 = fakeOnlineSong("vid_b")

        val tracks = SelectionDownloadPolicy.extractDownloadableTracks(
            songs = listOf(local, downloadedOnline, pending1, pending1, pending2),
            isDownloaded = { it.id == "vid_done" },
        )

        assertEquals(listOf("vid_a", "vid_b"), tracks.map { it.id })
        assertTrue(
            SelectionDownloadPolicy.extractDownloadableTracks(listOf(local, downloadedOnline)) {
                it.id == "vid_done"
            }.isEmpty()
        )
    }
}
