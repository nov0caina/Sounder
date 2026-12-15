package org.nov0caina.sounder.detail

import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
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
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class AlbumOfflinePlaybackPolicyTest {

    private fun fakeLocalSong(title: String): Song {
        val uri: Uri = TestUri.parse("file:///music/$title.opus")
        val album = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("a".toByteArray())}")!!
            override val name = Naming.simple().name("A", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = org.oxycblt.musikr.tag.ReleaseType.Album(null)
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
            override val durationMs = 120_000L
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

    private fun fakeOnlineSong(id: String, title: String): OnlineSong =
        OnlineSong(
            onlineTrack = OnlineTrack(id = id, title = title, artist = "Artist", album = "Album", durationMs = 120_000L, artworkUrl = null),
            uri = TestUri.parse("https://www.youtube.com/watch?v=$id"),
        )

    @Test
    fun offlineDisabledAndPlayableFiltering_handlesLocalCachedAndOnlineTracks() {
        val local = fakeLocalSong("Local Track")
        val onlineCached = fakeOnlineSong("vid_cached", "Cached Track")
        val onlineUncached = fakeOnlineSong("vid_remote", "Remote Track")
        val tracks = listOf(local, onlineCached, onlineUncached)

        val isOfflineAvailable: (String) -> Boolean = { it == "vid_cached" }

        assertFalse(AlbumOfflinePlaybackPolicy.isSongDisabledOffline(local, isConnected = false, isOfflineAvailable))
        assertFalse(AlbumOfflinePlaybackPolicy.isSongDisabledOffline(onlineCached, isConnected = false, isOfflineAvailable))
        assertTrue(AlbumOfflinePlaybackPolicy.isSongDisabledOffline(onlineUncached, isConnected = false, isOfflineAvailable))
        assertFalse(AlbumOfflinePlaybackPolicy.isSongDisabledOffline(onlineUncached, isConnected = true, isOfflineAvailable))

        assertEquals(
            listOf(local, onlineCached),
            AlbumOfflinePlaybackPolicy.filterPlayableSongs(tracks, isConnected = false, isOfflineAvailable),
        )
        assertEquals(
            tracks,
            AlbumOfflinePlaybackPolicy.filterPlayableSongs(tracks, isConnected = true, isOfflineAvailable),
        )
    }
}
