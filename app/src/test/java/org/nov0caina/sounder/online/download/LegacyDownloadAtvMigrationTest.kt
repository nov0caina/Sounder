package org.nov0caina.sounder.online.download

import androidx.work.NetworkType
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineTrack

class LegacyDownloadAtvMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `buildWorkRequest requires unmetered Wi-Fi network`() {
        val request = LegacyDownloadAtvMigrationWorker.buildWorkRequest()
        assertEquals(NetworkType.UNMETERED, request.workSpec.constraints.requiredNetworkType)
    }

    @Test
    fun `upgrades confirmed OMV download to ATV, evicts stale cache, and triggers single library reindex`() = runBlocking {
        val root = tempFolder.newFolder("Sounder")
        val albumDir = File(root, "Queen/A Night at the Opera").apply { mkdirs() }
        val oldFile = File(albumDir, "01 - Bohemian Rhapsody.opus").apply { writeText("old-video-audio") }
        val untrackedUserFile = File(tempFolder.newFolder("UserMusic"), "MyRecording.mp3").apply { writeText("user-owned") }

        val registry = mutableMapOf("omv_bohemian" to oldFile.absolutePath)
        val verifiedIds = mutableSetOf<String>()
        val noReplacementIds = mutableSetOf<String>()
        val evictedCacheIds = mutableListOf<String>()
        var reindexCount = 0

        val migrator = LegacyDownloadAtvMigrator(
            getTrackedSnapshot = { registry.toMap() },
            isAtvAudited = { it in verifiedIds || it in noReplacementIds },
            markAtvVerified = { verifiedIds.add(it) },
            markAtvNoReplacement = { noReplacementIds.add(it) },
            inspectTrackVideoType = { id ->
                InnerTubeClient.PlayerVideoMetadata(
                    videoId = id,
                    title = "Bohemian Rhapsody (Official Video)",
                    author = "Queen",
                    musicVideoType = "MUSIC_VIDEO_TYPE_OMV",
                    durationMs = 365_000L,
                    isNonAtvVideo = true,
                )
            },
            findAtvCounterpart = { title, artist, _ ->
                assertEquals("Bohemian Rhapsody (Official Video)", title)
                assertEquals("Queen", artist)
                OnlineTrack(
                    id = "atv_bohemian",
                    title = "Bohemian Rhapsody",
                    artist = "Queen",
                    album = "A Night at the Opera",
                    durationMs = 354_000L,
                    artworkUrl = "https://lh3.googleusercontent.com/art=w544-h544-l90-rj",
                )
            },
            replaceLegacyDownload = { oldId, file, atvTrack, _ ->
                val newFile = File(file.parentFile, "${file.nameWithoutExtension}.m4a")
                newFile.writeText("official-atv-audio")
                file.delete()
                registry.remove(oldId)
                registry[atvTrack.id] = newFile.absolutePath
                verifiedIds.add(atvTrack.id)
                AtvReplacementOutcome.Replaced
            },
            onReplacementSuccess = { oldId -> evictedCacheIds.add(oldId) },
            onAnyReplaced = { reindexCount++ },
            cooldownMs = 0L,
        )

        val status = migrator.run()
        assertEquals(MigrationRunStatus.COMPLETED, status)
        assertFalse(oldFile.exists())
        assertTrue(File(albumDir, "01 - Bohemian Rhapsody.m4a").exists())
        assertEquals("atv_bohemian", registry.keys.single())
        assertTrue("atv_bohemian" in verifiedIds)
        assertEquals(listOf("omv_bohemian"), evictedCacheIds)
        assertEquals(1, reindexCount)
        assertTrue(untrackedUserFile.exists())
        assertEquals("user-owned", untrackedUserFile.readText())
    }

    @Test
    fun `preserves existing downloaded file untouched when no ATV counterpart exists and is idempotent`() = runBlocking {
        val root = tempFolder.newFolder("SounderNoMatch")
        val albumDir = File(root, "Artist/Single").apply { mkdirs() }
        val legacyFile = File(albumDir, "Artist - Rare Acoustic.opus").apply { writeText("rare-audio-bytes") }

        val verifiedIds = mutableSetOf<String>()
        val noReplacementIds = mutableSetOf<String>()
        var inspectCalls = 0
        var replaceCalls = 0
        var reindexCalls = 0

        val migrator = LegacyDownloadAtvMigrator(
            getTrackedSnapshot = { mapOf("ugc_rare" to legacyFile.absolutePath) },
            isAtvAudited = { it in verifiedIds || it in noReplacementIds },
            markAtvVerified = { verifiedIds.add(it) },
            markAtvNoReplacement = { noReplacementIds.add(it) },
            inspectTrackVideoType = { id ->
                inspectCalls++
                InnerTubeClient.PlayerVideoMetadata(
                    videoId = id,
                    title = "Rare Acoustic",
                    author = "Artist",
                    musicVideoType = "MUSIC_VIDEO_TYPE_UGC",
                    isNonAtvVideo = true,
                )
            },
            findAtvCounterpart = { _, _, _ -> null },
            replaceLegacyDownload = { _, _, _, _ ->
                replaceCalls++
                AtvReplacementOutcome.Replaced
            },
            onReplacementSuccess = {},
            onAnyReplaced = { reindexCalls++ },
            cooldownMs = 0L,
        )

        assertEquals(MigrationRunStatus.COMPLETED, migrator.run())
        assertTrue(legacyFile.exists())
        assertEquals("rare-audio-bytes", legacyFile.readText())
        assertTrue("ugc_rare" in noReplacementIds)
        assertEquals(0, replaceCalls)
        assertEquals(0, reindexCalls)
        assertEquals(1, inspectCalls)

        // Second run must skip audited entry completely
        assertEquals(MigrationRunStatus.COMPLETED, migrator.run())
        assertEquals(1, inspectCalls)
    }

    @Test
    fun `marks ATV downloads verified without downloading audio and skips already audited IDs`() = runBlocking {
        val root = tempFolder.newFolder("SounderAtvOnly")
        val file1 = File(root, "Artist/Album/01 - Track.m4a").apply { parentFile?.mkdirs(); writeText("atv-1") }
        val file2 = File(root, "Artist/Album/02 - Track.m4a").apply { writeText("atv-2") }

        val verifiedIds = mutableSetOf("atv_already_verified")
        val inspected = mutableListOf<String>()
        var findCalls = 0
        var replaceCalls = 0

        val migrator = LegacyDownloadAtvMigrator(
            getTrackedSnapshot = {
                mapOf(
                    "atv_already_verified" to file1.absolutePath,
                    "atv_needs_audit" to file2.absolutePath,
                )
            },
            isAtvAudited = { it in verifiedIds },
            markAtvVerified = { verifiedIds.add(it) },
            markAtvNoReplacement = {},
            inspectTrackVideoType = { id ->
                inspected.add(id)
                InnerTubeClient.PlayerVideoMetadata(
                    videoId = id,
                    title = "Track",
                    author = "Artist",
                    musicVideoType = "MUSIC_VIDEO_TYPE_ATV",
                    isNonAtvVideo = false,
                )
            },
            findAtvCounterpart = { _, _, _ ->
                findCalls++
                null
            },
            replaceLegacyDownload = { _, _, _, _ ->
                replaceCalls++
                AtvReplacementOutcome.Replaced
            },
            onReplacementSuccess = {},
            onAnyReplaced = {},
            cooldownMs = 0L,
        )

        assertEquals(MigrationRunStatus.COMPLETED, migrator.run())
        assertEquals(listOf("atv_needs_audit"), inspected)
        assertTrue("atv_needs_audit" in verifiedIds)
        assertEquals(0, findCalls)
        assertEquals(0, replaceCalls)
    }

    @Test
    fun `transient inspection failure leaves track unaudited and requests retry`() = runBlocking {
        val root = tempFolder.newFolder("SounderRetry")
        val file = File(root, "Artist/Album/01 - Song.opus").apply { parentFile?.mkdirs(); writeText("bytes") }

        val verifiedIds = mutableSetOf<String>()
        val noReplacementIds = mutableSetOf<String>()

        val migrator = LegacyDownloadAtvMigrator(
            getTrackedSnapshot = { mapOf("track_offline" to file.absolutePath) },
            isAtvAudited = { it in verifiedIds || it in noReplacementIds },
            markAtvVerified = { verifiedIds.add(it) },
            markAtvNoReplacement = { noReplacementIds.add(it) },
            inspectTrackVideoType = { null },
            findAtvCounterpart = { _, _, _ -> null },
            replaceLegacyDownload = { _, _, _, _ -> AtvReplacementOutcome.Replaced },
            onReplacementSuccess = {},
            onAnyReplaced = {},
            cooldownMs = 0L,
        )

        assertEquals(MigrationRunStatus.RETRY_NEEDED, migrator.run())
        assertTrue(verifiedIds.isEmpty())
        assertTrue(noReplacementIds.isEmpty())
        assertTrue(file.exists())
    }
}
