/*
 * Copyright (c) 2026 Auxio Project
 * FSCoverStorageTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.oxycblt.musikr.covers.stored

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FSCoverStorageTest {
    @Test
    fun indexSynchronizesAcrossPreexistingWriteLsAndRm() = runTest {
        val tempDir = Files.createTempDirectory("fscover-test").toFile()
        try {
            tempDir.resolve("existing-cover").writeBytes(byteArrayOf(1, 2, 3))
            val storage = CoverStorage.at(tempDir)

            assertNotNull(storage.find("existing-cover"))
            assertNull(storage.find("missing-cover"))

            // Delete underlying file directly: find() uses in-memory pre-populated index
            // rather than issuing a stat() syscall, proving find() reads the index.
            assertTrue(tempDir.resolve("existing-cover").delete())
            assertNotNull(storage.find("existing-cover"))

            // rm() evicts from both disk and index.
            storage.rm("existing-cover")
            assertNull(storage.find("existing-cover"))

            // write() adds to index and makes it visible to find() and ls().
            storage.write("new-cover") { out -> out.write(byteArrayOf(4, 5, 6)) }
            assertNotNull(storage.find("new-cover"))
            assertEquals(listOf("new-cover"), storage.ls(emptySet()))
            assertEquals(emptyList<String>(), storage.ls(setOf("new-cover")))

            storage.rm("new-cover")
            assertNull(storage.find("new-cover"))
            assertEquals(emptyList<String>(), storage.ls(emptySet()))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
