package org.nov0caina.sounder.list.adapter

import android.net.TestUri
import java.util.UUID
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

class SimpleDiffCallbackTest {

    private val diffCallback =
        object : SimpleDiffCallback<Item>() {
            override fun areContentsTheSame(oldItem: Item, newItem: Item): Boolean =
                oldItem == newItem
        }

    private fun fakeSong(uidSeed: String, title: String): Song {
        val uri = TestUri.parse("file:///Music/$uidSeed.mp3")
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
                Music.UID.fromString("uas${UUID.nameUUIDFromBytes(uidSeed.toByteArray())}")!!
            override val name = Naming.simple().name(title, null)
            override val track = 1
            override val disc: Disc? = null
            override val date: Date? = null
            override val uri = uri
            override val path = Path(Volume.ThirdParty(uri), Components.parseUnix("Music/$uidSeed.mp3"))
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
    fun `areItemsTheSame compares Music instances strictly by UID`() {
        val oldSong = fakeSong("same-seed", "Original Title")
        val mergedSong = fakeSong("same-seed", "Updated Title")
        val otherSong = fakeSong("other-seed", "Original Title")

        assertTrue(diffCallback.areItemsTheSame(oldSong, mergedSong))
        assertFalse(diffCallback.areItemsTheSame(oldSong, otherSong))
    }

    @Test
    fun `areItemsTheSame falls back to equality for non-Music items`() {
        val h1 = BasicHeader(101)
        val h1Copy = BasicHeader(101)
        val h2 = BasicHeader(202)

        assertTrue(diffCallback.areItemsTheSame(h1, h1Copy))
        assertFalse(diffCallback.areItemsTheSame(h1, h2))
    }
}
