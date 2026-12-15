package org.nov0caina.sounder.online.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        RecentArtistEntity::class,
        OnlinePlaylistTrackEntity::class,
        CachedTrackEntity::class,
        PlaybackRecord::class,
        FavoriteArtistEntity::class,
        ExcludedRecommendationEntity::class,
        SavedAlbumEntity::class,
        SavedAlbumTrackEntity::class,
    ],
    version = 8,
    exportSchema = false
)
abstract class OnlineDatabase : RoomDatabase() {
    abstract fun recentArtistsDao(): RecentArtistsDao
    abstract fun onlinePlaylistTrackDao(): OnlinePlaylistTrackDao
    abstract fun cachedTrackDao(): CachedTrackDao
    abstract fun playbackRecordDao(): PlaybackRecordDao
    abstract fun favoriteArtistDao(): FavoriteArtistDao
    abstract fun excludedRecommendationDao(): ExcludedRecommendationDao
    abstract fun savedAlbumDao(): SavedAlbumDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_tracks` (
                        `videoId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT,
                        `durationMs` INTEGER NOT NULL,
                        `artworkUrl` TEXT,
                        `localCoverPath` TEXT,
                        `localLyricsPath` TEXT,
                        `artistId` TEXT,
                        `albumId` TEXT,
                        `trackNumber` INTEGER,
                        `year` INTEGER,
                        `audioExtension` TEXT NOT NULL DEFAULT 'opus',
                        `cachedAtMs` INTEGER NOT NULL,
                        `lastPlayedMs` INTEGER NOT NULL,
                        `playCount` INTEGER NOT NULL,
                        PRIMARY KEY(`videoId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playback_records` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `track_id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `album` TEXT,
                        `genre` TEXT,
                        `artwork_url` TEXT,
                        `duration_ms` INTEGER NOT NULL,
                        `played_ms` INTEGER NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `time_of_day` INTEGER NOT NULL,
                        `day_of_week` INTEGER NOT NULL,
                        `source_type` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_records_artist` ON `playback_records` (`artist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_records_timestamp` ON `playback_records` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_records_time_of_day_day_of_week` ON `playback_records` (`time_of_day`, `day_of_week`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playback_records_track_id` ON `playback_records` (`track_id`)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `favorite_artists` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `avatar_url` TEXT,
                        `subtitle` TEXT,
                        `added_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_favorite_artists_added_at` ON `favorite_artists` (`added_at`)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `excluded_recommendations` (
                        `entry_key` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `item_id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `subtitle` TEXT,
                        `artist_id` TEXT,
                        `album_id` TEXT,
                        `artwork_url` TEXT,
                        `excluded_at` INTEGER NOT NULL,
                        PRIMARY KEY(`entry_key`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_excluded_recommendations_excluded_at` ON `excluded_recommendations` (`excluded_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_excluded_recommendations_type` ON `excluded_recommendations` (`type`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_albums` (
                        `album_id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `artist_id` TEXT,
                        `year` TEXT,
                        `cover_url` TEXT,
                        `track_count` INTEGER NOT NULL,
                        `total_duration_ms` INTEGER NOT NULL,
                        `added_at` INTEGER NOT NULL,
                        PRIMARY KEY(`album_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_albums_added_at` ON `saved_albums` (`added_at`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_album_tracks` (
                        `album_id` TEXT NOT NULL,
                        `track_id` TEXT NOT NULL,
                        `track_index` INTEGER NOT NULL,
                        `disc_number` INTEGER,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `duration_ms` INTEGER NOT NULL,
                        `artwork_url` TEXT,
                        PRIMARY KEY(`album_id`, `track_id`),
                        FOREIGN KEY(`album_id`) REFERENCES `saved_albums`(`album_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_saved_album_tracks_album_id` ON `saved_album_tracks` (`album_id`)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_tracks_lastPlayedMs` ON `cached_tracks` (`lastPlayedMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recent_artists_last_viewed_at` ON `recent_artists` (`last_viewed_at`)")
            }
        }
    }
}

