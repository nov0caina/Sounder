package org.nov0caina.sounder.online.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsFileParserTest {

    @Test
    fun `parses standard lyricsfile YAML with word sync and ignores nested words`() {
        val yaml = """
            version: '1.0'
            metadata:
              title: Rosetta Stoned
              artist: Tool
              album: 10,000 Days
              duration_ms: 671000
              instrumental: false
              language: en
            lines:
            - text: Alrighty then, picture this, if you will
              start_ms: 9390
              end_ms: 17240
              words:
              - text: 'Alrighty '
                start_ms: 9390
              - text: 'then, '
                start_ms: 10380
            - text: '10 to 2 a.m., X, Yogi DMT and a box of Krispy Kremes'
              start_ms: 17270
              end_ms: 20440
            plain: |-
              Fallback plain
        """.trimIndent()

        val parsed = LyricsFileParser.parse(yaml)
        assertEquals(2, parsed.size)
        assertEquals(9390L, parsed[0].timeMs)
        assertEquals("Alrighty then, picture this, if you will", parsed[0].text)
        assertEquals(17270L, parsed[1].timeMs)
        assertEquals("10 to 2 a.m., X, Yogi DMT and a box of Krispy Kremes", parsed[1].text)
    }

    @Test
    fun `handles single-quoted escaped apostrophes double-quoted escapes and empty lines`() {
        val yaml = """
            version: '1.0'
            lines:
            - text: '"Fuck me, it''s gotta be The Deadhead Chemistry'
              start_ms: 60200
            - text: ''
              start_ms: 65000
            - text: "Line with \"quotes\" and \\backslash"
              start_ms: 70500
            - start_ms: 1000
              text: Earlier out-of-order line
        """.trimIndent()

        val parsed = LyricsFileParser.parse(yaml)
        assertEquals(3, parsed.size)
        assertEquals(1000L, parsed[0].timeMs)
        assertEquals("Earlier out-of-order line", parsed[0].text)
        assertEquals(60200L, parsed[1].timeMs)
        assertEquals("\"Fuck me, it's gotta be The Deadhead Chemistry", parsed[1].text)
        assertEquals(70500L, parsed[2].timeMs)
        assertEquals("Line with \"quotes\" and \\backslash", parsed[2].text)
    }

    @Test
    fun `handles indented lines items and missing or malformed inputs`() {
        assertTrue(LyricsFileParser.parse(null).isEmpty())
        assertTrue(LyricsFileParser.parse("   ").isEmpty())
        assertTrue(LyricsFileParser.parse("metadata:\n  title: Foo").isEmpty())
        assertTrue(LyricsFileParser.parse("lines:\n- text: No timestamp").isEmpty())

        val indentedYaml = """
            lines:
              - text: Indented line
                start_ms: 4200
        """.trimIndent()
        val parsed = LyricsFileParser.parse(indentedYaml)
        assertEquals(1, parsed.size)
        assertEquals(4200L, parsed[0].timeMs)
        assertEquals("Indented line", parsed[0].text)
    }
}
