package org.nov0caina.sounder.search

import java.text.Normalizer
import kotlin.math.abs

/**
 * Typo-tolerant and accent-insensitive string matcher combining diacritic normalization,
 * phonetic skeleton equivalence, and token-level Damerau-Levenshtein edit distance.
 */
object FuzzySearchMatcher {

    private val DIACRITICS_REGEX = Regex("\\p{Mn}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    /** Pre-normalized & tokenized representation shared across candidate scoring in a search pass. */
    data class PreparedQuery(
        val norm: String,
        val compact: String,
        val tokens: List<String>,
        val skeleton: String,
        val tokenSkeletons: List<String>,
    )

    /** Pre-normalized & tokenized representation cached for a searchable corpus item. */
    data class PreparedCandidate(
        val norm: String,
        val compact: String,
        val tokens: List<String>,
        val skeleton: String,
        val tokenSkeletons: List<String>,
    )

    private class EditDistanceScratch {
        var prev2 = IntArray(64)
        var prev1 = IntArray(64)
        var curr = IntArray(64)

        fun ensureCapacity(minSize: Int) {
            if (prev1.size >= minSize) return
            val newSize = maxOf(minSize, prev1.size * 2)
            prev2 = IntArray(newSize)
            prev1 = IntArray(newSize)
            curr = IntArray(newSize)
        }
    }

    private val dpScratch = ThreadLocal.withInitial { EditDistanceScratch() }

    /**
     * Normalizes text by stripping diacritics, converting to lowercase, and collapsing punctuation
     * and repeated whitespace into single spaces.
     */
    fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
        val noAccents = DIACRITICS_REGEX.replace(decomposed, "")
        val alnum = NON_ALNUM_REGEX.replace(noAccents.lowercase(), " ")
        return WHITESPACE_REGEX.replace(alnum, " ").trim()
    }

    /** Precomputes query normalizations, tokens, and phonetic skeletons once per search. */
    fun prepareQuery(query: String): PreparedQuery {
        val norm = normalize(query)
        if (norm.isEmpty()) {
            return PreparedQuery("", "", emptyList(), "", emptyList())
        }
        val compact = removeSpaces(norm)
        val tokens = splitTokens(norm)
        val skeleton = phoneticSkeletonFromNormalized(compact)
        val tokenSkeletons =
            if (compact.length >= 3) {
                tokens.map { phoneticSkeletonFromNormalized(it) }
            } else {
                emptyList()
            }
        return PreparedQuery(
            norm = norm,
            compact = compact,
            tokens = tokens,
            skeleton = skeleton,
            tokenSkeletons = tokenSkeletons,
        )
    }

    /** Precomputes candidate normalizations, tokens, and phonetic skeletons once per corpus build. */
    fun prepareCandidate(candidate: String): PreparedCandidate {
        val norm = normalize(candidate)
        if (norm.isEmpty()) {
            return PreparedCandidate("", "", emptyList(), "", emptyList())
        }
        val compact = removeSpaces(norm)
        val tokens = splitTokens(norm)
        val skeleton = phoneticSkeletonFromNormalized(compact)
        val tokenSkeletons = tokens.map { phoneticSkeletonFromNormalized(it) }
        return PreparedCandidate(
            norm = norm,
            compact = compact,
            tokens = tokens,
            skeleton = skeleton,
            tokenSkeletons = tokenSkeletons,
        )
    }

    private fun removeSpaces(norm: String): String {
        if (' ' !in norm) return norm
        val sb = StringBuilder(norm.length)
        for (i in 0 until norm.length) {
            val ch = norm[i]
            if (ch != ' ') sb.append(ch)
        }
        return sb.toString()
    }

    private fun splitTokens(norm: String): List<String> {
        if (norm.isEmpty()) return emptyList()
        if (' ' !in norm) return listOf(norm)
        val result = ArrayList<String>(4)
        var start = 0
        val len = norm.length
        while (start < len) {
            while (start < len && norm[start] == ' ') start++
            if (start >= len) break
            var end = start + 1
            while (end < len && norm[end] != ' ') end++
            result.add(norm.substring(start, end))
            start = end + 1
        }
        return result
    }

    private fun collapseConsecutiveDuplicates(src: String): String {
        val len = src.length
        if (len <= 1) return src
        var hasDup = false
        for (i in 1 until len) {
            if (src[i] == src[i - 1]) {
                hasDup = true
                break
            }
        }
        if (!hasDup) return src
        val sb = StringBuilder(len)
        var prev = '\u0000'
        for (i in 0 until len) {
            val ch = src[i]
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    /**
     * Produces a phonetic skeleton from a normalized lowercase alphanumeric string without spaces,
     * avoiding redundant Unicode normalization and chained regex passes.
     */
    internal fun phoneticSkeletonFromNormalized(normNoSpaces: String): String {
        if (normNoSpaces.isEmpty()) return ""
        val src = collapseConsecutiveDuplicates(normNoSpaces)
        val len = src.length
        val out = StringBuilder(len)

        fun appendChar(c: Char) {
            if (c == 'h' && out.isNotEmpty()) return
            if (out.isNotEmpty() && out[out.length - 1] == c) return
            out.append(c)
        }

        var i = 0
        while (i < len) {
            val c = src[i]
            when {
                c == 't' && i + 3 < len &&
                    src[i + 1] == 'i' && src[i + 2] == 'o' && src[i + 3] == 'n' -> {
                    appendChar('s')
                    appendChar('o')
                    appendChar('n')
                    i += 4
                }
                c == 's' && i + 3 < len &&
                    (src[i + 1] == 'i' || src[i + 1] == 'h') &&
                    src[i + 2] == 'o' && src[i + 3] == 'n' -> {
                    appendChar('s')
                    appendChar('o')
                    appendChar('n')
                    i += 4
                }
                (c == 's' || c == 'c') && i + 1 < len && src[i + 1] == 'h' -> {
                    appendChar('s')
                    i += 2
                }
                c == 'p' && i + 1 < len && src[i + 1] == 'h' -> {
                    appendChar('f')
                    i += 2
                }
                c == 'q' && i + 1 < len && src[i + 1] == 'u' -> {
                    appendChar('c')
                    i += 2
                }
                c == 'c' && i + 1 < len && src[i + 1] == 'k' -> {
                    appendChar('c')
                    i += 2
                }
                c == 'v' -> {
                    appendChar('b')
                    i++
                }
                c == 'z' -> {
                    appendChar('s')
                    i++
                }
                c == 'k' -> {
                    appendChar('c')
                    i++
                }
                c == 'y' -> {
                    appendChar('i')
                    i++
                }
                c == 'w' -> {
                    appendChar('u')
                    i++
                }
                else -> {
                    appendChar(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /**
     * Produces a phonetic skeleton so common bilingual/orthographic misspellings (e.g.
     * "eleveishon" vs "elevation", "bad buny" vs "bad bunny", "kendrik" vs "kendrick") match.
     */
    fun phoneticSkeleton(text: String): String =
        phoneticSkeletonFromNormalized(removeSpaces(normalize(text)))

    /**
     * Computes Damerau-Levenshtein distance allowing insertions, deletions, substitutions,
     * and adjacent character transpositions using a reusable 3-row rolling buffer.
     */
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        val lenA = a.length
        val lenB = b.length
        val scratch = dpScratch.get()!!
        scratch.ensureCapacity(lenB + 1)

        var prev2 = scratch.prev2
        var prev1 = scratch.prev1
        var curr = scratch.curr

        for (j in 0..lenB) prev1[j] = j

        for (i in 1..lenA) {
            curr[0] = i
            val aPrev = a[i - 1]
            val aPrev2 = if (i > 1) a[i - 2] else '\u0000'
            for (j in 1..lenB) {
                val bPrev = b[j - 1]
                val cost = if (aPrev == bPrev) 0 else 1
                var best = prev1[j] + 1
                val insertCost = curr[j - 1] + 1
                if (insertCost < best) best = insertCost
                val subCost = prev1[j - 1] + cost
                if (subCost < best) best = subCost
                if (i > 1 && j > 1 && aPrev == b[j - 2] && aPrev2 == bPrev) {
                    val transCost = prev2[j - 2] + cost
                    if (transCost < best) best = transCost
                }
                curr[j] = best
            }
            val swap = prev2
            prev2 = prev1
            prev1 = curr
            curr = swap
        }
        return prev1[lenB]
    }

    /**
     * Bounded Damerau-Levenshtein check returning exact distance when `<= maxDist`,
     * or `maxDist + 1` as soon as length delta or rolling row minimums exceed [maxDist].
     */
    internal fun editDistanceBounded(
        a: String,
        b: String,
        maxDist: Int,
        bLenOverride: Int = b.length,
    ): Int {
        if (maxDist < 0) return 0
        val lenA = a.length
        val lenB = bLenOverride
        if (abs(lenA - lenB) > maxDist) return maxDist + 1
        if (lenA == lenB && lenB == b.length && a == b) return 0
        if (lenA == 0) return if (lenB <= maxDist) lenB else maxDist + 1
        if (lenB == 0) return if (lenA <= maxDist) lenA else maxDist + 1

        val scratch = dpScratch.get()!!
        scratch.ensureCapacity(lenB + 1)

        var prev2 = scratch.prev2
        var prev1 = scratch.prev1
        var curr = scratch.curr

        for (j in 0..lenB) prev1[j] = j
        var prevRowMin = 0

        for (i in 1..lenA) {
            curr[0] = i
            var rowMin = i
            val aPrev = a[i - 1]
            val aPrev2 = if (i > 1) a[i - 2] else '\u0000'
            for (j in 1..lenB) {
                val bPrev = b[j - 1]
                val cost = if (aPrev == bPrev) 0 else 1
                var best = prev1[j] + 1
                val insertCost = curr[j - 1] + 1
                if (insertCost < best) best = insertCost
                val subCost = prev1[j - 1] + cost
                if (subCost < best) best = subCost
                if (i > 1 && j > 1 && aPrev == b[j - 2] && aPrev2 == bPrev) {
                    val transCost = prev2[j - 2] + cost
                    if (transCost < best) best = transCost
                }
                curr[j] = best
                if (best < rowMin) rowMin = best
            }
            if (i > 1 && minOf(rowMin, prevRowMin) > maxDist) {
                return maxDist + 1
            }
            prevRowMin = rowMin
            val swap = prev2
            prev2 = prev1
            prev1 = curr
            curr = swap
        }
        val dist = prev1[lenB]
        return if (dist <= maxDist) dist else maxDist + 1
    }

    /**
     * Returns a relevance score in `0..100` indicating how strongly [candidate] matches [query].
     * A score of `0` indicates no match; higher scores indicate closer matches.
     */
    fun scoreMatch(candidate: String, query: String): Int =
        scoreMatch(prepareCandidate(candidate), prepareQuery(query))

    /** Scores a pre-normalized [PreparedCandidate] against a pre-normalized [PreparedQuery]. */
    fun scoreMatch(candidate: PreparedCandidate, query: PreparedQuery): Int {
        val normQ = query.norm
        val normC = candidate.norm
        if (normQ.isEmpty() || normC.isEmpty()) return 0

        if (normC == normQ) return 100
        if (normC.startsWith(normQ)) return 90
        if (normC.contains(normQ)) return 80

        val compactQ = query.compact
        val compactC = candidate.compact
        if (compactC.startsWith(compactQ)) return 75
        if (compactC.contains(compactQ)) return 68

        val qTokens = query.tokens
        val cTokens = candidate.tokens
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0

        val allowFuzzy = compactQ.length >= 3
        var worstTokenScore = 100
        for (idx in qTokens.indices) {
            val qt = qTokens[idx]
            val skelQ = if (allowFuzzy && idx < query.tokenSkeletons.size) {
                query.tokenSkeletons[idx]
            } else {
                ""
            }
            val bestForToken = bestTokenScore(qt, skelQ, cTokens, candidate.tokenSkeletons, allowFuzzy)
            if (bestForToken == 0) {
                worstTokenScore = 0
                break
            }
            worstTokenScore = minOf(worstTokenScore, bestForToken)
        }
        if (worstTokenScore > 0) return worstTokenScore

        if (!allowFuzzy) return 0

        // Single/compact whole-string fallback for missing spaces (e.g. "cold play" -> "Coldplay")
        val maxCompactDist = if (compactQ.length <= 5) 1 else 2
        val compactDist = editDistanceBounded(compactQ, compactC, maxCompactDist)
        if (compactDist <= maxCompactDist) {
            return (55 - compactDist * 10).coerceAtLeast(30)
        }
        val skelQ = query.skeleton
        val skelC = candidate.skeleton
        if (skelQ.length >= 3 &&
            (skelC.contains(skelQ) || editDistanceBounded(skelQ, skelC, 1) <= 1)
        ) {
            return 45
        }

        return 0
    }

    private fun bestTokenScore(
        queryToken: String,
        skelQ: String,
        candidateTokens: List<String>,
        candidateTokenSkeletons: List<String>,
        allowFuzzy: Boolean,
    ): Int {
        val maxDist = when {
            !allowFuzzy -> 0
            queryToken.length <= 2 -> 0
            queryToken.length <= 4 -> 1
            else -> 2
        }

        var best = 0
        for (i in candidateTokens.indices) {
            val ct = candidateTokens[i]
            when {
                ct == queryToken -> return 75
                ct.startsWith(queryToken) -> best = maxOf(best, 70)
                ct.contains(queryToken) -> best = maxOf(best, 65)
                allowFuzzy -> {
                    val skelC = if (i < candidateTokenSkeletons.size) {
                        candidateTokenSkeletons[i]
                    } else {
                        phoneticSkeletonFromNormalized(ct)
                    }
                    if (skelQ.length >= 3 && skelC.isNotEmpty()) {
                        if (skelC == skelQ) {
                            best = maxOf(best, 55)
                        } else if (skelC.startsWith(skelQ)) {
                            best = maxOf(best, 50)
                        } else if (queryToken.length >= 4) {
                            val skelMax = if (skelQ.length <= 4) 1 else 2
                            val skelDist = editDistanceBounded(skelQ, skelC, skelMax)
                            if (skelDist <= skelMax) {
                                best = maxOf(best, 44 - skelDist * 5)
                            }
                        }
                    }

                    if (maxDist > 0) {
                        val directDist = editDistanceBounded(queryToken, ct, maxDist)
                        if (directDist <= maxDist) {
                            best = maxOf(best, 42 - directDist * 6)
                        } else if (ct.length > queryToken.length + 1 && queryToken.length >= 4) {
                            val prefixLen = minOf(ct.length, queryToken.length + 1)
                            val prefixDist = editDistanceBounded(queryToken, ct, maxDist, bLenOverride = prefixLen)
                            if (prefixDist <= maxDist) {
                                best = maxOf(best, 38 - prefixDist * 6)
                            }
                        }
                    }
                }
            }
        }
        return best
    }
}
