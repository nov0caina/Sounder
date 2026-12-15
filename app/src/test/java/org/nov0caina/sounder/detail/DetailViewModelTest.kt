package org.nov0caina.sounder.detail

import android.content.Context
import android.net.Uri
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.list.ListSettings
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.IndexingState
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.playback.ActionMode
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.playback.replaygain.ReplayGainMode
import org.nov0caina.sounder.playback.replaygain.ReplayGainPreAmp
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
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

class DetailViewModelTest {

    private val fakeVolume = object : Volume.Internal {
        override val mediaStoreName: String = "external_primary"
        override val components: Components = Components.root()
        override fun resolveName(context: Context): String = "Internal"
    }

    private fun fakeUid(seed: String, micro: Char): Music.UID {
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray())
        return Music.UID.fromString("us$micro$uuid")!!
    }

    private fun createFakeAlbum(seed: String): Album {
        val albumUid = fakeUid("album-$seed", 'a')
        val songs = mutableListOf<Song>()
        val album = object : Album {
            override val uid: Music.UID = albumUid
            override val name: Name = Naming.simple().name("Album $seed", null)
            override val dates: Date.Range? = null
            override val releaseType: ReleaseType = ReleaseType.Album(null)
            override val covers: CoverCollection = CoverCollection.from(emptyList())
            override val durationMs: Long = 180_000L
            override val addedMs: Long = 1_000L
            override val artists: List<Artist> = emptyList()
            override val songs: Collection<Song>
                get() = songs
        }
        songs += object : Song {
            override val uid: Music.UID = fakeUid("song-$seed", 's')
            override val name: Name.Known = Naming.simple().name("Track 1 ($seed)", null)
            override val track: Int = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri: Uri
                get() = throw UnsupportedOperationException()
            override val path: Path = Path(fakeVolume, Components.parseUnix("Music/Sounder/$seed.m4a"))
            override val format: Format = Format.AAC
            override val size: Long = 1024L
            override val durationMs: Long = 180_000L
            override val bitrateKbps: Int = 256
            override val sampleRateHz: Int = 44100
            override val replayGainAdjustment: ReplayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs: Long = 1_000L
            override val addedMs: Long = 1_000L
            override val cover: Cover? = null
            override val album: Album = album
            override val artists: List<Artist> = emptyList()
            override val genres: List<Genre> = emptyList()
        }
        return album
    }

    private class FakeListSettings : ListSettings {
        private val defaultSort = Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
        override var songSort: Sort = defaultSort
        override var albumSort: Sort = defaultSort
        override var artistSort: Sort = defaultSort
        override var genreSort: Sort = defaultSort
        override var playlistSort: Sort = defaultSort
        override var albumSongSort: Sort = defaultSort
        override var artistSongSort: Sort = defaultSort
        override var genreSongSort: Sort = defaultSort
        override fun registerListener(listener: ListSettings.Listener) {}
        override fun unregisterListener(listener: ListSettings.Listener) {}
    }

    private class FakePlaybackSettings : PlaybackSettings {
        override val barAction: ActionMode = ActionMode.NEXT
        override val headsetAutoplay: Boolean = false
        override val replayGainMode: ReplayGainMode = ReplayGainMode.DYNAMIC
        override var replayGainPreAmp: ReplayGainPreAmp = ReplayGainPreAmp(0f, 0f)
        override val playInListWith: PlaySong = PlaySong.FromAll
        override val inParentPlaybackMode: PlaySong? = null
        override val keepShuffle: Boolean = false
        override val rewindWithPrev: Boolean = false
        override val pauseOnRepeat: Boolean = false
        override val rememberPause: Boolean = false
        override val exitOnTaskRemoval: Boolean = false
        override fun registerListener(listener: PlaybackSettings.Listener) {}
        override fun unregisterListener(listener: PlaybackSettings.Listener) {}
    }

    private class FakeMusicRepository : MusicRepository {
        override val library: Library? = null
        override val indexingState: IndexingState? = null
        override fun addUpdateListener(listener: MusicRepository.UpdateListener) {}
        override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {}
        override fun addIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {}
        override fun registerWorker(worker: MusicRepository.IndexingWorker) {}
        override fun unregisterWorker(worker: MusicRepository.IndexingWorker) {}
        override fun find(uid: Music.UID): Music? = null
        override suspend fun createPlaylist(name: String, songs: List<Song>) {}
        override suspend fun renamePlaylist(playlist: Playlist, name: String) {}
        override suspend fun deletePlaylist(playlist: Playlist) {}
        override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {}
        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {}
        override fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong> = emptyList()
        override fun pruneDeletedSongs(songUids: Set<Music.UID>) {}
        override fun requestIndex(withCache: Boolean) {}
        override suspend fun index(worker: MusicRepository.IndexingWorker, withCache: Boolean) {}
    }

    private open class FakeDetailGenerator(
        private val albumsByUid: MutableMap<Music.UID, Album>,
    ) : DetailGenerator {
        override fun any(uid: Music.UID): Detail<out MusicParent>? = null
        override fun album(uid: Music.UID): Detail<Album>? {
            val album = albumsByUid[uid] ?: return null
            return Detail(album, listOf(DetailSection.Songs(album.songs.toList())))
        }
        override fun artist(uid: Music.UID): Detail<Artist>? = null
        override fun genre(uid: Music.UID): Detail<Genre>? = null
        override fun playlist(uid: Music.UID): Detail<Playlist>? = null
        override fun attach() {}
        override fun release() {}
    }

    private fun createViewModel(
        albums: MutableMap<Music.UID, Album>,
        albumCalls: AtomicInteger? = null,
        musicRepository: MusicRepository = FakeMusicRepository(),
    ): DetailViewModel {
        val factory = object : DetailGenerator.Factory {
            override fun create(invalidator: DetailGenerator.Invalidator): DetailGenerator =
                object : FakeDetailGenerator(albums) {
                    override fun album(uid: Music.UID): Detail<Album>? {
                        albumCalls?.incrementAndGet()
                        return super.album(uid)
                    }

                    override fun playlist(uid: Music.UID): Detail<Playlist>? {
                        val pl = musicRepository.library?.findPlaylist(uid) ?: return null
                        return Detail(pl, if (pl.songs.isEmpty()) emptyList() else listOf(DetailSection.Songs(pl.songs)))
                    }
                }
        }
        return DetailViewModel(
            listSettings = FakeListSettings(),
            musicRepository = musicRepository,
            playbackSettings = FakePlaybackSettings(),
            detailGeneratorFactory = factory,
            computeDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun onAlbumDeleted_clearsCurrentAlbumAndSongsWhenMatching() {
        val albumA = createFakeAlbum("A")
        val albumB = createFakeAlbum("B")
        val albums = mutableMapOf(albumA.uid to albumA, albumB.uid to albumB)
        val viewModel = createViewModel(albums)

        viewModel.setAlbum(albumA.uid)
        assertNotNull(viewModel.currentAlbum.value)
        assertTrue(viewModel.albumSongList.value.isNotEmpty())

        // Deleting an unrelated album leaves current state untouched
        viewModel.onAlbumDeleted(albumB.uid)
        assertEquals(albumA.uid, viewModel.currentAlbum.value?.uid)
        assertTrue(viewModel.albumSongList.value.isNotEmpty())

        // Deleting the active album clears both album and song list immediately
        viewModel.onAlbumDeleted(albumA.uid)
        assertNull(viewModel.currentAlbum.value)
        assertTrue(viewModel.albumSongList.value.isEmpty())
    }

    @Test
    fun invalidate_whenAlbumMissing_clearsBothParentAndStaleList() {
        val albumA = createFakeAlbum("MissingOnRefresh")
        val albums = mutableMapOf(albumA.uid to albumA)
        val viewModel = createViewModel(albums)

        viewModel.setAlbum(albumA.uid)
        assertNotNull(viewModel.currentAlbum.value)
        assertTrue(viewModel.albumSongList.value.isNotEmpty())

        albums.remove(albumA.uid)
        viewModel.invalidate(MusicType.ALBUMS, null)

        assertNull(viewModel.currentAlbum.value)
        assertTrue(viewModel.albumSongList.value.isEmpty())
    }

    @Test
    fun setAlbum_usesStructuralUidEqualityAcrossDistinctUidInstances() {
        val albumA = createFakeAlbum("Structural")
        val albumCalls = AtomicInteger(0)
        val viewModel = createViewModel(mutableMapOf(albumA.uid to albumA), albumCalls = albumCalls)

        viewModel.setAlbum(albumA.uid)
        assertEquals(1, albumCalls.get())

        val equalCopyUid = Music.UID.fromString(albumA.uid.toString())!!
        viewModel.setAlbum(equalCopyUid)
        // Must recognize equal UID via == rather than reference ===
        assertEquals(1, albumCalls.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun savePlaylistEdit_clearsEditedStateBeforeCommitAndRewritesOnce() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val albumA = createFakeAlbum("PlaylistSource")
            val song = albumA.songs.first()
            val playlistUid = fakeUid("pl-1", 'p')
            var editedStateSeenDuringRewrite: List<Song>? = listOf(song)
            val rewriteCalls = AtomicInteger(0)
            val playlist = object : Playlist {
                override val uid: Music.UID = playlistUid
                override val name: Name.Known = Naming.simple().name("Mix", null)
                override val songs: List<Song> = listOf(song)
                override val durationMs: Long = 180_000L
                override val covers: CoverCollection = CoverCollection.from(emptyList())
            }
            val lib = object : Library {
                override val songs = setOf(song)
                override val albums = setOf(albumA)
                override val artists = emptySet<Artist>()
                override val genres = emptySet<Genre>()
                override val playlists = setOf(playlist)
                override fun empty() = false
                override fun findSong(uid: Music.UID) = song.takeIf { it.uid == uid }
                override fun findSongByPath(path: Path) = null
                override fun findAlbum(uid: Music.UID) = albumA.takeIf { it.uid == uid }
                override fun findArtist(uid: Music.UID) = null
                override fun findGenre(uid: Music.UID) = null
                override fun findPlaylist(uid: Music.UID) = playlist.takeIf { it.uid == uid }
                override fun findPlaylistByName(name: String) = null
            }
            lateinit var viewModel: DetailViewModel
            val rewriteLatch = CountDownLatch(1)
            val repo = object : MusicRepository {
                override val library: Library = lib
                override val indexingState: IndexingState? = null
                override fun addUpdateListener(listener: MusicRepository.UpdateListener) {}
                override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {}
                override fun addIndexingListener(listener: MusicRepository.IndexingListener) {}
                override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {}
                override fun registerWorker(worker: MusicRepository.IndexingWorker) {}
                override fun unregisterWorker(worker: MusicRepository.IndexingWorker) {}
                override fun find(uid: Music.UID): Music? = null
                override suspend fun createPlaylist(name: String, songs: List<Song>) {}
                override suspend fun renamePlaylist(playlist: Playlist, name: String) {}
                override suspend fun deletePlaylist(playlist: Playlist) {}
                override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {}
                override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {
                    rewriteCalls.incrementAndGet()
                    editedStateSeenDuringRewrite = viewModel.editedPlaylist.value
                    rewriteLatch.countDown()
                }
                override fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong> = emptyList()
                override fun pruneDeletedSongs(songUids: Set<Music.UID>) {}
                override fun requestIndex(withCache: Boolean) {}
                override suspend fun index(worker: MusicRepository.IndexingWorker, withCache: Boolean) {}
            }
            viewModel = createViewModel(mutableMapOf(), musicRepository = repo)

            viewModel.setPlaylist(playlistUid)
            viewModel.startPlaylistEdit()
            assertNotNull(viewModel.editedPlaylist.value)

            viewModel.savePlaylistEdit()
            assertTrue(rewriteLatch.await(2, TimeUnit.SECONDS))
            assertEquals(1, rewriteCalls.get())
            assertNull(editedStateSeenDuringRewrite)
            assertNull(viewModel.editedPlaylist.value)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
