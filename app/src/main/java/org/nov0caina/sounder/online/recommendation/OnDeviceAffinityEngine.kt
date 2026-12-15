package org.nov0caina.sounder.online.recommendation

import kotlin.math.pow
import org.nov0caina.sounder.online.db.CachedTrackEntity
import org.nov0caina.sounder.online.db.PlaybackRecord
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.SongMatcher

data class ArtistAffinity(
    val displayName: String,
    val normalizedName: String,
    val artistId: String?,
    val totalScore: Double,
    val behavioralScore: Double,
    val isFavoriteArtist: Boolean,
    val qualifyingPlayCount: Int,
    val hasNonRecordSignal: Boolean,
    val latestTimestampMs: Long,
    val timeBucketScores: Map<Int, Double>,
    val genres: Set<String>,
    val topSeedTracks: List<OnlineTrack>,
)

data class TrackAffinity(
    val track: OnlineTrack,
    val baseScore: Double,
    val contextualScore: Double,
    val playCount: Int,
    val latestTimestampMs: Long,
    val isFavoriteOrDownloaded: Boolean,
    val timeBucketScores: Map<Int, Double>,
)

data class AffinitySnapshot(
    val rankedArtists: List<ArtistAffinity>,
    val rankedFamiliarTracks: List<TrackAffinity>,
    val contextualFamiliarTracks: List<TrackAffinity>,
    val artistScoreByNormName: Map<String, Double>,
    val trackScoreByKey: Map<String, Double>,
    val genreAffinities: Map<String, Double>,
) {
    companion object {
        val EMPTY = AffinitySnapshot(
            rankedArtists = emptyList(),
            rankedFamiliarTracks = emptyList(),
            contextualFamiliarTracks = emptyList(),
            artistScoreByNormName = emptyMap(),
            trackScoreByKey = emptyMap(),
            genreAffinities = emptyMap(),
        )
    }
}

/**
 * Pure, privacy-preserving on-device multi-signal affinity scorer and seed selector.
 *
 * Combines 14-day exponential time-decay, completion ratio weighting, time-of-day/day-of-week
 * context, multi-artist credit splitting, favorite artists, favorited/playlist songs, downloads,
 * streaming cache, and recently explored artists without requiring any database schema changes.
 */
object OnDeviceAffinityEngine {

    const val HALF_LIFE_MS = 14L * 24L * 60L * 60L * 1000L
    const val MAX_DECAY_WINDOW_MS = 90L * 24L * 60L * 60L * 1000L
    const val MIN_DECAY_FLOOR = 0.05

    private const val FAVORITE_ARTIST_BASELINE_WEIGHT = 8.0
    private const val SAVED_ALBUM_ARTIST_WEIGHT = 5.0
    private const val FAVORITE_SONG_ARTIST_WEIGHT = 3.5
    private const val FAVORITE_SONG_TRACK_WEIGHT = 4.0
    private const val DOWNLOADED_SONG_ARTIST_WEIGHT = 2.5
    private const val DOWNLOADED_SONG_TRACK_WEIGHT = 3.0
    private const val CACHE_TRACK_PLAY_WEIGHT = 0.9
    private const val RECENT_ARTIST_WEIGHT = 1.5
    private const val FEATURED_ARTIST_CREDIT_MULTIPLIER = 0.55
    private const val TIME_OF_DAY_CONTEXT_BOOST = 1.8
    private const val DAY_OF_WEEK_CONTEXT_BOOST = 0.7

    private val ARTIST_CREDIT_SPLIT_REGEX =
        Regex("""(?i)\s*(?:,|&|•|\+|\s/\s|\bfeat\.|\bfeat\b|\bft\.|\bft\b|\bwith\b|\bvs\.|\bvs\b|\sx\s)\s*""")

    private val YOUTUBE_VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")

    private val METRIC_SUBTITLE_MARKERS = listOf(
        "monthly audience", "monthly listener", "oyentes", "listeners",
        "subscriber", "suscriptor", "inscritos", "abonnés", "abonnenten",
    )

    fun isYoutubeVideoId(id: String?): Boolean {
        val trimmed = id?.trim().orEmpty()
        return YOUTUBE_VIDEO_ID_REGEX.matches(trimmed)
    }

    fun trackAffinityKey(title: String, artist: String): String =
        "${SongMatcher.normalizeTitle(title)}|${SongMatcher.normalizeArtist(artist)}"

    fun computeDecay(recordTimestampMs: Long, nowMs: Long): Double {
        if (recordTimestampMs <= 0L || nowMs <= recordTimestampMs) return 1.0
        val elapsedMs = nowMs - recordTimestampMs
        if (elapsedMs >= MAX_DECAY_WINDOW_MS) return MIN_DECAY_FLOOR
        return 2.0.pow(-elapsedMs.toDouble() / HALF_LIFE_MS.toDouble())
            .coerceAtLeast(MIN_DECAY_FLOOR)
    }

    fun computeCompletionFactor(playedMs: Long, durationMs: Long): Double {
        if (durationMs <= 0L) return 0.75
        val ratio = (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.2)
        return (0.4 + 0.8 * ratio).coerceIn(0.4, 1.25)
    }

    fun splitArtistCredits(rawArtist: String): List<Pair<String, Double>> {
        val trimmed = rawArtist.trim()
        if (trimmed.isEmpty()) return emptyList()
        val lower = trimmed.lowercase()
        if (METRIC_SUBTITLE_MARKERS.any { lower.contains(it) }) return emptyList()

        val tokens = ARTIST_CREDIT_SPLIT_REGEX.split(trimmed)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(trimmed) }

        val result = mutableListOf<Pair<String, Double>>()
        val seenNorm = mutableSetOf<String>()
        tokens.forEachIndexed { index, token ->
            val norm = SongMatcher.normalizeArtist(token)
            if (norm.isNotEmpty() && seenNorm.add(norm)) {
                val weight = if (index == 0) 1.0 else FEATURED_ARTIST_CREDIT_MULTIPLIER
                result.add(token to weight)
            }
        }
        return result
    }

    private class MutableArtistAcc(
        var displayName: String,
        val normalizedName: String,
    ) {
        var artistId: String? = null
        var totalScore: Double = 0.0
        var behavioralScore: Double = 0.0
        var isFavoriteArtist: Boolean = false
        var qualifyingPlayCount: Int = 0
        var hasNonRecordSignal: Boolean = false
        var latestTimestampMs: Long = 0L
        val timeBucketScores = HashMap<Int, Double>()
        val genres = LinkedHashSet<String>()
        val trackCandidates = HashMap<String, Pair<OnlineTrack, Double>>()

        fun addTrackCandidate(track: OnlineTrack, weight: Double) {
            if (track.id.isBlank() || track.title.isBlank()) return
            val key = trackAffinityKey(track.title, track.artist)
            val existing = trackCandidates[key]
            val candidateScore = weight +
                (if (isYoutubeVideoId(track.id)) 0.25 else 0.0) +
                (if (!track.artworkUrl.isNullOrBlank()) 0.1 else 0.0)
            if (existing == null || candidateScore > existing.second) {
                trackCandidates[key] = track to candidateScore
            }
        }

        fun toImmutable(): ArtistAffinity = ArtistAffinity(
            displayName = displayName,
            normalizedName = normalizedName,
            artistId = artistId,
            totalScore = totalScore,
            behavioralScore = behavioralScore,
            isFavoriteArtist = isFavoriteArtist,
            qualifyingPlayCount = qualifyingPlayCount,
            hasNonRecordSignal = hasNonRecordSignal,
            latestTimestampMs = latestTimestampMs,
            timeBucketScores = timeBucketScores.toMap(),
            genres = genres.toSet(),
            topSeedTracks = trackCandidates.values
                .sortedByDescending { it.second }
                .map { it.first }
                .take(5),
        )
    }

    private class MutableTrackAcc(
        val key: String,
        var representative: OnlineTrack,
        var representativePriority: Int,
    ) {
        var baseScore: Double = 0.0
        var contextualScore: Double = 0.0
        var playCount: Int = 0
        var latestTimestampMs: Long = 0L
        var isFavoriteOrDownloaded: Boolean = false
        val timeBucketScores = HashMap<Int, Double>()

        fun considerRepresentative(candidate: OnlineTrack, priority: Int) {
            if (candidate.id.isBlank() || candidate.title.isBlank()) return
            val currentHasArt = !representative.artworkUrl.isNullOrBlank() || !representative.localCoverPath.isNullOrBlank()
            val candidateHasArt = !candidate.artworkUrl.isNullOrBlank() || !candidate.localCoverPath.isNullOrBlank()
            val better = when {
                priority > representativePriority -> true
                priority < representativePriority -> false
                candidateHasArt && !currentHasArt -> true
                isYoutubeVideoId(candidate.id) && !isYoutubeVideoId(representative.id) -> true
                else -> false
            }
            if (better) {
                representative = candidate
                representativePriority = priority
            }
        }

        fun toImmutable(): TrackAffinity = TrackAffinity(
            track = representative,
            baseScore = baseScore,
            contextualScore = contextualScore,
            playCount = playCount,
            latestTimestampMs = latestTimestampMs,
            isFavoriteOrDownloaded = isFavoriteOrDownloaded,
            timeBucketScores = timeBucketScores.toMap(),
        )
    }

    fun buildSnapshot(
        records: List<PlaybackRecord> = emptyList(),
        favoriteArtists: List<OnlineArtistSummary> = emptyList(),
        favoritedTracks: List<OnlineTrack> = emptyList(),
        downloadedTracks: List<OnlineTrack> = emptyList(),
        cachedTracks: List<CachedTrackEntity> = emptyList(),
        recentArtists: List<OnlineArtistSummary> = emptyList(),
        savedAlbums: List<OnlineAlbumSummary> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        sinceTimestampMs: Long = 0L,
        currentTimeOfDay: Int = PlaybackRecord.TIME_MORNING,
        currentDayOfWeek: Int = 2,
        insightsEnabled: Boolean = true,
        exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
    ): AffinitySnapshot {
        if (!insightsEnabled) return AffinitySnapshot.EMPTY

        val artistMap = LinkedHashMap<String, MutableArtistAcc>()
        val trackMap = LinkedHashMap<String, MutableTrackAcc>()
        val genreMap = HashMap<String, Double>()

        fun getOrCreateArtist(rawName: String, artistId: String? = null): MutableArtistAcc? {
            val cleanName = rawName.trim()
            val norm = SongMatcher.normalizeArtist(cleanName)
            if (norm.isEmpty()) return null
            if (exclusionFilter.isSeedArtistExcluded(cleanName, artistId)) return null
            val acc = artistMap.getOrPut(norm) { MutableArtistAcc(cleanName, norm) }
            if (!artistId.isNullOrBlank() && acc.artistId.isNullOrBlank()) {
                acc.artistId = artistId
            }
            return acc
        }

        fun addGenreScore(rawGenre: String?, weight: Double) {
            val g = rawGenre?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
            genreMap[g] = (genreMap[g] ?: 0.0) + weight
        }

        fun recordTrackAffinity(
            track: OnlineTrack,
            key: String,
            priority: Int,
            baseWeight: Double,
            contextualWeight: Double,
            timestampMs: Long,
            incrementPlay: Boolean,
            markFavoriteOrDownloaded: Boolean,
            timeBucket: Int? = null,
        ) {
            if (track.id.isBlank() || track.title.isBlank()) return
            val acc = trackMap[key] ?: MutableTrackAcc(key, track, priority).also { trackMap[key] = it }
            acc.considerRepresentative(track, priority)
            acc.baseScore += baseWeight
            acc.contextualScore += contextualWeight
            if (incrementPlay) acc.playCount += 1
            if (timestampMs > acc.latestTimestampMs) acc.latestTimestampMs = timestampMs
            if (markFavoriteOrDownloaded) acc.isFavoriteOrDownloaded = true
            if (timeBucket != null) {
                acc.timeBucketScores[timeBucket] = (acc.timeBucketScores[timeBucket] ?: 0.0) + baseWeight
            }
        }

        // 1. Playback records (decayed + completion-weighted + time/day contextualized)
        for (record in records) {
            if (record.trackId.isBlank() || record.title.isBlank()) continue
            val track = record.toOnlineTrack()
            if (exclusionFilter.isTrackExcluded(track)) continue

            val decay = computeDecay(record.timestamp, nowMs)
            val completion = computeCompletionFactor(record.playedMs, record.durationMs)
            val baseWeight = decay * completion
            val timeMatch = if (record.timeOfDay == currentTimeOfDay) TIME_OF_DAY_CONTEXT_BOOST else 0.0
            val dayMatch = if (record.dayOfWeek == currentDayOfWeek) DAY_OF_WEEK_CONTEXT_BOOST else 0.0
            val contextualWeight = baseWeight * (1.0 + timeMatch + dayMatch)

            val repPriority = when {
                record.sourceType == PlaybackRecord.SOURCE_STREAM && !record.artworkUrl.isNullOrBlank() -> 4
                !record.artworkUrl.isNullOrBlank() -> 3
                record.sourceType == PlaybackRecord.SOURCE_STREAM -> 2
                else -> 1
            }
            val key = trackAffinityKey(track.title, track.artist)
            recordTrackAffinity(
                track = track,
                key = key,
                priority = repPriority,
                baseWeight = baseWeight,
                contextualWeight = contextualWeight,
                timestampMs = record.timestamp,
                incrementPlay = true,
                markFavoriteOrDownloaded = false,
                timeBucket = record.timeOfDay,
            )

            addGenreScore(record.genre, baseWeight)

            val credits = splitArtistCredits(record.artist)
            for ((creditName, share) in credits) {
                val acc = getOrCreateArtist(creditName) ?: continue
                val artistWeight = baseWeight * share
                acc.totalScore += artistWeight
                acc.behavioralScore += artistWeight
                if (record.timestamp >= sinceTimestampMs) {
                    acc.qualifyingPlayCount += 1
                }
                if (record.timestamp > acc.latestTimestampMs) {
                    acc.latestTimestampMs = record.timestamp
                }
                acc.timeBucketScores[record.timeOfDay] =
                    (acc.timeBucketScores[record.timeOfDay] ?: 0.0) + artistWeight
                record.genre?.trim()?.takeIf { it.isNotEmpty() }?.let { acc.genres.add(it) }
                acc.addTrackCandidate(track, artistWeight)
            }
        }

        // 2. Favorite artists (additive baseline so they don't starve active playback history)
        favoriteArtists.forEachIndexed { index, fav ->
            val acc = getOrCreateArtist(fav.name, fav.id) ?: return@forEachIndexed
            acc.isFavoriteArtist = true
            acc.hasNonRecordSignal = true
            // Preserve slight recency tie-breaker among favorites
            val recencyTie = ((favoriteArtists.size - index).coerceAtLeast(0)) * 0.001
            acc.totalScore += FAVORITE_ARTIST_BASELINE_WEIGHT + recencyTie
        }

        // 3. Favorited / playlist tracks (online Favorites + local Favorites)
        for (favTrack in favoritedTracks) {
            if (exclusionFilter.isTrackExcluded(favTrack)) continue
            val key = trackAffinityKey(favTrack.title, favTrack.artist)
            recordTrackAffinity(
                track = favTrack,
                key = key,
                priority = if (isYoutubeVideoId(favTrack.id)) 5 else 3,
                baseWeight = FAVORITE_SONG_TRACK_WEIGHT,
                contextualWeight = FAVORITE_SONG_TRACK_WEIGHT,
                timestampMs = 0L,
                incrementPlay = false,
                markFavoriteOrDownloaded = true,
            )
            for ((creditName, share) in splitArtistCredits(favTrack.artist)) {
                val acc = getOrCreateArtist(creditName, favTrack.artistId) ?: continue
                val w = FAVORITE_SONG_ARTIST_WEIGHT * share
                acc.totalScore += w
                acc.behavioralScore += w
                acc.hasNonRecordSignal = true
                acc.addTrackCandidate(favTrack, w)
            }
        }

        // 4. Downloaded tracks
        for (dlTrack in downloadedTracks) {
            if (exclusionFilter.isTrackExcluded(dlTrack)) continue
            val key = trackAffinityKey(dlTrack.title, dlTrack.artist)
            recordTrackAffinity(
                track = dlTrack,
                key = key,
                priority = if (isYoutubeVideoId(dlTrack.id)) 4 else 2,
                baseWeight = DOWNLOADED_SONG_TRACK_WEIGHT,
                contextualWeight = DOWNLOADED_SONG_TRACK_WEIGHT,
                timestampMs = 0L,
                incrementPlay = false,
                markFavoriteOrDownloaded = true,
            )
            for ((creditName, share) in splitArtistCredits(dlTrack.artist)) {
                val acc = getOrCreateArtist(creditName, dlTrack.artistId) ?: continue
                val w = DOWNLOADED_SONG_ARTIST_WEIGHT * share
                acc.totalScore += w
                acc.behavioralScore += w
                acc.hasNonRecordSignal = true
                acc.addTrackCandidate(dlTrack, w)
            }
        }

        // 5. Cached streaming tracks
        for (cached in cachedTracks) {
            val track = cached.toOnlineTrack()
            if (exclusionFilter.isTrackExcluded(track)) continue
            val decay = computeDecay(cached.lastPlayedMs, nowMs)
            val cacheWeight = cached.playCount.coerceAtLeast(1) * CACHE_TRACK_PLAY_WEIGHT * decay
            val key = trackAffinityKey(track.title, track.artist)
            recordTrackAffinity(
                track = track,
                key = key,
                priority = 3,
                baseWeight = cacheWeight * 0.5,
                contextualWeight = cacheWeight * 0.5,
                timestampMs = cached.lastPlayedMs,
                incrementPlay = false,
                markFavoriteOrDownloaded = false,
            )
            for ((creditName, share) in splitArtistCredits(cached.artist)) {
                val acc = getOrCreateArtist(creditName, cached.artistId) ?: continue
                val w = cacheWeight * share
                acc.totalScore += w
                acc.behavioralScore += w
                acc.hasNonRecordSignal = true
                if (cached.lastPlayedMs > acc.latestTimestampMs) {
                    acc.latestTimestampMs = cached.lastPlayedMs
                }
                acc.addTrackCandidate(track, w)
            }
        }

        // 6. Recently explored artists (lightweight exploratory signal)
        recentArtists.forEachIndexed { index, recent ->
            val acc = getOrCreateArtist(recent.name, recent.id) ?: return@forEachIndexed
            val recencyTie = ((recentArtists.size - index).coerceAtLeast(0)) * 0.001
            acc.totalScore += RECENT_ARTIST_WEIGHT + recencyTie
            acc.hasNonRecordSignal = true
        }

        // 7. Saved online albums (explicit library curation signal)
        savedAlbums.forEachIndexed { index, savedAlbum ->
            if (exclusionFilter.isAlbumExcluded(savedAlbum)) return@forEachIndexed
            val artistRaw = savedAlbum.artistName.orEmpty()
            val recencyTie = ((savedAlbums.size - index).coerceAtLeast(0)) * 0.001
            for ((creditName, share) in splitArtistCredits(artistRaw)) {
                val acc = getOrCreateArtist(creditName, savedAlbum.artistId) ?: continue
                val w = (SAVED_ALBUM_ARTIST_WEIGHT * share) + recencyTie
                acc.totalScore += w
                acc.behavioralScore += w
                acc.hasNonRecordSignal = true
            }
        }

        val rankedArtists = artistMap.values
            .map { it.toImmutable() }
            .sortedWith(
                compareByDescending<ArtistAffinity> { it.totalScore }
                    .thenByDescending { it.latestTimestampMs }
            )

        val allTracks = trackMap.values.map { it.toImmutable() }
        val rankedFamiliar = allTracks
            .sortedWith(
                compareByDescending<TrackAffinity> { it.baseScore }
                    .thenByDescending { it.playCount }
                    .thenByDescending { it.latestTimestampMs }
            )
        val contextualFamiliar = allTracks
            .sortedWith(
                compareByDescending<TrackAffinity> { it.contextualScore }
                    .thenByDescending { it.playCount }
                    .thenByDescending { it.latestTimestampMs }
            )

        val artistScoreByNorm = rankedArtists.associate { it.normalizedName to it.totalScore }
        val trackScoreByKey = trackMap.values.associate { it.key to it.baseScore }

        return AffinitySnapshot(
            rankedArtists = rankedArtists,
            rankedFamiliarTracks = rankedFamiliar,
            contextualFamiliarTracks = contextualFamiliar,
            artistScoreByNormName = artistScoreByNorm,
            trackScoreByKey = trackScoreByKey,
            genreAffinities = genreMap.toMap(),
        )
    }

    /**
     * Selects up to [maxArtists] eligible seed artists while preventing saved favorite artists
     * from starving active behavioral listening history when [maxArtists] >= 3.
     */
    fun selectSeedArtists(
        snapshot: AffinitySnapshot,
        minPlays: Int = 2,
        maxArtists: Int = 4,
    ): List<ArtistAffinity> {
        if (maxArtists <= 0 || snapshot.rankedArtists.isEmpty()) return emptyList()
        val eligible = snapshot.rankedArtists.filter { artist ->
            artist.isFavoriteArtist || artist.hasNonRecordSignal || artist.qualifyingPlayCount >= minPlays
        }
        if (eligible.isEmpty()) return emptyList()
        if (eligible.size <= maxArtists || maxArtists < 3) {
            return eligible.take(maxArtists)
        }

        val topCandidates = eligible.take(maxArtists).toMutableList()
        val nonFavBehavioral = eligible.filter {
            !it.isFavoriteArtist && (it.qualifyingPlayCount >= minPlays || it.behavioralScore > 0.0)
        }
        if (nonFavBehavioral.isNotEmpty() && topCandidates.all { it.isFavoriteArtist }) {
            val reservedSlots = maxOf(1, maxArtists / 3)
            val injected = nonFavBehavioral.take(reservedSlots)
            val retainedFavorites = topCandidates.take(maxArtists - injected.size)
            return retainedFavorites + injected
        }
        return topCandidates
    }

    /**
     * Picks the featured seed artist for "Because you listen to [Artist]" with smooth
     * cross-session rotation among the top affinity pool.
     */
    fun selectFeaturedSeedArtist(
        eligibleSeeds: List<ArtistAffinity>,
        rotationCursor: Int = 0,
        recentRotatedNorms: List<String> = emptyList(),
    ): ArtistAffinity? {
        if (eligibleSeeds.isEmpty()) return null
        if (eligibleSeeds.size == 1) return eligibleSeeds.first()
        if (rotationCursor == 0 && recentRotatedNorms.isEmpty()) {
            return eligibleSeeds.first()
        }

        val topScore = eligibleSeeds.first().totalScore
        val pool = eligibleSeeds
            .take(5)
            .filter { it.totalScore >= topScore * 0.35 }
            .ifEmpty { listOf(eligibleSeeds.first()) }
        if (pool.size == 1) return pool.first()

        var idx = rotationCursor.mod(pool.size)
        val lastNorm = recentRotatedNorms.firstOrNull()
        if (!lastNorm.isNullOrBlank() && pool[idx].normalizedName == lastNorm) {
            idx = (idx + 1).mod(pool.size)
        }
        return pool[idx]
    }

    /**
     * Selects the strongest familiar seed track for the active [currentTimeOfDay] bucket,
     * preferring tracks with online YouTube IDs when scores are close.
     */
    fun selectTopTimeBucketSeedTrack(
        snapshot: AffinitySnapshot,
        currentTimeOfDay: Int,
    ): OnlineTrack? {
        val candidates = snapshot.contextualFamiliarTracks
            .filter { it.track.title.isNotBlank() && it.track.artist.isNotBlank() }
        if (candidates.isEmpty()) return null

        val bucketMatches = candidates.filter { (it.timeBucketScores[currentTimeOfDay] ?: 0.0) > 0.0 }
        val pool = bucketMatches.ifEmpty { candidates }
        return pool.maxByOrNull { item ->
            val bucketWeight = item.timeBucketScores[currentTimeOfDay] ?: 0.0
            val ytTie = if (isYoutubeVideoId(item.track.id)) 0.15 else 0.0
            (bucketWeight * 2.0) + item.contextualScore + ytTie
        }?.track
    }
}
