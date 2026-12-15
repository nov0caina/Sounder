package org.nov0caina.sounder.online.db

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineTrack

class SavedAlbumDatabaseTest {

    @Test
    fun savedAlbumEntity_conversionsPreserveFields() {
        val tracks = listOf(
            OnlineTrack(
                id = "vid1",
                title = "Track 1",
                artist = "Artist",
                album = "Album",
                durationMs = 120_000L,
                artworkUrl = "https://img/cover.jpg",
                trackNumber = 1,
            ),
            OnlineTrack(
                id = "vid2",
                title = "Track 2",
                artist = "Artist",
                album = "Album",
                durationMs = 180_000L,
                artworkUrl = "https://img/cover.jpg",
                trackNumber = 2,
            ),
        )
        val detail = OnlineAlbumDetail(
            id = "MPREb_123",
            title = "Album",
            artist = "Artist",
            year = "2022",
            coverUrl = "https://img/cover.jpg",
            tracks = tracks,
            artistId = "UC_ARTIST",
        )

        val entity = SavedAlbumEntity.fromDetail(detail, addedAt = 987654321L)
        assertEquals("MPREb_123", entity.albumId)
        assertEquals("Album", entity.title)
        assertEquals("Artist", entity.artist)
        assertEquals("UC_ARTIST", entity.artistId)
        assertEquals("2022", entity.year)
        assertEquals("https://img/cover.jpg", entity.coverUrl)
        assertEquals(2, entity.trackCount)
        assertEquals(300_000L, entity.totalDurationMs)
        assertEquals(987654321L, entity.addedAt)

        val summary = entity.toSummary()
        assertEquals("MPREb_123", summary.id)
        assertEquals("Album", summary.title)
        assertEquals("2022", summary.year)
        assertEquals("https://img/cover.jpg", summary.coverUrl)
        assertEquals("Artist", summary.artistName)
        assertEquals("UC_ARTIST", summary.artistId)
    }

    @Test
    fun savedAlbumWithTracks_ordersByDiscThenTrackIndex() {
        val album = SavedAlbumEntity(
            albumId = "MPREb_1",
            title = "Double Album",
            artist = "Artist",
            artistId = null,
            year = "2020",
            coverUrl = null,
            trackCount = 3,
            totalDurationMs = 300_000L,
            addedAt = 100L,
        )
        val tDisc2 = SavedAlbumTrackEntity("MPREb_1", "v3", 1, 2, "D2T1", "Artist", 100_000L, null)
        val tDisc1Track2 = SavedAlbumTrackEntity("MPREb_1", "v2", 2, 1, "D1T2", "Artist", 100_000L, null)
        val tDisc1Track1 = SavedAlbumTrackEntity("MPREb_1", "v1", 1, 1, "D1T1", "Artist", 100_000L, null)

        val withTracks = SavedAlbumWithTracks(album, listOf(tDisc2, tDisc1Track2, tDisc1Track1))
        assertEquals(listOf("v1", "v2", "v3"), withTracks.orderedTracks().map { it.trackId })
    }

    @Test
    fun migration_6_7_createsSavedAlbumTablesIndicesAndCascadeDelete() {
        assertNotNull(OnlineDatabase.MIGRATION_6_7)
        assertEquals(6, OnlineDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, OnlineDatabase.MIGRATION_6_7.endVersion)

        val statements = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                statements += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        OnlineDatabase.MIGRATION_6_7.migrate(dbProxy)

        assertTrue(statements.any { it.contains("CREATE TABLE IF NOT EXISTS `saved_albums`") })
        assertTrue(statements.any { it.contains("CREATE INDEX IF NOT EXISTS `index_saved_albums_added_at`") })
        assertTrue(
            statements.any {
                it.contains("CREATE TABLE IF NOT EXISTS `saved_album_tracks`") &&
                    it.contains("ON DELETE CASCADE")
            }
        )
        assertTrue(statements.any { it.contains("CREATE INDEX IF NOT EXISTS `index_saved_album_tracks_album_id`") })
    }

    @Test
    fun migration_7_8_createsCachedTracksAndRecentArtistsIndices() {
        assertNotNull(OnlineDatabase.MIGRATION_7_8)
        assertEquals(7, OnlineDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, OnlineDatabase.MIGRATION_7_8.endVersion)

        val statements = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                statements += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        OnlineDatabase.MIGRATION_7_8.migrate(dbProxy)

        assertTrue(
            statements.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_cached_tracks_lastPlayedMs` ON `cached_tracks` (`lastPlayedMs`)")
            }
        )
        assertTrue(
            statements.any {
                it.contains("CREATE INDEX IF NOT EXISTS `index_recent_artists_last_viewed_at` ON `recent_artists` (`last_viewed_at`)")
            }
        )
    }
}
