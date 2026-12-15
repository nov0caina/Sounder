package org.nov0caina.sounder.online.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.innertube.InnerTubeParser
import org.nov0caina.sounder.online.lyrics.LrcLibClient
import org.nov0caina.sounder.online.lyrics.LyricsSanitizer
import org.nov0caina.sounder.online.model.OnlineTrack
import org.oxycblt.musikr.metadata.TagLibJNI
import timber.log.Timber as L

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LegacyDownloadAtvMigrationEntryPoint {
    fun innerTubeClient(): InnerTubeClient
    fun lrcLibClient(): LrcLibClient
    fun onlineSettings(): OnlineSettings
    fun downloadManager(): DownloadManager
    fun streamingCacheManager(): StreamingCacheManager
    fun okHttpClient(): OkHttpClient
}

internal sealed class AtvReplacementOutcome {
    data object Replaced : AtvReplacementOutcome()
    data object TransientFailure : AtvReplacementOutcome()
}

internal enum class MigrationRunStatus {
    COMPLETED,
    RETRY_NEEDED,
}

/**
 * Pure coordinator for auditing Sounder-tracked downloads (`sounder_downloads_store`)
 * and upgrading confirmed `OMV`/`UGC` entries to official `MUSIC_VIDEO_TYPE_ATV` audio.
 */
internal class LegacyDownloadAtvMigrator(
    private val getTrackedSnapshot: () -> Map<String, String>,
    private val isAtvAudited: (String) -> Boolean,
    private val markAtvVerified: (String) -> Unit,
    private val markAtvNoReplacement: (String) -> Unit,
    private val inspectTrackVideoType: suspend (String) -> InnerTubeClient.PlayerVideoMetadata?,
    private val findAtvCounterpart: suspend (String, String?, String) -> OnlineTrack?,
    private val replaceLegacyDownload: suspend (
        oldTrackId: String,
        oldFile: File,
        atvTrack: OnlineTrack,
        meta: InnerTubeClient.PlayerVideoMetadata,
    ) -> AtvReplacementOutcome,
    private val onReplacementSuccess: suspend (oldTrackId: String) -> Unit,
    private val onAnyReplaced: () -> Unit,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val isStopped: () -> Boolean = { false },
) {
    suspend fun run(): MigrationRunStatus {
        val snapshot = getTrackedSnapshot()
        if (snapshot.isEmpty()) return MigrationRunStatus.COMPLETED

        var processedRequests = 0
        var hadTransientFailure = false
        var anyReplaced = false

        for ((oldTrackId, oldPath) in snapshot) {
            if (isStopped()) break
            if (isAtvAudited(oldTrackId)) continue

            val oldFile = File(oldPath)
            if (!oldFile.exists() || !oldFile.isFile) continue

            if (processedRequests > 0 && cooldownMs > 0L) {
                sleep(cooldownMs)
            }
            processedRequests++

            val meta = try {
                inspectTrackVideoType(oldTrackId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed inspecting video type for downloaded track %s", oldTrackId)
                null
            }

            if (meta == null) {
                hadTransientFailure = true
                continue
            }

            if (!meta.isNonAtvVideo) {
                markAtvVerified(oldTrackId)
                continue
            }

            val (searchTitle, searchArtist) = deriveTrackQueryInfo(oldFile, meta)
            if (searchTitle.isBlank()) {
                markAtvNoReplacement(oldTrackId)
                continue
            }

            val counterpartResult = try {
                Result.success(findAtvCounterpart(searchTitle, searchArtist, oldTrackId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Transient error finding ATV counterpart for %s", oldTrackId)
                Result.failure(e)
            }

            if (counterpartResult.isFailure) {
                hadTransientFailure = true
                continue
            }

            val atvTrack = counterpartResult.getOrNull()
            if (atvTrack == null) {
                markAtvNoReplacement(oldTrackId)
                continue
            }

            when (replaceLegacyDownload(oldTrackId, oldFile, atvTrack, meta)) {
                AtvReplacementOutcome.Replaced -> {
                    onReplacementSuccess(oldTrackId)
                    anyReplaced = true
                }
                AtvReplacementOutcome.TransientFailure -> {
                    hadTransientFailure = true
                }
            }
        }

        if (anyReplaced) {
            onAnyReplaced()
        }

        return if (hadTransientFailure) MigrationRunStatus.RETRY_NEEDED else MigrationRunStatus.COMPLETED
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 1200L
        private val LEADING_TRACK_NUM_REGEX = Regex("""^(\d{1,3})\s*-\s*(.+)$""")

        internal fun deriveTrackQueryInfo(
            oldFile: File,
            meta: InnerTubeClient.PlayerVideoMetadata,
        ): Pair<String, String?> {
            val albumDir = oldFile.parentFile
            val artistDir = albumDir?.parentFile
            val folderArtist = artistDir?.name
                ?.takeIf { it.isNotBlank() && !it.equals("Sounder", ignoreCase = true) }

            val rawBaseName = oldFile.nameWithoutExtension
            val strippedTrackPrefix = LEADING_TRACK_NUM_REGEX.matchEntire(rawBaseName)?.groupValues?.get(2)
                ?: rawBaseName
            val fileTitle = if (!folderArtist.isNullOrBlank() && strippedTrackPrefix.startsWith("$folderArtist - ", ignoreCase = true)) {
                strippedTrackPrefix.substring(folderArtist.length + 3).trim()
            } else {
                strippedTrackPrefix.trim()
            }

            val searchTitle = meta.title?.takeIf { it.isNotBlank() } ?: fileTitle
            val searchArtist = folderArtist ?: meta.author?.removeSuffix(" - Topic")?.takeIf { it.isNotBlank() }
            return searchTitle to searchArtist
        }

        internal fun parseLeadingTrackNumber(fileNameWithoutExt: String): Int =
            LEADING_TRACK_NUM_REGEX.matchEntire(fileNameWithoutExt)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }
}

/**
 * One-time unmetered Wi-Fi background worker that audits tracks downloaded by Sounder and upgrades
 * legacy `OMV`/`UGC` files to official `MUSIC_VIDEO_TYPE_ATV` audio when available.
 */
class LegacyDownloadAtvMigrationWorker(
    private val context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    private val entryPoint = EntryPointAccessors.fromApplication(
        context.applicationContext,
        LegacyDownloadAtvMigrationEntryPoint::class.java
    )

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadManager = entryPoint.downloadManager()
        val innerTubeClient = entryPoint.innerTubeClient()
        val streamingCacheManager = entryPoint.streamingCacheManager()
        val okHttpClient = entryPoint.okHttpClient().newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        val migrator = LegacyDownloadAtvMigrator(
            getTrackedSnapshot = { downloadManager.getTrackedDownloadsSnapshot() },
            isAtvAudited = { id -> downloadManager.isAtvAudited(id) },
            markAtvVerified = { id -> downloadManager.markAtvVerified(id) },
            markAtvNoReplacement = { id -> downloadManager.markAtvNoReplacement(id) },
            inspectTrackVideoType = { id -> innerTubeClient.inspectTrackVideoType(id) },
            findAtvCounterpart = { title, artist, excludeId ->
                innerTubeClient.findAtvCounterpart(title, artist, excludeId)
            },
            replaceLegacyDownload = { oldId, oldFile, atvTrack, meta ->
                downloadAndReplace(
                    okHttpClient = okHttpClient,
                    oldTrackId = oldId,
                    oldFile = oldFile,
                    atvTrack = atvTrack,
                    legacyMeta = meta,
                )
            },
            onReplacementSuccess = { oldId ->
                streamingCacheManager.removeCachedTrack(oldId)
            },
            onAnyReplaced = {
                downloadManager.requestDebouncedLibraryIndex()
            },
            isStopped = { isStopped },
        )

        val status = migrator.run()
        if (status == MigrationRunStatus.RETRY_NEEDED && !isStopped && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private suspend fun downloadAndReplace(
        okHttpClient: OkHttpClient,
        oldTrackId: String,
        oldFile: File,
        atvTrack: OnlineTrack,
        legacyMeta: InnerTubeClient.PlayerVideoMetadata,
    ): AtvReplacementOutcome {
        val quality = entryPoint.onlineSettings().audioQuality
        val streamInfo = entryPoint.innerTubeClient().resolveStreamInfo(
            videoId = atvTrack.id,
            quality = quality,
            title = atvTrack.title,
            artist = atvTrack.artist,
        ) ?: return AtvReplacementOutcome.TransientFailure

        val streamUrl = streamInfo.url
        if (streamUrl.isBlank()) return AtvReplacementOutcome.TransientFailure

        val resolvedAtvId = streamInfo.resolvedVideoId?.takeIf { it.isNotBlank() } ?: atvTrack.id
        val ext = if (streamUrl.contains("itag=140") || streamUrl.contains("itag=18") || streamUrl.contains("mp4")) {
            "m4a"
        } else {
            "opus"
        }

        val tempFile = File(context.cacheDir, "atv_mig_${resolvedAtvId}.$ext.tmp")
        var downloaded = false
        try {
            val request = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return AtvReplacementOutcome.TransientFailure
                val body = response.body ?: return AtvReplacementOutcome.TransientFailure
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            if (isStopped) {
                                tempFile.delete()
                                return AtvReplacementOutcome.TransientFailure
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
            downloaded = tempFile.exists() && tempFile.length() > 0L
        } catch (e: Exception) {
            L.w(e, "Failed downloading ATV replacement for %s", oldTrackId)
        }

        if (!downloaded) {
            tempFile.delete()
            return AtvReplacementOutcome.TransientFailure
        }

        val targetDir = oldFile.parentFile ?: run {
            tempFile.delete()
            return AtvReplacementOutcome.TransientFailure
        }
        val baseFileName = oldFile.nameWithoutExtension
        val destFile = File(targetDir, "$baseFileName.$ext")
        val existingAlbum = targetDir.name.takeIf { it.isNotBlank() }
        val existingArtist = targetDir.parentFile?.name
            ?.takeIf { it.isNotBlank() && !it.equals("Sounder", ignoreCase = true) }

        val resolvedTitle = LyricsSanitizer.cleanTitle(atvTrack.title, atvTrack.artist)
        val resolvedArtist = atvTrack.artist.ifBlank { existingArtist ?: legacyMeta.author ?: "Unknown Artist" }
        val resolvedAlbum = atvTrack.album?.takeIf { it.isNotBlank() } ?: existingAlbum ?: "Single"
        val trackNumber = LegacyDownloadAtvMigrator.parseLeadingTrackNumber(baseFileName)
            .takeIf { it > 0 } ?: (atvTrack.trackNumber ?: 0)
        val resolvedDurationMs = when {
            streamInfo.durationMs > 0L -> streamInfo.durationMs
            atvTrack.durationMs > 0L -> atvTrack.durationMs
            else -> legacyMeta.durationMs
        }

        val coverBytes = fetchSquareArtworkBytes(okHttpClient, atvTrack.artworkUrl)
            ?: File(targetDir, "$baseFileName.jpg").takeIf { it.exists() && it.length() > 0L }?.let {
                runCatching { it.readBytes() }.getOrNull()
            }
            ?: File(targetDir, "cover.jpg").takeIf { it.exists() && it.length() > 0L }?.let {
                runCatching { it.readBytes() }.getOrNull()
            }

        try {
            TagLibJNI.writeTags(
                path = tempFile.absolutePath,
                title = resolvedTitle,
                artist = resolvedArtist,
                album = resolvedAlbum,
                genre = null,
                coverData = coverBytes,
                track = trackNumber,
                year = atvTrack.year ?: 0,
            )
        } catch (e: Throwable) {
            L.w(e, "TagLib writeTags failed during ATV migration for %s", tempFile.absolutePath)
        }

        val stagingFile = File(targetDir, ".$baseFileName.$ext.staging")
        var savedDirect = false
        try {
            if (stagingFile.exists()) stagingFile.delete()
            tempFile.copyTo(stagingFile, overwrite = true)
            savedDirect = stagingFile.renameTo(destFile)
            if (!savedDirect) {
                val backupFile = if (destFile.exists()) {
                    File(targetDir, ".$baseFileName.$ext.bak").also { bak ->
                        if (bak.exists()) bak.delete()
                        destFile.renameTo(bak)
                    }
                } else null
                try {
                    stagingFile.copyTo(destFile, overwrite = true)
                    stagingFile.delete()
                    savedDirect = destFile.exists() && destFile.length() > 0L
                    if (savedDirect) {
                        backupFile?.delete()
                    } else {
                        destFile.delete()
                        backupFile?.renameTo(destFile)
                    }
                } catch (copyError: Exception) {
                    stagingFile.delete()
                    destFile.delete()
                    backupFile?.renameTo(destFile)
                    throw copyError
                }
            }
        } catch (e: Exception) {
            L.w(e, "Direct replacement failed for %s, trying MediaStore", destFile.absolutePath)
            stagingFile.delete()
        }

        var savedViaMediaStore = false
        if (!savedDirect) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, "$baseFileName.$ext")
                    put(MediaStore.Audio.Media.TITLE, resolvedTitle)
                    put(MediaStore.Audio.Media.ARTIST, resolvedArtist)
                    put(MediaStore.Audio.Media.ALBUM, resolvedAlbum)
                    if (trackNumber > 0) put(MediaStore.Audio.Media.TRACK, trackNumber)
                    put(MediaStore.Audio.Media.MIME_TYPE, if (ext == "m4a") "audio/mp4" else "audio/ogg")
                    put(
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        "Music/Sounder/${sanitizeFileName(resolvedArtist)}/${sanitizeFileName(resolvedAlbum)}"
                    )
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    var bytesCopied = 0L
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        bytesCopied = tempFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    if (bytesCopied > 0L) {
                        values.clear()
                        values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                        context.contentResolver.update(uri, values, null, null)
                        savedViaMediaStore = true
                    } else {
                        context.contentResolver.delete(uri, null, null)
                    }
                }
            } catch (e: Exception) {
                L.e(e, "MediaStore replacement failed for %s", baseFileName)
            }
        }
        tempFile.delete()

        val directVerified = savedDirect && destFile.exists() && destFile.length() > 0L
        if (!directVerified && !savedViaMediaStore) {
            return AtvReplacementOutcome.TransientFailure
        }

        if (oldFile.exists() && (savedViaMediaStore || oldFile.absolutePath != destFile.absolutePath)) {
            oldFile.delete()
            MediaScannerConnection.scanFile(context, arrayOf(oldFile.absolutePath), null, null)
        }

        if (coverBytes != null && coverBytes.isNotEmpty()) {
            runCatching {
                File(targetDir, "$baseFileName.jpg").writeBytes(coverBytes)
                File(targetDir, "cover.jpg").writeBytes(coverBytes)
            }
        }

        runCatching {
            withTimeoutOrNull(2500L) {
                val durationSec = if (resolvedDurationMs > 0L) (resolvedDurationMs / 1000L).toInt() else null
                val lyrics = entryPoint.lrcLibClient().getLyrics(
                    trackName = resolvedTitle,
                    artistName = resolvedArtist,
                    albumName = resolvedAlbum,
                    durationSeconds = durationSec,
                )
                val lrcFile = File(targetDir, "$baseFileName.lrc")
                if (lyrics.hasSyncedLyrics) {
                    val lrcContent = lyrics.syncedLyrics.joinToString("\n") { line ->
                        val minutes = line.timeMs / 60_000
                        val seconds = (line.timeMs % 60_000) / 1000
                        val hundredths = (line.timeMs % 1000) / 10
                        String.format(Locale.US, "[%02d:%02d.%02d] %s", minutes, seconds, hundredths, line.text)
                    }
                    lrcFile.writeText(lrcContent)
                } else if (lyrics.hasPlainLyrics) {
                    lrcFile.writeText(lyrics.plainLyrics.orEmpty())
                }
            }
        }

        MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), null, null)
        entryPoint.downloadManager().replaceMigratedDownloadRecord(
            oldTrackId = oldTrackId,
            newTrackId = resolvedAtvId,
            title = resolvedTitle,
            artist = resolvedArtist,
            album = resolvedAlbum,
            durationMs = resolvedDurationMs,
            newLocalPath = destFile.absolutePath,
        )
        return AtvReplacementOutcome.Replaced
    }

    private fun fetchSquareArtworkBytes(client: OkHttpClient, artworkUrl: String?): ByteArray? {
        if (artworkUrl.isNullOrBlank()) return null
        return try {
            val upgraded = InnerTubeParser.upgradeArtworkResolution(artworkUrl)
            val req = Request.Builder().url(upgraded).header("User-Agent", "Mozilla/5.0").build()
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) res.body?.bytes()?.takeIf { it.isNotEmpty() } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()

    companion object {
        private const val MAX_RETRY_ATTEMPTS = 4

        fun buildWorkRequest(): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .build()
            return OneTimeWorkRequestBuilder<LegacyDownloadAtvMigrationWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("sounder_legacy_atv_migration")
                .build()
        }
    }
}
