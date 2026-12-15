package org.nov0caina.sounder.online.download

import android.net.TestUri
import android.net.Uri
import java.util.UUID
import org.junit.Assert.assertEquals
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
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class PlaylistDownloadResolverTest {

    private fun fakeLocalSong(title: String, pathStr: String = "Music/MyMP3s/$title.mp3"): Song {
        val uri: Uri = TestUri.parse("file:///$pathStr")
        val album = object : Album {
            override val uid = Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("alb".toByteArray())}")!!
            override val name = Naming.simple().name("Local Album", null)
            override val songs: Collection<Song> = emptyList()
            override val dates: Date.Range? = null
            override val releaseType = ReleaseType.Album(null)
            override val covers = CoverCollection.from(emptyList())
            override val durationMs = 0L
            override val addedMs = 0L
            override val artists: List<Artist> = emptyList()
        }
        return object : Song {
            override val uid = Music.UID.fromString("uas${UUID.nameUUIDFromBytes(pathStr.toByteArray())}")!!
            override val name = Naming.simple().name(title, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(Volume.ThirdParty(uri), Components.parseUnix(pathStr))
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

    private fun fakeOnlineSong(id: String, title: String = "Online $id"): OnlineSong =
        OnlineSong(
            onlineTrack = OnlineTrack(id, title, "Artist $id", "Album", 200_000L, null),
            uri = TestUri.parse("https://music.youtube.com/watch?v=$id"),
        )

    @Test
    fun `empty and local-only playlists resolve to HIDDEN`() {
        val emptySummary = PlaylistDownloadResolver.resolve(
            songs = emptyList(),
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { null },
            uriBuilder = TestUri::parse,
        )
        assertEquals(PlaylistDownloadStatus.HIDDEN, emptySummary.status)

        val localOnly = PlaylistDownloadResolver.resolve(
            songs = listOf(fakeLocalSong("Personal MP3")),
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { null },
            uriBuilder = TestUri::parse,
        )
        assertEquals(PlaylistDownloadStatus.HIDDEN, localOnly.status)
        assertEquals(0, localOnly.totalOnlineCount)
    }

    @Test
    fun `mixed playlist excludes user local songs and counts only online tracks`() {
        val userLocal = fakeLocalSong("User File", "Music/MyMP3s/User File.mp3")
        val online1 = fakeOnlineSong("vid_1")
        val online2 = fakeOnlineSong("vid_2")

        val summary = PlaylistDownloadResolver.resolve(
            songs = listOf(userLocal, online1, online2),
            isDownloaded = { it.id == "vid_1" },
            isEnqueuedOrDownloading = { false },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { null },
            uriBuilder = TestUri::parse,
        )

        assertEquals(PlaylistDownloadStatus.AVAILABLE, summary.status)
        assertEquals(2, summary.totalOnlineCount)
        assertEquals(1, summary.downloadedCount)
        assertEquals(listOf("vid_2"), summary.pendingTracks.map { it.id })
        assertTrue(summary.downloadedLocalSongs.none { it.uid == userLocal.uid })
    }

    @Test
    fun `in-progress playlist resolves to DOWNLOADING with active track IDs`() {
        val summary = PlaylistDownloadResolver.resolve(
            songs = listOf(fakeOnlineSong("vid_1"), fakeOnlineSong("vid_2"), fakeOnlineSong("vid_3")),
            isDownloaded = { it.id == "vid_1" },
            isEnqueuedOrDownloading = { it.id == "vid_2" },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { null },
            uriBuilder = TestUri::parse,
        )

        assertEquals(PlaylistDownloadStatus.DOWNLOADING, summary.status)
        assertEquals(3, summary.totalOnlineCount)
        assertEquals(1, summary.downloadedCount)
        assertEquals(1, summary.downloadingCount)
        assertEquals(listOf("vid_2"), summary.activeTrackIds)
        assertEquals(listOf("vid_3"), summary.pendingTracks.map { it.id })
    }

    @Test
    fun `completed playlist with Sounder-downloaded local song marks COMPLETED and schedules online preservation`() {
        val userLocal = fakeLocalSong("Own MP3", "Music/Personal/Own.mp3")
        val sounderLocal = fakeLocalSong("Sounder Track", "Music/Sounder/Artist/Album/01 - Sounder Track.opus")

        val summary = PlaylistDownloadResolver.resolve(
            songs = listOf(userLocal, sounderLocal),
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { song ->
                if (song.uid == sounderLocal.uid) {
                    TrackedDownloadInfo(
                        trackId = "vid_sounder_99",
                        localFilePath = "/storage/emulated/0/Music/Sounder/Artist/Album/01 - Sounder Track.opus",
                        title = "Sounder Track",
                        artist = "Artist",
                        album = "Album",
                    )
                } else {
                    null
                }
            },
            localSongMetadata = { Triple("Sounder Track", "Artist", "Album") },
            existingOnlineTrackIds = emptySet(),
            uriBuilder = TestUri::parse,
        )

        assertEquals(PlaylistDownloadStatus.COMPLETED, summary.status)
        assertEquals(1, summary.totalOnlineCount)
        assertEquals(1, summary.downloadedCount)
        assertEquals(listOf(sounderLocal), summary.downloadedLocalSongs)
        assertEquals(listOf("vid_sounder_99"), summary.tracksToPreserveOnline.map { it.onlineTrack.id })
    }

    @Test
    fun `multiple local tracks share a hoisted snapshot lookup map without repeated snapshot builds`() {
        val local1 = fakeLocalSong("Track 1", "Music/Sounder/A/B/01.opus")
        val local2 = fakeLocalSong("Track 2", "Music/Sounder/A/B/02.opus")
        val local3 = fakeLocalSong("Personal", "Music/Personal/03.mp3")
        var snapshotReads = 0
        val hoistedSnapshot = run {
            snapshotReads++
            mapOf(
                "/storage/Music/Sounder/A/B/01.opus" to "vid_1",
                "/storage/Music/Sounder/A/B/02.opus" to "vid_2",
            )
        }

        val summary = PlaylistDownloadResolver.resolve(
            songs = listOf(local1, local2, local3),
            isDownloaded = { false },
            isEnqueuedOrDownloading = { false },
            findLocalLibrarySong = { null },
            findTrackedDownloadForLocalSong = { song ->
                val trackId = hoistedSnapshot["/storage/${song.path.components}"] ?: return@resolve null
                TrackedDownloadInfo(trackId, "/storage/${song.path.components}", song.name.raw, "A", "B")
            },
            localSongMetadata = { song -> Triple(song.name.raw, "A", "B") },
            existingOnlineTrackIds = setOf("vid_1", "vid_2"),
            uriBuilder = TestUri::parse,
        )

        assertEquals(1, snapshotReads)
        assertEquals(PlaylistDownloadStatus.COMPLETED, summary.status)
        assertEquals(2, summary.downloadedCount)
        assertEquals(listOf(local1, local2), summary.downloadedLocalSongs)
    }
}
