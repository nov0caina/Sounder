package org.nov0caina.sounder.music

import android.content.Context
import android.net.TestUri
import android.net.Uri
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.nov0caina.sounder.image.covers.SettingCovers
import org.nov0caina.sounder.music.locations.LocationMode
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackEntity
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.cache.CacheResult
import org.oxycblt.musikr.cache.CachedFile
import org.oxycblt.musikr.cache.MutableCache
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.covers.MutableCovers
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.File
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.fs.saf.SAF
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class MusicRepositoryConcurrencyTest {
    private class FakeDao(var rows: List<OnlinePlaylistTrackEntity> = emptyList()) : OnlinePlaylistTrackDao {
        override suspend fun insertOrUpdate(track: OnlinePlaylistTrackEntity) {}
        override suspend fun getByPlaylistName(playlistName: String) =
            rows.filter { it.playlistName == playlistName }
        override suspend fun getAll() = rows
        override fun observeAll(): Flow<List<OnlinePlaylistTrackEntity>> = emptyFlow()
        override suspend fun delete(playlistName: String, songUid: String) {}
        override suspend fun deleteForPlaylist(playlistName: String) {}
    }

    private fun makeRepo(dao: OnlinePlaylistTrackDao = FakeDao()): MusicRepositoryImpl {
        val noOpCache = object : MutableCache {
            override suspend fun read(file: File) = CacheResult.Miss(file)
            override suspend fun write(cachedFile: CachedFile) {}
            override suspend fun writeAll(cachedFiles: List<CachedFile>) {}
            override suspend fun cleanup(excluding: List<CachedFile>) {}
        }
        val settingCovers = object : SettingCovers {
            override suspend fun mutate(context: Context, revision: UUID): MutableCovers<out Cover> =
                throw UnsupportedOperationException()
        }
        val settings = object : MusicSettings {
            override var revision: UUID? = null
            override var locationMode = LocationMode.MEDIA_STORE
            override var safQuery = SAF.Query(emptyList(), emptyList(), withHidden = false, multithread = false)
            override var mediaStoreQuery = MediaStore.Query(MediaStore.FilterMode.EXCLUDE, emptyList(), true)
            override var excludeVoiceNotes = true
            override var excludeShortAudio = true
            override val shouldBeObserving = false
            override var separators = ""
            override val intelligentSorting = true
            override val useFileTreeCache = true
            override fun forceLocationUpdate() {}
            override fun registerListener(listener: MusicSettings.Listener) {}
            override fun unregisterListener(listener: MusicSettings.Listener) {}
        }
        return MusicRepositoryImpl(
            context = null,
            cache = noOpCache,
            storedPlaylists = null,
            settingCovers = settingCovers,
            musicSettings = settings,
            onlinePlaylistTrackDao = dao,
            autoLoadOnlineCache = false,
        )
    }

    @Test
    fun loadOnlineTracksIntoCache_populatesAtomicSnapshotWithoutEmptyWindow() = runTest {
        val entity = OnlinePlaylistTrackEntity(
            playlistName = "Workout",
            songUid = "uo_yt_abc",
            trackId = "yt_abc",
            title = "Track One",
            artist = "Artist One",
            album = "Album One",
            durationMs = 200_000L,
            artworkUrl = null,
        )
        val dao = FakeDao(listOf(entity))
        val repo = makeRepo(dao)

        repo.loadOnlineTracksIntoCache(TestUri::parse)

        val loaded = repo.getOnlineTracksForPlaylist("Workout")
        assertEquals(1, loaded.size)
        assertEquals("yt_abc", loaded.first().onlineTrack.id)
    }

    @Test
    fun listenerDispatch_isSnapshotSafeAndFindReadsLockFree() {
        val repo = makeRepo()
        val volume = object : Volume.Internal {
            override val mediaStoreName = "external_primary"
            override val components = Components.root()
            override fun resolveName(context: Context) = "Internal"
        }
        val songUid = Music.UID.fromString("uas${UUID.nameUUIDFromBytes("s1".toByteArray())}")!!
        val uri: Uri = TestUri.parse("file:///music/s1.opus")
        val album = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("a1".toByteArray())}")!!
            override val name = Naming.simple().name("Album", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = org.oxycblt.musikr.tag.ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = emptyList()
        }
        val song = object : Song {
            override val uid = songUid
            override val name = Naming.simple().name("Song", null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(volume, Components.parseUnix("Music/Song.opus"))
            override val format = Format.Opus
            override val size = 100L
            override val durationMs = 1000L
            override val bitrateKbps = 128
            override val sampleRateHz = 44100
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 0L
            override val addedMs = 0L
            override val cover: Cover? = null
            override val album = album
            override val artists: List<Artist> = emptyList()
            override val genres: List<Genre> = emptyList()
        }
        val library = object : MutableLibrary {
            override val songs = setOf(song)
            override val albums = setOf(album)
            override val artists = emptySet<Artist>()
            override val genres = emptySet<Genre>()
            override val playlists = emptySet<Playlist>()
            override fun empty() = false
            override fun findSong(uid: Music.UID) = song.takeIf { it.uid == uid }
            override fun findSongByPath(path: Path) = null
            override fun findAlbum(uid: Music.UID) = album.takeIf { it.uid == uid }
            override fun findArtist(uid: Music.UID) = null
            override fun findGenre(uid: Music.UID) = null
            override fun findPlaylist(uid: Music.UID) = null
            override fun findPlaylistByName(name: String) = null
            override suspend fun createPlaylist(name: String, songs: List<Song>) = this
            override suspend fun renamePlaylist(playlist: Playlist, name: String) = this
            override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) = this
            override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) = this
            override suspend fun deletePlaylist(playlist: Playlist) = this
        }
        repo.library = library

        val calls = AtomicInteger(0)
        lateinit var selfRemovingListener: MusicRepository.UpdateListener
        selfRemovingListener = object : MusicRepository.UpdateListener {
            override fun onMusicChanges(changes: MusicRepository.Changes) {
                val count = calls.incrementAndGet()
                if (count == 1) {
                    assertSame(song, repo.find(songUid))
                } else {
                    // Concurrent listener removal & lock-free find() inside callback must not
                    // throw ConcurrentModificationException or deadlock.
                    assertNull(repo.find(songUid))
                    assertSame(album, repo.find(album.uid))
                    repo.removeUpdateListener(selfRemovingListener)
                }
            }
        }
        repo.addUpdateListener(selfRemovingListener)

        repo.pruneDeletedSongs(setOf(songUid))
        repo.pruneDeletedSongs(setOf(songUid))
        assertEquals(2, calls.get())
        assertNull(repo.find(songUid))
    }
}
