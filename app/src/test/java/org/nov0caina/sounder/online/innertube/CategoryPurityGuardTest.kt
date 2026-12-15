package org.nov0caina.sounder.online.innertube

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineTrack

class CategoryPurityGuardTest {

    @Test
    fun matchMoodGenreEntryPrefersExactMatchesAndRejectsRegionalPopAndLatinPop() {
        val client = InnerTubeClient()
        val entriesWithRegionalBeforePop = listOf(
            InnerTubeParser.MoodGenreEntry("Arabic Pop", "FEmusic_moods_and_genres_category", "p_ar"),
            InnerTubeParser.MoodGenreEntry("J-Pop", "FEmusic_moods_and_genres_category", "p_jp"),
            InnerTubeParser.MoodGenreEntry("K-Pop", "FEmusic_moods_and_genres_category", "p_kp"),
            InnerTubeParser.MoodGenreEntry("Latin Pop", "FEmusic_moods_and_genres_category", "p_lp"),
            InnerTubeParser.MoodGenreEntry("Pop", "FEmusic_moods_and_genres_category", "p_pop"),
            InnerTubeParser.MoodGenreEntry("Reggaeton", "FEmusic_moods_and_genres_category", "p_reg"),
        )

        assertEquals("p_pop", client.matchMoodGenreEntry(entriesWithRegionalBeforePop, "Pop")?.params)
        assertEquals("p_reg", client.matchMoodGenreEntry(entriesWithRegionalBeforePop, "Latin & Reggaeton")?.params)
        assertEquals("p_kp", client.matchMoodGenreEntry(entriesWithRegionalBeforePop, "K-Pop")?.params)

        // When only regional variants exist without canonical Pop, must return null rather than J-Pop
        val onlyRegionalPop = listOf(
            InnerTubeParser.MoodGenreEntry("J-Pop", "FEmusic_moods_and_genres_category", "p_jp"),
            InnerTubeParser.MoodGenreEntry("K-Pop", "FEmusic_moods_and_genres_category", "p_kp"),
            InnerTubeParser.MoodGenreEntry("Cantopop", "FEmusic_moods_and_genres_category", "p_cp"),
        )
        assertNull(client.matchMoodGenreEntry(onlyRegionalPop, "Pop"))

        // Latin & Reggaeton must never fall back to Latin Pop when Reggaeton/Latin is absent
        val onlyLatinPop = listOf(
            InnerTubeParser.MoodGenreEntry("Latin Pop", "FEmusic_moods_and_genres_category", "p_lp"),
        )
        assertNull(client.matchMoodGenreEntry(onlyLatinPop, "Latin & Reggaeton"))
    }

    @Test
    fun selectCategoryPlaylistsFiltersOffGenreShelvesAndPrioritizesCorePlaylists() {
        val client = InnerTubeClient().apply {
            deviceLanguageProvider = { "es" }
        }

        val popPlaylists = listOf(
            InnerTubeParser.CategoryPlaylistRef("VL_jpop", "J-Pop Hits 2026", "Anime & J-Pop"),
            InnerTubeParser.CategoryPlaylistRef("VL_kpop", "K-Pop ON!", "Trending"),
            InnerTubeParser.CategoryPlaylistRef("VL_today", "Pop's Biggest Hits", "Featured"),
            InnerTubeParser.CategoryPlaylistRef("VL_cjk", "人気のポップス", "Trending"),
            InnerTubeParser.CategoryPlaylistRef("VL_lpop", "Latin Pop Now", "Featured"),
        )
        assertEquals(listOf("VL_today"), client.selectCategoryPlaylists(popPlaylists, "Pop", "es"))

        val latinPlaylists = listOf(
            InnerTubeParser.CategoryPlaylistRef("VL_rock_es", "Clásicos del Rock en Español", "Playlists"),
            InnerTubeParser.CategoryPlaylistRef("VL_baladas", "Baladas Románticas", "Featured"),
            InnerTubeParser.CategoryPlaylistRef("VL_pop_es", "Pop en Español", "Featured"),
            InnerTubeParser.CategoryPlaylistRef("VL_perreo", "Reggaeton Perreo 2026", "Urbano"),
            InnerTubeParser.CategoryPlaylistRef("VL_salsa", "Éxitos de Salsa y Bachata", "Tropical"),
        )
        assertEquals(listOf("VL_perreo", "VL_salsa"), client.selectCategoryPlaylists(latinPlaylists, "Latin & Reggaeton", "es"))
    }

    @Test
    fun popCategoryFiltersEastAsianScriptAndJPopKPopBleedWhileRankingWesternPopIconsFirst() = runBlocking {
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult = when (params) {
                PARAMS_ARTISTS -> OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_ts", "Taylor Swift", "https://img/ts.jpg", "90M monthly audience"),
                        OnlineArtistSummary("UC_dl", "Dua Lipa", "https://img/dl.jpg", "75M monthly audience"),
                        OnlineArtistSummary("UC_wk", "The Weeknd", "https://img/wk.jpg", "110M monthly audience"),
                        OnlineArtistSummary("UC_bm", "Bruno Mars", "https://img/bm.jpg", "85M monthly audience"),
                        OnlineArtistSummary("UC_ag", "Ariana Grande", "https://img/ag.jpg", "80M monthly audience"),
                        OnlineArtistSummary("UC_es", "Ed Sheeran", "https://img/es.jpg", "78M monthly audience"),
                        OnlineArtistSummary("UC_yoasobi", "YOASOBI", "https://img/yoasobi.jpg", "12M monthly audience"),
                        OnlineArtistSummary("UC_fujii", "Fujii Kaze", "https://img/fk.jpg", "15M monthly audience"),
                        OnlineArtistSummary("UC_bts", "BTS", "https://img/bts.jpg", "45M monthly audience"),
                    )
                )
                PARAMS_SONGS -> OnlineSearchResult(
                    tracks = listOf(
                        OnlineTrack("v_jp1", "アイドル", "YOASOBI", "THE BOOK", 213_000L, "https://img/y.jpg", artistId = "UC_yoasobi"),
                        OnlineTrack("v_jp2", "死ぬのがいいわ - Shinunoga E-Wa", "Fujii Kaze", "HELP EVER", 185_000L, "https://img/f.jpg", artistId = "UC_fujii"),
                        OnlineTrack("v_jp3", "Usseewa", "Ado", "Kyogen", 206_000L, "https://img/a.jpg", artistId = "UC_ado"),
                        OnlineTrack("v_fnf", "Bang Bang Bang", "BBpanzu", "FNF", 140_000L, "https://img/bb.jpg", artistId = "UC_bb"),
                        OnlineTrack("v_kp", "Dynamite", "BTS", "BE", 199_000L, "https://img/bts.jpg", artistId = "UC_bts"),
                        OnlineTrack("v_p1", "Anti-Hero", "Taylor Swift", "Midnights", 200_000L, "https://img/t1.jpg", artistId = "UC_ts"),
                        OnlineTrack("v_p2", "Levitating", "Dua Lipa", "Future Nostalgia", 203_000L, "https://img/t2.jpg", artistId = "UC_dl"),
                        OnlineTrack("v_p3", "Blinding Lights", "The Weeknd", "After Hours", 200_000L, "https://img/t3.jpg", artistId = "UC_wk"),
                        OnlineTrack("v_p4", "Die With A Smile", "Bruno Mars", "Single", 251_000L, "https://img/t4.jpg", artistId = "UC_bm"),
                        OnlineTrack("v_p5", "we can't be friends", "Ariana Grande", "eternal sunshine", 228_000L, "https://img/t5.jpg", artistId = "UC_ag"),
                        OnlineTrack("v_p6", "Shape of You", "Ed Sheeran", "Divide", 233_000L, "https://img/t6.jpg", artistId = "UC_es"),
                    )
                )
                else -> OnlineSearchResult()
            }

            override suspend fun browseArtist(browseId: String) =
                OnlineArtistDetail(browseId, "Pop Artist", "https://img/$browseId.jpg", null)
        }.apply {
            deviceLanguageProvider = { "es" }
        }

        val result = client.searchCategorized("Pop", isCategory = true)
        val artistNames = result.artists.map { it.name }.toSet()
        val trackArtists = result.tracks.map { it.artist }.toSet()

        assertFalse("YOASOBI" in artistNames || "YOASOBI" in trackArtists)
        assertFalse("Fujii Kaze" in artistNames || "Fujii Kaze" in trackArtists)
        assertFalse("Ado" in trackArtists)
        assertFalse("BBpanzu" in trackArtists)
        assertFalse("BTS" in artistNames || "BTS" in trackArtists)
        assertEquals(6, result.tracks.size)
        // Top 6 spotlight must contain 6 distinct Western Pop artists
        assertEquals(6, result.tracks.take(6).map { it.artist }.distinct().size)
    }

    @Test
    fun latinAndReggaetonCategoryRejectsMexicanRockIndieSynthPopAndBallads() = runBlocking {
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult = when (params) {
                PARAMS_ARTISTS -> OnlineSearchResult(
                    artists = listOf(
                        OnlineArtistSummary("UC_zoe", "Zoé", "https://img/zoe.jpg", "14M monthly audience"),
                        OnlineArtistSummary("UC_bel", "Belanova", "https://img/bel.jpg", "11M monthly audience"),
                        OnlineArtistSummary("UC_moe", "Moenia", "https://img/moe.jpg", "4M monthly audience"),
                        OnlineArtistSummary("UC_bb", "Bad Bunny", "https://img/bb.jpg", "80M monthly audience"),
                        OnlineArtistSummary("UC_dy", "Daddy Yankee", "https://img/dy.jpg", "48M monthly audience"),
                        OnlineArtistSummary("UC_kg", "Karol G", "https://img/kg.jpg", "55M monthly audience"),
                        OnlineArtistSummary("UC_fe", "Feid", "https://img/fe.jpg", "42M monthly audience"),
                        OnlineArtistSummary("UC_ra", "Rauw Alejandro", "https://img/ra.jpg", "40M monthly audience"),
                        OnlineArtistSummary("UC_rs", "Romeo Santos", "https://img/rs.jpg", "25M monthly audience"),
                    )
                )
                PARAMS_SONGS -> OnlineSearchResult(
                    tracks = listOf(
                        OnlineTrack("t_zoe", "Soñé", "Zoé", "Rocanlover", 198_000L, "https://img/1.jpg", artistId = "UC_zoe"),
                        OnlineTrack("t_bel", "Rosa Pastel", "Belanova", "Dulce Beat", 186_000L, "https://img/2.jpg", artistId = "UC_bel"),
                        OnlineTrack("t_moe", "Morir Tres Veces", "Moenia", "Adición", 237_000L, "https://img/3.jpg", artistId = "UC_moe"),
                        OnlineTrack("t_boc", "Vivo por ella", "Andrea Bocelli, Marta Sánchez", "Romanza", 260_000L, "https://img/4.jpg", artistId = "UC_boc"),
                        OnlineTrack("t_mon", "Mi Buen Amor", "Mon Laferte", "La Trenza", 225_000L, "https://img/5.jpg", artistId = "UC_mon"),
                        OnlineTrack("t_jul", "Algo Está Cambiando", "Julieta Venegas", "Sí", 241_000L, "https://img/6.jpg", artistId = "UC_jul"),
                        OnlineTrack("t_ait", "SUPERESTRELLA", "Aitana", "alpha", 170_000L, "https://img/7.jpg", artistId = "UC_ait"),
                        OnlineTrack("t_reg1", "Tití Me Preguntó", "Bad Bunny", "Un Verano Sin Ti", 243_000L, "https://img/r1.jpg", artistId = "UC_bb"),
                        OnlineTrack("t_reg2", "Gasolina", "Daddy Yankee", "Barrio Fino", 192_000L, "https://img/r2.jpg", artistId = "UC_dy"),
                        OnlineTrack("t_reg3", "PROVENZA", "Karol G", "MAÑANA SERÁ BONITO", 207_000L, "https://img/r3.jpg", artistId = "UC_kg"),
                        OnlineTrack("t_reg4", "Luna", "Feid", "FERXXOCALIPSIS", 196_000L, "https://img/r4.jpg", artistId = "UC_fe"),
                        OnlineTrack("t_reg5", "Todo De Ti", "Rauw Alejandro", "Vice Versa", 199_000L, "https://img/r5.jpg", artistId = "UC_ra"),
                        OnlineTrack("t_reg6", "Propuesta Indecente", "Romeo Santos", "Fórmula Vol. 2", 235_000L, "https://img/r6.jpg", artistId = "UC_rs"),
                    )
                )
                else -> OnlineSearchResult()
            }

            override suspend fun browseArtist(browseId: String) =
                OnlineArtistDetail(browseId, "Latin Artist", "https://img/$browseId.jpg", null)
        }.apply {
            deviceLanguageProvider = { "es" }
        }

        val result = client.searchCategorized("Latin & Reggaeton", isCategory = true)
        val blocked = listOf("Zoé", "Belanova", "Moenia", "Andrea Bocelli", "Mon Laferte", "Julieta Venegas", "Aitana")
        for (name in blocked) {
            assertFalse("$name should not appear in Latin artists", result.artists.any { it.name.contains(name, ignoreCase = true) })
            assertFalse("$name should not appear in Latin tracks", result.tracks.any { it.artist.contains(name, ignoreCase = true) })
        }
        assertEquals(
            setOf("t_reg1", "t_reg2", "t_reg3", "t_reg4", "t_reg5", "t_reg6"),
            result.tracks.map { it.id }.toSet(),
        )
    }

    @Test
    fun kPopCategoryAllowsHangulAndManualSearchNeverBlocksAnyArtistOrScript() = runBlocking {
        val client = object : InnerTubeClient() {
            override internal suspend fun fetchSearchPayload(query: String, params: String?): OnlineSearchResult {
                return if (query == "K-Pop" || query.contains("BTS") || query.contains("BLACKPINK") || query.contains("Stray Kids")) {
                    OnlineSearchResult(
                        artists = listOf(OnlineArtistSummary("UC_bts", "BTS", "https://img/bts.jpg", "45M monthly audience")),
                        tracks = listOf(OnlineTrack("v_kr", "봄날 (Spring Day)", "BTS", "You Never Walk Alone", 274_000L, "https://img/kr.jpg", artistId = "UC_bts")),
                    )
                } else {
                    OnlineSearchResult(
                        artists = listOf(
                            OnlineArtistSummary("UC_zoe", "Zoé", "https://img/zoe.jpg", "14M monthly audience"),
                            OnlineArtistSummary("UC_yoasobi", "YOASOBI", "https://img/y.jpg", "12M monthly audience"),
                        ),
                        tracks = listOf(
                            OnlineTrack("v_zoe", "Soñé", "Zoé", "Rocanlover", 198_000L, "https://img/1.jpg", artistId = "UC_zoe"),
                            OnlineTrack("v_yoa", "アイドル", "YOASOBI", "THE BOOK", 213_000L, "https://img/2.jpg", artistId = "UC_yoasobi"),
                        ),
                    )
                }
            }

            override suspend fun browseArtist(browseId: String) = when (browseId) {
                "UC_zoe" -> OnlineArtistDetail(browseId, "Zoé", "https://img/$browseId.jpg", null)
                "UC_yoasobi" -> OnlineArtistDetail(browseId, "YOASOBI", "https://img/$browseId.jpg", null)
                else -> OnlineArtistDetail(browseId, "BTS", "https://img/$browseId.jpg", null)
            }
        }.apply {
            deviceLanguageProvider = { "es" }
        }

        val kpop = client.searchCategorized("K-Pop", isCategory = true)
        assertTrue(kpop.tracks.any { it.id == "v_kr" })
        assertTrue(kpop.artists.any { it.name == "BTS" })

        val manualZoe = client.searchCategorized("Zoé", isCategory = false)
        assertTrue(manualZoe.artists.any { it.name == "Zoé" })
        assertTrue(manualZoe.tracks.any { it.id == "v_zoe" })

        val manualYoasobi = client.searchCategorized("YOASOBI", isCategory = false)
        assertTrue(manualYoasobi.artists.any { it.name == "YOASOBI" })
        assertTrue(manualYoasobi.tracks.any { it.id == "v_yoa" })
    }
}
