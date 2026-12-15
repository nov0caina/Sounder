package org.nov0caina.sounder.util

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MediaDeletionUtilTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("sounder_deletion_test").toFile()
    }

    @Test
    fun testPreservesArtistDirectoryWhenOtherAlbumsExist() {
        // Artist directory with two albums
        val artistDir = File(tempRoot, "Queen").apply { mkdirs() }
        val album1Dir = File(artistDir, "A Night at the Opera").apply { mkdirs() }
        val album2Dir = File(artistDir, "News of the World").apply { mkdirs() }

        // Album 1 has no remaining audio, only companions
        File(album1Dir, "cover.jpg").writeText("cover artwork")
        File(album1Dir, "Bohemian Rhapsody.lrc").writeText("[00:00.00] Lyrics")

        // Album 2 has an audio file
        File(album2Dir, "We Will Rock You.m4a").writeText("audio content")

        val result = MediaDeletionUtil.cleanAlbumAndArtistDirs(album1Dir)

        assertTrue("Should clean album 1 directory", result)
        assertFalse("Album 1 directory should be deleted", album1Dir.exists())
        assertTrue("Artist directory must remain intact because Album 2 exists", artistDir.exists())
        assertTrue("Album 2 directory must remain intact", album2Dir.exists())
    }

    @Test
    fun testDeletesArtistDirectoryWhenLastAlbumIsDeleted() {
        // Artist directory with a single album
        val artistDir = File(tempRoot, "Queen").apply { mkdirs() }
        val albumDir = File(artistDir, "A Night at the Opera").apply { mkdirs() }

        // Album has only companion files left
        File(albumDir, "cover.jpg").writeText("cover artwork")
        File(albumDir, "Bohemian Rhapsody.lrc").writeText("[00:00.00] Lyrics")

        val result = MediaDeletionUtil.cleanAlbumAndArtistDirs(albumDir)

        assertTrue("Should clean album directory", result)
        assertFalse("Album directory should be deleted", albumDir.exists())
        assertFalse("Artist directory should be deleted since no albums remain", artistDir.exists())
    }

    @Test
    fun testAbortsCleanupIfAudioFilesStillRemainInAlbum() {
        val artistDir = File(tempRoot, "Pink Floyd").apply { mkdirs() }
        val albumDir = File(artistDir, "The Dark Side of the Moon").apply { mkdirs() }
        val audioFile = File(albumDir, "Time.flac").apply { writeText("audio content") }

        val result = MediaDeletionUtil.cleanAlbumAndArtistDirs(albumDir)

        assertFalse("Should not delete album when audio files remain", result)
        assertTrue("Album directory must still exist", albumDir.exists())
        assertTrue("Audio file must still exist", audioFile.exists())
        assertTrue("Artist directory must still exist", artistDir.exists())
    }

    @Test
    fun testDeletesMatchingLrcVariantsForSingleDeletedSong() {
        val artistDir = File(tempRoot, "Coldplay").apply { mkdirs() }
        val albumDir = File(artistDir, "Parachutes").apply { mkdirs() }
        val track1 = File(albumDir, "01 - Yellow.m4a").apply { writeText("audio") }
        val track2 = File(albumDir, "02 - Sparks.m4a").apply { writeText("audio") }

        val lrcExact = File(albumDir, "01 - Yellow.lrc").apply { writeText("[00:00] Look at the stars") }
        val lrcBase = File(albumDir, "Yellow.lrc").apply { writeText("[00:00] Look at the stars") }
        val otherTrackLrc = File(albumDir, "02 - Sparks.lrc").apply { writeText("[00:00] Did I drive you away") }

        MediaDeletionUtil.deleteAuxFilesForSong(albumDir, track1, "Yellow")

        assertFalse("Exact matching .lrc must be deleted", lrcExact.exists())
        assertFalse("Title-matching .lrc must be deleted", lrcBase.exists())
        assertTrue("Other track .lrc must be preserved while audio remains", otherTrackLrc.exists())
        assertTrue("Track 2 audio must remain intact", track2.exists())
    }

    @Test
    fun testBatchPostMediaStoreDeletionCleansCompanionsAndEmptyDirectories() {
        val artistDir = File(tempRoot, "Tool").apply { mkdirs() }
        val deletedAlbumDir = File(artistDir, "Lateralus").apply { mkdirs() }
        val partialAlbumDir = File(artistDir, "Fear Inoculum").apply { mkdirs() }

        // Simulates MediaStore already having removed both audio files of Lateralus,
        // leaving companion .lrc / cover.jpg behind.
        val latTrack1 = File(deletedAlbumDir, "01 - The Grudge.m4a")
        val latTrack2 = File(deletedAlbumDir, "02 - Schism.m4a")
        File(deletedAlbumDir, "01 - The Grudge.lrc").writeText("[00:00]")
        File(deletedAlbumDir, "02 - Schism.lrc").writeText("[00:00]")
        File(deletedAlbumDir, "cover.jpg").writeText("cover")

        // Partial album still has track 2 audio on disk, only track 1 was deleted.
        val fiTrack1 = File(partialAlbumDir, "01 - Fear Inoculum.m4a")
        val fiTrack1Lrc = File(partialAlbumDir, "01 - Fear Inoculum.lrc").apply { writeText("[00:00]") }
        val fiTrack1Art = File(partialAlbumDir, "01 - Fear Inoculum.jpg").apply { writeText("art") }
        val fiTrack2 = File(partialAlbumDir, "02 - Pneuma.m4a").apply { writeText("audio") }
        val fiTrack2Lrc = File(partialAlbumDir, "02 - Pneuma.lrc").apply { writeText("[00:00]") }

        val pathsToScan = MediaDeletionUtil.cleanPostMediaStoreDeletionFiles(
            listOf(
                latTrack1 to "The Grudge",
                latTrack2 to "Schism",
                fiTrack1 to "Fear Inoculum",
            )
        )

        assertFalse("Empty album directory should be removed", deletedAlbumDir.exists())
        assertTrue("Deleted album dir path should be reported for MediaScanner", deletedAlbumDir.absolutePath in pathsToScan)
        assertTrue("Partial album dir must remain", partialAlbumDir.exists())
        assertFalse("Deleted track 1 lrc should be removed", fiTrack1Lrc.exists())
        assertFalse("Deleted track 1 jpg should be removed", fiTrack1Art.exists())
        assertTrue("Remaining track 2 audio must stay intact", fiTrack2.exists())
        assertTrue("Remaining track 2 lrc must stay intact", fiTrack2Lrc.exists())
        assertTrue("Artist directory must stay intact because partial album remains", artistDir.exists())
    }

    @Test
    fun testPostMediaStoreDeletionPreservesUserOwnedLocalDirectory() {
        val sounderArtistDir = File(tempRoot, "Sounder/Daft Punk").apply { mkdirs() }
        val sounderAlbumDir = File(sounderArtistDir, "Discovery").apply { mkdirs() }
        val sounderTrack = File(sounderAlbumDir, "01 - One More Time.opus")
        File(sounderAlbumDir, "01 - One More Time.lrc").writeText("[00:00] One more time")
        File(sounderAlbumDir, "cover.jpg").writeText("cover")

        val userLocalDir = File(tempRoot, "MyMP3s").apply { mkdirs() }
        val userLocalTrack = File(userLocalDir, "Personal Song.mp3").apply { writeText("mp3") }

        MediaDeletionUtil.cleanPostMediaStoreDeletionFiles(
            listOf(sounderTrack to "One More Time")
        )

        assertFalse("Sounder album directory should be cleaned up", sounderAlbumDir.exists())
        assertFalse("Empty Sounder artist directory should be cleaned up", sounderArtistDir.exists())
        assertTrue("User-owned local file must never be touched", userLocalTrack.exists())
        assertTrue("User-owned local directory must remain intact", userLocalDir.exists())
    }
}
