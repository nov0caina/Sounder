package org.nov0caina.sounder.online.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.LrcLine
import org.nov0caina.sounder.online.model.LyricsResult

class LyricsMatcherTest {

    @Test
    fun `normalizes multilingual Latin accents Cyrillic CJK and apostrophes`() {
        assertEquals(LyricsMatcher.normalize("Canción Animal"), LyricsMatcher.normalize("Cancion Animal"))
        assertEquals(LyricsMatcher.normalize("Don't Stop Me Now"), LyricsMatcher.normalize("Dont Stop Me Now"))
        assertEquals("группа крови", LyricsMatcher.normalize("Группа Крови!"))
        assertEquals("夜に駆ける", LyricsMatcher.normalize("夜に駆ける"))
    }

    @Test
    fun `matches multi-artist strings and rejects substring false positives`() {
        assertTrue(LyricsMatcher.matchArtist("TOOL", "TOOL;Tool") > 0.9)
        assertTrue(LyricsMatcher.matchArtist("The Beatles", "Beatles") >= 0.9)
        assertTrue(LyricsMatcher.matchArtist("Bad Bunny, Feid", "Bad Bunny") >= 0.9)
        assertTrue(LyricsMatcher.matchArtist("Simon & Garfunkel", "Simon & Garfunkel") == 1.0)

        assertEquals(0.0, LyricsMatcher.matchArtist("TOOL", "Toolbox"), 0.001)
        assertEquals(0.0, LyricsMatcher.matchArtist("Queen", "Queens of the Stone Age"), 0.001)
        assertEquals(0.0, LyricsMatcher.matchArtist("Tool", "A Perfect Circle"), 0.001)
    }

    @Test
    fun `validates short exact titles vs combined titles and release suffixes`() {
        assertEquals(0.0, LyricsMatcher.matchTitle("One", "One More Time"), 0.001)
        assertEquals(0.0, LyricsMatcher.matchTitle("Rosetta Stoned", "Lost Keys (Blame Hofmann) / Rosetta Stoned"), 0.001)

        assertTrue(LyricsMatcher.matchTitle("Bohemian Rhapsody", "Bohemian Rhapsody - 2011 Remaster") == 1.0)
        assertTrue(LyricsMatcher.matchTitle("Smells Like Teen Spirit", "Smells Like Teen Spirit (Remastered)") == 1.0)
        assertTrue(LyricsMatcher.matchTitle("Master of Puppets", "Master Of Puppets Remastered") >= 0.75)
    }

    @Test
    fun `enforces flexible duration tolerance boundaries`() {
        // 120s track -> ±15s floor
        assertTrue(LyricsMatcher.isDurationCompatible(120, 135.0))
        assertFalse(LyricsMatcher.isDurationCompatible(120, 136.0))

        // 180s track -> ±18s (10%)
        assertTrue(LyricsMatcher.isDurationCompatible(180, 198.0))
        assertFalse(LyricsMatcher.isDurationCompatible(180, 199.0))

        // 671s track (Rosetta Stoned) -> ±30s cap
        assertTrue(LyricsMatcher.isDurationCompatible(671, 674.0))
        assertTrue(LyricsMatcher.isDurationCompatible(671, 700.0))
        assertFalse(LyricsMatcher.isDurationCompatible(671, 741.0))
        assertFalse(LyricsMatcher.isDurationCompatible(671, 832.0))
        assertFalse(LyricsMatcher.isDurationCompatible(671, 226.0))
    }

    @Test
    fun `detects timestamp overflow and legacy sync anomalies without false positives`() {
        // Overflow: timestamps run past track end + 20s -> rejected
        val overflowCandidate = LyricsCandidate(
            trackName = "Short Song",
            artistName = "Artist",
            albumName = "Album",
            durationSeconds = 120.0,
            result = LyricsResult(
                syncedLyrics = listOf(
                    LrcLine(5_000L, "Start"),
                    LrcLine(145_000L, "Way past end")
                )
            )
        )
        val overflowEval = LyricsMatcher.evaluate(overflowCandidate, "Short Song", "Artist", "Album", 120)
        assertFalse(overflowEval.isValid)

        // Rosetta Stoned corrupted legacy sync (02:38..03:42 inside 11:11 track) -> valid with anomaly flag
        val rosettaCorrupt = LyricsCandidate(
            trackName = "Rosetta Stoned",
            artistName = "Tool",
            albumName = "10,000 Days",
            durationSeconds = 671.0,
            result = LyricsResult(
                syncedLyrics = listOf(
                    LrcLine(158_540L, "Excuse me? Doctor?"),
                    LrcLine(222_430L, "Tell me everything.")
                )
            )
        )
        val rosettaEval = LyricsMatcher.evaluate(rosettaCorrupt, "Rosetta Stoned", "TOOL", "10,000 Days", 671)
        assertTrue(rosettaEval.isValid)
        assertTrue(rosettaEval.hasSyncAnomaly)

        // Lost Keys (226s track) with the exact same timestamps -> NOT an anomaly
        val lostKeysEval = LyricsMatcher.evaluate(
            rosettaCorrupt.copy(trackName = "Lost Keys (Blame Hofmann)", durationSeconds = 226.0),
            "Lost Keys (Blame Hofmann)",
            "TOOL",
            "10,000 Days",
            226
        )
        assertTrue(lostKeysEval.isValid)
        assertFalse(lostKeysEval.hasSyncAnomaly)

        // Free Bird (548s track with vocal section 0:24..4:40 and 4-min guitar solo outro) -> NOT an anomaly
        val freeBirdCandidate = LyricsCandidate(
            trackName = "Free Bird",
            artistName = "Lynyrd Skynyrd",
            albumName = null,
            durationSeconds = 548.0,
            result = LyricsResult(
                syncedLyrics = listOf(
                    LrcLine(24_000L, "If I leave here tomorrow"),
                    LrcLine(280_000L, "Lord knows I can't change")
                )
            )
        )
        val freeBirdEval = LyricsMatcher.evaluate(freeBirdCandidate, "Free Bird", "Lynyrd Skynyrd", null, 548)
        assertTrue(freeBirdEval.isValid)
        assertFalse(freeBirdEval.hasSyncAnomaly)
    }

    @Test
    fun `ranks exact synced lyricsfile candidate above plain distant or anomalous candidates`() {
        val anomalous = LyricsCandidate(
            trackName = "Rosetta Stoned",
            artistName = "Tool",
            albumName = "10,000 Days",
            durationSeconds = 671.0,
            result = LyricsResult(
                syncedLyrics = listOf(
                    LrcLine(158_540L, "Excuse me? Doctor?"),
                    LrcLine(222_430L, "Tell me everything.")
                )
            )
        )
        val plain = LyricsCandidate(
            trackName = "Rosetta Stoned",
            artistName = "Tool",
            albumName = "10,000 Days",
            durationSeconds = 671.0,
            result = LyricsResult(plainLyrics = "Alrighty then...")
        )
        val exactLyricsFile = LyricsCandidate(
            trackName = "Rosetta Stoned",
            artistName = "TOOL;Tool",
            albumName = "10,000 Days",
            durationSeconds = 671.0,
            result = LyricsResult(
                syncedLyrics = listOf(
                    LrcLine(9_390L, "Alrighty then, picture this, if you will"),
                    LrcLine(667_440L, "Goddamn, shit the bed!")
                )
            ),
            usedLyricsFile = true
        )

        val evalAnomalous = LyricsMatcher.evaluate(anomalous, "Rosetta Stoned", "TOOL", "10,000 Days", 671)
        val evalPlain = LyricsMatcher.evaluate(plain, "Rosetta Stoned", "TOOL", "10,000 Days", 671)
        val evalExact = LyricsMatcher.evaluate(exactLyricsFile, "Rosetta Stoned", "TOOL", "10,000 Days", 671)

        assertTrue(evalExact.score > evalPlain.score)
        assertTrue(evalPlain.score > evalAnomalous.score)
        assertFalse(evalExact.hasSyncAnomaly)
    }
}
