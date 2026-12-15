package org.nov0caina.sounder.online.recommendation

import kotlin.math.floor
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionFilter
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.SongMatcher

/**
 * Pure helper that weaves ~70% canonical category/mood discovery items with ~30% compatible
 * user-affine in-genre items without ever leaking off-genre or excluded entries.
 */
object CategoryPersonalizationBlender {

    fun isChristianCategory(categoryTitle: String, categoryApiQuery: String): Boolean {
        val combined = "$categoryTitle $categoryApiQuery".lowercase()
        return combined.contains("christian") ||
            combined.contains("worship") ||
            combined.contains("cristian") ||
            combined.contains("alabanza") ||
            combined.contains("gospel")
    }

    private fun categoryGenreKeywords(categoryTitle: String, categoryApiQuery: String): Set<String> {
        val lower = "$categoryTitle $categoryApiQuery".lowercase()
        return when {
            isChristianCategory(categoryTitle, categoryApiQuery) ->
                setOf("christian", "worship", "gospel", "cristian", "alabanza", "ccm")
            lower.contains("k-pop") || lower.contains("kpop") ->
                setOf("k-pop", "kpop", "korean")
            lower.contains("indie") ->
                setOf("indie", "alternative", "shoegaze", "folk", "dream pop", "rock")
            lower.contains("metal") ->
                setOf("metal", "heavy metal", "metalcore", "thrash", "hard rock", "rock")
            lower.contains("rock") ->
                setOf("rock", "alternative", "punk", "grunge", "classic rock", "metal", "indie")
            lower.contains("hip-hop") || lower.contains("hip hop") || lower.contains("rap") ->
                setOf("hip hop", "hip-hop", "rap", "trap", "urban")
            lower.contains("electronic") || lower.contains("edm") || lower.contains("dance") ->
                setOf("electronic", "edm", "dance", "house", "techno", "synth", "trance")
            lower.contains("jazz") || lower.contains("blues") ->
                setOf("jazz", "blues", "swing", "bossa")
            lower.contains("latin") || lower.contains("reggaeton") ->
                setOf("latin", "reggaeton", "salsa", "bachata", "cumbia", "urbano", "merengue", "dembow", "tropical")
            lower.contains("classical") ->
                setOf("classical", "clasic", "symphony", "orchestra", "piano", "baroque", "chamber")
            lower.contains("r&b") || lower.contains("rnb") || lower.contains("soul") ->
                setOf("r&b", "rnb", "soul", "neo soul", "motown", "funk")
            lower.contains("pop") ->
                setOf("pop", "electropop", "synth pop", "dance pop", "latin pop")
            lower.contains("workout") ->
                setOf("rock", "metal", "hip hop", "rap", "electronic", "dance", "pop", "reggaeton", "latin", "workout", "fitness")
            lower.contains("focus") ->
                setOf("classical", "jazz", "ambient", "instrumental", "lofi", "electronic", "indie", "focus", "soundtrack")
            lower.contains("party") ->
                setOf("pop", "dance", "electronic", "reggaeton", "latin", "hip hop", "k-pop", "funk", "party")
            lower.contains("chill") ->
                setOf("indie", "r&b", "soul", "jazz", "ambient", "lofi", "acoustic", "chill", "folk")
            else -> emptySet()
        }
    }

    private fun isActivityMood(categoryApiQuery: String): Boolean {
        val norm = categoryApiQuery.trim().lowercase()
        return norm == "workout" || norm == "focus" || norm == "party" || norm == "chill"
    }

    /**
     * Selects up to [maxSeeds] user-affine artists compatible with the active Category/Mood so
     * personal recommendations enhance the genre rather than overriding it.
     *
     * Supports streaming histories that lack ID3 genre tags (`PlaybackRecord.genre == null`) by
     * matching against [canonicalResult], [canonicalAnchorNorms], and 1-hop [relatedArtistNormsBySeedNorm]
     * overlap against the category roster.
     */
    fun selectCompatibleSeeds(
        snapshot: AffinitySnapshot,
        categoryTitle: String,
        categoryApiQuery: String,
        canonicalResult: OnlineSearchResult,
        maxSeeds: Int = 2,
        canonicalAnchorNorms: Set<String> = InnerTubeClient.categoryCanonicalAnchorNames(categoryApiQuery),
        relatedArtistNormsBySeedNorm: Map<String, Set<String>> = emptyMap(),
    ): List<ArtistAffinity> {
        if (maxSeeds <= 0 || snapshot.rankedArtists.isEmpty()) return emptyList()

        val isChristian = isChristianCategory(categoryTitle, categoryApiQuery)
        val keywords = categoryGenreKeywords(categoryTitle, categoryApiQuery)
        val activityMood = isActivityMood(categoryApiQuery)

        val canonicalArtistIds = HashSet<String>()
        val canonicalArtistNorms = HashSet<String>()
        for (artist in canonicalResult.artists) {
            if (artist.id.isNotBlank()) canonicalArtistIds.add(artist.id)
            val norm = SongMatcher.normalizeArtist(artist.name)
            if (norm.isNotEmpty()) canonicalArtistNorms.add(norm)
        }
        for (track in canonicalResult.tracks) {
            track.artistId?.takeIf { it.isNotBlank() }?.let(canonicalArtistIds::add)
            for ((credit, _) in OnDeviceAffinityEngine.splitArtistCredits(track.artist)) {
                val norm = SongMatcher.normalizeArtist(credit)
                if (norm.isNotEmpty()) canonicalArtistNorms.add(norm)
            }
        }
        val combinedReferenceNorms = canonicalArtistNorms + canonicalAnchorNorms

        val eligible = snapshot.rankedArtists.filter { artist ->
            artist.isFavoriteArtist || artist.hasNonRecordSignal || artist.qualifyingPlayCount >= 2
        }

        val compatible = eligible.filter { artist ->
            if (InnerTubeClient.isOffGenreCategoryArtist(artist.displayName, categoryApiQuery)) {
                return@filter false
            }
            if (isChristian && InnerTubeClient.isChristianSecularArtistBlocked(artist.displayName)) {
                return@filter false
            }
            val inCanonical = (artist.artistId != null && artist.artistId in canonicalArtistIds) ||
                artist.normalizedName in canonicalArtistNorms
            val inAnchorRoster = !isChristian && artist.normalizedName in canonicalAnchorNorms
            val genreMatches = keywords.isNotEmpty() && artist.genres.any { g ->
                val gl = g.lowercase()
                keywords.any { kw -> gl.contains(kw) || kw.contains(gl) }
            }
            val graphOverlap = if (!isChristian) {
                val neighbors = relatedArtistNormsBySeedNorm[artist.normalizedName].orEmpty()
                neighbors.count { it in combinedReferenceNorms } >= 2
            } else {
                false
            }
            inCanonical || inAnchorRoster || genreMatches || graphOverlap
        }

        if (compatible.isNotEmpty()) {
            return compatible.take(maxSeeds)
        }

        // For non-genre activity moods (Workout/Focus/Party/Chill), when local records lack ID3
        // genre tags, allow top behavioral seeds as long as no genre boundary exists.
        if (activityMood && !isChristian) {
            return eligible
                .filter { it.topSeedTracks.isNotEmpty() }
                .take(maxSeeds)
        }
        return emptyList()
    }

    /**
     * Blends ~70% canonical category catalog results with ~30% user-affine personal tracks and
     * artists while preserving the top 2 canonical anchors, deduplicating across pools, capping
     * personal tracks per primary artist, and enforcing exclusions and Christian boundaries.
     */
    fun blendCategoryResults(
        canonical: OnlineSearchResult,
        personalTracks: List<OnlineTrack>,
        personalArtists: List<OnlineArtistSummary>,
        isChristianCategory: Boolean = false,
        categoryApiQuery: String = "",
        exclusionFilter: RecommendationExclusionFilter = RecommendationExclusionFilter.EMPTY,
        maxPersonalShare: Double = 0.30,
        maxTracksPerPersonalArtist: Int = 2,
    ): OnlineSearchResult {
        fun isTrackAllowed(track: OnlineTrack): Boolean {
            if (track.id.isBlank() || track.title.isBlank()) return false
            if (exclusionFilter.isTrackExcluded(track)) return false
            if (isChristianCategory && InnerTubeClient.isChristianSecularArtistBlocked(track.artist)) {
                return false
            }
            if (categoryApiQuery.isNotBlank() && InnerTubeClient.isOffGenreCategoryTrack(track, categoryApiQuery)) {
                return false
            }
            return true
        }

        fun isArtistAllowed(artist: OnlineArtistSummary): Boolean {
            if (artist.id.isBlank() || artist.name.isBlank()) return false
            if (exclusionFilter.isArtistExcluded(artist.id, artist.name)) return false
            if (isChristianCategory && InnerTubeClient.isChristianSecularArtistBlocked(artist.name)) {
                return false
            }
            if (categoryApiQuery.isNotBlank() && InnerTubeClient.isOffGenreCategoryArtist(artist.name, categoryApiQuery)) {
                return false
            }
            return true
        }

        val cleanCanonicalTracks = canonical.tracks.filter(::isTrackAllowed)
        val cleanCanonicalArtists = canonical.artists.filter(::isArtistAllowed)

        val canonicalTrackIds = cleanCanonicalTracks.map { it.id }.toHashSet()
        val canonicalTrackKeys = cleanCanonicalTracks.map {
            OnDeviceAffinityEngine.trackAffinityKey(it.title, it.artist)
        }.toHashSet()

        val filteredPersonalTracks = mutableListOf<OnlineTrack>()
        val seenPersonalTrackIds = HashSet<String>()
        val seenPersonalTrackKeys = HashSet<String>()
        val personalPerArtistCounts = HashMap<String, Int>()
        for (track in personalTracks) {
            if (!isTrackAllowed(track)) continue
            if (track.id in canonicalTrackIds) continue
            val key = OnDeviceAffinityEngine.trackAffinityKey(track.title, track.artist)
            if (key in canonicalTrackKeys) continue
            if (!seenPersonalTrackIds.add(track.id) || !seenPersonalTrackKeys.add(key)) continue

            val primaryArtist = OnDeviceAffinityEngine.splitArtistCredits(track.artist)
                .firstOrNull()?.first ?: track.artist
            val artistKey = SongMatcher.normalizeArtist(primaryArtist)
            val usedCount = personalPerArtistCounts[artistKey] ?: 0
            if (artistKey.isNotEmpty() && usedCount >= maxTracksPerPersonalArtist) continue
            if (artistKey.isNotEmpty()) {
                personalPerArtistCounts[artistKey] = usedCount + 1
            }
            filteredPersonalTracks.add(track)
        }

        val canonicalArtistIds = cleanCanonicalArtists.map { it.id }.toHashSet()
        val canonicalArtistNorms = cleanCanonicalArtists.map { SongMatcher.normalizeArtist(it.name) }.toHashSet()
        val filteredPersonalArtists = mutableListOf<OnlineArtistSummary>()
        val seenPersonalArtistIds = HashSet<String>()
        val seenPersonalArtistNorms = HashSet<String>()
        for (artist in personalArtists) {
            if (!isArtistAllowed(artist)) continue
            if (artist.id in canonicalArtistIds) continue
            val norm = SongMatcher.normalizeArtist(artist.name)
            if (norm.isNotEmpty() && norm in canonicalArtistNorms) continue
            if (!seenPersonalArtistIds.add(artist.id)) continue
            if (norm.isNotEmpty() && !seenPersonalArtistNorms.add(norm)) continue
            filteredPersonalArtists.add(artist)
        }

        val blendedTracks = weave7030(
            canonical = cleanCanonicalTracks,
            personal = filteredPersonalTracks,
            maxPersonalShare = maxPersonalShare,
        )
        val blendedArtists = weave7030(
            canonical = cleanCanonicalArtists,
            personal = filteredPersonalArtists,
            maxPersonalShare = maxPersonalShare,
        )
        return OnlineSearchResult(
            artists = blendedArtists,
            tracks = blendedTracks,
        )
    }

    private fun <T> weave7030(
        canonical: List<T>,
        personal: List<T>,
        maxPersonalShare: Double,
    ): List<T> {
        if (personal.isEmpty() || canonical.size < 3) return canonical
        val clampedShare = maxPersonalShare.coerceIn(0.05, 0.45)
        val maxPersonalCount = floor((canonical.size * clampedShare) / (1.0 - clampedShare))
            .toInt()
            .coerceAtLeast(1)
            .coerceAtMost(personal.size)

        val result = ArrayList<T>(canonical.size + maxPersonalCount)
        var catIdx = 0
        var userIdx = 0

        // Preserve top 2 canonical anchors untouched so category identity stays strong
        while (catIdx < 2 && catIdx < canonical.size) {
            result.add(canonical[catIdx++])
        }

        // Weave [user, cat, cat, ...] keeping ~30% personal density
        while (catIdx < canonical.size) {
            if (userIdx < maxPersonalCount) {
                result.add(personal[userIdx++])
            }
            var step = 0
            while (step < 2 && catIdx < canonical.size) {
                result.add(canonical[catIdx++])
                step++
            }
        }
        return result
    }
}
