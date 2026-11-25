package org.nov0caina.sounder.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber as L

enum class ArtistCoverSource {
    AUTO,
    MANUAL,
    LOCAL_FALLBACK,
    NOT_FOUND,
}

enum class ArtistCoverResetResult {
    REVERTED_TO_AUTO,
    SET_LOCAL_FALLBACK,
    NO_OP,
}

data class ArtistCoverMetadata(
    val source: ArtistCoverSource,
    val ytmArtistId: String? = null,
    val lastAttemptMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

/**
 * Manages persisted official and user-selected profile photos for local library artists under
 * `context.filesDir/artist_covers/`, alongside lightweight metadata and reactive change tokens.
 */
object ArtistCoverManager {
    private const val COVERS_DIR_NAME = "artist_covers"
    private const val METADATA_FILE_NAME = "metadata.json"
    private const val MAX_COVER_DIMENSION = 640
    private const val JPEG_QUALITY = 90
    const val NOT_FOUND_TTL_MS = 7L * 24L * 60L * 60L * 1000L

    private val PLACEHOLDER_NAMES = setOf(
        "unknown",
        "unknown artist",
        "<unknown>",
        "artista desconocido",
        "various artists",
        "varios artistas",
        "various",
    )

    private val revisionCounter = AtomicLong(0L)
    private val _coverChanges = MutableStateFlow(0L)

    /** Emits an incremented revision token whenever any artist photo or fallback state changes. */
    val coverChanges: StateFlow<Long> = _coverChanges

    private val signatureCache = ConcurrentHashMap<String, Long>()
    private val metadataStores = ConcurrentHashMap<String, ConcurrentHashMap<String, ArtistCoverMetadata>>()
    private val metadataLock = Any()

    fun normalizeArtistName(artistName: String): String =
        Normalizer.normalize(artistName.trim(), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()

    fun normalizeKey(artistName: String): String {
        val normalized = normalizeArtistName(artistName)
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isPlaceholderArtistName(artistName: String?): Boolean {
        if (artistName.isNullOrBlank()) return true
        return normalizeArtistName(artistName) in PLACEHOLDER_NAMES
    }

    fun getCoversDir(baseFilesDir: File): File {
        val dir = File(baseFilesDir, COVERS_DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getCoverFile(context: Context, artistName: String): File? =
        getCoverFile(context.filesDir, artistName)

    fun getCoverFile(baseFilesDir: File, artistName: String): File? {
        if (isPlaceholderArtistName(artistName)) return null
        val key = normalizeKey(artistName)
        val metadata = getOrLoadMetadataMap(baseFilesDir)[key]
        if (metadata?.source == ArtistCoverSource.LOCAL_FALLBACK ||
            metadata?.source == ArtistCoverSource.NOT_FOUND
        ) {
            signatureCache.remove(key)
            return null
        }
        val file = File(File(baseFilesDir, COVERS_DIR_NAME), "$key.jpg")
        return if (file.exists() && file.isFile && file.length() > 0L) {
            signatureCache[key] = file.lastModified()
            file
        } else {
            signatureCache.remove(key)
            null
        }
    }

    fun getCoverSignature(artistName: String): Long {
        if (isPlaceholderArtistName(artistName)) return 0L
        return signatureCache[normalizeKey(artistName)] ?: 0L
    }

    fun getCoverSignature(context: Context, artistName: String): Long =
        getCoverSignature(context.filesDir, artistName)

    fun getCoverSignature(baseFilesDir: File, artistName: String): Long =
        getCoverFile(baseFilesDir, artistName)?.lastModified() ?: 0L

    fun getMetadata(context: Context, artistName: String): ArtistCoverMetadata? =
        getMetadata(context.filesDir, artistName)

    fun getMetadata(baseFilesDir: File, artistName: String): ArtistCoverMetadata? {
        if (isPlaceholderArtistName(artistName)) return null
        return getOrLoadMetadataMap(baseFilesDir)[normalizeKey(artistName)]
    }

    fun canAutoUpdate(context: Context, artistName: String): Boolean =
        canAutoUpdate(context.filesDir, artistName)

    fun canAutoUpdate(baseFilesDir: File, artistName: String): Boolean {
        if (isPlaceholderArtistName(artistName)) return false
        val metadata = getOrLoadMetadataMap(baseFilesDir)[normalizeKey(artistName)] ?: return true
        return metadata.source != ArtistCoverSource.MANUAL &&
            metadata.source != ArtistCoverSource.LOCAL_FALLBACK
    }

    fun isNegativeCacheActive(
        context: Context,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = isNegativeCacheActive(context.filesDir, artistName, nowMs)

    fun isNegativeCacheActive(
        baseFilesDir: File,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (isPlaceholderArtistName(artistName)) return true
        val metadata = getOrLoadMetadataMap(baseFilesDir)[normalizeKey(artistName)] ?: return false
        if (metadata.source != ArtistCoverSource.NOT_FOUND) return false
        val elapsed = nowMs - metadata.lastAttemptMs
        return elapsed in 0 until NOT_FOUND_TTL_MS
    }

    fun saveAutoCoverBytes(
        context: Context,
        artistName: String,
        bytes: ByteArray,
        ytmArtistId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): File? = saveAutoCoverBytes(context.filesDir, artistName, bytes, ytmArtistId, nowMs)

    fun saveAutoCoverBytes(
        baseFilesDir: File,
        artistName: String,
        bytes: ByteArray,
        ytmArtistId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): File? {
        if (!canAutoUpdate(baseFilesDir, artistName) || bytes.isEmpty()) return null
        return writeCoverBytesInternal(
            baseFilesDir = baseFilesDir,
            artistName = artistName,
            bytes = bytes,
            source = ArtistCoverSource.AUTO,
            ytmArtistId = ytmArtistId,
            nowMs = nowMs,
        )
    }

    fun saveManualCoverBytes(
        context: Context,
        artistName: String,
        bytes: ByteArray,
        ytmArtistId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): File? = saveManualCoverBytes(context.filesDir, artistName, bytes, ytmArtistId, nowMs)

    fun saveManualCoverBytes(
        baseFilesDir: File,
        artistName: String,
        bytes: ByteArray,
        ytmArtistId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): File? {
        if (isPlaceholderArtistName(artistName) || bytes.isEmpty()) return null
        return writeCoverBytesInternal(
            baseFilesDir = baseFilesDir,
            artistName = artistName,
            bytes = bytes,
            source = ArtistCoverSource.MANUAL,
            ytmArtistId = ytmArtistId,
            nowMs = nowMs,
        )
    }

    suspend fun saveManualCoverFromUri(
        context: Context,
        artistName: String,
        uri: Uri,
        nowMs: Long = System.currentTimeMillis(),
    ): File? =
        withContext(Dispatchers.IO) {
            if (isPlaceholderArtistName(artistName)) return@withContext null
            val key = normalizeKey(artistName)
            val dir = getCoversDir(context.filesDir)
            val target = File(dir, "$key.jpg")
            try {
                val bitmap = decodeDownscaledBitmap(context, uri)
                if (bitmap != null) {
                    FileOutputStream(target).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    }
                    bitmap.recycle()
                } else {
                    val stream: InputStream =
                        context.contentResolver.openInputStream(uri) ?: return@withContext null
                    stream.use { input ->
                        FileOutputStream(target).use { output ->
                            input.copyTo(output)
                        }
                    }
                }
                if (!target.exists() || target.length() <= 0L) {
                    return@withContext null
                }
                target.setLastModified(nowMs)
                signatureCache[key] = target.lastModified()
                val existingYtmId = getOrLoadMetadataMap(context.filesDir)[key]?.ytmArtistId
                updateMetadataEntry(
                    baseFilesDir = context.filesDir,
                    key = key,
                    metadata =
                        ArtistCoverMetadata(
                            source = ArtistCoverSource.MANUAL,
                            ytmArtistId = existingYtmId,
                            lastAttemptMs = nowMs,
                            updatedAtMs = nowMs,
                        ),
                )
                notifyCoverChanged()
                target
            } catch (e: Exception) {
                L.e(e, "Failed to save manual artist cover for %s from %s", artistName, uri)
                null
            }
        }

    fun recordNotFound(
        context: Context,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) = recordNotFound(context.filesDir, artistName, nowMs)

    fun recordNotFound(
        baseFilesDir: File,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (!canAutoUpdate(baseFilesDir, artistName)) return
        if (getCoverFile(baseFilesDir, artistName) != null) return
        val key = normalizeKey(artistName)
        val existingYtmId = getOrLoadMetadataMap(baseFilesDir)[key]?.ytmArtistId
        updateMetadataEntry(
            baseFilesDir = baseFilesDir,
            key = key,
            metadata =
                ArtistCoverMetadata(
                    source = ArtistCoverSource.NOT_FOUND,
                    ytmArtistId = existingYtmId,
                    lastAttemptMs = nowMs,
                    updatedAtMs = nowMs,
                ),
        )
    }

    fun resetCover(
        context: Context,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ArtistCoverResetResult = resetCover(context.filesDir, artistName, nowMs)

    fun resetCover(
        baseFilesDir: File,
        artistName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ArtistCoverResetResult {
        if (isPlaceholderArtistName(artistName)) return ArtistCoverResetResult.NO_OP
        val key = normalizeKey(artistName)
        val map = getOrLoadMetadataMap(baseFilesDir)
        val existing = map[key]
        val file = File(File(baseFilesDir, COVERS_DIR_NAME), "$key.jpg")
        val hadFile = file.exists()
        if (hadFile) {
            file.delete()
        }
        signatureCache.remove(key)

        return when {
            existing?.source == ArtistCoverSource.MANUAL -> {
                removeMetadataEntry(baseFilesDir, key)
                notifyCoverChanged()
                ArtistCoverResetResult.REVERTED_TO_AUTO
            }
            existing?.source == ArtistCoverSource.AUTO || hadFile -> {
                updateMetadataEntry(
                    baseFilesDir = baseFilesDir,
                    key = key,
                    metadata =
                        ArtistCoverMetadata(
                            source = ArtistCoverSource.LOCAL_FALLBACK,
                            ytmArtistId = existing?.ytmArtistId,
                            lastAttemptMs = nowMs,
                            updatedAtMs = nowMs,
                        ),
                )
                notifyCoverChanged()
                ArtistCoverResetResult.SET_LOCAL_FALLBACK
            }
            existing?.source == ArtistCoverSource.LOCAL_FALLBACK -> {
                removeMetadataEntry(baseFilesDir, key)
                notifyCoverChanged()
                ArtistCoverResetResult.REVERTED_TO_AUTO
            }
            else -> ArtistCoverResetResult.NO_OP
        }
    }

    fun notifyCoverChanged() {
        _coverChanges.value = revisionCounter.incrementAndGet()
    }

    internal fun clearMemoryCacheForTests() {
        signatureCache.clear()
        metadataStores.clear()
    }

    private fun writeCoverBytesInternal(
        baseFilesDir: File,
        artistName: String,
        bytes: ByteArray,
        source: ArtistCoverSource,
        ytmArtistId: String?,
        nowMs: Long,
    ): File? {
        val key = normalizeKey(artistName)
        val dir = getCoversDir(baseFilesDir)
        val target = File(dir, "$key.jpg")
        return try {
            val processed = downscaleJpegBytes(bytes)
            target.writeBytes(processed)
            target.setLastModified(nowMs)
            signatureCache[key] = target.lastModified()
            val previous = getOrLoadMetadataMap(baseFilesDir)[key]
            updateMetadataEntry(
                baseFilesDir = baseFilesDir,
                key = key,
                metadata =
                    ArtistCoverMetadata(
                        source = source,
                        ytmArtistId = ytmArtistId?.takeIf { it.isNotBlank() } ?: previous?.ytmArtistId,
                        lastAttemptMs = nowMs,
                        updatedAtMs = nowMs,
                    ),
            )
            notifyCoverChanged()
            target
        } catch (e: Exception) {
            L.e(e, "Failed to write artist cover bytes for %s", artistName)
            null
        }
    }

    private fun downscaleJpegBytes(bytes: ByteArray): ByteArray {
        return try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOptions)
            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight
            if (width <= 0 || height <= 0) return bytes

            var sampleSize = 1
            while (width / (sampleSize * 2) >= MAX_COVER_DIMENSION &&
                height / (sampleSize * 2) >= MAX_COVER_DIMENSION
            ) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
                ?: return bytes
            val scaled =
                if (decoded.width <= MAX_COVER_DIMENSION && decoded.height <= MAX_COVER_DIMENSION) {
                    decoded
                } else {
                    val ratio =
                        minOf(
                            MAX_COVER_DIMENSION.toFloat() / decoded.width,
                            MAX_COVER_DIMENSION.toFloat() / decoded.height,
                        )
                    val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                    val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                }
            val output = ByteArrayOutputStream()
            val compressed = scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            scaled.recycle()
            if (compressed && output.size() > 0) output.toByteArray() else bytes
        } catch (_: Throwable) {
            // Pure JVM unit tests lack Android native BitmapFactory implementation
            bytes
        }
    }

    private fun decodeDownscaledBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            }
            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight
            if (width <= 0 || height <= 0) return null

            var sampleSize = 1
            while (width / (sampleSize * 2) >= MAX_COVER_DIMENSION &&
                height / (sampleSize * 2) >= MAX_COVER_DIMENSION
            ) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded =
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOptions)
                } ?: return null

            if (decoded.width <= MAX_COVER_DIMENSION && decoded.height <= MAX_COVER_DIMENSION) {
                decoded
            } else {
                val ratio =
                    minOf(
                        MAX_COVER_DIMENSION.toFloat() / decoded.width,
                        MAX_COVER_DIMENSION.toFloat() / decoded.height,
                    )
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            }
        } catch (e: Exception) {
            L.w(e, "Could not decode downscaled bitmap from %s", uri)
            null
        }
    }

    private fun getOrLoadMetadataMap(
        baseFilesDir: File
    ): ConcurrentHashMap<String, ArtistCoverMetadata> {
        val storeKey = baseFilesDir.absolutePath
        metadataStores[storeKey]?.let { return it }

        synchronized(metadataLock) {
            metadataStores[storeKey]?.let { return it }
            val loaded = ConcurrentHashMap<String, ArtistCoverMetadata>()
            val metadataFile = File(File(baseFilesDir, COVERS_DIR_NAME), METADATA_FILE_NAME)
            if (metadataFile.exists() && metadataFile.isFile) {
                try {
                    val raw = metadataFile.readText()
                    if (raw.isNotBlank()) {
                        val root = JSONObject(raw)
                        val keys = root.keys()
                        while (keys.hasNext()) {
                            val entryKey = keys.next()
                            val obj = root.optJSONObject(entryKey) ?: continue
                            val sourceStr = obj.optString("source")
                            val source =
                                runCatching { ArtistCoverSource.valueOf(sourceStr) }.getOrNull()
                                    ?: continue
                            val ytmArtistId = obj.optString("ytmArtistId").takeIf { it.isNotBlank() }
                            val lastAttemptMs = obj.optLong("lastAttemptMs", 0L)
                            val updatedAtMs = obj.optLong("updatedAtMs", 0L)
                            loaded[entryKey] =
                                ArtistCoverMetadata(
                                    source = source,
                                    ytmArtistId = ytmArtistId,
                                    lastAttemptMs = lastAttemptMs,
                                    updatedAtMs = updatedAtMs,
                                )
                        }
                    }
                } catch (e: Exception) {
                    L.w(e, "Failed to parse artist cover metadata")
                }
            }
            metadataStores[storeKey] = loaded
            return loaded
        }
    }

    private fun updateMetadataEntry(
        baseFilesDir: File,
        key: String,
        metadata: ArtistCoverMetadata,
    ) {
        synchronized(metadataLock) {
            val map = getOrLoadMetadataMap(baseFilesDir)
            map[key] = metadata
            persistMetadataMap(baseFilesDir, map)
        }
    }

    private fun removeMetadataEntry(baseFilesDir: File, key: String) {
        synchronized(metadataLock) {
            val map = getOrLoadMetadataMap(baseFilesDir)
            if (map.remove(key) != null) {
                persistMetadataMap(baseFilesDir, map)
            }
        }
    }

    private fun persistMetadataMap(
        baseFilesDir: File,
        map: Map<String, ArtistCoverMetadata>,
    ) {
        try {
            val dir = getCoversDir(baseFilesDir)
            val target = File(dir, METADATA_FILE_NAME)
            val temp = File(dir, "$METADATA_FILE_NAME.tmp")
            val root = JSONObject()
            for ((key, value) in map) {
                root.put(
                    key,
                    JSONObject().apply {
                        put("source", value.source.name)
                        if (!value.ytmArtistId.isNullOrBlank()) {
                            put("ytmArtistId", value.ytmArtistId)
                        }
                        put("lastAttemptMs", value.lastAttemptMs)
                        put("updatedAtMs", value.updatedAtMs)
                    },
                )
            }
            temp.writeText(root.toString())
            if (target.exists()) {
                target.delete()
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } catch (e: Exception) {
            L.w(e, "Failed to persist artist cover metadata")
        }
    }
}
