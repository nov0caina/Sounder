package org.nov0caina.sounder.music

import android.content.Context
import android.net.TestUri
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.fs.AddedMs
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.FS
import org.oxycblt.musikr.fs.FSUpdate
import org.oxycblt.musikr.fs.File
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.util.tryAsyncWith

class SounderCompositeFSTest {
    private class FakeVolume : Volume.Internal {
        override val mediaStoreName = "external_primary"
        override val components = Components.parseUnix("storage/emulated/0")

        override fun resolveName(context: Context) = "Internal"
    }

    private fun fakeFile(pathStr: String): File {
        val uri = TestUri.parse("content://media/external/audio/media/${pathStr.hashCode()}")
        return File(
            uri = uri,
            path = Path(FakeVolume(), Components.parseUnix(pathStr)),
            addedMs = object : AddedMs {
                override suspend fun resolve(): Long = 1L
            },
            modifiedMs = 1L,
            mimeType = "audio/mpeg",
            size = 100L,
            parent = null,
        )
    }

    private fun fakeFs(seedFiles: List<File>, exploreCount: AtomicInteger): FS =
        object : FS {
            override suspend fun explore(files: Channel<File>): Deferred<Result<Unit>> =
                coroutineScope {
                    tryAsyncWith(files, Dispatchers.Unconfined) { out ->
                        exploreCount.incrementAndGet()
                        for (file in seedFiles) {
                            out.send(file)
                        }
                    }
                }

            override fun track(): Flow<FSUpdate> = emptyFlow()
        }

    @Test
    fun primaryMediaStoreCoversSounder_matchesExcludeAndIncludePaths() {
        val volume = FakeVolume()
        val rock = Path(volume, Components.parseUnix("Music/Rock"))
        val music = Path(volume, Components.parseUnix("Music"))
        val sounder = Path(volume, Components.parseUnix("Music/Sounder"))
        val download = Path(volume, Components.parseUnix("Download"))

        assertTrue(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.EXCLUDE,
                emptyList(),
            )
        )
        assertTrue(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.EXCLUDE,
                listOf(rock),
            )
        )
        assertFalse(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.EXCLUDE,
                listOf(music),
            )
        )
        assertFalse(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.EXCLUDE,
                listOf(sounder),
            )
        )

        assertFalse(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.INCLUDE,
                emptyList(),
            )
        )
        assertFalse(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.INCLUDE,
                listOf(download),
            )
        )
        assertTrue(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.INCLUDE,
                listOf(download, sounder),
            )
        )
        assertTrue(
            SounderCompositeFS.primaryMediaStoreCoversSounder(
                MediaStore.FilterMode.INCLUDE,
                listOf(music),
            )
        )
    }

    @Test
    fun explore_skipsSounderFsWhenNullAndDeduplicatesWhenPresent() = runBlocking {
        val primaryCalls = AtomicInteger(0)
        val sounderCalls = AtomicInteger(0)
        val trackA = fakeFile("Music/Sounder/trackA.mp3")
        val trackB = fakeFile("Music/Rock/trackB.mp3")

        val singlePass =
            SounderCompositeFS(
                primarySources = listOf(fakeFs(listOf(trackA, trackB), primaryCalls)),
                sounderFs = null,
            )
        val out1 = Channel<File>(Channel.UNLIMITED)
        val task1 = singlePass.explore(out1)
        val collected1 = buildList { for (f in out1) add(f) }
        task1.await().getOrThrow()

        assertEquals(2, collected1.size)
        assertEquals(1, primaryCalls.get())
        assertEquals(0, sounderCalls.get())

        val fallback =
            SounderCompositeFS(
                primarySources = listOf(fakeFs(listOf(trackB), primaryCalls)),
                sounderFs = fakeFs(listOf(trackA, trackB), sounderCalls),
            )
        val out2 = Channel<File>(Channel.UNLIMITED)
        val task2 = fallback.explore(out2)
        val collected2 = buildList { for (f in out2) add(f) }
        task2.await().getOrThrow()

        assertEquals(2, collected2.size)
        assertEquals(2, primaryCalls.get())
        assertEquals(1, sounderCalls.get())
    }
}
