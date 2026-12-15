package org.nov0caina.sounder.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzySearchMatcherTest {

    @Test
    fun `exact and diacritic-free matches score highest`() {
        val exact = FuzzySearchMatcher.scoreMatch("Canción Bonita", "Canción Bonita")
        val accentless = FuzzySearchMatcher.scoreMatch("Canción Bonita", "cancion")
        assertEquals(100, exact)
        assertTrue("Accentless query should match with high score ($accentless)", accentless >= 80)
    }

    @Test
    fun `handles transposed, repeated, and omitted typo characters`() {
        assertTrue(FuzzySearchMatcher.scoreMatch("Coldplay", "coldplayy") > 0)
        assertTrue(FuzzySearchMatcher.scoreMatch("The Beatles", "beatls") > 0)
        assertTrue(FuzzySearchMatcher.scoreMatch("Kendrick Lamar", "kendrik") > 0)
        assertTrue(FuzzySearchMatcher.scoreMatch("Bad Bunny", "bad buny") > 0)
        assertTrue(FuzzySearchMatcher.scoreMatch("Elevation Worship", "eleveishon worship") > 0)
        assertTrue(FuzzySearchMatcher.scoreMatch("Metallica", "metalica") > 0)
    }

    @Test
    fun `exact matches outrank fuzzy matches and unrelated strings return zero`() {
        val exactScore = FuzzySearchMatcher.scoreMatch("Yellow", "yellow")
        val fuzzyScore = FuzzySearchMatcher.scoreMatch("Yellow", "yelow")
        val unrelatedScore = FuzzySearchMatcher.scoreMatch("Yellow", "symphony")
        assertTrue(exactScore > fuzzyScore)
        assertTrue(fuzzyScore > 0)
        assertEquals(0, unrelatedScore)
    }

    @Test
    fun `bounded affinity breaks same-tier ties without overriding exact or prefix relevance`() {
        // Exact match with zero affinity (105.0) MUST outrank prefix match with max affinity (98.8)
        val exactNoAff = SearchEngineImpl.computeLocalSearchItemScore("Me", null, "me", affinityBonus = 0)
        val prefixMaxAff = SearchEngineImpl.computeLocalSearchItemScore("Metallica", null, "me", affinityBonus = 4)
        assertTrue("Exact match ($exactNoAff) must outrank prefix+maxAffinity ($prefixMaxAff)", exactNoAff > prefixMaxAff)

        // Prefix match with max affinity (98.8) MUST outrank substring-only match with max affinity (95.8)
        val prefixNoAff = SearchEngineImpl.computeLocalSearchItemScore("Megadeth", null, "me", affinityBonus = 0)
        val substringMaxAff = SearchEngineImpl.computeLocalSearchItemScore("Remember Me", null, "me", affinityBonus = 4)
        assertTrue("Prefix ($prefixNoAff) must outrank substring+maxAffinity ($substringMaxAff)", prefixNoAff > substringMaxAff)

        // Within the exact same prefix tier, higher personal affinity (bonus=4 vs 0) breaks the tie
        assertTrue("Same-tier high affinity ($prefixMaxAff) must outrank zero affinity ($prefixNoAff)", prefixMaxAff > prefixNoAff)

        // Affinity bonus is clamped to 0..4 and never exceeds +0.8 over base score
        val clampedHigh = SearchEngineImpl.computeLocalSearchItemScore("Metallica", null, "me", affinityBonus = 99)
        assertEquals(prefixMaxAff, clampedHigh, 0.0001)
    }

    @Test
    fun `short queries skip fuzzy and phonetic passes cleanly`() {
        assertEquals(0, FuzzySearchMatcher.scoreMatch("Yellow", "xz"))
        assertEquals(0, FuzzySearchMatcher.scoreMatch("Beatles", "xz"))
        assertEquals(100, FuzzySearchMatcher.scoreMatch("Me", "me"))
        assertEquals(90, FuzzySearchMatcher.scoreMatch("Metallica", "me"))
        assertEquals(80, FuzzySearchMatcher.scoreMatch("The Beatles", "be"))
    }

    @Test
    fun `prepared query and candidate match legacy scoreMatch identically`() {
        val pairs = listOf(
            "Canción Bonita" to "cancion",
            "Elevation Worship" to "eleveishon worship",
            "Bad Bunny" to "bad buny",
            "Kendrick Lamar" to "kendrik",
            "Coldplay" to "cold play",
            "Metallica" to "metalica",
            "Symphony No. 9" to "symphony",
            "Ac/Dc - Back In Black" to "acdc back",
            "Random Track" to "zzzzzz",
        )
        for ((candidate, query) in pairs) {
            val pq = FuzzySearchMatcher.prepareQuery(query)
            val pc = FuzzySearchMatcher.prepareCandidate(candidate)
            assertEquals(
                "Prepared score mismatch for ($candidate, $query)",
                FuzzySearchMatcher.scoreMatch(candidate, query),
                FuzzySearchMatcher.scoreMatch(pc, pq),
            )
        }
    }

    @Test
    fun `phoneticSkeleton handles multi-char rules, duplicates, and silent h consistently`() {
        val samples = listOf(
            "elevation" to "elebason",
            "eleveishon" to "elebeison",
            "passion" to "pason",
            "fashion" to "fasion",
            "back" to "bac",
            "ckh" to "c",
            "hello" to "helo",
            "photo" to "foto",
            "queen" to "cen",
            "the" to "te",
            "choose" to "sose",
            "yellow" to "ielou",
            "aabbcc" to "abc",
        )
        for ((raw, expected) in samples) {
            assertEquals("Skeleton mismatch for $raw", expected, FuzzySearchMatcher.phoneticSkeleton(raw))
        }
    }

    @Test
    fun `bounded editDistance enforces length-difference pruning and rolling buffer reuse`() {
        // Length difference > maxDist returns maxDist + 1 without failing
        assertEquals(2, FuzzySearchMatcher.editDistanceBounded("ab", "abcdef", maxDist = 1))
        assertEquals(3, FuzzySearchMatcher.editDistanceBounded("short", "muchlongerstring", maxDist = 2))

        // Buffer grows and shrinks cleanly across repeated calls of varying lengths
        assertEquals(1, FuzzySearchMatcher.editDistance("ca", "ac"))
        assertEquals(
            3,
            FuzzySearchMatcher.editDistance(
                "supercalifragilisticexpialidocious",
                "supercalifragilisticxxxxalidocious",
            ),
        )
        assertEquals(2, FuzzySearchMatcher.editDistance("kitten", "sittin"))
        assertEquals(1, FuzzySearchMatcher.editDistanceBounded("metalica", "metallica", maxDist = 2))
    }
}
