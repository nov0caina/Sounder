package org.nov0caina.sounder.online.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineTrack

class OnlineAlbumSaveActionTest {

    private val summary = OnlineAlbumSummary(
        id = "MPREb_test",
        title = "Mutter",
        year = "2001",
        coverUrl = "https://img/mutter.jpg",
        artistName = "Rammstein",
        artistId = "UC_RAMMSTEIN",
    )

    private val fullDetail = OnlineAlbumDetail(
        id = "MPREb_test",
        title = "Mutter",
        artist = "Rammstein",
        year = "2001",
        coverUrl = "https://img/mutter.jpg",
        tracks = listOf(
            OnlineTrack("vid1", "Mein Herz brennt", "Rammstein", "Mutter", 279_000L, null, trackNumber = 1)
        ),
        artistId = "UC_RAMMSTEIN",
    )

    @Test
    fun toggleSaveAlbumCore_savesResolvedAlbumWhenNotSaved() = runTest {
        var saved: OnlineAlbumDetail? = null
        val result = OnlineCatalogActionViewModel.toggleSaveAlbumCore(
            album = summary,
            isSaved = { false },
            resolveDetail = { fullDetail },
            saveDetail = { saved = it },
            removeById = {},
        )

        assertEquals(true, result)
        assertEquals(fullDetail, saved)
    }

    @Test
    fun toggleSaveAlbumCore_removesWhenAlreadySavedWithoutResolvingDetail() = runTest {
        var resolveCalled = false
        var removedId: String? = null
        val result = OnlineCatalogActionViewModel.toggleSaveAlbumCore(
            album = summary,
            isSaved = { true },
            resolveDetail = {
                resolveCalled = true
                fullDetail
            },
            saveDetail = {},
            removeById = { removedId = it },
        )

        assertEquals(false, result)
        assertFalse(resolveCalled)
        assertEquals("MPREb_test", removedId)
    }

    @Test
    fun toggleSaveAlbumCore_returnsNullWhenDetailResolutionFailsOffline() = runTest {
        var saveCalled = false
        val result = OnlineCatalogActionViewModel.toggleSaveAlbumCore(
            album = summary,
            isSaved = { false },
            resolveDetail = { null },
            saveDetail = { saveCalled = true },
            removeById = {},
        )

        assertNull(result)
        assertTrue(!saveCalled)
    }
}
