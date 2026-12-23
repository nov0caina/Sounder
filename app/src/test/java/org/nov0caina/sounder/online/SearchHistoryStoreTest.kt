package org.nov0caina.sounder.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryStoreTest {

    @Test
    fun record_deduplicatesCaseInsensitivelyAndMovesLatestToTop() {
        var persisted: String? = null
        val store = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )

        store.record("coldplay")
        store.record("Daft Punk")
        store.record("  Coldplay  ")

        assertEquals(listOf("Coldplay", "Daft Punk"), store.history.value)

        // Reloading from persisted storage preserves exact ordering and casing
        val reloaded = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )
        assertEquals(listOf("Coldplay", "Daft Punk"), reloaded.history.value)
    }

    @Test
    fun record_ignoresBlankAndSupportsSpecialCharacters() {
        var persisted: String? = null
        val store = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )

        store.record("")
        store.record("   ")
        store.record("AC|DC \"Back in Black\"")
        store.record("P!nk & Sia")

        assertEquals(listOf("P!nk & Sia", "AC|DC \"Back in Black\""), store.history.value)

        val reloaded = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )
        assertEquals(listOf("P!nk & Sia", "AC|DC \"Back in Black\""), reloaded.history.value)
    }

    @Test
    fun record_capsHistoryAtMaxEntries() {
        var persisted: String? = null
        val store = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
            maxEntries = 20,
        )

        for (i in 1..25) {
            store.record("query $i")
        }

        assertEquals(20, store.history.value.size)
        assertEquals("query 25", store.history.value.first())
        assertEquals("query 6", store.history.value.last())
    }

    @Test
    fun removeAndClear_updateStateAndPersistence() {
        var persisted: String? = null
        val store = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )

        store.record("Radiohead")
        store.record("Muse")
        store.record("Oasis")

        store.remove("muse")
        assertEquals(listOf("Oasis", "Radiohead"), store.history.value)

        store.clear()
        assertTrue(store.history.value.isEmpty())

        val reloaded = SearchHistoryStore(
            readRaw = { persisted },
            writeRaw = { persisted = it },
        )
        assertTrue(reloaded.history.value.isEmpty())
    }

    @Test
    fun decode_corruptJsonFallsBackSilentlyToEmptyList() {
        val store = SearchHistoryStore(
            readRaw = { "{not-a-valid-json-array" },
            writeRaw = {},
        )
        assertTrue(store.history.value.isEmpty())
    }
}
