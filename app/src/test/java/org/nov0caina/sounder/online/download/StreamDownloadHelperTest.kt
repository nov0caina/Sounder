package org.nov0caina.sounder.online.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamDownloadHelperTest {

    @Test
    fun parseContentRangeTotalLength_extractsTotalSize() {
        assertEquals(3_224_268L, StreamDownloadHelper.parseContentRangeTotalLength("bytes 0-1048575/3224268"))
        assertEquals(1_048_576L, StreamDownloadHelper.parseContentRangeTotalLength("BYTES 524288-1048575/1048576"))
        assertNull(StreamDownloadHelper.parseContentRangeTotalLength("bytes 0-1023/*"))
        assertNull(StreamDownloadHelper.parseContentRangeTotalLength("bytes 0-1023/0"))
        assertNull(StreamDownloadHelper.parseContentRangeTotalLength(null))
        assertNull(StreamDownloadHelper.parseContentRangeTotalLength("invalid"))
    }

    @Test
    fun parseClenFromUrl_extractsContentLengthQueryParam() {
        assertEquals(
            3_173_208L,
            StreamDownloadHelper.parseClenFromUrl("https://rr1.googlevideo.com/videoplayback?c=IOS_PRODUCER&clen=3173208&itag=140"),
        )
        assertEquals(
            1_197_023L,
            StreamDownloadHelper.parseClenFromUrl("https://rr1.googlevideo.com/videoplayback?clen=1197023&c=VISIONOS"),
        )
        assertNull(StreamDownloadHelper.parseClenFromUrl("https://example.com/audio.opus"))
        assertNull(StreamDownloadHelper.parseClenFromUrl(null))
    }

    @Test
    fun isTransferComplete_validatesExpectedSizeWhenKnown() {
        assertFalse(StreamDownloadHelper.isTransferComplete(0L, 1000L))
        assertFalse(StreamDownloadHelper.isTransferComplete(0L, -1L))
        assertFalse(StreamDownloadHelper.isTransferComplete(999L, 1000L))
        assertTrue(StreamDownloadHelper.isTransferComplete(1000L, 1000L))
        assertTrue(StreamDownloadHelper.isTransferComplete(1024L, 1000L))
        assertTrue(StreamDownloadHelper.isTransferComplete(512L, -1L))
    }

    @Test
    fun audioExtensionForStreamUrl_mapsFormatsAccurately() {
        assertEquals("m4a", StreamDownloadHelper.audioExtensionForStreamUrl("https://rr.googlevideo.com/videoplayback?itag=140"))
        assertEquals("m4a", StreamDownloadHelper.audioExtensionForStreamUrl("https://rr.googlevideo.com/videoplayback?itag=139"))
        assertEquals("m4a", StreamDownloadHelper.audioExtensionForStreamUrl("https://rr.googlevideo.com/videoplayback?mime=audio%2Fmp4"))
        assertEquals("opus", StreamDownloadHelper.audioExtensionForStreamUrl("https://rr.googlevideo.com/videoplayback?itag=251"))
    }
}
