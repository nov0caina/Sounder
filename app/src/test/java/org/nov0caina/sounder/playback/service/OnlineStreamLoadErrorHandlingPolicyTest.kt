package org.nov0caina.sounder.playback.service

import android.net.TestUri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.nov0caina.sounder.online.innertube.InnerTubeClient

@OptIn(UnstableApi::class)
class OnlineStreamLoadErrorHandlingPolicyTest {

    private fun httpStatusException(code: Int): HttpDataSource.InvalidResponseCodeException =
        HttpDataSource.InvalidResponseCodeException(
            code,
            "HTTP $code",
            null,
            emptyMap(),
            DataSpec(TestUri.parse("https://rr.googlevideo.com/videoplayback")),
            ByteArray(0),
        )

    @Test
    fun retryDelayMsFor_failsFastOnExpiredBlockedOrTimeoutErrors() {
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(httpStatusException(403), 1))
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(httpStatusException(404), 1))
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(httpStatusException(410), 1))
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(SocketTimeoutException("timeout"), 1))
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(FileNotFoundException("missing"), 1))
        assertEquals(
            C.TIME_UNSET,
            OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(
                ParserException.createForMalformedContainer("bad", null),
                1,
            ),
        )
    }

    @Test
    fun retryDelayMsFor_allowsSingleShortRetryForTransientNetworkErrors() {
        assertEquals(
            OnlineStreamLoadErrorHandlingPolicy.TRANSIENT_RETRY_DELAY_MS,
            OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(httpStatusException(503), 1),
        )
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(httpStatusException(503), 2))
        assertEquals(
            OnlineStreamLoadErrorHandlingPolicy.TRANSIENT_RETRY_DELAY_MS,
            OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(IOException("reset by peer"), 1),
        )
        assertEquals(C.TIME_UNSET, OnlineStreamLoadErrorHandlingPolicy.retryDelayMsFor(IOException("reset by peer"), 2))
    }

    @Test
    fun streamClientAndUserAgentDetection_matchesInnerTubeClientParameter() {
        val visionOsUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=VISIONOS&expire=9999999999"
        val iosProducerUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=IOS_PRODUCER&expire=9999999999"
        val iosUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=IOS&expire=9999999999"
        val tvUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=TVHTML5_SIMPLY_EMBEDDED_PLAYER&expire=9999999999"
        val androidUrl = "https://rr1---sn.googlevideo.com/videoplayback?c=ANDROID&expire=9999999999"
        val unknownUrl = "https://cdn.example.com/audio.m4a"

        assertEquals(InnerTubeClient.Companion.StreamClient.VISIONOS, InnerTubeClient.detectStreamClient(visionOsUrl))
        assertEquals(InnerTubeClient.VISIONOS_USER_AGENT, InnerTubeClient.userAgentForStreamUri(visionOsUrl))

        assertEquals(InnerTubeClient.Companion.StreamClient.IOS_PRODUCER, InnerTubeClient.detectStreamClient(iosProducerUrl))
        assertEquals(InnerTubeClient.IOS_PRODUCER_USER_AGENT, InnerTubeClient.userAgentForStreamUri(iosProducerUrl))

        assertEquals(InnerTubeClient.Companion.StreamClient.IOS, InnerTubeClient.detectStreamClient(iosUrl))
        assertEquals(InnerTubeClient.IOS_USER_AGENT, InnerTubeClient.userAgentForStreamUri(iosUrl))

        assertEquals(InnerTubeClient.Companion.StreamClient.TV, InnerTubeClient.detectStreamClient(tvUrl))
        assertEquals(InnerTubeClient.TV_USER_AGENT, InnerTubeClient.userAgentForStreamUri(tvUrl))

        assertEquals(InnerTubeClient.Companion.StreamClient.ANDROID, InnerTubeClient.detectStreamClient(androidUrl))
        assertEquals(InnerTubeClient.ANDROID_USER_AGENT, InnerTubeClient.userAgentForStreamUri(androidUrl))

        assertNull(InnerTubeClient.detectStreamClient(unknownUrl))
        assertEquals(InnerTubeClient.ANDROID_USER_AGENT, InnerTubeClient.userAgentForStreamUri(unknownUrl))
    }
}
