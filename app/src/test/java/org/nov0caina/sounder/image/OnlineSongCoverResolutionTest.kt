package org.nov0caina.sounder.image

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnlineSongCoverResolutionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `prefers existing local cover file over cached file and artwork url`() {
        val localFile = tempFolder.newFile("local.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val cachedFile = tempFolder.newFile("cached.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val resolved = CoverView.resolveOnlineCoverData(
            localCoverPath = localFile.absolutePath,
            cachedCoverFile = cachedFile,
            artworkUrl = "https://example.com/cover.jpg",
        )

        assertEquals(localFile, resolved)
    }

    @Test
    fun `falls back to cached cover file when local cover file is missing or empty`() {
        val emptyLocal = tempFolder.newFile("empty.jpg")
        val cachedFile = tempFolder.newFile("cached.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }

        val resolved = CoverView.resolveOnlineCoverData(
            localCoverPath = emptyLocal.absolutePath,
            cachedCoverFile = cachedFile,
            artworkUrl = "https://example.com/cover.jpg",
        )

        assertEquals(cachedFile, resolved)
    }

    @Test
    fun `returns content uri string when local and cached files are absent`() {
        val contentUri = "content://org.nov0caina.sounder.debug.image.CoverProvider/covers/mcs:123"

        val resolved = CoverView.resolveOnlineCoverData(
            localCoverPath = null,
            cachedCoverFile = null,
            artworkUrl = "  $contentUri  ",
        )

        assertEquals(contentUri, resolved)
    }

    @Test
    fun `returns trimmed https url when no local cover exists`() {
        val url = "https://lh3.googleusercontent.com/sample-cover=w544-h544-l90-rj"

        val resolved = CoverView.resolveOnlineCoverData(
            localCoverPath = "   ",
            cachedCoverFile = File(tempFolder.root, "missing.jpg"),
            artworkUrl = " $url ",
        )

        assertEquals(url, resolved)
    }

    @Test
    fun `returns null when all cover sources are missing or blank`() {
        val resolved = CoverView.resolveOnlineCoverData(
            localCoverPath = "",
            cachedCoverFile = null,
            artworkUrl = "   ",
        )

        assertNull(resolved)
    }
}
