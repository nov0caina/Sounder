package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.R

class OnlineAlbumNavigationPolicyTest {

    @Test
    fun returnsTrueWhenPreviousDestinationIsSameArtistById() {
        assertTrue(
            shouldPopToPreviousArtist(
                previousDestinationId = R.id.online_artist_fragment,
                previousArtistId = "UC_12345",
                previousArtistName = "Rammstein",
                targetArtistId = "UC_12345",
                targetArtistName = "Rammstein",
            )
        )
    }

    @Test
    fun returnsFalseWhenPreviousDestinationIsDifferentArtistIdEvenIfNameMatches() {
        assertFalse(
            shouldPopToPreviousArtist(
                previousDestinationId = R.id.online_artist_fragment,
                previousArtistId = "UC_12345",
                previousArtistName = "Phoenix",
                targetArtistId = "UC_99999",
                targetArtistName = "Phoenix",
            )
        )
    }

    @Test
    fun fallsBackToNormalizedNameWhenEitherArtistIdIsBlank() {
        assertTrue(
            shouldPopToPreviousArtist(
                previousDestinationId = R.id.online_artist_fragment,
                previousArtistId = "UC_12345",
                previousArtistName = "  Deftones ",
                targetArtistId = "",
                targetArtistName = "deftones",
            )
        )
    }

    @Test
    fun returnsFalseWhenPreviousDestinationIsNotOnlineArtistOrEmpty() {
        assertFalse(
            shouldPopToPreviousArtist(
                previousDestinationId = R.id.home_feed_fragment,
                previousArtistId = "UC_12345",
                previousArtistName = "TOOL",
                targetArtistId = "UC_12345",
                targetArtistName = "TOOL",
            )
        )
        assertFalse(
            shouldPopToPreviousArtist(
                previousDestinationId = null,
                previousArtistId = "UC_12345",
                previousArtistName = "TOOL",
                targetArtistId = "UC_12345",
                targetArtistName = "TOOL",
            )
        )
        assertFalse(
            shouldPopToPreviousArtist(
                previousDestinationId = R.id.online_artist_fragment,
                previousArtistId = "",
                previousArtistName = "",
                targetArtistId = "",
                targetArtistName = "",
            )
        )
    }
}
