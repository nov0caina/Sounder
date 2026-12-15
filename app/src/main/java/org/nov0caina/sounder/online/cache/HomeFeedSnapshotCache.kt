package org.nov0caina.sounder.online.cache

import android.content.Context
import java.io.File
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.online.model.HomeFeedData
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import timber.log.Timber as L

/**
 * Serializable snapshot of personalized Home recommendation pools paired with lightweight
 * catalog fallback data. Stored strictly in transient cache storage with a bounded TTL
 * to keep Room database schemas unchanged.
 */
data class HomeFeedSnapshot(
    val savedAtMs: Long,
    val locale: String,
    val becauseYouListenArtist: String?,
    val becauseYouListenTracks: List<OnlineTrack>,
    val multiSeedDiscoveryTracks: List<OnlineTrack>,
    val favoriteArtistTracks: List<OnlineTrack>,
    val heroTimeRadioTracks: List<OnlineTrack>,
    val artistRecommendedAlbums: List<OnlineAlbumSummary>,
    val recommendedPopularArtists: List<OnlineArtistSummary>,
    val feedData: HomeFeedData,
) {
    /** Returns true if at least one personalized recommendation pool is populated. */
    fun hasPersonalizedContent(): Boolean =
        becauseYouListenTracks.isNotEmpty() ||
            multiSeedDiscoveryTracks.isNotEmpty() ||
            favoriteArtistTracks.isNotEmpty() ||
            heroTimeRadioTracks.isNotEmpty() ||
            artistRecommendedAlbums.isNotEmpty() ||
            recommendedPopularArtists.isNotEmpty()
}

/**
 * Lightweight file-backed JSON cache for personalized `Inicio` recommendations with TTL expiry,
 * locale matching, atomic temp-file writes, and self-healing corrupt-file recovery.
 */
class HomeFeedSnapshotCache(
    private val cacheFile: File,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    /**
     * Reads the cached snapshot if present, structurally valid, matching [expectedLocale],
     * containing personalized pools, and within [ttlMs] of [nowMs]. Returns null otherwise.
     */
    fun readFresh(
        nowMs: Long = System.currentTimeMillis(),
        expectedLocale: String = currentLocaleKey(),
    ): HomeFeedSnapshot? {
        if (!cacheFile.exists() || !cacheFile.isFile || cacheFile.length() <= 0L) {
            return null
        }
        return try {
            val raw = cacheFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) {
                deleteSafely()
                return null
            }
            val root = JSONObject(raw)
            if (root.optInt(KEY_VERSION, -1) != SCHEMA_VERSION) {
                deleteSafely()
                return null
            }
            val savedAtMs = root.optLong(KEY_SAVED_AT_MS, 0L)
            if (savedAtMs <= 0L || nowMs - savedAtMs > ttlMs || nowMs < savedAtMs - CLOCK_SKEW_TOLERANCE_MS) {
                return null
            }
            val locale = root.optString(KEY_LOCALE, "")
            if (locale != expectedLocale) {
                return null
            }

            val snapshot = HomeFeedSnapshot(
                savedAtMs = savedAtMs,
                locale = locale,
                becauseYouListenArtist = root.optNullableString(KEY_BECAUSE_ARTIST),
                becauseYouListenTracks = parseTracks(root.optJSONArray(KEY_BECAUSE_TRACKS)),
                multiSeedDiscoveryTracks = parseTracks(root.optJSONArray(KEY_MULTI_SEED_TRACKS)),
                favoriteArtistTracks = parseTracks(root.optJSONArray(KEY_FAVORITE_TRACKS)),
                heroTimeRadioTracks = parseTracks(root.optJSONArray(KEY_HERO_TIME_TRACKS)),
                artistRecommendedAlbums = parseAlbums(root.optJSONArray(KEY_ALBUMS)),
                recommendedPopularArtists = parseArtists(root.optJSONArray(KEY_RECOMMENDED_ARTISTS)),
                feedData = parseFeedData(root.optJSONObject(KEY_FEED_DATA)),
            )
            if (!snapshot.hasPersonalizedContent()) {
                return null
            }
            snapshot
        } catch (e: Exception) {
            L.w(e, "Corrupt HomeFeedSnapshotCache file deleted")
            deleteSafely()
            null
        }
    }

    /** Atomically persists [snapshot] to disk using a staging file and rename. */
    fun write(snapshot: HomeFeedSnapshot) {
        if (!snapshot.hasPersonalizedContent()) return
        try {
            val parent = cacheFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val root = JSONObject().apply {
                put(KEY_VERSION, SCHEMA_VERSION)
                put(KEY_SAVED_AT_MS, snapshot.savedAtMs)
                put(KEY_LOCALE, snapshot.locale)
                if (!snapshot.becauseYouListenArtist.isNullOrBlank()) {
                    put(KEY_BECAUSE_ARTIST, snapshot.becauseYouListenArtist)
                } else {
                    put(KEY_BECAUSE_ARTIST, JSONObject.NULL)
                }
                put(KEY_BECAUSE_TRACKS, serializeTracks(snapshot.becauseYouListenTracks.take(MAX_TRACKS_PER_POOL)))
                put(KEY_MULTI_SEED_TRACKS, serializeTracks(snapshot.multiSeedDiscoveryTracks.take(MAX_TRACKS_PER_POOL)))
                put(KEY_FAVORITE_TRACKS, serializeTracks(snapshot.favoriteArtistTracks.take(MAX_TRACKS_PER_POOL)))
                put(KEY_HERO_TIME_TRACKS, serializeTracks(snapshot.heroTimeRadioTracks.take(MAX_TRACKS_PER_POOL)))
                put(KEY_ALBUMS, serializeAlbums(snapshot.artistRecommendedAlbums.take(MAX_ALBUMS_PER_POOL)))
                put(KEY_RECOMMENDED_ARTISTS, serializeArtists(snapshot.recommendedPopularArtists.take(MAX_ARTISTS_PER_POOL)))
                put(KEY_FEED_DATA, serializeFeedData(snapshot.feedData))
            }
            val payload = root.toString()
            val tempFile = File(parent, "${cacheFile.name}.tmp")
            tempFile.writeText(payload, Charsets.UTF_8)
            if (!tempFile.renameTo(cacheFile)) {
                tempFile.copyTo(cacheFile, overwrite = true)
                tempFile.delete()
            }
        } catch (e: Exception) {
            L.w(e, "Failed to write HomeFeedSnapshotCache")
        }
    }

    /** Deletes the cached snapshot from disk. */
    fun clear() {
        deleteSafely()
    }

    private fun deleteSafely() {
        runCatching {
            if (cacheFile.exists()) {
                cacheFile.delete()
            }
        }
    }

    private fun serializeFeedData(feed: HomeFeedData): JSONObject = JSONObject().apply {
        put(KEY_FEED_TRENDING_TRACKS, serializeTracks(feed.trendingTracks.take(MAX_TRACKS_PER_POOL)))
        put(KEY_FEED_TRENDING_ALBUMS, serializeAlbums(feed.trendingAlbums.take(MAX_ALBUMS_PER_POOL)))
        put(KEY_FEED_POPULAR_ARTISTS, serializeArtists(feed.popularArtists.take(MAX_ARTISTS_PER_POOL)))
        put(KEY_FEED_QUICK_PICKS, serializeTracks(feed.quickPicks.take(MAX_TRACKS_PER_POOL)))
    }

    private fun parseFeedData(obj: JSONObject?): HomeFeedData {
        if (obj == null) return HomeFeedData()
        return HomeFeedData(
            trendingTracks = parseTracks(obj.optJSONArray(KEY_FEED_TRENDING_TRACKS)),
            trendingAlbums = parseAlbums(obj.optJSONArray(KEY_FEED_TRENDING_ALBUMS)),
            popularArtists = parseArtists(obj.optJSONArray(KEY_FEED_POPULAR_ARTISTS)),
            quickPicks = parseTracks(obj.optJSONArray(KEY_FEED_QUICK_PICKS)),
        )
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

    private fun serializeAlbums(albums: List<OnlineAlbumSummary>): JSONArray = JSONArray().apply {
        for (album in albums) {
            put(
                JSONObject().apply {
                    put("id", album.id)
                    put("title", album.title)
                    putNullable("year", album.year)
                    putNullable("coverUrl", album.coverUrl)
                    putNullable("artistName", album.artistName)
                    putNullable("artistId", album.artistId)
                }
            )
        }
    }

    private fun parseAlbums(array: JSONArray?): List<OnlineAlbumSummary> {
        if (array == null) return emptyList()
        val list = ArrayList<OnlineAlbumSummary>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            val title = obj.optString("title", "").trim()
            if (id.isEmpty() || title.isEmpty()) continue
            list.add(
                OnlineAlbumSummary(
                    id = id,
                    title = title,
                    year = obj.optNullableString("year"),
                    coverUrl = obj.optNullableString("coverUrl"),
                    artistName = obj.optNullableString("artistName"),
                    artistId = obj.optNullableString("artistId"),
                )
            )
        }
        return list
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

    private fun JSONObject.putNullable(key: String, value: String?) {
        if (value == null) put(key, JSONObject.NULL) else put(key, value)
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key, "")
        return value.takeIf { it.isNotBlank() && it != "null" }
    }

    companion object {
        const val DEFAULT_TTL_MS = 6L * 60L * 60L * 1000L
        const val SOFT_REFRESH_AGE_MS = 60L * 60L * 1000L
        private const val CLOCK_SKEW_TOLERANCE_MS = 60_000L

        fun isSoftStale(
            snapshot: HomeFeedSnapshot,
            nowMs: Long = System.currentTimeMillis(),
            softRefreshAgeMs: Long = SOFT_REFRESH_AGE_MS,
        ): Boolean = (nowMs - snapshot.savedAtMs) >= softRefreshAgeMs
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "home_personalized_snapshot_v1.json"

        private const val MAX_TRACKS_PER_POOL = 40
        private const val MAX_ALBUMS_PER_POOL = 24
        private const val MAX_ARTISTS_PER_POOL = 24

        private const val KEY_VERSION = "version"
        private const val KEY_SAVED_AT_MS = "savedAtMs"
        private const val KEY_LOCALE = "locale"
        private const val KEY_BECAUSE_ARTIST = "becauseYouListenArtist"
        private const val KEY_BECAUSE_TRACKS = "becauseYouListenTracks"
        private const val KEY_MULTI_SEED_TRACKS = "multiSeedDiscoveryTracks"
        private const val KEY_FAVORITE_TRACKS = "favoriteArtistTracks"
        private const val KEY_HERO_TIME_TRACKS = "heroTimeRadioTracks"
        private const val KEY_ALBUMS = "artistRecommendedAlbums"
        private const val KEY_RECOMMENDED_ARTISTS = "recommendedPopularArtists"
        private const val KEY_FEED_DATA = "feedData"
        private const val KEY_FEED_TRENDING_TRACKS = "trendingTracks"
        private const val KEY_FEED_TRENDING_ALBUMS = "trendingAlbums"
        private const val KEY_FEED_POPULAR_ARTISTS = "popularArtists"
        private const val KEY_FEED_QUICK_PICKS = "quickPicks"

        fun currentLocaleKey(): String =
            "${Locale.getDefault().language.lowercase()}-${Locale.getDefault().country.uppercase()}"

        fun forContext(context: Context): HomeFeedSnapshotCache =
            HomeFeedSnapshotCache(File(context.cacheDir, FILE_NAME))
    }
}
