/*
 * Copyright (c) 2023 Auxio Project
 * SystemModule.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback.service

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.cache.RotatingCacheEvictor
import org.nov0caina.sounder.online.cache.RoutingCacheDataSourceFactory
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.repository.OnlineMusicRepository

@Module
@InstallIn(SingletonComponent::class)
@OptIn(UnstableApi::class)
class SystemModule {
    @Provides
    @Singleton
    fun streamingCacheEvictor(
        onlineSettings: OnlineSettings,
    ): RotatingCacheEvictor = RotatingCacheEvictor(
        maxBytesProvider = { onlineSettings.streamingCacheSizeBytes },
    )

    @Provides
    @Singleton
    fun streamingCache(
        @ApplicationContext context: Context,
        evictor: RotatingCacheEvictor,
    ): Cache {
        val cacheDir = File(context.cacheDir, StreamingCacheManager.CACHE_DIR_NAME).apply {
            mkdirs()
        }
        return SimpleCache(cacheDir, evictor, StandaloneDatabaseProvider(context))
    }

    @Provides
    fun mediaSourceFactory(
        dataSourceFactory: DataSource.Factory,
        extractorsFactory: ExtractorsFactory,
    ): MediaSource.Factory =
        ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .setLoadErrorHandlingPolicy(OnlineStreamLoadErrorHandlingPolicy())

    @Provides
    @Singleton
    fun dataSourceFactory(
        @ApplicationContext context: Context,
        onlineRepository: Lazy<OnlineMusicRepository>,
        streamingCache: Lazy<Cache>,
        streamingCacheManager: Lazy<StreamingCacheManager>,
        sharedOkHttpClient: OkHttpClient,
    ): DataSource.Factory {
        val directHttpClient = sharedOkHttpClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val directHttpDataSourceFactory = OkHttpDataSource.Factory(directHttpClient)
            .setUserAgent("Sounder")
        val directDataSourceFactory = DefaultDataSource.Factory(context, directHttpDataSourceFactory)

        val streamHttpClient = sharedOkHttpClient.newBuilder()
            .connectTimeout(STREAM_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(STREAM_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val streamHttpDataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(null)

        // Upstream factory invoked ONLY on cache misses (never invoked when SimpleCache serves a hit)
        val resolvingUpstreamFactory = ResolvingDataSource.Factory(streamHttpDataSourceFactory) { dataSpec ->
            val uriStr = dataSpec.uri.toString()
            val needsResolution = uriStr.contains("watch?v=") ||
                uriStr.startsWith("https://music.youtube.com/watch") ||
                uriStr.startsWith("sounder://") ||
                isExpiredGoogleVideoUrl(dataSpec.uri)

            val resolvedSpec = if (needsResolution) {
                val videoId = RoutingCacheDataSourceFactory.extractVideoId(dataSpec)
                if (videoId.isNullOrBlank()) {
                    throw IOException("Missing videoId for stream URI")
                }
                val repo = onlineRepository.get()
                val cachedTrack = repo.getCachedTrack(videoId)
                val streamUrl = runBlocking {
                    try {
                        repo.resolveStreamUrl(
                            trackId = videoId,
                            title = cachedTrack?.title,
                            artist = cachedTrack?.artist,
                        )
                    } catch (e: Exception) {
                        null
                    }
                }
                if (streamUrl.isNullOrBlank()) {
                    throw IOException("Failed to resolve playable stream URL for $videoId")
                }
                streamingCacheManager.get().recordStreamExtension(videoId, streamUrl)
                dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setKey(StreamingCacheManager.cacheKeyFor(videoId))
                    .build()
            } else {
                dataSpec
            }

            val existingHeaders = resolvedSpec.httpRequestHeaders
            val updatedHeaders = LinkedHashMap<String, String>(existingHeaders.size + 2).apply {
                putAll(existingHeaders)
                if (!containsKey("User-Agent")) {
                    put("User-Agent", InnerTubeClient.userAgentForStreamUri(resolvedSpec.uri.toString()))
                }
                val isGooglevideo = resolvedSpec.uri.host?.contains("googlevideo.com", ignoreCase = true) == true
                if (
                    isGooglevideo &&
                        resolvedSpec.position == 0L &&
                        resolvedSpec.length == C.LENGTH_UNSET.toLong() &&
                        keys.none { it.equals("Range", ignoreCase = true) }
                ) {
                    // Explicit Range triggers YouTube CDN's unthrottled fast transfer path (~7-10 MB/s vs ~32 KB/s).
                    put("Range", "bytes=0-")
                }
            }
            resolvedSpec.buildUpon()
                .setHttpRequestHeaders(updatedHeaders)
                .build()
        }

        return RoutingCacheDataSourceFactory(
            directDataSourceFactory = directDataSourceFactory,
            cacheDataSourceFactoryProvider = {
                val cache = streamingCache.get()
                CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(resolvingUpstreamFactory)
                    .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache))
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            },
            downloadedFileProvider = { videoId ->
                val sp = context.getSharedPreferences("sounder_downloads_store", Context.MODE_PRIVATE)
                val localPath = sp.getString(videoId, null) ?: sp.getString("path_$videoId", null)
                if (localPath != null) File(localPath).takeIf { it.exists() } else null
            },
            onCacheStreamClosed = {
                streamingCacheManager.get().refreshCacheMetrics()
            },
        )
    }

    private fun isExpiredGoogleVideoUrl(uri: Uri): Boolean {
        val host = uri.host ?: return false
        if (!host.contains("googlevideo.com", ignoreCase = true)) return false
        val expireSec = uri.getQueryParameter("expire")?.toLongOrNull() ?: return false
        val nowSec = System.currentTimeMillis() / 1000L
        return expireSec <= nowSec + 60L
    }

    private companion object {
        const val STREAM_CONNECT_TIMEOUT_MS = 12_000
        const val STREAM_READ_TIMEOUT_MS = 15_000
    }

    @Provides
    fun extractorsFactory() = ExtractorsFactory {
        // Define our own extractors so we can exclude non-audio parsers.
        // Ordering is derived from the DefaultExtractorsFactory's optimized ordering:
        // https://docs.google.com/document/d/1w2mKaWMxfz2Ei8-LdxqbPs1VLe_oudB-eryXXw9OvQQ.
        arrayOf(
            FlacExtractor(),
            WavExtractor(),
            FragmentedMp4Extractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            Mp4Extractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            OggExtractor(),
            MatroskaExtractor(DefaultSubtitleParserFactory.UNSUPPORTED),
            // Enable constant bitrate seeking so that certain MP3s/AACs are seekable
            AdtsExtractor(AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
            Mp3Extractor(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING),
        )
    }
}
