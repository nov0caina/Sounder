package org.nov0caina.sounder.online

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.nov0caina.sounder.online.cache.CategoryResultsSnapshotCache
import org.nov0caina.sounder.online.db.CachedTrackDao
import org.nov0caina.sounder.online.db.ExcludedRecommendationDao
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.OnlineDatabase
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.PlaybackRecordDao
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.db.SavedAlbumDao
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.online.repository.OnlineMusicRepositoryImpl

@Module
@InstallIn(SingletonComponent::class)
abstract class OnlineModule {

    @Binds
    @Singleton
    abstract fun bindOnlineMusicRepository(
        impl: OnlineMusicRepositoryImpl
    ): OnlineMusicRepository

    @Binds
    @Singleton
    abstract fun bindOnlineSettings(
        impl: OnlineSettingsImpl
    ): OnlineSettings

    companion object {
        @Provides
        @Singleton
        fun provideOnlineDatabase(
            @ApplicationContext context: Context
        ): OnlineDatabase {
            return Room.databaseBuilder(
                context,
                OnlineDatabase::class.java,
                "auxio_online.db"
            ).addMigrations(
                OnlineDatabase.MIGRATION_2_3,
                OnlineDatabase.MIGRATION_3_4,
                OnlineDatabase.MIGRATION_4_5,
                OnlineDatabase.MIGRATION_5_6,
                OnlineDatabase.MIGRATION_6_7,
                OnlineDatabase.MIGRATION_7_8,
            )
                .fallbackToDestructiveMigration(true)
                .build()
        }

        @Provides
        @Singleton
        fun provideFavoriteArtistDao(database: OnlineDatabase): FavoriteArtistDao {
            return database.favoriteArtistDao()
        }

        @Provides
        @Singleton
        fun provideExcludedRecommendationDao(database: OnlineDatabase): ExcludedRecommendationDao {
            return database.excludedRecommendationDao()
        }

        @Provides
        @Singleton
        fun provideSavedAlbumDao(database: OnlineDatabase): SavedAlbumDao {
            return database.savedAlbumDao()
        }

        @Provides
        @Singleton
        fun provideRecentArtistsDao(database: OnlineDatabase): RecentArtistsDao {
            return database.recentArtistsDao()
        }

        @Provides
        @Singleton
        fun provideOnlinePlaylistTrackDao(database: OnlineDatabase): OnlinePlaylistTrackDao {
            return database.onlinePlaylistTrackDao()
        }

        @Provides
        @Singleton
        fun provideCachedTrackDao(database: OnlineDatabase): CachedTrackDao {
            return database.cachedTrackDao()
        }

        @Provides
        @Singleton
        fun providePlaybackRecordDao(database: OnlineDatabase): PlaybackRecordDao {
            return database.playbackRecordDao()
        }

        @Provides
        @Singleton
        fun provideCategoryResultsSnapshotCache(
            @ApplicationContext context: Context,
        ): CategoryResultsSnapshotCache = CategoryResultsSnapshotCache.forContext(context)

        @Provides
        @Singleton
        fun provideSharedOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 40
                        maxRequestsPerHost = 16
                    }
                )
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }

        @Provides
        @Singleton
        fun provideInnerTubeClient(
            onlineSettings: OnlineSettings,
            okHttpClient: OkHttpClient,
        ): InnerTubeClient {
            return InnerTubeClient(onlineSettings, okHttpClient)
        }
    }
}
