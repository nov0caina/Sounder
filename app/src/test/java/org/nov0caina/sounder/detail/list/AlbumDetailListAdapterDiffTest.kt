package org.nov0caina.sounder.detail.list

import android.net.TestUri
import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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

class AlbumDetailListAdapterDiffTest {

    private fun fakeSong(seed: String, title: String): Song {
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
    fun `DIFF_CALLBACK compares DiscHeader contents accurately`() {
        val d1a = DiscHeader(Disc(1, "Side A"))
        val d1aCopy = DiscHeader(Disc(1, "Side A"))
        val d1b = DiscHeader(Disc(1, "Side B"))
        val dNull = DiscHeader(null)
        val dNullCopy = DiscHeader(null)

        assertTrue(AlbumDetailListAdapter.DIFF_CALLBACK.areItemsTheSame(d1a, d1aCopy))
        assertTrue(AlbumDetailListAdapter.DIFF_CALLBACK.areContentsTheSame(d1a, d1aCopy))

        assertFalse(AlbumDetailListAdapter.DIFF_CALLBACK.areContentsTheSame(d1a, d1b))
        assertFalse(AlbumDetailListAdapter.DIFF_CALLBACK.areContentsTheSame(d1a, dNull))
        assertTrue(AlbumDetailListAdapter.DIFF_CALLBACK.areContentsTheSame(dNull, dNullCopy))
    }

    @Test
    fun `DIFF_CALLBACK handles Song UID identity and content changes`() {
        val s1 = fakeSong("t1", "Track 1")
        val s1Renamed = fakeSong("t1", "Track 1 (Remaster)")

        assertTrue(AlbumDetailListAdapter.DIFF_CALLBACK.areItemsTheSame(s1, s1Renamed))
        assertFalse(AlbumDetailListAdapter.DIFF_CALLBACK.areContentsTheSame(s1, s1Renamed))
    }
}
