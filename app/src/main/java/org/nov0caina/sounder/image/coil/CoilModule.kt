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
    ): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_PERCENT)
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

    private companion object {
        const val MEMORY_CACHE_PERCENT = 0.22
        const val IMAGE_DISK_CACHE_DIR = "image_cache"
        const val IMAGE_DISK_CACHE_MAX_BYTES = 120L * 1024L * 1024L
    }
}
