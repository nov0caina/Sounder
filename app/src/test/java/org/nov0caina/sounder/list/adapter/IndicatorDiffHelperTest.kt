package org.nov0caina.sounder.list.adapter

import android.net.TestUri
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.list.BasicHeader
import org.nov0caina.sounder.list.Item
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.covers.Cover
import org.oxycblt.musikr.covers.CoverCollection
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.tag.Date
import org.oxycblt.musikr.tag.Disc
import org.oxycblt.musikr.tag.ReleaseType
import org.oxycblt.musikr.tag.ReplayGainAdjustment
import org.oxycblt.musikr.tag.interpret.Naming

class IndicatorDiffHelperTest {

    private fun fakeSong(seed: String, title: String = seed): Song {
        val uri = TestUri.parse("file:///Music/$seed.mp3")
        val album =
            object : Album {
                override val uid =
                    Music.UID.fromString("uaa${UUID.nameUUIDFromBytes("alb".toByteArray())}")!!
                override val name = Naming.simple().name("Album", null)
                override val songs: Collection<Song> = emptyList()
                override val dates: Date.Range? = null
                override val releaseType = ReleaseType.Album(null)
                override val covers = CoverCollection.from(emptyList())
                override val durationMs = 0L
                override val addedMs = 0L
                override val artists: List<Artist> = emptyList()
            }
        return object : Song {
            override val uid =
                Music.UID.fromString("uas${UUID.nameUUIDFromBytes(seed.toByteArray())}")!!
            override val name = Naming.simple().name(title, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(Volume.ThirdParty(uri), Components.parseUnix("Music/$seed.mp3"))
            override val format = Format.Opus
            override val size = 100L
            override val durationMs = 180_000L
            override val bitrateKbps = 320
            override val sampleRateHz = 44100
            override val replayGainAdjustment = ReplayGainAdjustment(null, null)
            override val modifiedMs = 0L
            override val addedMs = 0L
            override val cover: Cover? = null
            override val album = album
            override val artists: List<Artist> = emptyList()
            override val genres: List<Genre> = emptyList()
        }
    }

    @Test
    fun `playing indicator finds all matching positions by UID including duplicate playlist tracks`() {
        val header = BasicHeader(1)
        val songA1 = fakeSong("a", "Song A v1")
        val songA2 = fakeSong("a", "Song A v2")
        val songB = fakeSong("b", "Song B")
        val list: List<Item> = listOf(header, songA1, songB, songA2)

        val keyA = IndicatorDiffHelper.itemKey(songA1)
        val positions = IndicatorDiffHelper.findMatchingPositions(list, keyA)
        assertArrayEquals(intArrayOf(1, 3), positions)
        assertTrue(IndicatorDiffHelper.positionsStillMatchKey(list, positions, keyA))

        val reordered: List<Item> = listOf(header, songB, songA1, songA2)
        assertFalse(IndicatorDiffHelper.positionsStillMatchKey(reordered, positions, keyA))
    }

    @Test
    fun `selection indicator computes UID-only toggled positions without deep Music equality`() {
        val header = BasicHeader(1)
        val songA = fakeSong("a")
        val songACopy = fakeSong("a", "Song A Copy")
        val songB = fakeSong("b")
        val list: List<Item> = listOf(header, songA, songB, songACopy)

        val (uids1, nonMusic1) = IndicatorDiffHelper.buildSelectionKeys(setOf<Item>(songA))
        assertTrue(nonMusic1.isEmpty())
        assertEquals(
            listOf(1, 3),
            IndicatorDiffHelper.findToggledSelectionPositions(list, emptySet(), uids1),
        )

        val (uids2, _) = IndicatorDiffHelper.buildSelectionKeys(setOf<Item>(songACopy, songB))
        assertEquals(
            listOf(2),
            IndicatorDiffHelper.findToggledSelectionPositions(list, uids1, uids2),
        )

        val (uids3, _) = IndicatorDiffHelper.buildSelectionKeys(setOf<Item>(songB))
        assertEquals(
            listOf(1, 3),
            IndicatorDiffHelper.findToggledSelectionPositions(list, uids2, uids3),
        )
    }
}
