/*
 * Copyright (c) 2023 Auxio Project
 * NamingTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.oxycblt.musikr.tag.interpret

import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Interpretation
import org.oxycblt.musikr.fs.AddedMs
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.File
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.metadata.Properties
import org.oxycblt.musikr.pipeline.RawSong
import org.oxycblt.musikr.tag.Name
import org.oxycblt.musikr.tag.Placeholder
import org.oxycblt.musikr.tag.Token
import org.oxycblt.musikr.tag.parse.ParsedTags

class NamingTest {
    @Test
    fun name_simple_withoutPunct() {
        val name = Naming.simple().name("Loveless", null)
        assertEquals("Loveless", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        assertEquals("Loveless", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_simple_withPunct() {
        val name = Naming.simple().name("alt-J", null)
        assertEquals("alt-J", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        assertEquals("altJ", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_simple_oopsAllPunct() {
        val name = Naming.simple().name("!!!", null)
        assertEquals("!!!", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        assertEquals("!!!", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_simple_spacedPunct() {
        val name = Naming.simple().name("& Yet & Yet", null)
        assertEquals("& Yet & Yet", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Yet  Yet", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
    }

    @Test
    fun name_simple_withSort() {
        val name = Naming.simple().name("The Smile", "Smile")
        assertEquals("The Smile", name.raw)
        assertEquals("Smile", name.sort)
        val only = name.tokens.single()
        assertEquals("Smile", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withoutNumerics() {
        val name = Naming.intelligent().name("Loveless", null)
        assertEquals("Loveless", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        assertEquals("Loveless", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withSpacedStartNumerics() {
        val name = Naming.intelligent().name("15 Step", null)
        assertEquals("15 Step", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("15", first.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, first.type)
        val second = name.tokens[1]
        assertEquals("Step", second.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, second.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withPackedStartNumerics() {
        val name = Naming.intelligent().name("23Kid", null)
        assertEquals("23Kid", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("23", first.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, first.type)
        val second = name.tokens[1]
        assertEquals("Kid", second.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, second.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withSpacedMiddleNumerics() {
        val name = Naming.intelligent().name("Foo 1 2 Bar", null)
        assertEquals("Foo 1 2 Bar", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Foo", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
        val second = name.tokens[1]
        assertEquals("1", second.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, second.type)
        val third = name.tokens[2]
        assertEquals(" ", third.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, third.type)
        val fourth = name.tokens[3]
        assertEquals("2", fourth.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, fourth.type)
        val fifth = name.tokens[4]
        assertEquals("Bar", fifth.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, fifth.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withPackedMiddleNumerics() {
        val name = Naming.intelligent().name("Foo12Bar", null)
        assertEquals("Foo12Bar", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Foo", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
        val second = name.tokens[1]
        assertEquals("12", second.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, second.type)
        val third = name.tokens[2]
        assertEquals("Bar", third.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, third.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withSpacedEndNumerics() {
        val name = Naming.intelligent().name("Foo 1", null)
        assertEquals("Foo 1", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Foo", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
        val second = name.tokens[1]
        assertEquals("1", second.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, second.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withoutArticle_withPackedEndNumerics() {
        val name = Naming.intelligent().name("Error404", null)
        assertEquals("Error404", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Error", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
        val second = name.tokens[1]
        assertEquals("404", second.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, second.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withThe_withoutNumerics() {
        val name = Naming.intelligent().name("The National Anthem", null)
        assertEquals("The National Anthem", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("National Anthem", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withAn_withoutNumerics() {
        val name = Naming.intelligent().name("An Eagle in Your Mind", null)
        assertEquals("An Eagle in Your Mind", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Eagle in Your Mind", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
    }

    @Test
    fun name_intelligent_withoutPunct_withA_withoutNumerics() {
        val name = Naming.intelligent().name("A Song For Our Fathers", null)
        assertEquals("A Song For Our Fathers", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Song For Our Fathers", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
    }

    @Test
    fun name_intelligent_withPunct_withoutArticle_withoutNumerics() {
        val name = Naming.intelligent().name("alt-J", null)
        assertEquals("alt-J", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        // Punctuation is replaced with spaces to create token boundaries
        assertEquals("alt J", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_intelligent_oopsAllPunct_withoutArticle_withoutNumerics() {
        val name = Naming.intelligent().name("!!!", null)
        assertEquals("!!!", name.raw)
        assertEquals(null, name.sort)
        val only = name.tokens.single()
        assertEquals("!!!", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_intelligent_withoutPunct_shortArticle_withNumerics() {
        val name = Naming.intelligent().name("the 1", null)
        assertEquals("the 1", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("1", first.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, first.type)
    }

    @Test
    fun name_intelligent_spacedPunct_withoutArticle_withoutNumerics() {
        val name = Naming.intelligent().name("& Yet & Yet", null)
        assertEquals("& Yet & Yet", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        // Punctuation is replaced with spaces, so each & becomes a space
        assertEquals("Yet   Yet", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
    }

    @Test
    fun name_intelligent_withPunct_withoutArticle_withNumerics() {
        val name = Naming.intelligent().name("Design : 2 : 3", null)
        assertEquals("Design : 2 : 3", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("Design", first.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, first.type)
        val second = name.tokens[1]
        assertEquals("2", second.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, second.type)
        val third = name.tokens[2]
        // Punctuation is replaced with spaces, so : becomes a space
        assertEquals("   ", third.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, third.type)
        val fourth = name.tokens[3]
        assertEquals("3", fourth.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, fourth.type)
    }

    @Test
    fun name_intelligent_oopsAllPunct_withoutArticle_oopsAllNumerics() {
        val name = Naming.intelligent().name("2 + 2 = 5", null)
        assertEquals("2 + 2 = 5", name.raw)
        assertEquals(null, name.sort)
        val first = name.tokens[0]
        assertEquals("2", first.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, first.type)
        val second = name.tokens[1]
        // Punctuation is replaced with spaces, so + becomes a space
        assertEquals("   ", second.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, second.type)
        val third = name.tokens[2]
        assertEquals("2", third.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, third.type)
        val fourth = name.tokens[3]
        // Punctuation is replaced with spaces, so = becomes a space
        assertEquals("   ", fourth.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, fourth.type)
        val fifth = name.tokens[4]
        assertEquals("5", fifth.collationKey.sourceString)
        assertEquals(Token.Type.NUMERIC, fifth.type)
    }

    @Test
    fun name_intelligent_withSort() {
        val name = Naming.intelligent().name("The Smile", "Smile")
        assertEquals("The Smile", name.raw)
        assertEquals("Smile", name.sort)
        val only = name.tokens.single()
        assertEquals("Smile", only.collationKey.sourceString)
        assertEquals(Token.Type.LEXICOGRAPHIC, only.type)
    }

    @Test
    fun name_equals_simple() {
        val a = Naming.simple().name("The Same", "Same")
        val b = Naming.simple().name("The Same", "Same")
        assertEquals(a, b)
    }

    @Test
    fun name_equals_differentSort() {
        val a = Naming.simple().name("The Same", "Same")
        val b = Naming.simple().name("The Same", null)
        assertNotEquals(a, b)
        assertNotEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun name_equals_intelligent_differentTokens() {
        val a = Naming.intelligent().name("The Same", "Same")
        val b = Naming.intelligent().name("Same", "Same")
        assertNotEquals(a, b)
        assertNotEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun name_compareTo_simple_withoutSort_withoutArticle_withoutNumeric() {
        val a = Naming.simple().name("A", null)
        val b = Naming.simple().name("B", null)
        assertEquals(-1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_simple_withoutSort_withArticle_withoutNumeric() {
        val a = Naming.simple().name("A Brain in a Bottle", null)
        val b = Naming.simple().name("Acid Rain", null)
        val c = Naming.simple().name("Boralis / Contrastellar", null)
        val d = Naming.simple().name("Breathe In", null)
        assertEquals(-1, a.compareTo(b))
        assertEquals(-1, a.compareTo(c))
        assertEquals(-1, a.compareTo(d))
    }

    @Test
    fun name_compareTo_simple_withSort_withoutArticle_withNumeric() {
        val a = Naming.simple().name("15 Step", null)
        val b = Naming.simple().name("128 Harps", null)
        val c = Naming.simple().name("1969", null)
        assertEquals(1, a.compareTo(b))
        assertEquals(-1, a.compareTo(c))
    }

    @Test
    fun name_compareTo_simple_withPartialSort() {
        val a = Naming.simple().name("A", "C")
        val b = Naming.simple().name("B", null)
        assertEquals(1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_simple_withSort() {
        val a = Naming.simple().name("D", "A")
        val b = Naming.simple().name("C", "B")
        assertEquals(-1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_intelligent_withoutSort_withoutArticle_withoutNumeric() {
        val a = Naming.intelligent().name("A", null)
        val b = Naming.intelligent().name("B", null)
        assertEquals(-1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_intelligent_withoutSort_withArticle_withoutNumeric() {
        val a = Naming.intelligent().name("A Brain in a Bottle", null)
        val b = Naming.intelligent().name("Acid Rain", null)
        val c = Naming.intelligent().name("Boralis / Contrastellar", null)
        val d = Naming.intelligent().name("Breathe In", null)
        assertEquals(1, a.compareTo(b))
        assertEquals(1, a.compareTo(c))
        assertEquals(-1, a.compareTo(d))
    }

    @Test
    fun name_compareTo_intelligent_withoutSort_withoutArticle_withNumeric() {
        val a = Naming.intelligent().name("15 Step", null)
        val b = Naming.intelligent().name("128 Harps", null)
        val c = Naming.intelligent().name("1969", null)
        assertEquals(-1, a.compareTo(b))
        assertEquals(-1, b.compareTo(c))
        assertEquals(-2, a.compareTo(c))
    }

    @Test
    fun name_compareTo_intelligent_withHyphenatedNumbers() {
        // This test ensures hyphenated numbers like "15-9" and "15-10" are sorted correctly.
        // The hyphen should act as a token boundary, so "15-9" = [15, 9] and "15-10" = [15, 10].
        val a = Naming.intelligent().name("15-9", null)
        val b = Naming.intelligent().name("15-10", null)
        val c = Naming.intelligent().name("16-1", null)
        // 15-9 should come before 15-10 (9 < 10 in the second token)
        assertEquals(-1, a.compareTo(b))
        // 15-10 should come before 16-1 (15 < 16 in the first token)
        assertEquals(-1, b.compareTo(c))
        // 15-9 should come before 16-1 (15 < 16 in the first token)
        assertEquals(-1, a.compareTo(c))
    }

    @Test
    fun name_compareTo_intelligent_withPartialSort_withoutArticle_withoutNumeric() {
        val a = Naming.simple().name("A", "C")
        val b = Naming.simple().name("B", null)
        assertEquals(1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_intelligent_withSort_withoutArticle_withoutNumeric() {
        val a = Naming.intelligent().name("D", "A")
        val b = Naming.intelligent().name("C", "B")
        assertEquals(-1, a.compareTo(b))
    }

    @Test
    fun name_compareTo_mixed() {
        val a = Name.Unknown(Placeholder.ALBUM)
        val b = Naming.intelligent().name("A", null)
        assertEquals(-1, a.compareTo(b))
    }

    @Test
    fun name_intelligent_asciiFastPath_skipsTransliterator() {
        val calls = AtomicInteger(0)
        val naming =
            Naming.intelligent(
                object : LatinTransliterator {
                    override fun transliterate(input: String): String {
                        calls.incrementAndGet()
                        return input
                    }
                }
            )

        naming.name("The National Anthem 1999", null)
        naming.name("15 Step", null)
        assertEquals(0, calls.get())

        val transliterated = naming.name("Café Бетховен", null)
        assertEquals(1, calls.get())
        assertTrue(transliterated.tokens.isNotEmpty())
    }

    @Test
    fun threadLocalTransliterator_cachesSupportOnceAndIsolatesPerThread() {
        val supportChecks = AtomicInteger(0)
        val factoryCalls = AtomicInteger(0)
        val provider =
            ThreadLocalLatinTransliterator(
                isSupported = {
                    supportChecks.incrementAndGet()
                    true
                },
                createInstance = {
                    val id = factoryCalls.incrementAndGet()
                    val fn: (String) -> String = { value -> "$value#$id" }
                    fn
                },
            )

        assertEquals("α#1", provider.transliterate("α"))
        assertEquals("β#1", provider.transliterate("β"))

        var workerResult = ""
        var workerSecondResult = ""
        val worker = thread {
            workerResult = provider.transliterate("γ")
            workerSecondResult = provider.transliterate("δ")
        }
        worker.join()

        assertEquals("γ#2", workerResult)
        assertEquals("δ#2", workerSecondResult)
        assertEquals(1, supportChecks.get())
        assertEquals(2, factoryCalls.get())
    }

    @Test
    fun name_compareTo_tokenOrderingAndLengthTieBreak() {
        val shortPrefix = Naming.intelligent().name("Track 2", null)
        val longerSamePrefix = Naming.intelligent().name("Track 2 Beta", null)
        val later = Naming.intelligent().name("Track 10", null)

        assertTrue(shortPrefix < longerSamePrefix)
        assertTrue(longerSamePrefix > shortPrefix)
        assertTrue(shortPrefix < later)
        assertEquals(0, shortPrefix.compareTo(Naming.intelligent().name("Track 2", null)))
    }

    @Test
    fun tagInterpreter_memoizesRepeatedNamesWithinPass() {
        val nameCalls = AtomicInteger(0)
        val countingNaming =
            object : Naming() {
                private val delegate = Naming.intelligent()

                override fun name(raw: String, sort: String?): Name.Known {
                    nameCalls.incrementAndGet()
                    return delegate.name(raw, sort)
                }
            }
        val interpretation =
            Interpretation(
                naming = countingNaming,
                separators = Separators.from(""),
            )
        val interpreter = TagInterpreter.new(interpretation)
        val volume = mockk<Volume>(relaxed = true)
        val addedMs = mockk<AddedMs>(relaxed = true)
        val file1 =
            File(
                uri = mockk(relaxed = true),
                path = Path(volume, Components.parseUnix("Music/Album/song1.mp3")),
                addedMs = addedMs,
                modifiedMs = 1L,
                mimeType = "audio/mpeg",
                size = 100L,
                parent = null,
            )
        val file2 =
            File(
                uri = mockk(relaxed = true),
                path = Path(volume, Components.parseUnix("Music/Album/song2.mp3")),
                addedMs = addedMs,
                modifiedMs = 2L,
                mimeType = "audio/mpeg",
                size = 100L,
                parent = null,
            )

        val tags1 =
            ParsedTags(
                name = "Song 1",
                durationMs = 180_000L,
                albumName = "Shared Album",
                artistNames = listOf("Shared Artist"),
                genreNames = listOf("Rock"),
            )
        val tags2 =
            ParsedTags(
                name = "Song 2",
                durationMs = 180_000L,
                albumName = "Shared Album",
                artistNames = listOf("Shared Artist"),
                genreNames = listOf("Rock"),
            )

        val pre1 = interpreter.interpret(RawSong(file1, Properties("audio/mpeg", 1000L, 128, 44100), tags1, null, 1L))
        val pre2 = interpreter.interpret(RawSong(file2, Properties("audio/mpeg", 1000L, 128, 44100), tags2, null, 2L))

        assertSame(pre1.preAlbum.name, pre2.preAlbum.name)
        assertSame(pre1.preArtists.single().name, pre2.preArtists.single().name)
        assertSame(pre1.preGenres.single().name, pre2.preGenres.single().name)
        // First song parses Song 1 + Shared Album + Shared Artist + Rock (4);
        // Second song only parses Song 2 (1).
        assertEquals(5, nameCalls.get())
    }
}
