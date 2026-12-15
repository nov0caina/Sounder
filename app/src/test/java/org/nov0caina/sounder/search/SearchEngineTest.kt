package org.nov0caina.sounder.search

import android.net.TestUri
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.nov0caina.sounder.music.MusicType
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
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

class SearchEngineTest {

    private fun createEngine(): SearchEngineImpl =
        SearchEngineImpl(
            resolveName = { name -> (name as? Name.Known)?.raw ?: "Unknown" },
            resolvePlaylistName = { playlist -> (playlist.name as? Name.Known)?.raw ?: "Unknown" },
            resolveNames = { list -> list.joinToString(", ") { (it.name as? Name.Known)?.raw ?: "Unknown" } },
        )

    private class FakeLibrary(
        override val songs: Set<Song>,
        override val albums: Set<Album>,
        override val artists: Set<Artist> = emptySet(),
        override val genres: Set<Genre> = emptySet(),
        override val playlists: Set<Playlist> = emptySet(),
    ) : Library {
        override fun empty() = songs.isEmpty()
        override fun findSong(uid: Music.UID) = songs.find { it.uid == uid }
        override fun findSongByPath(path: Path) = songs.find { it.path == path }
        override fun findAlbum(uid: Music.UID) = albums.find { it.uid == uid }
        override fun findArtist(uid: Music.UID) = artists.find { it.uid == uid }
        override fun findGenre(uid: Music.UID) = genres.find { it.uid == uid }
        override fun findPlaylist(uid: Music.UID) = playlists.find { it.uid == uid }
        override fun findPlaylistByName(name: String) = playlists.find { it.name.raw == name }
    }

    private fun fakeSongAndAlbum(seed: String, songTitle: String, artistName: String, albumTitle: String): Pair<Song, Album> {
        val uri = TestUri.parse("file:///Music/$seed.mp3")
        val artist = object : Artist {
            override val uid = Music.UID.fromString("uar${UUID.nameUUIDFromBytes(artistName.toByteArray())}")!!
            override val name = Naming.simple().name(artistName, null)
            override val songs: Collection<Song> = emptyList()
            override val explicitAlbums: Collection<Album> = emptyList()
            override val implicitAlbums: Collection<Album> = emptyList()
            override val durationMs: Long? = null
            override val covers = CoverCollection.from(emptyList())
            override val genres: List<Genre> = emptyList()
        }
        val album = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes(albumTitle.toByteArray())}")!!
            override val name = Naming.simple().name(albumTitle, null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = listOf(artist)
        }
        val song = object : Song {
            override val uid = Music.UID.fromString("uas${UUID.nameUUIDFromBytes(seed.toByteArray())}")!!
            override val name = Naming.simple().name(songTitle, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(Volume.ThirdParty(uri), Components.parseUnix("Music/$seed.mp3"))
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
            override val artists: List<Artist> = listOf(artist)
            override val genres: List<Genre> = emptyList()
        }
        return song to album
    }

    @Test
    fun `corpus is cached per library and savedAlbums identity and invalidates on snapshot change`() = runBlocking {
        val engine = createEngine()
        val (s1, a1) = fakeSongAndAlbum("s1", "Bohemian Rhapsody", "Queen", "A Night at the Opera")
        val lib1 = FakeLibrary(setOf(s1), setOf(a1), artists = s1.artists.toSet())
        val saved1 = listOf(a1)

        val r1 = engine.search(lib1, saved1, emptySet(), "bohemian")
        val r2 = engine.search(lib1, saved1, setOf(MusicType.SONGS), "queen")
        assertEquals(1, engine.corpusBuildCount)
        assertEquals(listOf(s1), r1.songs)
        assertEquals(listOf(s1), r2.songs)
        assertNull(r2.albums)

        // Changing savedAlbums reference triggers a rebuild
        val saved2 = listOf(a1)
        engine.search(lib1, saved2, emptySet(), "opera")
        assertEquals(2, engine.corpusBuildCount)

        // Changing library reference triggers a rebuild
        val lib2 = FakeLibrary(setOf(s1), setOf(a1), artists = s1.artists.toSet())
        engine.search(lib2, saved2, emptySet(), "bohemian")
        assertEquals(3, engine.corpusBuildCount)
    }

    @Test
    fun `computePreparedScore skips fallback when primaryScore is 95 or higher and skips affinity when baseScore is zero`() {
        val fallbackCalls = AtomicInteger(0)
        val affinityCalls = AtomicInteger(0)

        // Primary match >= 95 ("bohemian" inside "Bohemian Rhapsody") -> skips fallback, evaluates affinity
        val highScore = SearchEngineImpl.computePreparedScore(
            resolvedName = "Bohemian Rhapsody",
            sortName = null,
            normalizedNoPunctName = "Bohemian Rhapsody",
            preparedName = FuzzySearchMatcher.prepareCandidate("Bohemian Rhapsody"),
            preparedSortName = null,
            query = "bohemian",
            preparedQuery = FuzzySearchMatcher.prepareQuery("bohemian"),
            fallbackScore = { fallbackCalls.incrementAndGet(); 50 },
            affinityBonus = { affinityCalls.incrementAndGet(); 2 },
        )
        assertTrue(highScore >= 98.4)
        assertEquals(0, fallbackCalls.get())
        assertEquals(1, affinityCalls.get())

        // Zero match across primary + fallback -> skips affinity lookup completely
        val missScore = SearchEngineImpl.computePreparedScore(
            resolvedName = "Bohemian Rhapsody",
            sortName = null,
            normalizedNoPunctName = "Bohemian Rhapsody",
            preparedName = FuzzySearchMatcher.prepareCandidate("Bohemian Rhapsody"),
            preparedSortName = null,
            query = "zzzzzz",
            preparedQuery = FuzzySearchMatcher.prepareQuery("zzzzzz"),
            fallbackScore = { fallbackCalls.incrementAndGet(); 0 },
            affinityBonus = { affinityCalls.incrementAndGet(); 4 },
        )
        assertEquals(0.0, missScore, 0.0001)
        assertEquals(1, fallbackCalls.get())
        assertEquals(1, affinityCalls.get())
    }

    @Test
    fun `search honors cooperative coroutine cancellation and preserves 2-arg API`() = runBlocking {
        val engine = createEngine()
        val (s1, a1) = fakeSongAndAlbum("s1", "Yellow", "Coldplay", "Parachutes")
        val lib = FakeLibrary(setOf(s1), setOf(a1))

        val legacyResults = engine.search(SearchEngine.Items(songs = listOf(s1), albums = listOf(a1)), "yellow")
        assertNotNull(legacyResults.songs)
        assertEquals(listOf(s1), legacyResults.songs)

        val cancelledJob = Job().apply { cancel() }
        try {
            withContext(cancelledJob) {
                engine.search(lib, emptyList(), emptySet(), "yellow")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
    }
}
