package org.nov0caina.sounder.list.sort

import android.content.Context
import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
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
import org.oxycblt.musikr.tag.Placeholder
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class SortTest {
    private val fakeVolume = object : Volume.Internal {
        override val mediaStoreName = "external_primary"
        override val components = Components.root()
        override fun resolveName(context: Context) = "Internal"
    }

    private fun Name.rawOrNull(): String? = (this as? Name.Known)?.raw

    private fun uid(seed: String, micro: Char) =
        Music.UID.fromString("us$micro${UUID.nameUUIDFromBytes(seed.toByteArray())}")!!

    private fun artist(name: String?, songsCount: Int = 1, durationMs: Long? = 100L): Artist {
        val dummySongs = List(songsCount) { idx -> songStub("art-$name-$idx") }
        return object : Artist {
            override val uid = uid("artist-$name", 'r')
            override val name: Name =
                if (name != null) Naming.simple().name(name, null) else Name.Unknown(Placeholder.ARTIST)
            override val explicitAlbums: Collection<Album> = emptyList()
            override val implicitAlbums: Collection<Album> = emptyList()
            override val songs: Collection<Song> = dummySongs
            override val durationMs: Long? = durationMs
            override val covers = CoverCollection.from(emptyList())
            override val genres: List<Genre> = emptyList()
        }
    }

    private fun album(
        name: String,
        year: Int?,
        artists: List<Artist> = emptyList(),
        durationMs: Long = 100L,
        addedMs: Long = 100L,
        songsCount: Int = 1,
    ): Album {
        val dateRange = year?.let { Date.Range(Date.from(it.toString())!!, Date.from(it.toString())!!) }
        val dummySongs = List(songsCount) { idx -> songStub("alb-$name-$idx") }
        return object : Album {
            override val uid = uid("album-$name", 'a')
            override val name = Naming.simple().name(name, null)
            override val songs: Collection<Song> = dummySongs
            override val dates: Date.Range? = dateRange
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = durationMs
            override val addedMs = addedMs
            override val artists = artists
        }
    }

    private fun songStub(seed: String): Song {
        val uri: Uri = TestUri.parse("file:///music/$seed.opus")
        val a = object : Album {
            override val uid = uid("stub-alb-$seed", 'a')
            override val name = Naming.simple().name("Stub", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = emptyList()
        }
        return object : Song {
            override val uid = uid("stub-$seed", 's')
            override val name = Naming.simple().name(seed, null)
            override val track: Int? = null
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(fakeVolume, Components.parseUnix("Music/$seed.opus"))
            override val format = Format.Opus
            override val size = 10L
            override val durationMs = 10L
            override val bitrateKbps = 128
            override val sampleRateHz = 44100
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 0L
            override val addedMs = 0L
            override val cover: Cover? = null
            override val album = a
            override val artists: List<Artist> = emptyList()
            override val genres: List<Genre> = emptyList()
        }
    }

    private fun song(
        title: String,
        album: Album,
        artists: List<Artist> = album.artists,
        disc: Int? = null,
        track: Int? = null,
        durationMs: Long = 100L,
        addedMs: Long = 100L,
    ): Song {
        val uri: Uri = TestUri.parse("file:///music/$title.opus")
        return object : Song {
            override val uid = uid("song-$title-${album.uid}-$disc-$track", 's')
            override val name = Naming.simple().name(title, null)
            override val track = track
            override val disc = disc?.let { Disc(it, null) }
            override val date: Date? = album.dates?.min
            override val uri = uri
            override val path = Path(fakeVolume, Components.parseUnix("Music/$title.opus"))
            override val format = Format.Opus
            override val size = 10L
            override val durationMs = durationMs
            override val bitrateKbps = 128
            override val sampleRateHz = 44100
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 0L
            override val addedMs = addedMs
            override val cover: Cover? = null
            override val album = album
            override val artists = artists
            override val genres: List<Genre> = emptyList()
        }
    }

    private fun genre(name: String, songsCount: Int, durationMs: Long): Genre = object : Genre {
        override val uid = uid("genre-$name", 'g')
        override val name = Naming.simple().name(name, null)
        override val songs = List(songsCount) { idx -> songStub("g-$name-$idx") }
        override val artists: Collection<Artist> = emptyList()
        override val durationMs = durationMs
        override val covers = CoverCollection.from(emptyList())
    }

    private fun playlist(name: String, songsCount: Int, durationMs: Long): Playlist = object : Playlist {
        override val uid = uid("pl-$name", 'p')
        override val name = Naming.simple().name(name, null)
        override val songs = List(songsCount) { idx -> songStub("p-$name-$idx") }
        override val durationMs = durationMs
        override val covers = CoverCollection.from(emptyList())
    }

    @Test
    fun byTrack_keepsDiscAscendingAndFlipsTrackOnly() {
        val alb = album("A", 2020)
        val input = listOf(
            song("D2T2", alb, disc = 2, track = 2),
            song("NullDiscT2", alb, disc = null, track = 2),
            song("D1T10", alb, disc = 1, track = 10),
            song("D1T2B", alb, disc = 1, track = 2),
            song("D1T2A", alb, disc = 1, track = 2),
            song("D1NullTrack", alb, disc = 1, track = null),
        )

        val asc = Sort(Sort.Mode.ByTrack, Sort.Direction.ASCENDING).songs(input).map { it.name.raw }
        assertEquals(listOf("NullDiscT2", "D1NullTrack", "D1T2A", "D1T2B", "D1T10", "D2T2"), asc)

        val desc = Sort(Sort.Mode.ByTrack, Sort.Direction.DESCENDING).songs(input).map { it.name.raw }
        assertEquals(listOf("NullDiscT2", "D1T10", "D1T2A", "D1T2B", "D1NullTrack", "D2T2"), desc)
    }

    @Test
    fun byDisc_ordersNullableDiscThenTrackAndNameAscending() {
        val alb = album("A", 2020)
        val input = listOf(
            song("NullDisc", alb, disc = null, track = 1),
            song("D2T1", alb, disc = 2, track = 1),
            song("D1T2", alb, disc = 1, track = 2),
            song("D1T1", alb, disc = 1, track = 1),
        )

        val asc = Sort(Sort.Mode.ByDisc, Sort.Direction.ASCENDING).songs(input).map { it.name.raw }
        assertEquals(listOf("NullDisc", "D1T1", "D1T2", "D2T1"), asc)

        val desc = Sort(Sort.Mode.ByDisc, Sort.Direction.DESCENDING).songs(input).map { it.name.raw }
        assertEquals(listOf("D2T1", "D1T1", "D1T2", "NullDisc"), desc)
    }

    @Test
    fun byAlbum_ordersAlbumByDirectionThenDiscTrackNameAscending() {
        val a = album("Alpha", 2020)
        val z = album("Zulu", 2020)
        val input = listOf(
            song("Z1", z, disc = 1, track = 1),
            song("A2", a, disc = 1, track = 2),
            song("A1", a, disc = 1, track = 1),
        )

        assertEquals(
            listOf("A1", "A2", "Z1"),
            Sort(Sort.Mode.ByAlbum, Sort.Direction.ASCENDING).songs(input).map { it.name.raw },
        )
        assertEquals(
            listOf("Z1", "A1", "A2"),
            Sort(Sort.Mode.ByAlbum, Sort.Direction.DESCENDING).songs(input).map { it.name.raw },
        )
    }

    @Test
    fun byDate_preservesAlbumDateNullabilityAndSongDescendingAlbumNameTieBreak() {
        val noYear = album("Beta", year = null)
        val y2020Alpha = album("Alpha", year = 2020)
        val y2020Zulu = album("Zulu", year = 2020)

        val ascAlbums = Sort(Sort.Mode.ByDate, Sort.Direction.ASCENDING)
            .albums(listOf(y2020Zulu, y2020Alpha, noYear))
            .map { it.name.rawOrNull() }
        assertEquals(listOf("Beta", "Alpha", "Zulu"), ascAlbums)

        val descAlbums = Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING)
            .albums(listOf(noYear, y2020Zulu, y2020Alpha))
            .map { it.name.rawOrNull() }
        assertEquals(listOf("Alpha", "Zulu", "Beta"), descAlbums)

        // ByDate.sortSongs uses album.name DESCENDING as secondary tie-breaker
        val songs = listOf(
            song("S_Alpha", y2020Alpha, track = 1),
            song("S_Zulu", y2020Zulu, track = 1),
            song("S_Null", noYear, track = 1),
        )
        assertEquals(
            listOf("S_Null", "S_Zulu", "S_Alpha"),
            Sort(Sort.Mode.ByDate, Sort.Direction.ASCENDING).songs(songs).map { it.name.raw },
        )
        assertEquals(
            listOf("S_Zulu", "S_Alpha", "S_Null"),
            Sort(Sort.Mode.ByDate, Sort.Direction.DESCENDING).songs(songs).map { it.name.raw },
        )
    }

    @Test
    fun byArtist_ordersArtistWithDatesDescendingAndNameAscendingTieBreak() {
        val artA = artist("Alice")
        val artB = artist("Bob")
        val noArtistAlb = album("NoArtistAlb", 2022, emptyList())
        val artA2019 = album("Early", 2019, listOf(artA))
        val artA2023 = album("Recent", 2023, listOf(artA))
        val artB2021 = album("Mid", 2021, listOf(artB))

        val ascAlbums = Sort(Sort.Mode.ByArtist, Sort.Direction.ASCENDING)
            .albums(listOf(artA2019, artB2021, noArtistAlb, artA2023))
            .map { it.name.rawOrNull() }
        assertEquals(listOf("NoArtistAlb", "Recent", "Early", "Mid"), ascAlbums)

        val descAlbums = Sort(Sort.Mode.ByArtist, Sort.Direction.DESCENDING)
            .albums(listOf(artA2019, artB2021, noArtistAlb, artA2023))
            .map { it.name.rawOrNull() }
        assertEquals(listOf("Mid", "Recent", "Early", "NoArtistAlb"), descAlbums)
    }

    @Test
    fun byDuration_count_dateAdded_and_name_matchAllEntityTypes() {
        val aNull = artist("A_Null", songsCount = 5, durationMs = null)
        val aShort = artist("B_Short", songsCount = 1, durationMs = 50L)
        val aLong = artist("C_Long", songsCount = 3, durationMs = 500L)

        assertEquals(
            listOf("A_Null", "B_Short", "C_Long"),
            Sort(Sort.Mode.ByDuration, Sort.Direction.ASCENDING).artists(listOf(aLong, aShort, aNull)).map { it.name.rawOrNull() },
        )
        assertEquals(
            listOf("C_Long", "B_Short", "A_Null"),
            Sort(Sort.Mode.ByDuration, Sort.Direction.DESCENDING).artists(listOf(aNull, aShort, aLong)).map { it.name.rawOrNull() },
        )
        assertEquals(
            listOf("C_Long", "B_Short", "A_Null"),
            Sort(Sort.Mode.ByName, Sort.Direction.DESCENDING).artists(listOf(aShort, aNull, aLong)).map { it.name.rawOrNull() },
        )
        assertEquals(
            listOf("A_Null", "C_Long", "B_Short"),
            Sort(Sort.Mode.ByCount, Sort.Direction.DESCENDING).artists(listOf(aShort, aLong, aNull)).map { it.name.rawOrNull() },
        )

        val g1 = genre("Pop", 10, 200L)
        val g2 = genre("Ambient", 2, 200L)
        assertEquals(
            listOf("Ambient", "Pop"),
            Sort(Sort.Mode.ByDuration, Sort.Direction.ASCENDING).genres(listOf(g1, g2)).map { it.name.rawOrNull() },
        )
        assertEquals(
            listOf("Pop", "Ambient"),
            Sort(Sort.Mode.ByCount, Sort.Direction.DESCENDING).genres(listOf(g2, g1)).map { it.name.rawOrNull() },
        )

        val p1 = playlist("Mix B", 3, 100L)
        val p2 = playlist("Mix A", 3, 200L)
        assertEquals(
            listOf("Mix A", "Mix B"),
            Sort(Sort.Mode.ByCount, Sort.Direction.ASCENDING).playlists(listOf(p1, p2)).map { it.name.rawOrNull() },
        )
        assertEquals(
            listOf("Mix A", "Mix B"),
            Sort(Sort.Mode.ByDuration, Sort.Direction.DESCENDING).playlists(listOf(p1, p2)).map { it.name.rawOrNull() },
        )

        val albOld = album("Old", 2020, addedMs = 100L)
        val albNew = album("New", 2021, addedMs = 900L)
        assertEquals(
            listOf("New", "Old"),
            Sort(Sort.Mode.ByDateAdded, Sort.Direction.DESCENDING).albums(listOf(albOld, albNew)).map { it.name.rawOrNull() },
        )
        val sOld = song("SOld", albOld, addedMs = 10L)
        val sNew = song("SNew", albNew, addedMs = 20L)
        assertEquals(
            listOf("SOld", "SNew"),
            Sort(Sort.Mode.ByDateAdded, Sort.Direction.ASCENDING).songs(listOf(sNew, sOld)).map { it.name.raw },
        )
    }
}
