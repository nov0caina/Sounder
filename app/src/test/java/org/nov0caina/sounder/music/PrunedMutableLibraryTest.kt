package org.nov0caina.sounder.music

import android.content.Context
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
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

class PrunedMutableLibraryTest {

    private val fakeVolume = object : Volume.Internal {
        override val mediaStoreName: String = "external_primary"
        override val components: Components = Components.root()
        override fun resolveName(context: Context): String = "Internal"
    }

    private fun fakeUid(seed: String, micro: Char): Music.UID {
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray())
        return Music.UID.fromString("us$micro$uuid")!!
    }

    private class TestLibrary(
        override val songs: Set<Song>,
        override val albums: Set<Album>,
        override val artists: Set<Artist>,
        override val genres: Set<Genre>,
        override val playlists: Set<Playlist>,
    ) : MutableLibrary {
        override fun empty() = songs.isEmpty()
        override fun findSong(uid: Music.UID) = songs.find { it.uid == uid }
        override fun findSongByPath(path: Path) = songs.find { it.path == path }
        override fun findAlbum(uid: Music.UID) = albums.find { it.uid == uid }
        override fun findArtist(uid: Music.UID) = artists.find { it.uid == uid }
        override fun findGenre(uid: Music.UID) = genres.find { it.uid == uid }
        override fun findPlaylist(uid: Music.UID) = playlists.find { it.uid == uid }
        override fun findPlaylistByName(name: String) = playlists.find { it.name.raw == name }
        override suspend fun createPlaylist(name: String, songs: List<Song>) = this
        override suspend fun renamePlaylist(playlist: Playlist, name: String) = this
        override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>) = this
        override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) = this
        override suspend fun deletePlaylist(playlist: Playlist) = this
    }

    private inner class Fixture {
        val artistOzzySongs = mutableSetOf<Song>()
        val artistOzzyAlbums = mutableSetOf<Album>()
        val artistToolSongs = mutableSetOf<Song>()
        val artistToolAlbums = mutableSetOf<Album>()
        val genreRockSongs = mutableSetOf<Song>()
        val genreMetalSongs = mutableSetOf<Song>()

        val genreRock: Genre = object : Genre {
            override val uid = fakeUid("genre-rock", 'g')
            override val name = Naming.simple().name("Rock", null)
            override val songs: Collection<Song> get() = genreRockSongs
            override val artists: Collection<Artist> get() = setOf(artistOzzy, artistTool)
            override val durationMs: Long get() = genreRockSongs.sumOf { it.durationMs }
            override val covers = CoverCollection.from(emptyList())
        }

        val genreMetal: Genre = object : Genre {
            override val uid = fakeUid("genre-metal", 'g')
            override val name = Naming.simple().name("Metal", null)
            override val songs: Collection<Song> get() = genreMetalSongs
            override val artists: Collection<Artist> get() = setOf(artistTool)
            override val durationMs: Long get() = genreMetalSongs.sumOf { it.durationMs }
            override val covers = CoverCollection.from(emptyList())
        }

        val artistOzzy: Artist = object : Artist {
            override val uid = fakeUid("artist-ozzy", 'r')
            override val name = Naming.simple().name("Ozzy Osbourne", null)
            override val explicitAlbums: Collection<Album> get() = artistOzzyAlbums
            override val implicitAlbums: Collection<Album> = emptySet()
            override val songs: Collection<Song> get() = artistOzzySongs
            override val durationMs: Long get() = artistOzzySongs.sumOf { it.durationMs }
            override val covers = CoverCollection.from(emptyList())
            override val genres: List<Genre> get() = listOf(genreRock)
        }

        val artistTool: Artist = object : Artist {
            override val uid = fakeUid("artist-tool", 'r')
            override val name = Naming.simple().name("TOOL", null)
            override val explicitAlbums: Collection<Album> get() = artistToolAlbums
            override val implicitAlbums: Collection<Album> = emptySet()
            override val songs: Collection<Song> get() = artistToolSongs
            override val durationMs: Long get() = artistToolSongs.sumOf { it.durationMs }
            override val covers = CoverCollection.from(emptyList())
            override val genres: List<Genre> get() = listOf(genreRock, genreMetal)
        }

        val albumBlizzardSongs = mutableSetOf<Song>()
        val albumBlizzard: Album = object : Album {
            override val uid = fakeUid("album-blizzard", 'a')
            override val name = Naming.simple().name("Blizzard of Ozz", null)
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs: Long get() = albumBlizzardSongs.sumOf { it.durationMs }
            override val addedMs: Long = 100L
            override val artists: List<Artist> = listOf(artistOzzy)
            override val songs: Collection<Song> get() = albumBlizzardSongs
        }

        val album10kSongs = mutableSetOf<Song>()
        val album10k: Album = object : Album {
            override val uid = fakeUid("album-10k", 'a')
            override val name = Naming.simple().name("10,000 Days", null)
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs: Long get() = album10kSongs.sumOf { it.durationMs }
            override val addedMs: Long = 200L
            override val artists: List<Artist> = listOf(artistTool)
            override val songs: Collection<Song> get() = album10kSongs
        }

        private fun makeSong(
            seed: String,
            album: Album,
            artist: Artist,
            genre: Genre,
            durationMs: Long,
        ): Song = object : Song {
            override val uid = fakeUid(seed, 's')
            override val name = Naming.simple().name(seed, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri: Uri get() = throw UnsupportedOperationException()
            override val path = Path(fakeVolume, Components.parseUnix("Music/$seed.mp3"))
            override val format = Format.AAC
            override val size = 1024L
            override val durationMs = durationMs
            override val bitrateKbps = 320
            override val sampleRateHz = 44100
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 1000L
            override val addedMs = 1000L
            override val cover: Cover? = null
            override val album = album
            override val artists = listOf(artist)
            override val genres = listOf(genre)
        }

        val songCrazyTrain = makeSong("Crazy Train", albumBlizzard, artistOzzy, genreRock, 200_000L)
        val songMrCrowley = makeSong("Mr Crowley", albumBlizzard, artistOzzy, genreRock, 300_000L)
        val songVicarious = makeSong("Vicarious", album10k, artistTool, genreMetal, 400_000L)

        val playlistFavorites: Playlist

        val library: MutableLibrary

        init {
            albumBlizzardSongs += listOf(songCrazyTrain, songMrCrowley)
            album10kSongs += songVicarious
            artistOzzyAlbums += albumBlizzard
            artistToolAlbums += album10k
            artistOzzySongs += listOf(songCrazyTrain, songMrCrowley)
            artistToolSongs += songVicarious
            genreRockSongs += listOf(songCrazyTrain, songMrCrowley)
            genreMetalSongs += songVicarious

            playlistFavorites = object : Playlist {
                override val uid = fakeUid("playlist-fav", 'p')
                override val name = Naming.simple().name("Favorites", null)
                override val songs = listOf(songCrazyTrain, songVicarious)
                override val durationMs = 600_000L
                override val covers = CoverCollection.from(emptyList())
            }

            library = TestLibrary(
                songs = setOf(songCrazyTrain, songMrCrowley, songVicarious),
                albums = setOf(albumBlizzard, album10k),
                artists = setOf(artistOzzy, artistTool),
                genres = setOf(genreRock, genreMetal),
                playlists = setOf(playlistFavorites),
            )
        }
    }

    @Test
    fun pruneFullAlbum_removesAlbumAndEmptyParentsWhileKeepingUnaffectedInstancesIdentical() {
        val f = Fixture()
        val deleted = setOf(f.songCrazyTrain.uid, f.songMrCrowley.uid)

        val pruned = PrunedMutableLibrary.prune(f.library, deleted)

        assertEquals(setOf(f.songVicarious), pruned.songs)
        assertNull(pruned.findSong(f.songCrazyTrain.uid))
        assertNotNull(pruned.findSong(f.songVicarious.uid))

        // Deleted album disappears immediately
        assertEquals(setOf(f.album10k), pruned.albums)
        assertNull(pruned.findAlbum(f.albumBlizzard.uid))
        assertSame(f.album10k, pruned.findAlbum(f.album10k.uid))

        // Ozzy had only Blizzard of Ozz, so Ozzy and Rock (which only had those songs) disappear
        assertNull(pruned.findArtist(f.artistOzzy.uid))
        assertSame(f.artistTool, pruned.findArtist(f.artistTool.uid))
        assertNull(pruned.findGenre(f.genreRock.uid))
        // Genre Metal had artistTool untouched -> keeps exact instance
        assertSame(f.genreMetal, pruned.findGenre(f.genreMetal.uid))
    }

    @Test
    fun prunePartialAlbum_retainsAlbumWithRemainingSongsAndUpdatedDuration() {
        val f = Fixture()
        val deleted = setOf(f.songCrazyTrain.uid)

        val pruned = PrunedMutableLibrary.prune(f.library, deleted)

        val prunedAlbum = pruned.findAlbum(f.albumBlizzard.uid)
        assertNotNull(prunedAlbum)
        assertEquals(setOf(f.songMrCrowley), prunedAlbum!!.songs)
        assertEquals(300_000L, prunedAlbum.durationMs)
        assertEquals(listOf(f.songMrCrowley.artists.first().uid), prunedAlbum.artists.map { it.uid })

        val prunedArtist = pruned.findArtist(f.artistOzzy.uid)
        assertNotNull(prunedArtist)
        assertEquals(setOf(f.songMrCrowley), prunedArtist!!.songs)
        assertEquals(300_000L, prunedArtist.durationMs)
        assertEquals(listOf(prunedAlbum), prunedArtist.explicitAlbums.toList())
    }

    @Test
    fun pruneSongs_updatesPlaylistAndFlattensSubsequentPruneCalls() {
        val f = Fixture()

        val first = PrunedMutableLibrary.prune(f.library, setOf(f.songCrazyTrain.uid))
        val playlistAfterFirst = first.findPlaylist(f.playlistFavorites.uid)
        assertNotNull(playlistAfterFirst)
        assertEquals(listOf(f.songVicarious), playlistAfterFirst!!.songs)
        assertEquals(400_000L, playlistAfterFirst.durationMs)

        // Second prune removes the remaining song in Favorites; playlist itself stays present (empty)
        val second = PrunedMutableLibrary.prune(first, setOf(f.songVicarious.uid))
        val playlistAfterSecond = second.findPlaylist(f.playlistFavorites.uid)
        assertNotNull(playlistAfterSecond)
        assertTrue(playlistAfterSecond!!.songs.isEmpty())
        assertEquals(0L, playlistAfterSecond.durationMs)

        // Previously pruned song remains absent after chained prune
        assertNull(second.findSong(f.songCrazyTrain.uid))
        assertNull(second.findSong(f.songVicarious.uid))
        assertNotNull(second.findAlbum(f.albumBlizzard.uid))
        assertNull(second.findAlbum(f.album10k.uid))
    }
}
