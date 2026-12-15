package org.nov0caina.sounder.home

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSettingsMigrationTest {

    private class CountingSharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        var editCount = 0
        var applyCount = 0

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? =
            data[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            data[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            data[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            data[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            data[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor {
            editCount++
            return object : SharedPreferences.Editor {
                private val pending = LinkedHashMap<String, Any?>()
                private val removals = LinkedHashSet<String>()
                private var clearAll = false

                override fun putString(key: String?, value: String?) = apply {
                    if (key != null) pending[key] = value
                }

                override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                    if (key != null) pending[key] = values
                }

                override fun putInt(key: String?, value: Int) = apply {
                    if (key != null) pending[key] = value
                }

                override fun putLong(key: String?, value: Long) = apply {
                    if (key != null) pending[key] = value
                }

                override fun putFloat(key: String?, value: Float) = apply {
                    if (key != null) pending[key] = value
                }

                override fun putBoolean(key: String?, value: Boolean) = apply {
                    if (key != null) pending[key] = value
                }

                override fun remove(key: String?) = apply {
                    if (key != null) removals.add(key)
                }

                override fun clear() = apply { clearAll = true }

                override fun commit(): Boolean {
                    apply()
                    return true
                }

                override fun apply() {
                    applyCount++
                    if (clearAll) data.clear()
                    removals.forEach { data.remove(it) }
                    pending.forEach { (k, v) -> data[k] = v }
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {}

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {}
    }

    @Test
    fun migratePreferences_writesOnceOnInitialRunAndSkipsSubsequentRuns() {
        val prefs = CountingSharedPreferences()
        val homeTabsKey = "auxio_home_tabs"

        HomeSettingsImpl.migratePreferences(prefs, homeTabsKey)
        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
        assertEquals(
            HomeSettingsImpl.CURRENT_PREF_SCHEMA_VERSION,
            prefs.getInt(HomeSettingsImpl.KEY_PREF_SCHEMA_VERSION, 0),
        )
        assertTrue(prefs.getBoolean("sounder_offline_backup_tab_order_v1", false))

        // Subsequent cold starts must perform zero writes or edits.
        HomeSettingsImpl.migratePreferences(prefs, homeTabsKey)
        HomeSettingsImpl.migratePreferences(prefs, homeTabsKey)
        assertEquals(1, prefs.editCount)
        assertEquals(1, prefs.applyCount)
    }
}
