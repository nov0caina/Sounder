package org.nov0caina.sounder.list.menu

import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.db.SavedAlbumEntity
import org.nov0caina.sounder.online.db.SavedAlbumTrackEntity
import org.nov0caina.sounder.online.db.SavedAlbumWithTracks
import org.nov0caina.sounder.online.model.AlbumDownloadCoverage
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.SavedLibraryAlbum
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
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class AlbumMenuVisibilityTest {

    private fun fakeLocalSong(title: String): Song {
        val uri: Uri = TestUri.parse("file:///music/$title.opus")
        val album = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("a".toByteArray())}")!!
            override val name = Naming.simple().name("A", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = emptyList()
        }
        return object : Song {
            override val uid = Music.UID.fromString("uas${UUID.nameUUIDFromBytes(title.toByteArray())}")!!
            override val name = Naming.simple().name(title, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(Volume.ThirdParty(uri), Components.parseUnix("music/$title.opus"))
            override val format = Format.Opus
            override val size = 100L
            override val durationMs = 100_000L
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

    private fun fakeLocalAlbum(name: String, songs: List<Song>): Album = object : Album {
        override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes(name.toByteArray())}")!!
        override val name = Naming.simple().name(name, null)
        override val songs = songs
        override val dates: Date.Range? = null
        override val releaseType = ReleaseType.Album(null)
        override val covers = CoverCollection.from(emptyList())
        override val durationMs = songs.sumOf { it.durationMs }
        override val addedMs = 0L
        override val artists: List<Artist> = emptyList()
    }

    private fun fakeOnlineSong(id: String, title: String): OnlineSong =
        OnlineSong(
            onlineTrack = OnlineTrack(id, title, "Artist", "Album", 100_000L, null),
            uri = TestUri.parse("https://www.youtube.com/watch?v=$id"),
        )

    @Test
    fun pureLocalAlbum_showsDeleteAndOnlineAlbum_hidesDownloadAndRemove() {
        val local = fakeLocalAlbum("Local", listOf(fakeLocalSong("T1")))
        val state = AlbumMenuVisibility.resolve(local) { false }

        assertFalse(state.showDownloadAlbum)
        assertFalse(state.showRemoveFromLibrary)
        assertTrue(state.showDeleteDownloadAlbum)
        assertTrue(state.showOnlineAlbum)
    }

    @Test
    fun savedOnlineOnlyAlbum_showsDownloadRemoveAndOnlineAlbum_hidesDelete() {
        val entity = SavedAlbumEntity("MPREb_1", "Saved", "Artist", "UC1", "2024", null, 1, 100_000L, 10L)
        val track = SavedAlbumTrackEntity("MPREb_1", "vid1", 1, null, "T1", "Artist", 100_000L, null)
        val saved = SavedLibraryAlbum.standalone(SavedAlbumWithTracks(entity, listOf(track)), TestUri::parse)

        val state = AlbumMenuVisibility.resolve(saved) { false }

        assertTrue(state.showDownloadAlbum)
        assertTrue(state.showRemoveFromLibrary)
        assertFalse(state.showDeleteDownloadAlbum)
        assertTrue(state.showOnlineAlbum)
    }

    @Test
    fun savedPartialAlbum_showsAllFourActions() {
        val local = fakeLocalAlbum("Partial", listOf(fakeLocalSong("T1")))
        val entity = SavedAlbumEntity("MPREb_2", "Partial", "Artist", "UC1", "2024", null, 2, 200_000L, 10L)
        val saved = SavedLibraryAlbum.merged(
            localAlbum = local,
            saved = SavedAlbumWithTracks(entity, emptyList()),
            coverage = AlbumDownloadCoverage.PARTIAL,
            mergedSongsBuilder = { listOf(fakeLocalSong("T1"), fakeOnlineSong("vid2", "T2")) },
        )

        val state = AlbumMenuVisibility.resolve(saved) { false }

        assertTrue(state.showDownloadAlbum)
        assertTrue(state.showRemoveFromLibrary)
        assertTrue(state.showDeleteDownloadAlbum)
        assertTrue(state.showOnlineAlbum)
    }

    @Test
    fun savedFullDownloadedAlbum_showsRemoveDeleteAndOnlineAlbum_hidesDownload() {
        val local = fakeLocalAlbum("Full", listOf(fakeLocalSong("T1")))
        val entity = SavedAlbumEntity("MPREb_3", "Full", "Artist", "UC1", "2024", null, 1, 100_000L, 10L)
        val saved = SavedLibraryAlbum.merged(
            localAlbum = local,
            saved = SavedAlbumWithTracks(entity, emptyList()),
            coverage = AlbumDownloadCoverage.DOWNLOADED,
            mergedSongsBuilder = { listOf(fakeLocalSong("T1")) },
        )

        val state = AlbumMenuVisibility.resolve(saved) { false }

        assertFalse(state.showDownloadAlbum)
        assertTrue(state.showRemoveFromLibrary)
        assertTrue(state.showDeleteDownloadAlbum)
        assertTrue(state.showOnlineAlbum)
    }
}
