/*
 * Copyright (c) 2023 Auxio Project
 * HomeSettings.kt is part of Auxio.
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
 
package org.nov0caina.sounder.home

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import org.nov0caina.sounder.R
import org.nov0caina.sounder.home.tabs.Tab
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.settings.Settings
import org.nov0caina.sounder.util.unlikelyToBeNull
import timber.log.Timber as L

/**
 * User configuration specific to the home UI.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
interface HomeSettings : Settings<HomeSettings.Listener> {
    /** The tabs to show in the home UI. */
    var homeTabs: Array<Tab>
    /** Whether to hide artists considered "collaborators" from the home UI. */
    val shouldHideCollaborators: Boolean

    interface Listener {
        /** Called when the [homeTabs] configuration changes. */
        fun onTabsChanged() {}

        /** Called when the [shouldHideCollaborators] configuration changes. */
        fun onHideCollaboratorsChanged() {}
    }
}

class HomeSettingsImpl @Inject constructor(@ApplicationContext context: Context) :
    Settings.Impl<HomeSettings.Listener>(context), HomeSettings {
    override var homeTabs: Array<Tab>
        get() =
            migrateTabsIfNeeded(
                Tab.fromIntCode(
                    sharedPreferences.getInt(
                        getString(R.string.set_key_home_tabs),
                        Tab.SEQUENCE_DEFAULT,
                    )
                ) ?: unlikelyToBeNull(Tab.fromIntCode(Tab.SEQUENCE_DEFAULT))
            )
        set(value) {
            sharedPreferences.edit {
                putInt(getString(R.string.set_key_home_tabs), Tab.toIntCode(value))
                apply()
            }
        }

    override val shouldHideCollaborators: Boolean
        get() = sharedPreferences.getBoolean(getString(R.string.set_key_hide_collaborators), false)

    override fun migrate() {
        migratePreferences(sharedPreferences, getString(R.string.set_key_home_tabs))
    }

    override fun onSettingChanged(key: String, listener: HomeSettings.Listener) {
        when (key) {
            getString(R.string.set_key_home_tabs) -> {
                L.d("Dispatching tab setting change")
                listener.onTabsChanged()
            }
            getString(R.string.set_key_hide_collaborators) -> {
                L.d("Dispatching collaborator setting change")
                listener.onHideCollaboratorsChanged()
            }
        }
    }

    companion object {
        const val OLD_KEY_LIB_TABS = "auxio_lib_tabs"
        private const val KEY_OFFLINE_BACKUP_ORDER_MIGRATED_V1 = "sounder_offline_backup_tab_order_v1"
        internal const val KEY_PREF_SCHEMA_VERSION = "sounder_home_pref_schema_version"
        internal const val CURRENT_PREF_SCHEMA_VERSION = 1

        internal fun migratePreferences(prefs: SharedPreferences, homeTabsKey: String) {
            if (prefs.getInt(KEY_PREF_SCHEMA_VERSION, 0) >= CURRENT_PREF_SCHEMA_VERSION) {
                return
            }

            if (prefs.contains(OLD_KEY_LIB_TABS)) {
                L.d("Migrating tab setting")
                val oldTabs =
                    Tab.fromIntCode(prefs.getInt(OLD_KEY_LIB_TABS, Tab.SEQUENCE_DEFAULT))
                        ?: unlikelyToBeNull(Tab.fromIntCode(Tab.SEQUENCE_DEFAULT))

                // The playlist tab is now parsed, but it needs to be made visible.
                val playlistIndex = oldTabs.indexOfFirst { it.type == MusicType.PLAYLISTS }
                check(playlistIndex > -1) // This should exist, otherwise we are in big trouble
                oldTabs[playlistIndex] = Tab.Visible(MusicType.PLAYLISTS)

                prefs.edit {
                    putInt(homeTabsKey, Tab.toIntCode(migrateTabsIfNeeded(oldTabs)))
                    remove(OLD_KEY_LIB_TABS)
                }
            }

            if (prefs.contains(homeTabsKey)) {
                val rawCode = prefs.getInt(homeTabsKey, Tab.SEQUENCE_DEFAULT)
                val parsed = Tab.fromIntCode(rawCode)
                if (parsed != null) {
                    var migrated = migrateTabsIfNeeded(parsed)
                    if (!prefs.getBoolean(KEY_OFFLINE_BACKUP_ORDER_MIGRATED_V1, false)) {
                        migrated = positionOfflineBackupBetweenGenresAndDownloads(migrated)
                    }
                    val migratedCode = Tab.toIntCode(migrated)
                    prefs.edit {
                        if (migratedCode != rawCode) {
                            L.d(
                                "Migrating home tab sequence to place Offline Backup between Genres and Recent Downloads"
                            )
                            putInt(homeTabsKey, migratedCode)
                        }
                        putBoolean(KEY_OFFLINE_BACKUP_ORDER_MIGRATED_V1, true)
                        putInt(KEY_PREF_SCHEMA_VERSION, CURRENT_PREF_SCHEMA_VERSION)
                    }
                    return
                }
            }

            prefs.edit {
                putBoolean(KEY_OFFLINE_BACKUP_ORDER_MIGRATED_V1, true)
                putInt(KEY_PREF_SCHEMA_VERSION, CURRENT_PREF_SCHEMA_VERSION)
            }
        }

        fun migrateTabsIfNeeded(tabs: Array<Tab>): Array<Tab> {
            var list = tabs.toList()
            if (list.none { it.type == MusicType.DOWNLOADS }) {
                list = list + Tab.Visible(MusicType.DOWNLOADS)
            }
            if (list.none { it.type == MusicType.OFFLINE_BACKUP }) {
                list = Tab.insertOfflineBackupBetweenGenresAndDownloads(list)
            }
            return list.toTypedArray()
        }

        fun positionOfflineBackupBetweenGenresAndDownloads(tabs: Array<Tab>): Array<Tab> {
            val existingOffline = tabs.firstOrNull { it.type == MusicType.OFFLINE_BACKUP }
                ?: Tab.Visible(MusicType.OFFLINE_BACKUP)
            return Tab.insertOfflineBackupBetweenGenresAndDownloads(tabs.toList(), existingOffline)
                .toTypedArray()
        }

        fun reorderVisibleTabs(
            currentTabs: Array<Tab>,
            newVisibleOrder: List<MusicType>,
        ): Array<Tab> {
            val visibleIterator = newVisibleOrder.iterator()
            return Array(currentTabs.size) { idx ->
                when (val existing = currentTabs[idx]) {
                    is Tab.Visible -> {
                        if (visibleIterator.hasNext()) {
                            Tab.Visible(visibleIterator.next())
                        } else {
                            existing
                        }
                    }
                    is Tab.Invisible -> existing
                }
            }
        }
    }
}
