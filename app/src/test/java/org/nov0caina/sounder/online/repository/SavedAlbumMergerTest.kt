package org.nov0caina.sounder.online.repository

import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.SavedAlbumEntity
import org.nov0caina.sounder.online.db.SavedAlbumTrackEntity
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.SavedLibraryAlbum
import org.nov0caina.sounder.online.model.downloadCoverage
import org.nov0caina.sounder.online.model.isSavedFavorite
import org.nov0caina.sounder.online.model.onlineAlbumId
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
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

class SavedAlbumMergerTest {

    private fun fakeArtist(name: String): Artist = object : Artist {
        override val uid = Music.UID.fromString("uar${UUID.nameUUIDFromBytes(name.toByteArray())}")!!
        override val name = Naming.simple().name(name, null)
        override val songs: Collection<Song> = emptyList()
        override val explicitAlbums: Collection<Album> = emptyList()
        override val implicitAlbums: Collection<Album> = emptyList()
        override val durationMs: Long? = null
        override val covers = CoverCollection.from(emptyList())
        override val genres: List<Genre> = emptyList()
    }

    private fun fakeLocalAlbum(
        title: String,
        artistName: String,
        trackTitles: List<String>,
        seedSuffix: String = artistName,
    ): Album {
        val artist = fakeArtist(artistName)
        lateinit var albumRef: Album
        val songs = trackTitles.mapIndexed { idx, t ->
            object : Song {
                override val uid = Music.UID.fromString("uas${UUID.nameUUIDFromBytes("$title-$t".toByteArray())}")!!
                override val name = Naming.simple().name(t, null)
                override val track = idx + 1
                override val disc: Disc? = null
                override val date: Date? = Date.from("2022")
                override val uri: Uri = TestUri.parse("file:///music/$t.opus")
                override val path = Path(Volume.ThirdParty(uri), Components.parseUnix("music/$t.opus"))
                override val format = Format.Opus
                override val size = 1024L
                override val durationMs = 200_000L
                override val bitrateKbps = 160
                override val sampleRateHz = 48000
                override val replayGainAdjustment = ReplayGainAdjustment(null, null)
                override val modifiedMs = 100L
                override val addedMs = 100L
                override val cover: Cover? = null
                override val album: Album get() = albumRef
                override val artists = listOf(artist)
                override val genres: List<Genre> = emptyList()
            }
        }
        albumRef = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("local_${title}_$seedSuffix".toByteArray())}")!!
            override val name = Naming.simple().name(title, null)
            override val songs: Collection<Song> = songs
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = songs.sumOf { it.durationMs }
            override val addedMs = 100L
            override val artists = listOf(artist)
        }
        return albumRef
    }

    private fun savedAlbum(
        id: String = "MPREb_zeit",
        title: String = "Zeit",
        artist: String = "Rammstein",
        tracks: List<String> = listOf("Armee der Tristen", "Zeit", "Schwarz"),
    ): SavedAlbumWithTracks {
        val entity = SavedAlbumEntity(
            albumId = id,
            title = title,
            artist = artist,
            artistId = "UC_RAMMSTEIN",
            year = "2022",
            coverUrl = "https://img/zeit.jpg",
            trackCount = tracks.size,
            totalDurationMs = tracks.size * 210_000L,
            addedAt = 5000L,
        )
        val trackEntities = tracks.mapIndexed { index, trackTitle ->
            SavedAlbumTrackEntity(
                albumId = id,
                trackId = "vid_${index + 1}",
                trackIndex = index + 1,
                discNumber = null,
                title = trackTitle,
                artist = artist,
                durationMs = 210_000L,
                artworkUrl = "https://img/zeit.jpg",
            )
        }
        return SavedAlbumWithTracks(entity, trackEntities)
    }

    @Test
    fun standaloneSavedAlbum_projectsOnlineOnlyWithOrderedTracksAndParentAlbum() {
        val merged = SavedAlbumMerger.merge(
            localAlbums = emptyList(),
            savedAlbums = listOf(savedAlbum()),
            uriParser = TestUri::parse,
        )

        assertEquals(1, merged.size)
        val album = merged.single() as SavedLibraryAlbum
        assertEquals(AlbumDownloadCoverage.ONLINE_ONLY, album.downloadCoverage)
        assertTrue(album.isSavedFavorite)
        assertEquals("MPREb_zeit", album.onlineAlbumId)
        assertEquals(3, album.songs.size)
        assertEquals(listOf(1, 2, 3), album.songs.map { it.track })
        assertTrue(album.songs.all { it is OnlineSong })
        assertTrue(album.songs.all { it.album === album })
    }

    @Test
    fun partialDownloadMerge_deduplicatesAndPrefersLocalSongs() {
        val local = fakeLocalAlbum("Zeit", "Rammstein", listOf("Zeit"))
        val merged = SavedAlbumMerger.merge(
            localAlbums = listOf(local),
            savedAlbums = listOf(savedAlbum()),
            uriParser = TestUri::parse,
        )

        assertEquals(1, merged.size)
        val album = merged.single()
        assertEquals(local.uid, album.uid)
        assertTrue(album.isSavedFavorite)
        assertEquals(AlbumDownloadCoverage.PARTIAL, album.downloadCoverage)
        assertEquals(3, album.songs.size)

        val songs = album.songs.toList()
        assertTrue(songs[0] is OnlineSong)
        assertFalse(songs[1] is OnlineSong)
        assertTrue(songs[2] is OnlineSong)
    }

    @Test
    fun fullDownloadMerge_transitionsToDownloadedAndRevertsToOnlineOnlyWhenLocalDeleted() {
        val fullLocal = fakeLocalAlbum(
            "Zeit",
            "Rammstein",
            listOf("Armee der Tristen", "Zeit", "Schwarz"),
        )
        val saved = savedAlbum()

        val downloadedMerged = SavedAlbumMerger.merge(
            localAlbums = listOf(fullLocal),
            savedAlbums = listOf(saved),
            uriParser = TestUri::parse,
        )
        assertEquals(1, downloadedMerged.size)
        assertEquals(AlbumDownloadCoverage.DOWNLOADED, downloadedMerged.single().downloadCoverage)
        assertTrue(downloadedMerged.single().isSavedFavorite)

        // Simulate deleting downloaded audio files while keeping saved album record
        val afterDelete = SavedAlbumMerger.merge(
            localAlbums = emptyList(),
            savedAlbums = listOf(saved),
            uriParser = TestUri::parse,
        )
        assertEquals(1, afterDelete.size)
        assertEquals(AlbumDownloadCoverage.ONLINE_ONLY, afterDelete.single().downloadCoverage)
        assertTrue(afterDelete.single().isSavedFavorite)
    }

    @Test
    fun pureLocalAlbum_remainsDownloadedAndNotSavedFavorite() {
        val local = fakeLocalAlbum("Mutter", "Rammstein", listOf("Sonne"))
        val merged = SavedAlbumMerger.merge(
            localAlbums = listOf(local),
            savedAlbums = listOf(savedAlbum()),
            uriParser = TestUri::parse,
        )

        assertEquals(2, merged.size)
        val mutter = merged.first { (it.name as? Name.Known)?.raw == "Mutter" }
        assertEquals(AlbumDownloadCoverage.DOWNLOADED, mutter.downloadCoverage)
        assertFalse(mutter.isSavedFavorite)
        assertEquals(null, mutter.onlineAlbumId)
    }

    @Test
    fun merge_disambiguatesSameTitleAlbumsByArtistAndPreservesUsedLocalDeduplication() {
        val otherArtist = fakeLocalAlbum("Zeit", "Other Artist", listOf("Intro"))
        val matchingArtist = fakeLocalAlbum("Zeit", "Rammstein", listOf("Zeit"))
        val saved1 = savedAlbum(id = "MPREb_zeit_1", title = "Zeit", artist = "Rammstein")
        val saved2 = savedAlbum(id = "MPREb_zeit_2", title = "Zeit", artist = "Rammstein")

        val merged = SavedAlbumMerger.merge(
            localAlbums = listOf(otherArtist, matchingArtist),
            savedAlbums = listOf(saved1, saved2),
            uriParser = TestUri::parse,
        )

        // saved1 matches Rammstein's local album; saved2 does not reuse the already-matched local album
        // and becomes standalone; otherArtist remains untouched as pure local.
        assertEquals(3, merged.size)
        val matchingMerged = merged.first { it.uid == matchingArtist.uid } as SavedLibraryAlbum
        assertEquals(AlbumDownloadCoverage.PARTIAL, matchingMerged.downloadCoverage)
        val untouched = merged.first { it.uid == otherArtist.uid }
        assertFalse(untouched.isSavedFavorite)
    }
}
