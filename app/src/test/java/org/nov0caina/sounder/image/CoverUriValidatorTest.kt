package org.nov0caina.sounder.image

import java.io.File
import java.net.URLEncoder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverUriValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val prefix = "content://org.nov0caina.sounder.image.CoverProvider/covers/"

    @Test
    fun remoteHttpAndHttpsUrls_areAlwaysAvailable() {
        val coversDir = tempFolder.newFolder("covers")
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "https://lh3.googleusercontent.com/cover.jpg",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "http://example.com/art.png",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
    }

    @Test
    fun blankAndMalformedUris_areNotAvailable() {
        val coversDir = tempFolder.newFolder("covers")
        assertFalse(CoverUriValidator.isArtworkUriAvailable(null, prefix, coversDir) { true })
        assertFalse(CoverUriValidator.isArtworkUriAvailable("   ", prefix, coversDir) { true })
        assertFalse(CoverUriValidator.isArtworkUriAvailable("not-a-uri", prefix, coversDir) { true })
        assertFalse(CoverUriValidator.isArtworkUriAvailable(prefix, prefix, coversDir) { true })
        assertFalse(CoverUriValidator.isArtworkUriAvailable("${prefix}unknown:abc", prefix, coversDir) { true })
        assertFalse(CoverUriValidator.isArtworkUriAvailable("${prefix}mcs:../secret", prefix, coversDir) { true })
    }

    @Test
    fun storedCoverProviderUri_checksPhysicalFileAndSize() {
        val coversDir = tempFolder.newFolder("covers")
        val existing = File(coversDir, "abc123_tag").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val empty = File(coversDir, "empty_tag").apply { createNewFile() }

        // Both encoded (Uri.Builder.appendPath) and raw colon forms work
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "${prefix}mcs%3A${existing.name}",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "${prefix}mcs:${existing.name}",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )

        // Empty file or deleted file returns false
        assertFalse(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "${prefix}mcs%3A${empty.name}",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { true },
            )
        )
        existing.delete()
        assertFalse(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "${prefix}mcs%3A${existing.name}",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { true },
            )
        )
    }

    @Test
    fun folderCoverProviderUri_delegatesToContentReader() {
        val coversDir = tempFolder.newFolder("covers")
        val innerUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fcover.jpg"
        val encodedCoverId = URLEncoder.encode("mcf:$innerUri", Charsets.UTF_8.name())

        var requestedUri: String? = null
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "$prefix$encodedCoverId",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { uri ->
                    requestedUri = uri
                    true
                },
            )
        )
        assertTrue(requestedUri == innerUri)

        assertFalse(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "$prefix$encodedCoverId",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
    }

    @Test
    fun fileUriAndLocalCoverPath_validateExistenceAndNonEmptySize() {
        val coversDir = tempFolder.newFolder("covers")
        val albumDir = tempFolder.newFolder("My Album")
        val coverFile = File(albumDir, "cover art.jpg").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val emptyFile = File(albumDir, "empty.jpg").apply { createNewFile() }

        assertTrue(CoverUriValidator.isLocalCoverPathAvailable(coverFile.absolutePath))
        assertFalse(CoverUriValidator.isLocalCoverPathAvailable(emptyFile.absolutePath))
        assertFalse(CoverUriValidator.isLocalCoverPathAvailable(File(albumDir, "missing.jpg").absolutePath))

        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = coverFile.toURI().toString(),
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
        assertTrue(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = "file://${coverFile.absolutePath}",
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { false },
            )
        )
        assertFalse(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = emptyFile.toURI().toString(),
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { true },
            )
        )
        coverFile.delete()
        assertFalse(
            CoverUriValidator.isArtworkUriAvailable(
                uriString = coverFile.toURI().toString(),
                coverProviderPrefix = prefix,
                coversDir = coversDir,
                isContentUriReadable = { true },
            )
        )
    }
}
