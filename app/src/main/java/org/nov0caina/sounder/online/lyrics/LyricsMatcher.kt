package org.nov0caina.sounder.online.lyrics

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import org.nov0caina.sounder.online.model.LyricsResult

/**
 * Candidate lyrics record parsed from LRCLIB alongside its metadata for client-side validation.
 */
data class LyricsCandidate(
    val trackName: String,
    val artistName: String,
    val albumName: String?,
    val durationSeconds: Double?,
    val result: LyricsResult,
    val usedLyricsFile: Boolean = false
)

/**
 * Result of validating and scoring a [LyricsCandidate] against the requested track metadata.
 */
data class MatchEvaluation(
    val isValid: Boolean,
    val score: Double,
    val hasSyncAnomaly: Boolean,
    val sanitizedResult: LyricsResult
)

/**
 * Multilingual metadata, duration, and sync-timestamp validator and scorer for lyrics candidates.
 */
object LyricsMatcher {

    private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")
    private val APOSTROPHES_REGEX = Regex("['’‘`´]")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val ARTIST_SPLIT_REGEX = Regex("""(?i)\s*(?:;|,|&|/|\bfeat\.?|\bft\.?|\bwith\b|\bx\b)\s*""")
    private val RELEASE_SUFFIX_REGEX = Regex(
        """\s+-\s+(?:(?:\d{4}\s+)?remaster(?:ed)?|radio\s+edit|single\s+version|album\s+version|explicit|clean|mono|stereo|bonus\s+track|deluxe(?:\s+edition)?).*$""",
        RegexOption.IGNORE_CASE
    )

    private const val MIN_DURATION_TOLERANCE_SEC = 15.0
    private const val MAX_DURATION_TOLERANCE_SEC = 30.0
    private const val DURATION_TOLERANCE_RATIO = 0.10
    private const val SYNC_OVERFLOW_TOLERANCE_MS = 20_000L
    private const val ANOMALY_MIN_TRACK_SEC = 240
    private const val ANOMALY_MAX_END_RATIO = 0.40
    private const val ANOMALY_MAX_SPAN_RATIO = 0.15

    /**
     * Normalizes text across Latin, Cyrillic, Arabic, and CJK scripts by decomposing accents,
     * lowercasing with [Locale.ROOT], unifying apostrophes, and stripping punctuation.
     */
    fun normalize(text: String): String {
        if (text.isBlank()) return ""
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val noMarks = COMBINING_MARKS_REGEX.replace(decomposed, "")
        val lower = noMarks.lowercase(Locale.ROOT)
        val noApostrophes = APOSTROPHES_REGEX.replace(lower, "")
        return NON_ALNUM_REGEX.replace(noApostrophes, " ").trim()
    }

    /**
     * Splits a multi-artist string (e.g. `"TOOL;Tool"`, `"Bad Bunny, Feid"`) into normalized segments.
     */
    fun extractArtistSegments(rawArtist: String): List<String> {
        if (rawArtist.isBlank()) return emptyList()
        return ARTIST_SPLIT_REGEX.split(rawArtist)
            .map { segment ->
                val cleaned = if (segment.endsWith(" - Topic", ignoreCase = true)) {
                    segment.substring(0, segment.length - " - Topic".length)
                } else {
                    segment
                }
                normalize(cleaned)
            }
            .filter { it.isNotBlank() }
    }

    /**
     * Scores artist similarity in `[0.0, 1.0]`, returning `0.0` when artists do not match.
     * Never uses raw substring containment to avoid false matches like `"Tool"` vs `"Toolbox"`.
     */
    fun matchArtist(requestedArtist: String, candidateArtist: String): Double {
        val reqFull = normalize(LyricsSanitizer.cleanArtist(requestedArtist))
        val candFull = normalize(LyricsSanitizer.cleanArtist(candidateArtist))
        if (reqFull.isBlank() || candFull.isBlank()) return 0.0
        if (reqFull == candFull) return 1.0

        val reqSegments = extractArtistSegments(requestedArtist)
        val candSegments = extractArtistSegments(candidateArtist)
        if (reqSegments.isEmpty() || candSegments.isEmpty()) return 0.0

        val distinctCand = candSegments.distinct()
        if (distinctCand.size == 1 && distinctCand[0] == reqFull) return 1.0

        if (stripLeadingThe(reqFull) == stripLeadingThe(candFull)) return 0.95

        val reqPrimary = reqSegments.first()
        val candPrimary = candSegments.first()
        val exactSegmentHit = reqPrimary in candSegments ||
            candPrimary in reqSegments ||
            reqFull in candSegments ||
            candFull in reqSegments
        if (exactSegmentHit) return 0.95

        val reqNoThe = reqSegments.map(::stripLeadingThe)
        val candNoThe = candSegments.map(::stripLeadingThe)
        val noTheSegmentHit = reqNoThe.first() in candNoThe ||
            candNoThe.first() in reqNoThe ||
            stripLeadingThe(reqFull) in candNoThe ||
            stripLeadingThe(candFull) in reqNoThe
        if (noTheSegmentHit) return 0.90

        return 0.0
    }

    /**
     * Scores track title similarity in `[0.0, 1.0]`, returning `0.0` when titles are incompatible.
     * Short titles (1-2 tokens) require an exact normalized match after cleaning release/video tags.
     */
    fun matchTitle(
        requestedTitle: String,
        candidateTitle: String,
        requestedArtist: String? = null
    ): Double {
        val reqCleaned = stripReleaseSuffixes(LyricsSanitizer.cleanTitle(requestedTitle, requestedArtist))
        val candCleaned = stripReleaseSuffixes(LyricsSanitizer.cleanTitle(candidateTitle, requestedArtist))

        val reqNorm = normalize(reqCleaned)
        val candNorm = normalize(candCleaned)
        if (reqNorm.isBlank() || candNorm.isBlank()) return 0.0
        if (reqNorm == candNorm) return 1.0

        val reqTokens = reqNorm.split(' ').filter { it.isNotEmpty() }
        val candTokens = candNorm.split(' ').filter { it.isNotEmpty() }

        // Short titles require exact normalized match to prevent false positives such as
        // "One" vs "One More Time" or "Rosetta Stoned" vs "Lost Keys / Rosetta Stoned".
        if (reqTokens.size <= 2) {
            return 0.0
        }

        if (candTokens.size > reqTokens.size * 2 || reqTokens.size > candTokens.size * 2) {
            return 0.0
        }

        val reqSet = reqTokens.toSet()
        val candSet = candTokens.toSet()
        val intersection = reqSet.count { it in candSet }
        val f1 = (2.0 * intersection) / (reqSet.size + candSet.size)
        return if (f1 >= 0.75) f1 else 0.0
    }

    /**
     * Checks whether [candidateDurationSec] falls within flexible tolerance of [requestedDurationSec]:
     * `max(15s, min(30s, 10% of requestedDurationSec))`.
     */
    fun isDurationCompatible(requestedDurationSec: Int?, candidateDurationSec: Double?): Boolean {
        if (requestedDurationSec == null || requestedDurationSec <= 0) return true
        if (candidateDurationSec == null || candidateDurationSec <= 0.0) return true
        val tolerance = maxOf(
            MIN_DURATION_TOLERANCE_SEC,
            minOf(MAX_DURATION_TOLERANCE_SEC, requestedDurationSec * DURATION_TOLERANCE_RATIO)
        )
        return abs(candidateDurationSec - requestedDurationSec) <= tolerance
    }

    /**
     * Validates a [LyricsCandidate] against requested track metadata and computes a ranking score.
     */
    fun evaluate(
        candidate: LyricsCandidate,
        requestedTitle: String,
        requestedArtist: String,
        requestedAlbum: String? = null,
        requestedDurationSec: Int? = null
    ): MatchEvaluation {
        if (candidate.result.isEmpty) {
            return invalidEvaluation()
        }

        val artistScore = matchArtist(requestedArtist, candidate.artistName)
        if (artistScore <= 0.0) {
            return invalidEvaluation()
        }

        val titleScore = matchTitle(requestedTitle, candidate.trackName, requestedArtist)
        if (titleScore <= 0.0) {
            return invalidEvaluation()
        }

        if (!isDurationCompatible(requestedDurationSec, candidate.durationSeconds)) {
            return invalidEvaluation()
        }

        var hasSyncAnomaly = false
        if (candidate.result.hasSyncedLyrics && requestedDurationSec != null && requestedDurationSec > 0) {
            val durationMs = requestedDurationSec * 1000L
            val firstMs = candidate.result.syncedLyrics.first().timeMs
            val lastMs = candidate.result.syncedLyrics.last().timeMs

            if (lastMs > durationMs + SYNC_OVERFLOW_TOLERANCE_MS) {
                return invalidEvaluation()
            }

            hasSyncAnomaly = requestedDurationSec >= ANOMALY_MIN_TRACK_SEC &&
                lastMs < (durationMs * ANOMALY_MAX_END_RATIO).toLong() &&
                (lastMs - firstMs) < (durationMs * ANOMALY_MAX_SPAN_RATIO).toLong()
        }

        val durationProximityScore = if (
            requestedDurationSec != null &&
            requestedDurationSec > 0 &&
            candidate.durationSeconds != null &&
            candidate.durationSeconds > 0.0
        ) {
            val diff = abs(candidate.durationSeconds - requestedDurationSec)
            (1.0 / (1.0 + diff)) * 15.0
        } else {
            5.0
        }

        val albumBonus = if (
            !requestedAlbum.isNullOrBlank() &&
            !candidate.albumName.isNullOrBlank() &&
            normalize(requestedAlbum) == normalize(candidate.albumName)
        ) {
            5.0
        } else {
            0.0
        }

        val formatBonus = when {
            candidate.result.hasSyncedLyrics && candidate.usedLyricsFile -> 12.0
            candidate.result.hasSyncedLyrics -> 10.0
            candidate.result.hasPlainLyrics -> 4.0
            candidate.result.isInstrumental -> 2.0
            else -> 0.0
        }

        val anomalyPenalty = if (hasSyncAnomaly) 25.0 else 0.0
        val totalScore = (artistScore * 40.0) +
            (titleScore * 40.0) +
            durationProximityScore +
            albumBonus +
            formatBonus -
            anomalyPenalty

        return MatchEvaluation(
            isValid = true,
            score = totalScore,
            hasSyncAnomaly = hasSyncAnomaly,
            sanitizedResult = candidate.result
        )
    }

    private fun stripLeadingThe(normalized: String): String =
        normalized.removePrefix("the ").trim()

    private fun stripReleaseSuffixes(title: String): String =
        RELEASE_SUFFIX_REGEX.replace(title, "").trim()

    private fun invalidEvaluation(): MatchEvaluation =
        MatchEvaluation(
            isValid = false,
            score = 0.0,
            hasSyncAnomaly = false,
            sanitizedResult = LyricsResult()
        )
}
