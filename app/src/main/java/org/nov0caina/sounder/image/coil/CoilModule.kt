/*
 * Copyright (c) 2023 Auxio Project
 * CoilModule.kt is part of Auxio.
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
 
package org.nov0caina.sounder.image.coil

import android.app.ActivityManager
import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.transitionFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

@Module
@InstallIn(SingletonComponent::class)
class CoilModule {
    @Singleton
    @Provides
    fun imageLoader(
        @ApplicationContext context: Context,
        sharedOkHttpClient: OkHttpClient,
        coverKeyer: CoverFetcher.Keyer,
        coverFactory: CoverFetcher.Factory,
        galleryKeyer: GalleryComposeFetcher.Keyer,
        galleryFetcherFactory: GalleryComposeFetcher.Factory,
        smatteringKeyer: SmatteringCompositionFetcher.Keyer,
        smatteringFetcherFactory: SmatteringCompositionFetcher.Factory,
        stackKeyer: StackCompositionFetcher.Keyer,
        stackFetcherFactory: StackCompositionFetcher.Factory,
        gridKeyer: GridCompositionFetcher.Keyer,
        gridFetcherFactory: GridCompositionFetcher.Factory,
    ): ImageLoader {
        imageLoaderInitialized.set(true)
        val cachePercent = resolveMemoryCachePercent(context)
        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, cachePercent)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(context.cacheDir, IMAGE_DISK_CACHE_DIR).toOkioPath())
                    .maxSizeBytes(IMAGE_DISK_CACHE_MAX_BYTES)
                    .build()
            }
            .components {
                add(ThumbnailResizeInterceptor())
                add(OkHttpNetworkFetcherFactory(callFactory = { sharedOkHttpClient }))
                add(coverKeyer)
                add(coverFactory)
                add(galleryKeyer)
                add(galleryFetcherFactory)
                add(smatteringKeyer)
                add(smatteringFetcherFactory)
                add(stackKeyer)
                add(stackFetcherFactory)
                add(gridKeyer)
                add(gridFetcherFactory)
            }
            // Use our own crossfade with error drawable support
            .transitionFactory(ErrorCrossfadeTransitionFactory())
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
    }

    companion object {
        internal const val FOUR_GIB_BYTES = 4L * 1024L * 1024L * 1024L
        internal const val SIX_GIB_BYTES = 6L * 1024L * 1024L * 1024L
        internal const val LOW_RAM_MEMORY_CACHE_PERCENT = 0.12
        internal const val MID_RAM_MEMORY_CACHE_PERCENT = 0.16
        internal const val HIGH_RAM_MEMORY_CACHE_PERCENT = 0.20
        const val IMAGE_DISK_CACHE_DIR = "image_cache"
        const val IMAGE_DISK_CACHE_MAX_BYTES = 120L * 1024L * 1024L

        internal val imageLoaderInitialized = AtomicBoolean(false)

        internal fun isLowRamTier(isLowRamDevice: Boolean, totalRamBytes: Long): Boolean =
            isLowRamDevice || (totalRamBytes in 1L..FOUR_GIB_BYTES)

        internal fun computeMemoryCachePercent(
            isLowRamDevice: Boolean,
            totalRamBytes: Long,
        ): Double = when {
            isLowRamTier(isLowRamDevice, totalRamBytes) -> LOW_RAM_MEMORY_CACHE_PERCENT
            totalRamBytes in 1L..SIX_GIB_BYTES -> MID_RAM_MEMORY_CACHE_PERCENT
            else -> HIGH_RAM_MEMORY_CACHE_PERCENT
        }

        internal fun isLowRamTier(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return isLowRamTier(am.isLowRamDevice, info.totalMem)
        }

        private fun resolveMemoryCachePercent(context: Context): Double {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return HIGH_RAM_MEMORY_CACHE_PERCENT
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return computeMemoryCachePercent(am.isLowRamDevice, info.totalMem)
        }
    }
}
