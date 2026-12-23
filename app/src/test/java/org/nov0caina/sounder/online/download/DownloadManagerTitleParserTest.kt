package org.nov0caina.sounder.online.download

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadManagerTitleParserTest {

    @Test
    fun stripsLeadingTrackNumberAndArtistPrefixesWhilePreservingNormalTitles() {
        assertEquals("Aerials", DownloadManager.parseDisplayTitleFromFileName("14 - Aerials", "System Of A Down"))
        assertEquals("Gangsta's Paradise", DownloadManager.parseDisplayTitleFromFileName("03 - Gangsta's Paradise", "Coolio, L.V."))
        assertEquals("Chic 'N' Stu", DownloadManager.parseDisplayTitleFromFileName("01 - Chic 'N' Stu", "System Of A Down"))
        assertEquals("Passenger", DownloadManager.parseDisplayTitleFromFileName("Deftones - Passenger", "Deftones"))
        assertEquals("Passenger", DownloadManager.parseDisplayTitleFromFileName("deftones - Passenger", "Deftones"))

        // Preserve titles that do not match DownloadWorker prefixes
        assertEquals("1999", DownloadManager.parseDisplayTitleFromFileName("1999", "Prince"))
        assertEquals("21 Guns", DownloadManager.parseDisplayTitleFromFileName("21 Guns", "Green Day"))
        assertEquals("Self-Titled", DownloadManager.parseDisplayTitleFromFileName("Self-Titled", "Artist"))
        assertEquals("Part 1 - Overture", DownloadManager.parseDisplayTitleFromFileName("Part 1 - Overture", "Composer"))
    }
}
