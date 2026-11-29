package org.nov0caina.sounder.online.artist

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.nov0caina.sounder.image.ArtistCoverManager
import org.nov0caina.sounder.online.db.FavoriteArtistDao
import org.nov0caina.sounder.online.db.FavoriteArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistEntity
import org.nov0caina.sounder.online.db.RecentArtistsDao
import org.nov0caina.sounder.online.innertube.InnerTubeClient
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class ArtistOfficialPhotoFetcherTest {

    private class EmptyFavoriteDao : FavoriteArtistDao {
        override fun observeFavoriteArtists(): Flow<List<FavoriteArtistEntity>> = emptyFlow()
        override suspend fun getAll(): List<FavoriteArtistEntity> = emptyList()
        override fun observeIsFavorite(id: String): Flow<Boolean> = emptyFlow()
        override suspend fun isFavorite(id: String): Boolean = false
        override suspend fun insertOrUpdate(artist: FavoriteArtistEntity) {}
        override suspend fun deleteById(id: String) {}
        override suspend fun clearAll() {}
    }

    private class EmptyRecentDao : RecentArtistsDao {
        override fun getRecentArtistsFlow(): Flow<List<RecentArtistEntity>> = emptyFlow()
        override suspend fun getRecentArtists(): List<RecentArtistEntity> = emptyList()
        override suspend fun insertOrUpdate(artist: RecentArtistEntity) {}
        override suspend fun pruneOldArtists() {}
        override suspend fun deleteById(artistId: String) {}
        override suspend fun deleteByName(name: String) {}
        override suspend fun clearAll() {}
    }

    @Before
    fun setUp() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @After
    fun tearDown() {
        ArtistCoverManager.clearMemoryCacheForTests()
    }

    @Test
    fun fetchOfficialPhotos_combinesYtmAvatarHeaderAndDeezerUpToThree() = runTest {
        val tempDir = Files.createTempDirectory("fetcher_3_photos").toFile()
        try {
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String) =
                        listOf(
                            OnlineArtistSummary(
                                id = "UC_ABEL",
                                name = "Abel Meza",
                                avatarUrl = "https://yt3.googleusercontent.com/abel_avatar=w120-h120",
                                subtitle = "500K monthly audience",
                            )
                        )

                    override suspend fun browseArtistOverview(browseId: String) =
                        OnlineArtistDetail(
                            id = browseId,
                            name = "Abel Meza",
                            avatarUrl = "https://lh3.googleusercontent.com/abel_banner=w1200-h500",
                            description = null,
                        )
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = EmptyFavoriteDao(),
                    recentArtistsDao = EmptyRecentDao(),
                    canFetchProvider = { true },
                    imageDownloader = { null },
                )

            val fetcher =
                ArtistOfficialPhotoFetcher(
                    innerTubeClient = fakeClient,
                    artistCoverResolver = resolver,
                ).apply {
                    customHttpGet = { url ->
                        when {
                            url.contains("api.deezer.com") ->
                                """
                                {
                                  "data": [
                                    {
                                      "id": 99,
                                      "name": "Abel Meza",
                                      "picture_xl": "https://cdn-images.dzcdn.net/images/artist/abel_dz/1000x1000.jpg",
                                      "nb_fan": 12000
                                    }
                                  ]
                                }
                                """.trimIndent()
                            else -> null
                        }
                    }
                }

            val photos = fetcher.fetchOfficialPhotos("Abel Meza")
            assertEquals(3, photos.size)
            assertEquals(ArtistOfficialPhotoFetcher.SOURCE_YTM_AVATAR, photos[0].sourceLabel)
            assertEquals(ArtistOfficialPhotoFetcher.SOURCE_YTM_HEADER, photos[1].sourceLabel)
            assertEquals(ArtistOfficialPhotoFetcher.SOURCE_DEEZER, photos[2].sourceLabel)
            assertEquals("UC_ABEL", photos[0].ytmArtistId)
            assertEquals("UC_ABEL", photos[2].ytmArtistId)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fetchOfficialPhotos_deduplicatesIdenticalYtmImagesAndBackfillsFromTheAudioDbWithHardCap3() =
        runTest {
            val tempDir = Files.createTempDirectory("fetcher_dedup").toFile()
            try {
                val fakeClient =
                    object : InnerTubeClient() {
                        override suspend fun searchArtistsLightweight(query: String) =
                            if (query == "Tupac" || query == "2Pac") {
                                listOf(
                                    OnlineArtistSummary(
                                        id = "UC_2PAC",
                                        name = "2Pac",
                                        avatarUrl = "https://yt3.googleusercontent.com/same_pac_img=w120-h120-l90-rj",
                                    )
                                )
                            } else {
                                emptyList()
                            }

                        override suspend fun searchSongsLightweight(query: String) =
                            listOf(
                                OnlineTrack(
                                    id = "v1",
                                    title = "California Love",
                                    artist = "2Pac",
                                    album = "All Eyez On Me",
                                    durationMs = 280_000L,
                                    artworkUrl = null,
                                    artistId = "UC_2PAC",
                                )
                            )

                        override suspend fun browseArtistOverview(browseId: String) =
                            OnlineArtistDetail(
                                id = browseId,
                                name = "2Pac",
                                // Same underlying image as YTM avatar, just different size suffix
                                avatarUrl = "https://yt3.googleusercontent.com/same_pac_img=s800",
                                description = null,
                            )
                    }

                val resolver =
                    ArtistCoverResolver(
                        baseFilesDir = tempDir,
                        innerTubeClient = fakeClient,
                        favoriteArtistDao = EmptyFavoriteDao(),
                        recentArtistsDao = EmptyRecentDao(),
                        canFetchProvider = { true },
                        imageDownloader = { null },
                    )

                val requestedUrls = mutableListOf<String>()
                val fetcher =
                    ArtistOfficialPhotoFetcher(
                        innerTubeClient = fakeClient,
                        artistCoverResolver = resolver,
                    ).apply {
                        customHttpGet = { url ->
                            requestedUrls.add(url)
                            when {
                                url.contains("api.deezer.com") ->
                                    """
                                    {
                                      "data": [
                                        {
                                          "id": 10,
                                          "name": "2Pac",
                                          "picture_xl": "https://cdn-images.dzcdn.net/images/artist/2pac_dz/1000x1000.jpg",
                                          "nb_fan": 5000000
                                        }
                                      ]
                                    }
                                    """.trimIndent()
                                url.contains("theaudiodb.com") ->
                                    """
                                    {
                                      "artists": [
                                        {
                                          "strArtist": "2Pac",
                                          "strArtistThumb": "https://www.theaudiodb.com/images/media/artist/thumb/2pac_thumb.jpg",
                                          "strArtistFanart": "https://www.theaudiodb.com/images/media/artist/fanart/2pac_fanart1.jpg",
                                          "strArtistFanart2": "https://www.theaudiodb.com/images/media/artist/fanart/2pac_fanart2.jpg"
                                        }
                                      ]
                                    }
                                    """.trimIndent()
                                else -> null
                            }
                        }
                    }

                val photos = fetcher.fetchOfficialPhotos("Tupac", listOf("California Love"))
                // Hard capped at 3 despite TheAudioDB returning 3 extra candidates
                assertEquals(3, photos.size)
                assertEquals(ArtistOfficialPhotoFetcher.SOURCE_YTM_AVATAR, photos[0].sourceLabel)
                assertEquals(ArtistOfficialPhotoFetcher.SOURCE_DEEZER, photos[1].sourceLabel)
                assertEquals(ArtistOfficialPhotoFetcher.SOURCE_THEAUDIODB, photos[2].sourceLabel)
                // Canonical name "2Pac" was forwarded to external APIs
                assertTrue(requestedUrls.any { it.contains("q=2Pac") })
                assertTrue(requestedUrls.any { it.contains("s=2Pac") })
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun fetchOfficialPhotos_toleratesExternalFailures() = runTest {
        val tempDir = Files.createTempDirectory("fetcher_err").toFile()
        try {
            val fakeClient =
                object : InnerTubeClient() {
                    override suspend fun searchArtistsLightweight(query: String) =
                        listOf(
                            OnlineArtistSummary(
                                id = "UC_SOLO",
                                name = "Solo Artist",
                                avatarUrl = "https://yt3.googleusercontent.com/solo=w544-h544-l90-rj",
                            )
                        )

                    override suspend fun browseArtistOverview(browseId: String) =
                        OnlineArtistDetail(browseId, "Solo Artist", null, null)
                }

            val resolver =
                ArtistCoverResolver(
                    baseFilesDir = tempDir,
                    innerTubeClient = fakeClient,
                    favoriteArtistDao = EmptyFavoriteDao(),
                    recentArtistsDao = EmptyRecentDao(),
                    canFetchProvider = { true },
                    imageDownloader = { null },
                )

            val fetcher =
                ArtistOfficialPhotoFetcher(
                    innerTubeClient = fakeClient,
                    artistCoverResolver = resolver,
                ).apply {
                    customHttpGet = { throw IllegalStateException("External timeout") }
                }

            val photos = fetcher.fetchOfficialPhotos("Solo Artist")
            assertEquals(1, photos.size)
            assertEquals(ArtistOfficialPhotoFetcher.SOURCE_YTM_AVATAR, photos[0].sourceLabel)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
