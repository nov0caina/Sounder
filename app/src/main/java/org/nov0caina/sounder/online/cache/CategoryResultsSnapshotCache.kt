package org.nov0caina.sounder.online.cache

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import timber.log.Timber as L

/**
 * Lightweight bounded disk JSON cache for canonical Discover category and mood results.
 * Stored strictly in transient `cacheDir` storage with TTL expiry, atomic temp-file writes,
 * LRU file-count eviction, and self-healing corrupt-file cleanup (zero Room DDL impact).
 */
class CategoryResultsSnapshotCache(
    private val cacheDir: File,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val lock = Any()

    /**
     * Reads a fresh cached [OnlineSearchResult] for [cacheKey] within [ttlMs] of [nowMs],
     * or returns null on miss, expiry, or corruption.
     */
    fun readFresh(
        cacheKey: String,
        nowMs: Long = System.currentTimeMillis(),
    ): OnlineSearchResult? {
        if (cacheKey.isBlank()) return null
        val file = fileForKey(cacheKey)
        synchronized(lock) {
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return null
            }
            return try {
                val raw = file.readText(Charsets.UTF_8)
                if (raw.isBlank()) {
                    deleteSafely(file)
                    return null
                }
                val root = JSONObject(raw)
                if (root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION) {
                    deleteSafely(file)
                    return null
                }
                if (root.optString(KEY_CACHE_KEY, "") != cacheKey) {
                    return null
                }
                val savedAtMs = root.optLong(KEY_SAVED_AT_MS, 0L)
                if (savedAtMs <= 0L || nowMs - savedAtMs > ttlMs || nowMs < savedAtMs - CLOCK_SKEW_TOLERANCE_MS) {
                    deleteSafely(file)
                    return null
                }
                val artists = parseArtists(root.optJSONArray(KEY_ARTISTS))
                val tracks = parseTracks(root.optJSONArray(KEY_TRACKS))
                if (artists.isEmpty() && tracks.isEmpty()) {
                    return null
                }
                runCatching { file.setLastModified(nowMs) }
                OnlineSearchResult(artists = artists, tracks = tracks)
            } catch (e: Exception) {
                L.w(e, "Corrupt CategoryResultsSnapshotCache file deleted")
                deleteSafely(file)
                null
            }
        }
    }

    /** Atomically writes [result] for [cacheKey] to disk and evicts oldest entries beyond [maxEntries]. */
    fun write(
        cacheKey: String,
        result: OnlineSearchResult,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (cacheKey.isBlank()) return
        if (result.artists.isEmpty() && result.tracks.isEmpty()) return
        val file = fileForKey(cacheKey)
        synchronized(lock) {
            try {
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                val root = JSONObject().apply {
                    put(KEY_VERSION, SCHEMA_VERSION)
                    put(KEY_CACHE_KEY, cacheKey)
                    put(KEY_SAVED_AT_MS, nowMs)
                    put(KEY_ARTISTS, serializeArtists(result.artists.take(MAX_ARTISTS)))
                    put(KEY_TRACKS, serializeTracks(result.tracks.take(MAX_TRACKS)))
                }
                val tempFile = File(cacheDir, "${file.name}.tmp")
                tempFile.writeText(root.toString(), Charsets.UTF_8)
                if (!tempFile.renameTo(file)) {
                    tempFile.copyTo(file, overwrite = true)
                    tempFile.delete()
                }
                runCatching { file.setLastModified(nowMs) }
                evictOverflowLocked()
            } catch (e: Exception) {
                L.w(e, "Failed to write CategoryResultsSnapshotCache for key: %s", cacheKey)
            }
        }
    }

    /** Deletes the cached snapshot for [cacheKey], e.g., on pull-to-refresh. */
    fun remove(cacheKey: String) {
        if (cacheKey.isBlank()) return
        val file = fileForKey(cacheKey)
        synchronized(lock) {
            deleteSafely(file)
        }
    }

    /** Clears all cached category snapshots from disk. */
    fun clear() {
        synchronized(lock) {
            runCatching {
                cacheDir.listFiles()?.forEach { deleteSafely(it) }
            }
        }
    }

    private fun evictOverflowLocked() {
        val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= maxEntries) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        val toRemove = files.size - maxEntries
        for (i in 0 until toRemove) {
            deleteSafely(sortedOldestFirst[i])
        }
    }

    private fun fileForKey(cacheKey: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return File(cacheDir, "cat_$hex.json")
    }

    private fun deleteSafely(file: File) {
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun serializeArtists(artists: List<OnlineArtistSummary>): JSONArray = JSONArray().apply {
        for (artist in artists) {
            put(
                JSONObject().apply {
                    put("id", artist.id)
                    put("name", artist.name)
                    putNullable("avatarUrl", artist.avatarUrl)
                    putNullable("subtitle", artist.subtitle)
                }
            )
        }
    }

    private fun parseArtists(array: JSONArray?): List<OnlineArtistSummary> {
        if (array == null) return emptyList()
        val list = ArrayList<OnlineArtistSummary>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            list.add(
                OnlineArtistSummary(
                    id = id,
                    name = name,
                    avatarUrl = obj.optNullableString("avatarUrl"),
                    subtitle = obj.optNullableString("subtitle"),
                )
            )
        }
        return list
    }

    private fun serializeTracks(tracks: List<OnlineTrack>): JSONArray = JSONArray().apply {
        for (track in tracks) {
            put(
                JSONObject().apply {
                    put("id", track.id)
                    put("title", track.title)
                    put("artist", track.artist)
                    putNullable("album", track.album)
                    put("durationMs", track.durationMs)
                    putNullable("artworkUrl", track.artworkUrl)
                    putNullable("streamUrl", track.streamUrl)
                    if (track.trackNumber != null) put("trackNumber", track.trackNumber)
                    if (track.year != null) put("year", track.year)
                    put("isStudioTrack", track.isStudioTrack)
                    putNullable("albumId", track.albumId)
                    putNullable("artistId", track.artistId)
                    putNullable("localCoverPath", track.localCoverPath)
                    put("isExplicit", track.isExplicit)
                }
            )
        }
    }

    private fun parseTracks(array: JSONArray?): List<OnlineTrack> {
        if (array == null) return emptyList()
        val list = ArrayList<OnlineTrack>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            val title = obj.optString("title", "").trim()
            val artist = obj.optString("artist", "").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            list.add(
                OnlineTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    album = obj.optNullableString("album"),
                    durationMs = obj.optLong("durationMs", 0L),
                    artworkUrl = obj.optNullableString("artworkUrl"),
                    streamUrl = obj.optNullableString("streamUrl"),
                    trackNumber = if (obj.has("trackNumber") && !obj.isNull("trackNumber")) obj.optInt("trackNumber") else null,
                    year = if (obj.has("year") && !obj.isNull("year")) obj.optInt("year") else null,
                    isStudioTrack = obj.optBoolean("isStudioTrack", true),
                    albumId = obj.optNullableString("albumId"),
                    artistId = obj.optNullableString("artistId"),
                    localCoverPath = obj.optNullableString("localCoverPath"),
                    isExplicit = obj.optBoolean("isExplicit", false),
                )
            )
        }
        return list
    }

    private fun JSONObject.putNullable(key: String, value: String?) {
        if (value == null) put(key, JSONObject.NULL) else put(key, value)
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key, "")
        return value.takeIf { it.isNotBlank() && it != "null" }
    }

    companion object {
        const val DEFAULT_TTL_MS = 4L * 60L * 60L * 1000L
        const val MAX_ENTRIES = 20
        const val SCHEMA_VERSION = 1
        const val DIR_NAME = "discover_category_snapshots_v1"

        private const val CLOCK_SKEW_TOLERANCE_MS = 60_000L
        private const val MAX_ARTISTS = 120
        private const val MAX_TRACKS = 160

        private const val KEY_VERSION = "version"
        private const val KEY_CACHE_KEY = "cacheKey"
        private const val KEY_SAVED_AT_MS = "savedAtMs"
        private const val KEY_ARTISTS = "artists"
        private const val KEY_TRACKS = "tracks"

        fun forContext(context: Context): CategoryResultsSnapshotCache =
            CategoryResultsSnapshotCache(File(context.cacheDir, DIR_NAME))
    }
}
