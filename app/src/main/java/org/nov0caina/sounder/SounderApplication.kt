/*
 * Copyright (c) 2021 Auxio Project
 * Copyright (c) 2026 Sounder Project
 * SounderApplication.kt is part of Sounder.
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
 
package org.nov0caina.sounder

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.nov0caina.sounder.home.HomeSettings
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.image.ImageSettings
import org.nov0caina.sounder.image.PlaylistCoverManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.ui.UISettings
import org.nov0caina.sounder.util.CopyleftNoticeTree
import timber.log.Timber

/**
 * A modern, rational music player for Android with online streaming and local playback.
 *
 * @author Alexander Capehart (OxygenCobalt)
 * @author nov0caina
 */
@HiltAndroidApp
class SounderApplication : Application(), Configuration.Provider, SingletonImageLoader.Factory {
    @Inject lateinit var imageSettings: ImageSettings
    @Inject lateinit var playbackSettings: PlaybackSettings
    @Inject lateinit var uiSettings: UISettings
    @Inject lateinit var homeSettings: HomeSettings
    @Inject lateinit var downloadManager: Lazy<DownloadManager>
    @Inject lateinit var imageLoaderLazy: Lazy<ImageLoader>

    private val postStartupScheduled = AtomicBoolean(false)
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    override fun newImageLoader(context: PlatformContext): ImageLoader = imageLoaderLazy.get()

    override fun onCreate() {
        super.onCreate()
        @Suppress("KotlinConstantConditions")
        if (
            BuildConfig.APPLICATION_ID != "org.nov0caina.sounder" &&
                BuildConfig.APPLICATION_ID != "org.nov0caina.sounder.debug"
        ) {
            Timber.plant(CopyleftNoticeTree())
        } else if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        // Migrate any settings that may have changed in an app update.
        imageSettings.migrate()
        playbackSettings.migrate()
        uiSettings.migrate()
        homeSettings.migrate()

        // Apply night mode before any Activity is created so MainActivity avoids a cold-start recreate.
        AppCompatDelegate.setDefaultNightMode(uiSettings.theme)
    }

    /** Schedules deferred post-first-frame background checks once per process launch. */
    fun schedulePostStartupWork() {
        if (!postStartupScheduled.compareAndSet(false, true)) return
        ArtistCoverManager.preloadAsync(this)
        PlaylistCoverManager.preloadAsync(this)
        startupScope.launch {
            runCatching { downloadManager.get().scheduleLegacyAtvMigrationIfNeeded() }
        }
    }

    companion object {
        /** The [android.content.Intent] name for the "Shuffle All" shortcut. */
        const val INTENT_KEY_SHORTCUT_SHUFFLE = BuildConfig.APPLICATION_ID + ".action.SHUFFLE_ALL"
    }
}
