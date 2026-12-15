package org.nov0caina.sounder.home

import android.net.TestUri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.nov0caina.sounder.online.db.SavedAlbumEntity
import org.nov0caina.sounder.online.db.SavedAlbumTrackEntity
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.SavedLibraryAlbum
import org.nov0caina.sounder.online.model.downloadCoverage
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.interpret.Naming

class AlbumFilterTest {

    private fun localAlbum(name: String): Album = object : Album {
        override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes(name.toByteArray())}")!!
        override val name = Naming.simple().name(name, null)
        override val songs: Collection<Song> = emptyList()
        override val dates: Date.Range? = null
        override val releaseType = ReleaseType.Album(null)
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = 0L
        override val addedMs = 0L
        override val artists: List<Artist> = emptyList()
    }

    private fun savedOnlineOnly(id: String, title: String): SavedLibraryAlbum {
        val entity = SavedAlbumEntity(id, title, "Artist", null, "2024", null, 1, 1000L, 10L)
        val track = SavedAlbumTrackEntity(id, "vid_$id", 1, null, "Track", "Artist", 1000L, null)
        return SavedLibraryAlbum.standalone(SavedAlbumWithTracks(entity, listOf(track)), TestUri::parse)
    }

    private fun savedMerged(id: String, title: String, coverage: AlbumDownloadCoverage): SavedLibraryAlbum {
        val local = localAlbum(title)
        val entity = SavedAlbumEntity(id, title, "Artist", null, "2024", null, 1, 1000L, 10L)
        return SavedLibraryAlbum.merged(
            localAlbum = local,
            saved = SavedAlbumWithTracks(entity, emptyList()),
            coverage = coverage,
            mergedSongsBuilder = { emptyList() },
        )
    }

    @Test
    fun filterAlbums_appliesAllFavoritesAndDownloadedCorrectly() {
        val localOnly = localAlbum("Local Only")
        val onlineOnly = savedOnlineOnly("MPREb_1", "Saved Online")
        val partial = savedMerged("MPREb_2", "Saved Partial", AlbumDownloadCoverage.PARTIAL)
        val savedDownloaded = savedMerged("MPREb_3", "Saved Full", AlbumDownloadCoverage.DOWNLOADED)

        val all = listOf(localOnly, onlineOnly, partial, savedDownloaded)

        assertEquals(all, filterAlbums(all, AlbumFilter.ALL))
        assertEquals(
            listOf(onlineOnly, partial, savedDownloaded),
            filterAlbums(all, AlbumFilter.FAVORITES),
        )
        assertEquals(
            listOf(localOnly, partial, savedDownloaded),
            filterAlbums(all, AlbumFilter.DOWNLOADED),
        )
        assertEquals(AlbumDownloadCoverage.ONLINE_ONLY, onlineOnly.downloadCoverage)
    }
}
