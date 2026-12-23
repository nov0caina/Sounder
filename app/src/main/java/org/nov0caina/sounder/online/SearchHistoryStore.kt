package org.nov0caina.sounder.online

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Lightweight, non-Room store for recent manual online search queries.
 * Persists a bounded JSON array in [android.content.SharedPreferences] so Room database schemas
 * remain untouched across app upgrades.
 */
@Singleton
class SearchHistoryStore
internal constructor(
    private val readRaw: () -> String?,
    private val writeRaw: (String) -> Unit,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        readRaw = {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_RECENT_QUERIES, null)
        },
        writeRaw = { encoded ->
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_RECENT_QUERIES, encoded)
                .apply()
        },
        maxEntries = MAX_ENTRIES,
    )

    private val lock = Any()
    private val _history = MutableStateFlow(decode(readRaw(), maxEntries))
    val history: StateFlow<List<String>> = _history.asStateFlow()

    fun record(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val updated = buildList {
                add(trimmed)
                for (existing in _history.value) {
                    if (!existing.equals(trimmed, ignoreCase = true)) {
                        add(existing)
                    }
                }
            }.take(maxEntries.coerceAtLeast(1))
            _history.value = updated
            writeRaw(encode(updated))
        }
    }

    fun remove(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val updated = _history.value.filterNot { it.equals(trimmed, ignoreCase = true) }
            if (updated.size == _history.value.size) return
            _history.value = updated
            writeRaw(encode(updated))
        }
    }

    fun clear() {
        synchronized(lock) {
            if (_history.value.isEmpty()) {
                writeRaw("[]")
                return
            }
            _history.value = emptyList()
            writeRaw("[]")
        }
    }

    companion object {
        const val MAX_ENTRIES = 20
        private const val PREFS_NAME = "sounder_search_history"
        private const val KEY_RECENT_QUERIES = "recent_online_queries_v1"

        internal fun encode(entries: List<String>): String {
            val array = JSONArray()
            for (entry in entries) {
                array.put(entry)
            }
            return array.toString()
        }

        internal fun decode(raw: String?, maxEntries: Int = MAX_ENTRIES): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val array = JSONArray(raw)
                val seen = HashSet<String>()
                val limit = maxEntries.coerceAtLeast(1)
                buildList {
                    for (i in 0 until array.length()) {
                        val value = array.optString(i, "").trim()
                        if (value.isNotEmpty() && seen.add(value.lowercase())) {
                            add(value)
                            if (size >= limit) break
                        }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
