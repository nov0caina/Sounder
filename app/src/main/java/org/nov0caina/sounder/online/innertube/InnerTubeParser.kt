package org.nov0caina.sounder.online.innertube

import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject
import org.nov0caina.sounder.online.model.AudioQuality
import org.nov0caina.sounder.online.model.OnlineAlbumDetail
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistDetail
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineSearchResult
import org.nov0caina.sounder.online.model.OnlineSearchSuggestionEntity
import org.nov0caina.sounder.online.model.OnlineSearchSuggestions
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.online.model.SearchQuerySuggestion
import org.nov0caina.sounder.online.model.SearchSuggestionRun
import org.nov0caina.sounder.online.model.StreamInfo
import org.nov0caina.sounder.util.SongMatcher
import timber.log.Timber as L

/**
 * Handles parsing and normalization of responses from YouTube Music's InnerTube API.
 */
object InnerTubeParser {

    internal const val MUSIC_VIDEO_TYPE_ATV = "MUSIC_VIDEO_TYPE_ATV"
    internal const val MUSIC_VIDEO_TYPE_OMV = "MUSIC_VIDEO_TYPE_OMV"
    internal const val CATEGORY_MIN_SUBSCRIBERS = 10_000.0
    internal const val MAX_SUGGESTION_QUERIES = 10
    internal const val MAX_SUGGESTION_ENTITIES = 8

    internal data class MoodGenreEntry(
        val title: String,
        val browseId: String,
        val params: String,
    )

    internal data class CategoryPlaylistRef(
        val browseId: String,
        val title: String,
        val shelfHeader: String? = null,
    )

    internal data class CategoryBrowsePayload(
        val tracks: List<OnlineTrack> = emptyList(),
        val artists: List<OnlineArtistSummary> = emptyList(),
        val playlistBrowseIds: List<String> = emptyList(),
        val playlists: List<CategoryPlaylistRef> = emptyList(),
    )

    internal val LIVE_TITLE_REGEX = Regex(
        """(?i)(?:[\(\[]|\s+-\s+|\b)(?:live(?:\s+at|\s+in|\s+from|\s+version|\s+session)?|en\s+vivo|ao\s+vivo)(?:[\)\]]|\b)"""
    )

    internal val REMIX_TITLE_REGEX = Regex(
        """(?i)(?:[\(\[]|\s+-\s+|\b)(?:remix|rmx|vip\s+mix|club\s+mix|extended\s+mix|dub\s+mix)(?:[\)\]]|\b)"""
    )

    private val NON_ARTIST_PAGE_TYPES = setOf(
        "MUSIC_PAGE_TYPE_USER_CHANNEL",
        "MUSIC_PAGE_TYPE_USER_PROFILE",
        "MUSIC_PAGE_TYPE_PODCAST_SHOW",
        "MUSIC_PAGE_TYPE_PODCAST_EPISODE",
        "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE"
    )

    private val NON_ARTIST_SUBTITLE_LABELS = setOf(
        "profile", "perfil",
        "channel", "canal",
        "podcast", "podcasts",
        "episode", "episodio",
        "show", "programa",
        "audiobook", "audiolibro"
    )

    private val NON_MUSIC_AUDIO_LABELS = setOf(
        "episode", "episodio",
        "podcast", "podcasts",
        "audiobook", "audiolibro"
    )

    private val AUDIENCE_METRIC_KEYWORDS = listOf(
        "monthly audience", "monthly listener", "oyentes mensuales", "oyentes",
        "auditeurs", "hörer", "listeners", "ascoltatori", "ouvintes"
    )

    private val SUBSCRIBER_METRIC_KEYWORDS = listOf(
        "subscriber", "subscribers", "suscriptor", "suscriptores", "abonnés", "abonnenten", "inscritos"
    )

    private val GENERIC_CHANNEL_NAME_REGEX = Regex(
        """(?i)(\b(songs?|canciones|acordes|chords|radio|karaoke|tutorial|lyrics?|letras?|playlist|compilaci[oó]n|compilation|mix|mashup|covers?|tribute|8d|slowed|reverb|nightcore|sped\s+up|bass\s+boosted|ringtones?|podcast|podcasts|reupload|ai\s+music|musica\s+ia|ai\s+cover|suno|udio|fm|tv|type\s+beats?|background\s+music|work\s+music|study\s+music|gym\s+music|workout\s+music|sleep\s+music|music\s+explorer|beats?)\b|[-_\s](ia|ai)$)"""
    )

    private val GENRE_SPAM_CHANNEL_REGEX = Regex(
        """(?i)\b(metal|rock|pop|k-?pop|hip\s*hop|rap|trap|jazz|blues|classical|ambient|lofi|lo-fi|chill|chillout|focus|workout|party|gaming|edm|electronic|dance|indie|r&b|rnb|soul|latin|reggaeton|salsa|cumbia|bachata|worship|christian|cristian[oa]s?|alabanza|gospel|phonk|synthwave|beats?|study|work|gym|fitness|club|instrumental|explorer)\b"""
    )

    private val CATEGORY_GENERIC_LABEL_REGEX = Regex(
        """(?i)(?:^(?:the\s+)?(?:electronic|dance|edm|hip[\s-]*hop|rap|trap|rock|metal|pop|k[\s-]*pop|jazz|blues|latin|reggaeton|classical|indie|r&b|rnb|soul|christian|worship|gospel|workout|focus|party|chill|chillout|lofi|lo-fi|ambient|study|work|gym|fitness|sleep|club)\s+(?:music|beats?|songs?|hits?|radio|mix(?:es)?|playlist|explorer|work\s+music|channel|vibes|tracks?|instrumental|tv|fm|harry|kids|baby|toddler|nursery)\b|\b(?:hip[\s-]*hop|lofi|lo-fi|trap|rap|chill|study|workout|gym|electronic|ambient|type)\s+beats?\b|\b(?:work\s+music|study\s+music|music\s+explorer|background\s+music|gym\s+music|workout\s+music|sleep\s+music|focus\s+music|chill\s+music|party\s+music|electronic\s+music|chill\s+hits)\b)"""
    )

    private val CATEGORY_STOP_WORDS = setOf(
        "artists", "artistas", "composers", "canciones", "songs", "music", "musica", "mix", "and", "y",
    )

    private val CATEGORY_HOMONYM_ALIASES = mapOf(
        "electronic" to setOf("electronic", "dance", "edm"),
        "dance" to setOf("electronic", "dance", "edm"),
        "hip" to setOf("hip hop", "hiphop", "hip-hop", "rap"),
        "hiphop" to setOf("hip hop", "hiphop", "hip-hop", "rap"),
        "rap" to setOf("hip hop", "hiphop", "hip-hop", "rap"),
        "rock" to setOf("rock"),
        "metal" to setOf("metal", "heavy metal"),
        "pop" to setOf("pop"),
        "kpop" to setOf("k-pop", "kpop"),
        "jazz" to setOf("jazz", "blues"),
        "blues" to setOf("jazz", "blues"),
        "latin" to setOf("latin", "reggaeton"),
        "classical" to setOf("classical"),
        "indie" to setOf("indie", "indie rock", "alternative"),
        "rnb" to setOf("r&b", "rnb", "soul"),
        "r&b" to setOf("r&b", "rnb", "soul"),
        "focus" to setOf("focus"),
        "chill" to setOf("chill", "chillout"),
        "workout" to setOf("workout", "fitness"),
        "party" to setOf("party"),
    )

    private val JUNK_TRACK_TITLE_REGEX = Regex(
        """(?i)\b(karaoke\s+version|backing\s+track|guitar\s+lesson|piano\s+tutorial|how\s+to\s+play|ringtone|full\s+podcast)\b"""
    )

    private val VIDEO_SHELF_HEADER_REGEX = Regex(
        """(?i)\b(videos?|music\s+videos?|top\s+music\s+videos?|videos?\s+musicales?|videoclips?|clips?)\b"""
    )

    internal val VIDEO_TITLE_REGEX = Regex(
        """(?i)(?:\b(?:official\s+(?:music\s+)?video|video\s+oficial|music\s+video|lyric\s+video|official\s+visualizer|visualizer)\b|[\(\[]\s*m/?v\s*[\)\]])"""
    )

    private val DIACRITIC_MN_REGEX = Regex("\\p{Mn}+")
    private val METRIC_COUNT_REGEX = Regex("""(?i)(\d+(?:[.,]\d+)?)\s*([kmb]|mil)?""")
    private val CATEGORY_SPLIT_REGEX = Regex("""[\s/,&-]+""")
    private val NON_ALNUM_LOWER_REGEX = Regex("""[^a-z0-9]""")
    private val DURATION_REGEX = Regex("""^(\d{1,2}:)?\d{1,2}:\d{2}$""")
    private val INLINE_COUNT_REGEX = Regex("""(?i)\d+([.,]\d+)?\s*(m|k|b|mil|millones|views|visualizaciones|plays|reproducciones|oyentes|suscriptores?|subscribers?|canciones?|songs?)""")
    private val WORD_YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")
    private val FOUR_DIGIT_YEAR_REGEX = Regex("""^\d{4}$""")
    private val EP_WORD_REGEX = Regex("""\bep\b""")
    private val EPS_WORD_REGEX = Regex("""\beps?\b""")
    private val UPGRADE_W_H_REGEX = Regex("=w\\d+-h\\d+[^&?]*")
    private val UPGRADE_S_REGEX = Regex("=s\\d+[^&?]*")
    private val STRIP_W_H_END_REGEX = Regex("=w\\d+-h\\d+.*$")
    private val STRIP_S_END_REGEX = Regex("=s\\d+.*$")
    private val WIKI_TRAILER_REGEX = Regex("""(?is)[\s\n]*(From Wikipedia|De Wikipedia|Fuente:\s*Wikipedia).*$""")
    private val URL_PAREN_REGEX = Regex("""\(?\s*https?://\S+\s*\)?""")

    private val SONG_LABELS = setOf(
        "song", "canción", "cancion", "track", "pista", "chanson", "lied", "faixa", "brano"
    )
    private val VIDEO_LABELS = setOf(
        "video", "vídeo", "music video", "video musical", "clip", "vídeo musical"
    )
    private val IGNORED_TYPE_LABELS = setOf(
        "song", "canción", "cancion",
        "video", "vídeo",
        "track", "pista",
        "single", "sencillo",
        "ep",
        "album", "álbum",
        "playlist", "lista de reproducción", "lista de reproduccion",
        "artist", "artista"
    )
    private val ARTIST_SEPARATORS = setOf(
        "&", ",", "feat.", "feat", "ft.", "ft", "y", "with", "+", "x", "vs.", "vs", "prod.", "prod"
    )
    private val RELEASE_TYPE_LABELS = setOf(
        "album", "álbum", "single", "sencillo", "ep", "e.p."
    )
    private val IGNORED_BYLINE_SEPARATORS = setOf(
        "•", "·", ",", "&", "feat.", "ft.", "with", "x", "/"
    )

    private fun normalizeAsciiLower(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKD)
            .replace(DIACRITIC_MN_REGEX, "")
            .lowercase()
            .trim()

    internal fun isVideoShelfHeader(rawHeader: String?): Boolean {
        if (rawHeader.isNullOrBlank()) return false
        return VIDEO_SHELF_HEADER_REGEX.containsMatchIn(normalizeAsciiLower(rawHeader))
    }

    internal fun isVideoTitle(title: String?): Boolean {
        if (title.isNullOrBlank()) return false
        return VIDEO_TITLE_REGEX.containsMatchIn(normalizeAsciiLower(title))
    }

    internal fun isVideoThumbnail(thumbnails: JSONArray?): Boolean {
        if (thumbnails == null || thumbnails.length() == 0) return false
        val last = thumbnails.optJSONObject(thumbnails.length() - 1) ?: return false
        val url = last.optString("url").lowercase()
        if (url.contains("i.ytimg.com") || url.contains("ytimg.com/vi/")) {
            return true
        }
        val width = last.optInt("width", 0)
        val height = last.optInt("height", 0)
        return width > 0 && height > 0 && width.toDouble() / height.toDouble() > 1.15
    }

    internal val EXPLICIT_TITLE_REGEX = Regex(
        """(?i)(?:[\(\[]|\b)(explicit|uncensored|sin\s+censura)(?:[\)\]]|\b)"""
    )

    internal val CLEAN_TITLE_REGEX = Regex(
        """(?i)(?:[\(\[]|\s+-\s+|\b)(clean(\s+version|\s+edit)?|radio\s+edit|censored|censurad[ao])(?:[\)\]]|\b)"""
    )

    internal val STRIP_EDITION_TAGS_REGEX = Regex(
        """(?i)(?:\s*[\(\[](?:clean(?:\s+version|\s+edit)?|radio\s+edit|censored|censurad[ao]|explicit|uncensored|sin\s+censura)[\)\]]|\s+-\s+(?:clean(?:\s+version|\s+edit)?|radio\s+edit|explicit))"""
    )

    internal fun parseExplicitFromBadges(badges: JSONArray?): Boolean {
        if (badges == null) return false
        for (i in 0 until badges.length()) {
            val badgeObj = badges.optJSONObject(i)?.optJSONObject("musicInlineBadgeRenderer") ?: continue
            val iconType = badgeObj.optJSONObject("icon")?.optString("iconType").orEmpty()
            if (iconType.equals("MUSIC_EXPLICIT_BADGE", ignoreCase = true)) {
                return true
            }
            val nestedLabel = badgeObj.optJSONObject("accessibilityData")
                ?.optJSONObject("accessibilityData")
                ?.optString("label")
                .orEmpty()
            val directLabel = badgeObj.optString("accessibilityData", "")
            if (nestedLabel.contains("explicit", ignoreCase = true) ||
                nestedLabel.contains("explícit", ignoreCase = true) ||
                directLabel.contains("explicit", ignoreCase = true) ||
                directLabel.contains("explícit", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    internal fun parseMetricCount(text: String?): Double? {
        if (text.isNullOrBlank()) return null
        val match = METRIC_COUNT_REGEX.find(text.replace(",", "")) ?: return null
        val rawNum = match.groupValues[1].toDoubleOrNull() ?: return null
        return when (match.groupValues[2].lowercase()) {
            "k", "mil" -> rawNum * 1_000.0
            "m" -> rawNum * 1_000_000.0
            "b" -> rawNum * 1_000_000_000.0
            else -> rawNum
        }
    }

    internal fun hasMonthlyAudienceMetric(subtitle: String?): Boolean {
        if (subtitle.isNullOrBlank()) return false
        val lower = subtitle.lowercase()
        return AUDIENCE_METRIC_KEYWORDS.any { lower.contains(it) }
    }

    internal fun isLowQualityUserChannel(name: String, subtitle: String?): Boolean {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return true
        if (hasMonthlyAudienceMetric(subtitle)) return false

        val lowerSub = subtitle?.lowercase().orEmpty()
        val hasSubscriberMetric = SUBSCRIBER_METRIC_KEYWORDS.any { lowerSub.contains(it) }
        if (hasSubscriberMetric) {
            if (GENERIC_CHANNEL_NAME_REGEX.containsMatchIn(trimmedName)) return true
            val count = parseMetricCount(lowerSub) ?: 0.0
            if (GENRE_SPAM_CHANNEL_REGEX.containsMatchIn(trimmedName) && count < 50_000.0) return true
        }
        return false
    }

    /**
     * Strict category-mode channel hygiene filter that rejects generic beat farms / compilation
     * labels even when they carry monthly audience metrics, enforces a 10K subscriber floor on
     * unverified subscriber-only channels (preserving [allowlistedNormNames]), and excludes exact
     * homonymous genre names (e.g. "Electronic" in Electronic/Dance, "Focus" in Focus).
     */
    internal fun isCategorySpamChannel(
        name: String,
        subtitle: String?,
        categoryQuery: String,
        allowlistedNormNames: Set<String> = emptySet(),
    ): Boolean {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return true
        val normName = normalizeAsciiLower(trimmedName)
        if (normName in allowlistedNormNames) return false

        // 1. Generic beat-farm / genre-label channels rejected even with monthly audience
        if (CATEGORY_GENERIC_LABEL_REGEX.containsMatchIn(normName)) return true

        // 2. Exact homonym collision with the active category/mood (e.g. band "Electronic" or "Focus")
        val normCat = normalizeAsciiLower(categoryQuery)
        val catTokens = normCat.split(CATEGORY_SPLIT_REGEX)
            .filter { it.isNotEmpty() && it !in CATEGORY_STOP_WORDS }
        val homonyms = buildSet {
            add(normCat)
            for (tok in catTokens) {
                add(tok)
                CATEGORY_HOMONYM_ALIASES[tok]?.let(::addAll)
            }
            if (catTokens.isNotEmpty()) add(catTokens.joinToString(" "))
            if (catTokens.size >= 2) add(catTokens.joinToString(""))
        }
        val compactNormName = normName.replace(NON_ALNUM_LOWER_REGEX, "")
        if (homonyms.any { h ->
                val cleanH = h.trim()
                cleanH.isNotEmpty() && (normName == cleanH || compactNormName == cleanH.replace(NON_ALNUM_LOWER_REGEX, ""))
            }
        ) {
            return true
        }

        // 3. Shared low-quality user channel checks (reuploads, AI, lyrics, karaoke)
        if (isLowQualityUserChannel(trimmedName, subtitle)) return true

        // 4. Category-mode subscriber floor when monthly audience metric is absent
        if (!hasMonthlyAudienceMetric(subtitle)) {
            val lowerSub = subtitle?.lowercase().orEmpty()
            val hasSubMetric = SUBSCRIBER_METRIC_KEYWORDS.any { lowerSub.contains(it) }
            if (hasSubMetric) {
                val count = parseMetricCount(lowerSub) ?: 0.0
                if (count < CATEGORY_MIN_SUBSCRIBERS) return true
            }
        }
        return false
    }

    internal fun hasArtistMetricPart(text: String): Boolean {
        val lower = text.lowercase()
        return hasMonthlyAudienceMetric(text) || SUBSCRIBER_METRIC_KEYWORDS.any { lower.contains(it) }
    }

    private fun shouldDiscardArtistInParser(
        title: String,
        subtitle: String?,
        @Suppress("UNUSED_PARAMETER") pageType: String?
    ): Boolean = isLowQualityUserChannel(title, subtitle)


    /**
     * Parses YouTube Music `/youtubei/v1/music/get_search_suggestions` responses into
     * bold-annotated text query completions and filtered direct entity shortcuts (verified artists,
     * official `ATV` songs, and albums).
     */
    fun parseSearchSuggestions(jsonString: String): OnlineSearchSuggestions {
        if (jsonString.isBlank()) return OnlineSearchSuggestions.EMPTY
        return try {
            val root = JSONObject(jsonString)
            parseSearchSuggestions(root)
        } catch (e: Exception) {
            L.w(e, "Failed to parse InnerTube search suggestions JSON")
            OnlineSearchSuggestions.EMPTY
        }
    }

    internal fun parseSearchSuggestions(root: JSONObject): OnlineSearchSuggestions {
        val contents = root.optJSONArray("contents") ?: return OnlineSearchSuggestions.EMPTY
        val queries = mutableListOf<SearchQuerySuggestion>()
        val seenQueries = HashSet<String>()
        val entities = mutableListOf<OnlineSearchSuggestionEntity>()
        val seenEntityIds = HashSet<String>()

        for (i in 0 until contents.length()) {
            val sectionContents = contents.optJSONObject(i)
                ?.optJSONObject("searchSuggestionsSectionRenderer")
                ?.optJSONArray("contents") ?: continue

            for (j in 0 until sectionContents.length()) {
                val item = sectionContents.optJSONObject(j) ?: continue

                item.optJSONObject("searchSuggestionRenderer")?.let { suggestionRenderer ->
                    if (queries.size < MAX_SUGGESTION_QUERIES) {
                        parseQuerySuggestion(suggestionRenderer)?.let { parsed ->
                            if (seenQueries.add(parsed.query.lowercase())) {
                                queries.add(parsed)
                            }
                        }
                    }
                    return@let
                }

                item.optJSONObject("musicResponsiveListItemRenderer")?.let { entityRenderer ->
                    if (entities.size < MAX_SUGGESTION_ENTITIES) {
                        parseSuggestionEntity(entityRenderer)?.let { entity ->
                            if (seenEntityIds.add(entity.stableId)) {
                                entities.add(entity)
                            }
                        }
                    }
                }
            }
        }

        return OnlineSearchSuggestions(queries = queries, entities = entities)
    }

    private fun parseQuerySuggestion(renderer: JSONObject): SearchQuerySuggestion? {
        val runsArray = renderer.optJSONObject("suggestion")?.optJSONArray("runs")
        val runs = mutableListOf<SearchSuggestionRun>()
        if (runsArray != null) {
            for (k in 0 until runsArray.length()) {
                val runObj = runsArray.optJSONObject(k) ?: continue
                val text = runObj.optString("text", "")
                if (text.isNotEmpty()) {
                    runs.add(SearchSuggestionRun(text = text, isBold = runObj.optBoolean("bold", false)))
                }
            }
        }

        val endpointQuery = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("searchEndpoint")
            ?.optString("query")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val joinedRuns = runs.joinToString("") { it.text }.trim()
        val query = endpointQuery ?: joinedRuns
        if (query.isBlank()) return null

        val finalRuns = if (runs.isNotEmpty() && joinedRuns.equals(query, ignoreCase = true)) {
            runs
        } else {
            listOf(SearchSuggestionRun(text = query, isBold = false))
        }
        return SearchQuerySuggestion(query = query, runs = finalRuns)
    }

    private fun parseSuggestionEntity(renderer: JSONObject): OnlineSearchSuggestionEntity? {
        val flexColumns = renderer.optJSONArray("flexColumns") ?: return null
        if (flexColumns.length() < 1) return null

        val col0Runs = flexColumns.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")
        val title = col0Runs?.optJSONObject(0)?.optString("text")?.trim()
        if (title.isNullOrBlank()) return null

        var navEndpoint = renderer.optJSONObject("navigationEndpoint")
        if (navEndpoint == null && col0Runs.length() > 0) {
            navEndpoint = col0Runs.optJSONObject(0)?.optJSONObject("navigationEndpoint")
        }
        val browseEndpoint = navEndpoint?.optJSONObject("browseEndpoint")
        val browseId = browseEndpoint?.optString("browseId")?.trim().orEmpty()
        val pageType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType")
            ?.trim()
            .orEmpty()

        val col1Runs = if (flexColumns.length() > 1) {
            flexColumns.optJSONObject(1)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")
        } else {
            null
        }
        val subtitleParts = mutableListOf<String>()
        if (col1Runs != null) {
            for (k in 0 until col1Runs.length()) {
                val text = col1Runs.optJSONObject(k)?.optString("text")?.trim().orEmpty()
                if (text.isNotEmpty() && text != "•" && text != "·") {
                    subtitleParts.add(text)
                }
            }
        }

        if (NON_ARTIST_PAGE_TYPES.contains(pageType) ||
            browseId.startsWith("MPSP") ||
            browseId.startsWith("MPED") ||
            subtitleParts.any { NON_MUSIC_AUDIO_LABELS.contains(it.lowercase()) }
        ) {
            return null
        }

        val isPlaylist = pageType == "MUSIC_PAGE_TYPE_PLAYLIST" ||
            browseId.startsWith("VL") ||
            browseId.startsWith("PL") ||
            subtitleParts.any {
                it.equals("Playlist", ignoreCase = true) ||
                    it.equals("Lista de reproducción", ignoreCase = true) ||
                    it.equals("Lista de reproduccion", ignoreCase = true)
            }
        if (isPlaylist) return null

        val hasTopWatchEndpoint = navEndpoint?.optJSONObject("watchEndpoint") != null

        // 1. Album shortcut
        val isAlbum = !hasTopWatchEndpoint && (
            pageType == "MUSIC_PAGE_TYPE_ALBUM" ||
                browseId.startsWith("MPREb_") ||
                browseId.startsWith("OLAK5uy_")
            )
        if (isAlbum) {
            val baseAlbum = parseResponsiveAlbumItem(renderer) ?: return null
            var artistName: String? = baseAlbum.artistName
            var artistId: String? = baseAlbum.artistId
            if (col1Runs != null) {
                for (k in 0 until col1Runs.length()) {
                    val runObj = col1Runs.optJSONObject(k) ?: continue
                    val text = runObj.optString("text").trim()
                    if (text.isEmpty() || text == "•" || text == "·") continue
                    val lower = text.lowercase()
                    if (lower in ALBUM_TYPE_LABELS || WORD_YEAR_REGEX.matches(text)) continue
                    val runBrowse = runObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                    val runBrowseId = runBrowse?.optString("browseId")?.trim().orEmpty()
                    val runPageType = runBrowse?.optJSONObject("browseEndpointContextSupportedConfigs")
                        ?.optJSONObject("browseEndpointContextMusicConfig")
                        ?.optString("pageType")
                        ?.trim()
                        .orEmpty()
                    if (runPageType == "MUSIC_PAGE_TYPE_ARTIST" || runBrowseId.startsWith("UC")) {
                        artistName = text
                        if (runBrowseId.isNotBlank()) artistId = runBrowseId
                        break
                    } else if (artistName == null) {
                        artistName = text
                    }
                }
            }
            if (artistId == null) {
                artistId = extractMenuArtistBrowseId(renderer)
            }
            return OnlineSearchSuggestionEntity.Album(
                baseAlbum.copy(artistName = artistName, artistId = artistId)
            )
        }

        // 2. Artist shortcut
        val isFirstBadgeArtist = subtitleParts.firstOrNull()?.equals("Artist", ignoreCase = true) == true ||
            subtitleParts.firstOrNull()?.equals("Artista", ignoreCase = true) == true
        val hasArtistBadge = subtitleParts.any {
            it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true)
        }
        val hasArtistMetric = subtitleParts.any(::hasArtistMetricPart)
        val hasNonArtistSubtitle = subtitleParts.any { part ->
            NON_ARTIST_SUBTITLE_LABELS.any { part.equals(it, ignoreCase = true) }
        }
        val isArtist = !hasTopWatchEndpoint &&
            !hasNonArtistSubtitle &&
            browseId.isNotBlank() &&
            (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (browseId.startsWith("UC") && (isFirstBadgeArtist || hasArtistBadge || hasArtistMetric))) &&
            !title.equals("Various Artists", ignoreCase = true) &&
            !title.equals("Varios Artistas", ignoreCase = true)
        if (isArtist) {
            val subtitle = subtitleParts
                .filterNot { it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true) }
                .joinToString(" • ")
                .ifBlank { null }
            if (shouldDiscardArtistInParser(title, subtitle, pageType)) return null
            val thumbnails = renderer.optJSONObject("thumbnail")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            val thumbUrl = if (thumbnails != null && thumbnails.length() > 0) {
                upgradeArtworkResolution(thumbnails.getJSONObject(thumbnails.length() - 1).optString("url"))
            } else {
                null
            }
            return OnlineSearchSuggestionEntity.Artist(
                OnlineArtistSummary(
                    id = browseId,
                    name = title,
                    avatarUrl = thumbUrl,
                    subtitle = subtitle,
                )
            )
        }

        // 3. Official ATV Song shortcut
        val track = parseTrackItem(renderer, isSongsOnlyContext = false) ?: return null
        return OnlineSearchSuggestionEntity.Song(track)
    }

    private val ALBUM_TYPE_LABELS = setOf(
        "album", "álbum", "ep", "single", "sencillo"
    )

    /**
     * Parses search response JSON into categorized artists and official ATV tracks.
     */
    fun parseMultiCategorySearch(jsonString: String, isSongsOnlyContext: Boolean = false): OnlineSearchResult {
        return try {
            parseMultiCategorySearch(JSONObject(jsonString), isSongsOnlyContext)
        } catch (e: Exception) {
            L.w(e, "Failed to parse multi-category search results")
            OnlineSearchResult()
        }
    }

    internal fun parseMultiCategorySearch(root: JSONObject, isSongsOnlyContext: Boolean = false): OnlineSearchResult {
        val artists = mutableListOf<OnlineArtistSummary>()
        val tracks = mutableListOf<OnlineTrack>()
        val seenArtistIds = mutableSetOf<String>()
        val seenTrackIds = mutableSetOf<String>()

        try {
            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("tabbedSearchResultsRenderer")
                ?.optJSONArray("tabs") ?: return OnlineSearchResult()

            if (tabs.length() == 0) return OnlineSearchResult()

            val tabRenderer = tabs.getJSONObject(0).optJSONObject("tabRenderer")
            val sectionListContents = tabRenderer?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return OnlineSearchResult()

            for (i in 0 until sectionListContents.length()) {
                val section = sectionListContents.getJSONObject(i)

                // 1. Check musicCardShelfRenderer (top card result)
                val card = section.optJSONObject("musicCardShelfRenderer")
                if (card != null) {
                    parseCardShelf(card, artists, seenArtistIds, tracks, seenTrackIds)
                }

                // 2. Check musicShelfRenderer
                val musicShelf = section.optJSONObject("musicShelfRenderer")
                if (musicShelf != null) {
                    val shelfTitle = musicShelf.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    if (isVideoShelfHeader(shelfTitle)) continue
                    val contents = musicShelf.optJSONArray("contents") ?: continue
                    for (j in 0 until contents.length()) {
                        val item = contents.getJSONObject(j)
                        val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        parseSearchListItem(renderer, artists, seenArtistIds, tracks, seenTrackIds, isSongsOnlyContext)
                    }
                }

                // 3. Check itemSectionRenderer
                val itemSection = section.optJSONObject("itemSectionRenderer")
                if (itemSection != null) {
                    val contents = itemSection.optJSONArray("contents") ?: continue
                    for (j in 0 until contents.length()) {
                        val item = contents.getJSONObject(j)
                        val renderer = item.optJSONObject("musicResponsiveListItemRenderer")
                        if (renderer != null) {
                            parseSearchListItem(renderer, artists, seenArtistIds, tracks, seenTrackIds, isSongsOnlyContext)
                        }
                        val nestedShelf = item.optJSONObject("musicShelfRenderer")
                        if (nestedShelf != null) {
                            val nestedTitle = nestedShelf.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                            if (isVideoShelfHeader(nestedTitle)) continue
                            val nestedContents = nestedShelf.optJSONArray("contents") ?: continue
                            for (k in 0 until nestedContents.length()) {
                                val nestedRenderer = nestedContents.getJSONObject(k).optJSONObject("musicResponsiveListItemRenderer") ?: continue
                                parseSearchListItem(nestedRenderer, artists, seenArtistIds, tracks, seenTrackIds, isSongsOnlyContext)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse multi-category search results")
        }

        return OnlineSearchResult(
            artists = artists,
            tracks = prioritizeExplicitTracks(tracks)
        )
    }

    /**
     * Extracts the next search continuation token from an initial YouTube Music search response.
     */
    fun extractSearchContinuationToken(jsonString: String): String? {
        return try {
            extractSearchContinuationToken(JSONObject(jsonString))
        } catch (_: Exception) {
            null
        }
    }

    internal fun extractSearchContinuationToken(root: JSONObject): String? {
        return try {
            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("tabbedSearchResultsRenderer")
                ?.optJSONArray("tabs") ?: return null
            if (tabs.length() == 0) return null
            val sectionListContents = tabs.getJSONObject(0)
                .optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return null

            for (i in 0 until sectionListContents.length()) {
                val section = sectionListContents.getJSONObject(i)
                val shelf = section.optJSONObject("musicShelfRenderer")
                    ?: section.optJSONObject("itemSectionRenderer")
                        ?.optJSONArray("contents")
                        ?.optJSONObject(0)
                        ?.optJSONObject("musicShelfRenderer")
                val token = extractContinuationFromShelf(shelf)
                if (!token.isNullOrBlank()) return token
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses a search continuation response JSON into results and an optional subsequent token.
     */
    fun parseSearchContinuation(jsonString: String, isSongsOnlyContext: Boolean = false): Pair<OnlineSearchResult, String?> {
        val artists = mutableListOf<OnlineArtistSummary>()
        val tracks = mutableListOf<OnlineTrack>()
        val seenArtistIds = mutableSetOf<String>()
        val seenTrackIds = mutableSetOf<String>()
        var nextToken: String? = null

        try {
            val root = JSONObject(jsonString)
            val shelfContinuation = root.optJSONObject("continuationContents")
                ?.optJSONObject("musicShelfContinuation")
            if (shelfContinuation != null) {
                nextToken = extractContinuationFromShelf(shelfContinuation)
                val contents = shelfContinuation.optJSONArray("contents")
                if (contents != null) {
                    for (j in 0 until contents.length()) {
                        val renderer = contents.getJSONObject(j)
                            .optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        parseSearchListItem(renderer, artists, seenArtistIds, tracks, seenTrackIds, isSongsOnlyContext)
                    }
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse search continuation response")
        }

        val result = OnlineSearchResult(
            artists = artists,
            tracks = prioritizeExplicitTracks(tracks)
        )
        return result to nextToken
    }

    private fun extractContinuationFromShelf(shelf: JSONObject?): String? {
        if (shelf == null) return null
        val continuations = shelf.optJSONArray("continuations")
        if (continuations != null) {
            for (i in 0 until continuations.length()) {
                val token = continuations.optJSONObject(i)
                    ?.optJSONObject("nextContinuationData")
                    ?.optString("continuation")
                if (!token.isNullOrBlank()) return token
            }
        }
        val contents = shelf.optJSONArray("contents")
        if (contents != null) {
            for (i in contents.length() - 1 downTo 0) {
                val token = contents.optJSONObject(i)
                    ?.optJSONObject("continuationItemRenderer")
                    ?.optJSONObject("continuationEndpoint")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
                if (!token.isNullOrBlank()) return token
            }
        }
        return null
    }

    private fun parseCardShelf(
        card: JSONObject,
        artists: MutableList<OnlineArtistSummary>,
        seenArtistIds: MutableSet<String>,
        tracks: MutableList<OnlineTrack>,
        seenTrackIds: MutableSet<String>
    ) {
        val titleRuns = card.optJSONObject("title")?.optJSONArray("runs")
        val title = titleRuns?.optJSONObject(0)?.optString("text") ?: return
        val navEndpoint = titleRuns.optJSONObject(0)?.optJSONObject("navigationEndpoint")
        val browseEndpoint = navEndpoint?.optJSONObject("browseEndpoint")
        val browseId = browseEndpoint?.optString("browseId")
        val pageType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType")

        val subtitleRuns = card.optJSONObject("subtitle")?.optJSONArray("runs")
        val subtitleParts = mutableListOf<String>()
        if (subtitleRuns != null) {
            for (i in 0 until subtitleRuns.length()) {
                val text = subtitleRuns.getJSONObject(i).optString("text").trim()
                if (text != "•" && text.isNotEmpty()) subtitleParts.add(text)
            }
        }
        val hasArtistBadge = subtitleParts.any { it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true) }
        val hasArtistMetric = subtitleParts.any(::hasArtistMetricPart)
        val hasNonArtistSubtitle = subtitleParts.any { part ->
            NON_ARTIST_SUBTITLE_LABELS.any { part.equals(it, ignoreCase = true) }
        }
        val isBlockedPageType = NON_ARTIST_PAGE_TYPES.contains(pageType)
        val isBlockedBrowseId = browseId?.startsWith("MPSP") == true || browseId?.startsWith("MPED") == true

        val isArtist = !isBlockedPageType && !isBlockedBrowseId && !hasNonArtistSubtitle &&
            (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (browseId?.startsWith("UC") == true && (hasArtistBadge || hasArtistMetric))) &&
            navEndpoint?.optJSONObject("watchEndpoint") == null &&
            browseId?.startsWith("MPREb_") != true &&
            browseId?.startsWith("VL") != true &&
            browseId?.startsWith("PL") != true &&
            !title.equals("Various Artists", ignoreCase = true) &&
            !title.equals("Varios Artistas", ignoreCase = true)

        val thumbnails = card.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
        val thumbUrl = if (thumbnails != null && thumbnails.length() > 0) {
            upgradeArtworkResolution(thumbnails.getJSONObject(thumbnails.length() - 1).optString("url"))
        } else null

        if (isArtist && !browseId.isNullOrBlank()) {
            val subtitle = subtitleParts
                .filterNot { it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true) }
                .joinToString(" • ")
                .ifBlank { null }
            if (!shouldDiscardArtistInParser(title, subtitle, pageType) && seenArtistIds.add(browseId)) {
                artists.add(OnlineArtistSummary(id = browseId, name = title, avatarUrl = thumbUrl, subtitle = subtitle))
            }
        }
    }

    private fun parseSearchListItem(
        renderer: JSONObject,
        artists: MutableList<OnlineArtistSummary>,
        seenArtistIds: MutableSet<String>,
        tracks: MutableList<OnlineTrack>,
        seenTrackIds: MutableSet<String>,
        isSongsOnlyContext: Boolean = false
    ) {
        val flexColumns = renderer.optJSONArray("flexColumns") ?: return
        if (flexColumns.length() < 1) return

        val col0Runs = flexColumns.getJSONObject(0)
            .optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")
        val title = if (col0Runs != null && col0Runs.length() > 0) col0Runs.getJSONObject(0).optString("text") else null
        if (title.isNullOrBlank()) return

        // Check if item is an artist
        var browseId: String? = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId")
        if (browseId.isNullOrBlank() && col0Runs != null && col0Runs.length() > 0) {
            browseId = col0Runs.getJSONObject(0).optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId")
        }

        var navEndpoint = renderer.optJSONObject("navigationEndpoint")
        if (navEndpoint == null && col0Runs != null && col0Runs.length() > 0) {
            navEndpoint = col0Runs.getJSONObject(0).optJSONObject("navigationEndpoint")
        }
        val pageType = navEndpoint?.optJSONObject("browseEndpoint")
            ?.optJSONObject("browseEndpointContextSupportedConfigs")
            ?.optJSONObject("browseEndpointContextMusicConfig")
            ?.optString("pageType")

        val col1Runs = if (flexColumns.length() > 1) {
            flexColumns.getJSONObject(1)
                .optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")
        } else null

        val subtitleParts = mutableListOf<String>()
        if (col1Runs != null) {
            for (k in 0 until col1Runs.length()) {
                val text = col1Runs.getJSONObject(k).optString("text").trim()
                if (text != "•" && text.isNotEmpty()) {
                    subtitleParts.add(text)
                }
            }
        }

        val isFirstBadgeArtist = subtitleParts.firstOrNull()?.equals("Artist", ignoreCase = true) == true ||
            subtitleParts.firstOrNull()?.equals("Artista", ignoreCase = true) == true
        val hasArtistBadge = subtitleParts.any { it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true) }
        val hasArtistMetric = subtitleParts.any(::hasArtistMetricPart)
        val hasNonArtistSubtitle = subtitleParts.any { part ->
            NON_ARTIST_SUBTITLE_LABELS.any { part.equals(it, ignoreCase = true) }
        }
        val isBlockedPageType = NON_ARTIST_PAGE_TYPES.contains(pageType)
        val isBlockedBrowseId = browseId?.startsWith("MPSP") == true || browseId?.startsWith("MPED") == true

        val hasWatchEndpoint = renderer.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint") != null ||
            col0Runs?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint") != null

        val isArtist = !isBlockedPageType && !isBlockedBrowseId && !hasNonArtistSubtitle &&
            (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (browseId?.startsWith("UC") == true && (isFirstBadgeArtist || hasArtistBadge || hasArtistMetric))) &&
            !hasWatchEndpoint &&
            browseId?.startsWith("MPREb_") != true &&
            browseId?.startsWith("VL") != true &&
            browseId?.startsWith("PL") != true &&
            !title.equals("Various Artists", ignoreCase = true) &&
            !title.equals("Varios Artistas", ignoreCase = true)

        if (isArtist && !browseId.isNullOrBlank()) {
            val subtitle = subtitleParts
                .filterNot { it.equals("Artist", ignoreCase = true) || it.equals("Artista", ignoreCase = true) }
                .joinToString(" • ")
                .ifBlank { null }
            if (!shouldDiscardArtistInParser(title, subtitle, pageType) && seenArtistIds.add(browseId)) {
                val thumbnails = renderer.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                val thumbUrl = if (thumbnails != null && thumbnails.length() > 0) {
                    upgradeArtworkResolution(thumbnails.getJSONObject(thumbnails.length() - 1).optString("url"))
                } else null

                artists.add(OnlineArtistSummary(id = browseId, name = title, avatarUrl = thumbUrl, subtitle = subtitle))
            }
            return
        }

        val isPlaylist = pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || subtitleParts.any {
            it.equals("Playlist", ignoreCase = true) || it.equals("Lista de reproducción", ignoreCase = true) || it.equals("Lista de reproduccion", ignoreCase = true)
        }
        if (isPlaylist) {
            return
        }

        // Early block: non-music entities (user channels, profiles, podcast shows, podcast episodes) must not fall through to parseTrackItem
        val isNonMusicEntity = isBlockedPageType || isBlockedBrowseId || hasNonArtistSubtitle
        if (isNonMusicEntity) {
            return
        }

        // Attempt parsing as official ATV track
        val track = parseTrackItem(renderer, isSongsOnlyContext)
        if (track != null && seenTrackIds.add(track.id)) {
            tracks.add(track)
        }
    }

    /**
     * Parses search response JSON into a list of [OnlineTrack] models.
     */
    fun parseSearchResults(jsonString: String, isSongsOnlyContext: Boolean = false): List<OnlineTrack> {
        return parseMultiCategorySearch(jsonString, isSongsOnlyContext).tracks
    }

    internal fun extractMusicVideoType(renderer: JSONObject): String? {
        val paths = mutableListOf(
            renderer.optJSONObject("doubleTapCommand")?.optJSONObject("watchEndpoint"),
            renderer.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint"),
            renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
        )

        val flexColumns = renderer.optJSONArray("flexColumns")
        if (flexColumns != null && flexColumns.length() > 0) {
            val runs = flexColumns.optJSONObject(0)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")
            if (runs != null && runs.length() > 0) {
                paths.add(runs.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint"))
            }
        }

        val menuItems = renderer.optJSONObject("menu")
            ?.optJSONObject("menuRenderer")
            ?.optJSONArray("items")
        if (menuItems != null) {
            for (i in 0 until menuItems.length()) {
                val navWatch = menuItems.optJSONObject(i)
                    ?.optJSONObject("menuNavigationItemRenderer")
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                if (navWatch != null) paths.add(navWatch)
            }
        }

        for (endpoint in paths) {
            val type = endpoint?.optJSONObject("watchEndpointMusicSupportedConfigs")
                ?.optJSONObject("watchEndpointMusicConfig")
                ?.optString("musicVideoType")
            if (!type.isNullOrBlank()) return type
        }
        return null
    }

    internal fun extractMenuAlbumBrowseId(renderer: JSONObject): String? {
        val menuItems = renderer.optJSONObject("menu")
            ?.optJSONObject("menuRenderer")
            ?.optJSONArray("items") ?: return null
        for (i in 0 until menuItems.length()) {
            val browseEndpoint = menuItems.optJSONObject(i)
                ?.optJSONObject("menuNavigationItemRenderer")
                ?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint") ?: continue
            val bId = browseEndpoint.optString("browseId").trim()
            if (bId.isBlank() || bId.startsWith("MPSP") || bId.startsWith("MPED")) continue
            val pageType = browseEndpoint
                .optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")
                .orEmpty()
            if (pageType == "MUSIC_PAGE_TYPE_ALBUM" || bId.startsWith("MPRE")) {
                return bId
            }
        }
        return null
    }

    internal fun extractMenuArtistBrowseId(renderer: JSONObject): String? {
        val menuItems = renderer.optJSONObject("menu")
            ?.optJSONObject("menuRenderer")
            ?.optJSONArray("items") ?: return null
        for (i in 0 until menuItems.length()) {
            val browseEndpoint = menuItems.optJSONObject(i)
                ?.optJSONObject("menuNavigationItemRenderer")
                ?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint") ?: continue
            val bId = browseEndpoint.optString("browseId").trim()
            if (bId.isBlank() || bId.startsWith("MPSP") || bId.startsWith("MPED")) continue
            val pageType = browseEndpoint
                .optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")
                .orEmpty()
            if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || bId.startsWith("UC")) {
                return bId
            }
        }
        return null
    }

    /** Backfills missing metadata fields onto [primary] from [secondary]. */
    internal fun mergeTrackMetadata(primary: OnlineTrack, secondary: OnlineTrack): OnlineTrack {
        return primary.copy(
            album = primary.album?.takeIf { it.isNotBlank() } ?: secondary.album?.takeIf { it.isNotBlank() },
            albumId = primary.albumId?.takeIf { it.isNotBlank() } ?: secondary.albumId?.takeIf { it.isNotBlank() },
            artistId = primary.artistId?.takeIf { it.isNotBlank() } ?: secondary.artistId?.takeIf { it.isNotBlank() },
            artworkUrl = primary.artworkUrl?.takeIf { it.isNotBlank() } ?: secondary.artworkUrl?.takeIf { it.isNotBlank() },
            year = primary.year ?: secondary.year,
            trackNumber = primary.trackNumber ?: secondary.trackNumber,
            durationMs = if (primary.durationMs > 0L) primary.durationMs else secondary.durationMs,
            isExplicit = primary.isExplicit || secondary.isExplicit,
        )
    }

    internal fun trackMetadataCompletenessScore(track: OnlineTrack): Int =
        (if (!track.albumId.isNullOrBlank()) 2 else 0) +
            (if (!track.album.isNullOrBlank()) 1 else 0) +
            (if (!track.artistId.isNullOrBlank()) 1 else 0)

    fun parseTrackItem(renderer: JSONObject, isSongsOnlyContext: Boolean = false): OnlineTrack? {
        // Extract video ID
        val playlistItemData = renderer.optJSONObject("playlistItemData")
        var videoId = playlistItemData?.optString("videoId")
        if (videoId.isNullOrBlank()) {
            val doubleTapCommand = renderer.optJSONObject("doubleTapCommand")
            videoId = doubleTapCommand?.optJSONObject("watchEndpoint")?.optString("videoId")
        }
        if (videoId.isNullOrBlank()) {
            videoId = renderer.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
        }
        if (videoId.isNullOrBlank()) {
            videoId = renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
        }

        val flexColumns = renderer.optJSONArray("flexColumns") ?: return null
        if (flexColumns.length() < 2) return null

        // Column 0 contains Title
        val col0Runs = flexColumns.getJSONObject(0)
            .optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs") ?: return null

        val title = if (col0Runs.length() > 0) col0Runs.getJSONObject(0).optString("text") else return null
        if (JUNK_TRACK_TITLE_REGEX.containsMatchIn(title)) return null
        if (videoId.isNullOrBlank() && col0Runs.length() > 0) {
            videoId = col0Runs.getJSONObject(0).optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
        }

        if (videoId.isNullOrBlank()) return null

        val candidateEndpoints = listOfNotNull(
            renderer.optJSONObject("navigationEndpoint"),
            if (col0Runs.length() > 0) col0Runs.getJSONObject(0).optJSONObject("navigationEndpoint") else null,
            renderer.optJSONObject("doubleTapCommand")
        )
        for (endpoint in candidateEndpoints) {
            val browseEndpoint = endpoint.optJSONObject("browseEndpoint")
            val bId = browseEndpoint?.optString("browseId") ?: ""
            val pType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType") ?: ""
            val hasWatchEndpoint = endpoint.optJSONObject("watchEndpoint") != null
            if (NON_ARTIST_PAGE_TYPES.contains(pType) ||
                bId.startsWith("MPED") ||
                bId.startsWith("MPSP") ||
                (!hasWatchEndpoint && (pType == "MUSIC_PAGE_TYPE_ARTIST" || bId.startsWith("UC")))
            ) {
                return null
            }
        }

        var artist: String? = null
        var artistId: String? = null
        var album: String? = null
        var albumId: String? = null
        var durationMs = 0L

        // Check fixed columns for duration (common in album views)
        val fixedCols = renderer.optJSONArray("fixedColumns")
        if (fixedCols != null) {
            for (i in 0 until fixedCols.length()) {
                val fixedRuns = fixedCols.getJSONObject(i)
                    .optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                    ?.optJSONObject("text")
                    ?.optJSONArray("runs") ?: continue
                for (j in 0 until fixedRuns.length()) {
                    val t = fixedRuns.getJSONObject(j).optString("text").trim()
                    if (t.matches(DURATION_REGEX)) {
                        durationMs = parseDuration(t)
                        break
                    }
                }
            }
        }

        val songLabels = SONG_LABELS
        val videoLabels = VIDEO_LABELS
        var hasSongBadge = false
        var hasVideoBadge = false

        val ignoredTypeLabels = IGNORED_TYPE_LABELS
        val artistSeparators = ARTIST_SEPARATORS
        val countRegex = INLINE_COUNT_REGEX
        val durationRegex = DURATION_REGEX

        val artistRuns = mutableListOf<String>()
        val unclassifiedTextRuns = mutableListOf<String>()

        for (colIdx in 1 until flexColumns.length()) {
            val runs = flexColumns.getJSONObject(colIdx)
                .optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs") ?: continue

            for (k in 0 until runs.length()) {
                val runObj = runs.getJSONObject(k)
                val text = runObj.optString("text").trim()
                if (text.isEmpty() || text == "•" || text == "·") continue

                val navEndpoint = runObj.optJSONObject("navigationEndpoint")
                val browseEndpoint = navEndpoint?.optJSONObject("browseEndpoint")
                val browseId = browseEndpoint?.optString("browseId") ?: ""
                val pageType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType") ?: ""

                val lowerText = text.lowercase()
                if (NON_ARTIST_PAGE_TYPES.contains(pageType) ||
                    browseId.startsWith("MPED") ||
                    browseId.startsWith("MPSP") ||
                    NON_MUSIC_AUDIO_LABELS.contains(lowerText)
                ) {
                    return null
                }
                when {
                    songLabels.contains(lowerText) -> {
                        hasSongBadge = true
                    }
                    videoLabels.contains(lowerText) -> {
                        hasVideoBadge = true
                    }
                    pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> {
                        if (artistId == null && browseId.isNotBlank()) {
                            artistId = browseId
                        }
                        artistRuns.add(text)
                    }
                    pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPRE") -> {
                        if (album == null) {
                            album = text
                            if (browseId.isNotBlank()) albumId = browseId
                        }
                    }
                    durationRegex.matches(text) -> {
                        if (durationMs == 0L) durationMs = parseDuration(text)
                    }
                    ignoredTypeLabels.contains(lowerText) || artistSeparators.contains(lowerText) -> {
                        // Skip type label or artist separator (&, feat, ft, etc.)
                    }
                    countRegex.containsMatchIn(text) -> {
                        // Skip count/stats
                    }
                    else -> {
                        unclassifiedTextRuns.add(text)
                    }
                }
            }
        }

        if (artistRuns.isNotEmpty()) {
            artist = artistRuns.joinToString(", ")
        } else if (unclassifiedTextRuns.isNotEmpty()) {
            artist = unclassifiedTextRuns.removeAt(0)
        }

        if (artist.isNullOrBlank()) return null
        if (hasArtistMetricPart(artist)) return null
        val cleanArtistLower = artist.trim().lowercase()
        if (NON_MUSIC_AUDIO_LABELS.contains(cleanArtistLower) || cleanArtistLower == "show" || cleanArtistLower == "programa") {
            return null
        }
        if (artistId?.startsWith("MPSP") == true || artistId?.startsWith("MPED") == true) return null
        if (albumId?.startsWith("MPSP") == true || albumId?.startsWith("MPED") == true) return null

        if (album == null && unclassifiedTextRuns.isNotEmpty()) {
            val candidateAlbum = unclassifiedTextRuns.firstOrNull { 
                it.isNotBlank() && it !in artistSeparators && it.lowercase() !in artistSeparators 
            }
            if (candidateAlbum != null) {
                album = candidateAlbum
            }
        }

        if (albumId == null) {
            albumId = extractMenuAlbumBrowseId(renderer)
        }
        if (artistId == null) {
            artistId = extractMenuArtistBrowseId(renderer)
        }

        // Badges check
        val badges = renderer.optJSONArray("badges")
        var hasExplicitBadge = parseExplicitFromBadges(badges)
        if (badges != null) {
            for (i in 0 until badges.length()) {
                val badgeObj = badges.optJSONObject(i)?.optJSONObject("musicInlineBadgeRenderer")
                val nestedLabel = badgeObj?.optJSONObject("accessibilityData")
                    ?.optJSONObject("accessibilityData")
                    ?.optString("label")
                val label = nestedLabel?.takeIf { it.isNotBlank() }
                    ?: badgeObj?.optJSONObject("icon")?.optString("iconType")
                    ?: badgeObj?.optString("accessibilityData")
                    ?: ""
                val lower = label.lowercase()
                if (NON_MUSIC_AUDIO_LABELS.any { lower.contains(it) }) return null
                if (videoLabels.any { lower.contains(it) }) hasVideoBadge = true
                if (songLabels.any { lower.contains(it) }) hasSongBadge = true
                if (lower.contains("explicit") || lower.contains("explícit")) hasExplicitBadge = true
            }
        }
        val isExplicit = hasExplicitBadge || EXPLICIT_TITLE_REGEX.containsMatchIn(title)

        // Thumbnail
        val thumbnails = renderer.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")

        val musicVideoType = extractMusicVideoType(renderer)
        val hasVideoInTitle = isVideoTitle(title)
        val isAtvTrack = when {
            !musicVideoType.isNullOrBlank() -> musicVideoType == MUSIC_VIDEO_TYPE_ATV
            hasVideoBadge || hasVideoInTitle || isVideoThumbnail(thumbnails) -> false
            isSongsOnlyContext -> true
            hasSongBadge || albumId?.startsWith("MPRE") == true -> true
            else -> false
        }
        if (!isAtvTrack) return null

        var artworkUrl: String? = null
        if (thumbnails != null && thumbnails.length() > 0) {
            val lastThumb = thumbnails.getJSONObject(thumbnails.length() - 1).optString("url")
            artworkUrl = upgradeArtworkResolution(lastThumb)
        }

        return OnlineTrack(
            id = videoId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrl,
            isStudioTrack = true,
            albumId = albumId,
            artistId = artistId,
            isExplicit = isExplicit
        )
    }

    /**
     * Parses artist catalog profile details from an InnerTube browse response.
     */
    fun parseArtistDetail(browseId: String, jsonString: String): OnlineArtistDetail {
        var name = ""
        var description: String? = null
        var avatarUrl: String? = null
        var subscribers: String? = null
        val topSongs = mutableListOf<OnlineTrack>()
        val albums = mutableListOf<OnlineAlbumSummary>()
        val singles = mutableListOf<OnlineAlbumSummary>()
        val relatedArtists = mutableListOf<OnlineArtistSummary>()
        val seenAlbumIds = mutableSetOf<String>()
        val seenSingleIds = mutableSetOf<String>()
        var albumsBrowseId: String? = null
        var albumsBrowseParams: String? = null
        var singlesBrowseId: String? = null
        var singlesBrowseParams: String? = null

        fun normalizeHeader(raw: String): String =
            Normalizer.normalize(raw, Normalizer.Form.NFKD)
                .replace(DIACRITIC_MN_REGEX, "")
                .lowercase()
                .trim()

        fun addAlbumRelease(target: MutableList<OnlineAlbumSummary>, seen: MutableSet<String>, release: OnlineAlbumSummary) {
            if (release.id.isNotBlank() && seen.add(release.id)) {
                target.add(release)
            }
        }

        fun extractMoreBrowseEndpoint(headerRenderer: JSONObject?, shelfOrCarousel: JSONObject?): JSONObject? {
            return headerRenderer?.optJSONObject("moreContentButton")
                ?.optJSONObject("buttonRenderer")
                ?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?: headerRenderer?.optJSONObject("title")
                    ?.optJSONArray("runs")
                    ?.optJSONObject(0)
                    ?.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("browseEndpoint")
                ?: shelfOrCarousel?.optJSONObject("bottomEndpoint")
                    ?.optJSONObject("browseEndpoint")
        }

        fun parseTwoRowReleaseOrArtist(
            twoRow: JSONObject,
            headerNorm: String
        ) {
            val itemTitle = twoRow.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
            val itemBrowseId = twoRow.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
                ?.optString("browseId") ?: ""
            if (itemBrowseId.startsWith("MPSP") || itemBrowseId.startsWith("MPED")) {
                return
            }
            val thumbs = twoRow.optJSONObject("thumbnailRenderer")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            val itemThumb = if (thumbs != null && thumbs.length() > 0) {
                upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
            } else null

            val subtitleRuns = twoRow.optJSONObject("subtitle")?.optJSONArray("runs")
            val subtitleText = if (subtitleRuns != null) {
                (0 until subtitleRuns.length()).joinToString("") { subtitleRuns.getJSONObject(it).optString("text") }.trim()
            } else null

            val yearMatch = subtitleText?.let { WORD_YEAR_REGEX.find(it)?.value }
            val subtitleNorm = normalizeHeader(subtitleText.orEmpty())
            val isReleaseId = itemBrowseId.startsWith("MPREb_") || itemBrowseId.startsWith("OLAK5uy_")

            when {
                headerNorm.contains("album") ||
                    headerNorm.contains("release") ||
                    headerNorm.contains("lanzamiento") ||
                    headerNorm.contains("discogra") -> {
                    val release = OnlineAlbumSummary(
                        id = itemBrowseId,
                        title = itemTitle,
                        year = yearMatch ?: subtitleText,
                        coverUrl = itemThumb,
                        artistName = name.takeIf { it.isNotBlank() },
                        artistId = browseId.takeIf { it.isNotBlank() },
                    )
                    if (subtitleNorm.contains("single") || subtitleNorm.contains("sencillo") || EP_WORD_REGEX.containsMatchIn(subtitleNorm)) {
                        addAlbumRelease(singles, seenSingleIds, release)
                    } else {
                        addAlbumRelease(albums, seenAlbumIds, release)
                    }
                }
                headerNorm.contains("single") ||
                    headerNorm.contains("sencillo") ||
                    EPS_WORD_REGEX.containsMatchIn(headerNorm) -> {
                    addAlbumRelease(
                        singles,
                        seenSingleIds,
                        OnlineAlbumSummary(
                            id = itemBrowseId,
                            title = itemTitle,
                            year = yearMatch ?: subtitleText,
                            coverUrl = itemThumb,
                            artistName = name.takeIf { it.isNotBlank() },
                            artistId = browseId.takeIf { it.isNotBlank() },
                        ),
                    )
                }
                headerNorm.contains("fans") ||
                    headerNorm.contains("like") ||
                    headerNorm.contains("similar") ||
                    headerNorm.contains("gustan") ||
                    headerNorm.contains("similares") -> {
                    relatedArtists.add(OnlineArtistSummary(id = itemBrowseId, name = itemTitle, avatarUrl = itemThumb, subtitle = subtitleText))
                }
                isReleaseId -> {
                    val release = OnlineAlbumSummary(
                        id = itemBrowseId,
                        title = itemTitle,
                        year = yearMatch ?: subtitleText,
                        coverUrl = itemThumb,
                        artistName = name.takeIf { it.isNotBlank() },
                        artistId = browseId.takeIf { it.isNotBlank() },
                    )
                    if (subtitleNorm.contains("single") || subtitleNorm.contains("sencillo") || EP_WORD_REGEX.containsMatchIn(subtitleNorm)) {
                        addAlbumRelease(singles, seenSingleIds, release)
                    } else {
                        addAlbumRelease(albums, seenAlbumIds, release)
                    }
                }
            }
        }

        try {
            val root = JSONObject(jsonString)
            val header = root.optJSONObject("header")?.optJSONObject("musicImmersiveHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicVisualHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicHeaderRenderer")
            if (header != null) {
                name = header.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                val descRuns = header.optJSONObject("description")?.optJSONArray("runs")
                val rawDescription = if (descRuns != null) {
                    (0 until descRuns.length()).joinToString("") { descRuns.getJSONObject(it).optString("text") }
                } else null
                description = rawDescription?.let { cleanArtistDescription(it) }?.ifBlank { null }
                val thumbs = header.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                if (thumbs != null && thumbs.length() > 0) {
                    avatarUrl = upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
                }
                val candidateRunArrays = listOfNotNull(
                    header.optJSONObject("monthlyListenerCount")?.optJSONArray("runs"),
                    header.optJSONObject("subtitle")?.optJSONArray("runs"),
                    header.optJSONObject("subscriptionButton")
                        ?.optJSONObject("subscribeButtonRenderer")
                        ?.optJSONObject("longSubscriberCountText")
                        ?.optJSONArray("runs"),
                    header.optJSONObject("subscriptionButton")
                        ?.optJSONObject("subscribeButtonRenderer")
                        ?.optJSONObject("subscriberCountText")
                        ?.optJSONArray("runs")
                )
                for (runArray in candidateRunArrays) {
                    val texts = (0 until runArray.length())
                        .mapNotNull {
                            runArray.optJSONObject(it)?.optString("text")?.trim()
                                ?.takeIf { t -> t.isNotBlank() && t != "•" && t != "·" }
                        }
                    val metric = texts.firstOrNull { hasMonthlyAudienceMetric(it) }
                        ?: texts.firstOrNull { it.any(Char::isDigit) }
                    if (metric != null) {
                        subscribers = metric
                        break
                    }
                }
            }

            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
            val sections = if (tabs != null && tabs.length() > 0) {
                tabs.getJSONObject(0)
                    .optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
            } else null

            if (sections != null) {
                for (i in 0 until sections.length()) {
                    val section = sections.getJSONObject(i)
                    val shelf = section.optJSONObject("musicShelfRenderer")
                    val carousel = section.optJSONObject("musicCarouselShelfRenderer")
                    val grid = section.optJSONObject("gridRenderer")

                    if (shelf != null) {
                        val contents = shelf.optJSONArray("contents") ?: continue
                        val shelfTitle = shelf.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                        if (isVideoShelfHeader(shelfTitle)) continue
                        val shelfHeaderNorm = normalizeHeader(shelfTitle)
                        for (j in 0 until contents.length()) {
                            val item = contents.getJSONObject(j)
                            val twoRow = item.optJSONObject("musicTwoRowItemRenderer")
                            if (twoRow != null) {
                                parseTwoRowReleaseOrArtist(twoRow, shelfHeaderNorm)
                                continue
                            }
                            val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                            val itemBrowseId = renderer.optJSONObject("navigationEndpoint")
                                ?.optJSONObject("browseEndpoint")
                                ?.optString("browseId") ?: ""
                            if (itemBrowseId.startsWith("MPREb_") || itemBrowseId.startsWith("OLAK5uy_")) {
                                parseResponsiveAlbumItem(renderer)?.let { rel ->
                                    if (shelfHeaderNorm.contains("single") || shelfHeaderNorm.contains("sencillo") || EPS_WORD_REGEX.containsMatchIn(shelfHeaderNorm)) {
                                        addAlbumRelease(singles, seenSingleIds, rel)
                                    } else {
                                        addAlbumRelease(albums, seenAlbumIds, rel)
                                    }
                                }
                            } else {
                                val track = parseTrackItem(renderer)
                                if (track != null) {
                                    topSongs.add(track)
                                }
                            }
                        }
                    } else if (carousel != null) {
                        val carouselHeader = carousel.optJSONObject("header")
                            ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                        val headerTitle = carouselHeader?.optJSONObject("title")
                            ?.optJSONArray("runs")
                            ?.optJSONObject(0)
                            ?.optString("text") ?: ""
                        if (isVideoShelfHeader(headerTitle)) continue
                        val headerNorm = normalizeHeader(headerTitle)

                        val moreEndpoint = extractMoreBrowseEndpoint(carouselHeader, carousel)
                        val moreBrowseId = moreEndpoint?.optString("browseId")?.takeIf { it.isNotBlank() }
                        val moreParams = moreEndpoint?.optString("params")?.takeIf { it.isNotBlank() }
                        when {
                            moreBrowseId != null && (headerNorm.contains("album") || headerNorm.contains("release") || headerNorm.contains("lanzamiento") || headerNorm.contains("discogra")) -> {
                                if (albumsBrowseId == null) {
                                    albumsBrowseId = moreBrowseId
                                    albumsBrowseParams = moreParams
                                }
                            }
                            moreBrowseId != null && (headerNorm.contains("single") || headerNorm.contains("sencillo") || EPS_WORD_REGEX.containsMatchIn(headerNorm)) -> {
                                if (singlesBrowseId == null) {
                                    singlesBrowseId = moreBrowseId
                                    singlesBrowseParams = moreParams
                                }
                            }
                        }

                        val contents = carousel.optJSONArray("contents") ?: continue
                        for (j in 0 until contents.length()) {
                            val item = contents.getJSONObject(j)
                            val twoRow = item.optJSONObject("musicTwoRowItemRenderer") ?: continue
                            parseTwoRowReleaseOrArtist(twoRow, headerNorm)
                        }
                    } else if (grid != null) {
                        val gridTitle = grid.optJSONObject("header")
                            ?.optJSONObject("gridHeaderRenderer")
                            ?.optJSONObject("title")
                            ?.optJSONArray("runs")
                            ?.optJSONObject(0)
                            ?.optString("text") ?: ""
                        if (isVideoShelfHeader(gridTitle)) continue
                        val gridHeaderNorm = normalizeHeader(gridTitle)
                        val items = grid.optJSONArray("items") ?: continue
                        for (j in 0 until items.length()) {
                            val twoRow = items.optJSONObject(j)?.optJSONObject("musicTwoRowItemRenderer") ?: continue
                            parseTwoRowReleaseOrArtist(twoRow, gridHeaderNorm)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse artist detail for %s", browseId)
        }

        val prioritizedTopSongs = prioritizeExplicitTracks(topSongs)
        val resolvedAvatarUrl = avatarUrl?.takeIf { it.isNotBlank() }
            ?: prioritizedTopSongs.firstOrNull { !it.artworkUrl.isNullOrBlank() }?.artworkUrl
            ?: albums.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl
            ?: singles.firstOrNull { !it.coverUrl.isNullOrBlank() }?.coverUrl

        return OnlineArtistDetail(
            id = browseId,
            name = name.ifBlank { "Unknown Artist" },
            avatarUrl = resolvedAvatarUrl,
            description = description,
            topSongs = prioritizedTopSongs,
            albums = albums,
            singles = singles,
            relatedArtists = relatedArtists,
            subscribers = subscribers,
            albumsBrowseId = albumsBrowseId,
            albumsBrowseParams = albumsBrowseParams,
            singlesBrowseId = singlesBrowseId,
            singlesBrowseParams = singlesBrowseParams
        )
    }

    private fun parseResponsiveAlbumItem(renderer: JSONObject): OnlineAlbumSummary? {
        val navEndpoint = renderer.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
            ?: renderer.optJSONArray("flexColumns")
                ?.optJSONObject(0)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")
                ?.optJSONObject(0)
                ?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("browseEndpoint")
        val albumBrowseId = navEndpoint?.optString("browseId") ?: return null
        if (!albumBrowseId.startsWith("MPREb_") && !albumBrowseId.startsWith("OLAK5uy_")) return null

        val flexColumns = renderer.optJSONArray("flexColumns") ?: return null
        val title = flexColumns.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")
            ?.optJSONObject(0)
            ?.optString("text")
            ?.takeIf { it.isNotBlank() } ?: return null

        var yearText: String? = null
        if (flexColumns.length() > 1) {
            val col1Runs = flexColumns.optJSONObject(1)
                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")
                ?.optJSONArray("runs")
            if (col1Runs != null) {
                val joined = (0 until col1Runs.length()).joinToString("") { col1Runs.getJSONObject(it).optString("text") }.trim()
                yearText = WORD_YEAR_REGEX.find(joined)?.value ?: joined.takeIf { it.isNotBlank() }
            }
        }

        val thumbs = renderer.optJSONObject("thumbnail")
            ?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
        val coverUrl = if (thumbs != null && thumbs.length() > 0) {
            upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
        } else null

        return OnlineAlbumSummary(
            id = albumBrowseId,
            title = title,
            year = yearText,
            coverUrl = coverUrl
        )
    }

    /**
     * Parses a full artist discography browse page (or continuation response) returning all
     * album/single releases alongside an optional continuation token.
     */
    fun parseArtistDiscographyBrowseWithContinuation(jsonString: String): Pair<List<OnlineAlbumSummary>, String?> {
        val releases = mutableListOf<OnlineAlbumSummary>()
        val seenIds = mutableSetOf<String>()
        var nextToken: String? = null

        fun addTwoRowIfRelease(twoRow: JSONObject) {
            val title = twoRow.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
            val browseId = twoRow.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            if (title.isBlank() || browseId.isBlank()) return
            if (browseId.startsWith("MPSP") || browseId.startsWith("MPED")) return
            if (!browseId.startsWith("MPREb_") && !browseId.startsWith("OLAK5uy_")) return

            val thumbs = twoRow.optJSONObject("thumbnailRenderer")
                ?.optJSONObject("musicThumbnailRenderer")
                ?.optJSONObject("thumbnail")
                ?.optJSONArray("thumbnails")
            val coverUrl = if (thumbs != null && thumbs.length() > 0) {
                upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
            } else null

            val subtitleRuns = twoRow.optJSONObject("subtitle")?.optJSONArray("runs")
            val subtitleText = if (subtitleRuns != null) {
                (0 until subtitleRuns.length()).joinToString("") { subtitleRuns.getJSONObject(it).optString("text") }.trim()
            } else null
            val yearMatch = subtitleText?.let { WORD_YEAR_REGEX.find(it)?.value }

            if (seenIds.add(browseId)) {
                releases.add(
                    OnlineAlbumSummary(
                        id = browseId,
                        title = title,
                        year = yearMatch ?: subtitleText,
                        coverUrl = coverUrl
                    )
                )
            }
        }

        fun collectItemsArray(array: JSONArray?) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                obj.optJSONObject("musicTwoRowItemRenderer")?.let(::addTwoRowIfRelease)
                obj.optJSONObject("musicResponsiveListItemRenderer")?.let { resp ->
                    parseResponsiveAlbumItem(resp)?.let { rel ->
                        if (seenIds.add(rel.id)) releases.add(rel)
                    }
                }
                obj.optJSONObject("continuationItemRenderer")
                    ?.optJSONObject("continuationEndpoint")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { if (nextToken == null) nextToken = it }
            }
        }

        try {
            val root = JSONObject(jsonString)

            // 1. Standard browse response
            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
            if (tabs != null && tabs.length() > 0) {
                val sectionContents = tabs.getJSONObject(0)
                    .optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
                if (sectionContents != null) {
                    for (i in 0 until sectionContents.length()) {
                        val sec = sectionContents.optJSONObject(i) ?: continue
                        sec.optJSONObject("gridRenderer")?.let { grid ->
                            collectItemsArray(grid.optJSONArray("items"))
                            if (nextToken == null) nextToken = extractContinuationFromShelf(grid)
                        }
                        sec.optJSONObject("musicShelfRenderer")?.let { shelf ->
                            collectItemsArray(shelf.optJSONArray("contents"))
                            if (nextToken == null) nextToken = extractContinuationFromShelf(shelf)
                        }
                        sec.optJSONObject("musicCarouselShelfRenderer")?.let { carousel ->
                            collectItemsArray(carousel.optJSONArray("contents"))
                        }
                        sec.optJSONObject("itemSectionRenderer")?.optJSONArray("contents")?.let { itemContents ->
                            for (k in 0 until itemContents.length()) {
                                val nested = itemContents.optJSONObject(k) ?: continue
                                nested.optJSONObject("gridRenderer")?.let { g ->
                                    collectItemsArray(g.optJSONArray("items"))
                                    if (nextToken == null) nextToken = extractContinuationFromShelf(g)
                                }
                                nested.optJSONObject("musicShelfRenderer")?.let { s ->
                                    collectItemsArray(s.optJSONArray("contents"))
                                    if (nextToken == null) nextToken = extractContinuationFromShelf(s)
                                }
                            }
                        }
                    }
                }
            }

            // 2. Continuation response
            val cont = root.optJSONObject("continuationContents")
            cont?.optJSONObject("gridContinuation")?.let { gridCont ->
                collectItemsArray(gridCont.optJSONArray("items"))
                if (nextToken == null) nextToken = extractContinuationFromShelf(gridCont)
            }
            cont?.optJSONObject("musicShelfContinuation")?.let { shelfCont ->
                collectItemsArray(shelfCont.optJSONArray("contents"))
                if (nextToken == null) nextToken = extractContinuationFromShelf(shelfCont)
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse artist discography browse page")
        }

        return releases to nextToken
    }

    fun parseArtistDiscographyBrowse(jsonString: String): List<OnlineAlbumSummary> =
        parseArtistDiscographyBrowseWithContinuation(jsonString).first

    private fun extractArtistBrowseInfo(runs: JSONArray?): Pair<String?, String?> {
        if (runs == null) return null to null
        for (i in 0 until runs.length()) {
            val run = runs.optJSONObject(i) ?: continue
            val browseEndpoint = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: continue
            val browseId = browseEndpoint.optString("browseId").trim()
            if (browseId.isBlank()) continue
            val pageType = browseEndpoint
                .optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")
                ?.optString("pageType")
                .orEmpty()
            if (browseId.startsWith("UC") || pageType == "MUSIC_PAGE_TYPE_ARTIST") {
                val runText = run.optString("text").trim().takeIf { it.isNotBlank() }
                return browseId to runText
            }
        }
        return null to null
    }

    private fun extractArtistBrowseId(runs: JSONArray?): String? = extractArtistBrowseInfo(runs).first

    private data class AlbumTrackRow(
        val videoId: String,
        val title: String,
        val durationMs: Long,
        val trackNumber: Int,
        val isExplicit: Boolean,
        val isConfirmedAtv: Boolean,
    )

    /**
     * Parses album details and ordered tracklist from an InnerTube browse response.
     */
    fun parseAlbumDetail(browseId: String, jsonString: String): OnlineAlbumDetail {
        if (browseId.startsWith("MPSP") || browseId.startsWith("MPED")) {
            return OnlineAlbumDetail(id = browseId, title = "Unknown", artist = "Unknown Artist", year = null, coverUrl = null, tracks = emptyList())
        }

        var title = ""
        var artist = "Unknown Artist"
        var artistId: String? = null
        var year: String? = null
        var coverUrl: String? = null
        val candidateRows = mutableListOf<AlbumTrackRow>()
        val tracks = mutableListOf<OnlineTrack>()

        try {
            val root = JSONObject(jsonString)
            val twoCol = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")

            // 1. Header parsing
            val headerSection = twoCol?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?.optJSONObject(0)
                ?.optJSONObject("musicResponsiveHeaderRenderer")

            val detailHeader = root.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")

            val targetHeader = headerSection ?: detailHeader
            if (targetHeader != null) {
                title = targetHeader.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                val straplineRuns = targetHeader.optJSONObject("straplineTextOne")?.optJSONArray("runs")
                val strapline = straplineRuns?.optJSONObject(0)?.optString("text")
                if (!strapline.isNullOrBlank()) {
                    artist = strapline
                }
                artistId = extractArtistBrowseId(straplineRuns)

                val subtitleRuns = targetHeader.optJSONObject("subtitle")?.optJSONArray("runs")
                if (subtitleRuns != null) {
                    val subText = (0 until subtitleRuns.length()).joinToString("") { subtitleRuns.getJSONObject(it).optString("text") }
                    year = WORD_YEAR_REGEX.find(subText)?.value
                    if (artistId.isNullOrBlank()) {
                        artistId = extractArtistBrowseId(subtitleRuns)
                    }
                    if (artist == "Unknown Artist") {
                        for (k in 0 until subtitleRuns.length()) {
                            val t = subtitleRuns.getJSONObject(k).optString("text").trim()
                            if (t != "•" && t.isNotEmpty() && !t.equals("Album", true) && !t.matches(FOUR_DIGIT_YEAR_REGEX)) {
                                artist = t
                                break
                            }
                        }
                    }
                }

                val thumbs = targetHeader.optJSONObject("thumbnail")
                    ?.optJSONObject("musicThumbnailRenderer")
                    ?.optJSONObject("thumbnail")
                    ?.optJSONArray("thumbnails")
                    ?: targetHeader.optJSONObject("thumbnail")
                        ?.optJSONObject("croppedSquareThumbnailRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
                if (thumbs != null && thumbs.length() > 0) {
                    coverUrl = upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
                }
            }

            // 2. Tracklist parsing from secondaryContents
            val secondarySections = twoCol?.optJSONObject("secondaryContents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")

            if (secondarySections != null) {
                for (i in 0 until secondarySections.length()) {
                    val sec = secondarySections.getJSONObject(i)
                    val shelf = sec.optJSONObject("musicShelfRenderer") ?: continue
                    val contents = shelf.optJSONArray("contents") ?: continue

                    for (j in 0 until contents.length()) {
                        val item = contents.getJSONObject(j)
                        val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue

                        val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")
                            ?: renderer.optJSONObject("doubleTapCommand")?.optJSONObject("watchEndpoint")?.optString("videoId")
                            ?: continue

                        val flexColumns = renderer.optJSONArray("flexColumns")
                        val trackTitle = flexColumns?.optJSONObject(0)
                            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                            ?.optJSONObject("text")
                            ?.optJSONArray("runs")
                            ?.optJSONObject(0)
                            ?.optString("text") ?: "Track ${j + 1}"

                        if (JUNK_TRACK_TITLE_REGEX.containsMatchIn(trackTitle) || isVideoTitle(trackTitle)) {
                            continue
                        }

                        val trackMusicVideoType = extractMusicVideoType(renderer)
                        if (!trackMusicVideoType.isNullOrBlank() &&
                            trackMusicVideoType != MUSIC_VIDEO_TYPE_ATV &&
                            trackMusicVideoType != MUSIC_VIDEO_TYPE_OMV
                        ) {
                            continue
                        }

                        val trackThumbs = renderer.optJSONObject("thumbnail")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")
                            ?.optJSONArray("thumbnails")
                        val isConfirmedAtv = when (trackMusicVideoType) {
                            MUSIC_VIDEO_TYPE_ATV -> true
                            MUSIC_VIDEO_TYPE_OMV -> false
                            else -> !isVideoThumbnail(trackThumbs)
                        }

                        var durationMs = 0L
                        val fixedColumns = renderer.optJSONArray("fixedColumns")
                        if (fixedColumns != null && fixedColumns.length() > 0) {
                            val durationText = fixedColumns.getJSONObject(0)
                                .optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                                ?.optJSONObject("text")
                                ?.optJSONArray("runs")
                                ?.optJSONObject(0)
                                ?.optString("text")
                            if (!durationText.isNullOrBlank()) {
                                durationMs = parseDuration(durationText)
                            }
                        }

                        if (durationMs == 0L && flexColumns != null && flexColumns.length() > 1) {
                            val col1Runs = flexColumns.getJSONObject(1)
                                .optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                ?.optJSONObject("text")
                                ?.optJSONArray("runs")
                            if (col1Runs != null) {
                                for (k in 0 until col1Runs.length()) {
                                    val t = col1Runs.getJSONObject(k).optString("text").trim()
                                    if (t.contains(":")) {
                                        durationMs = parseDuration(t)
                                        break
                                    }
                                }
                            }
                        }

                        val parsedIndex = renderer.optJSONObject("index")
                            ?.optJSONArray("runs")
                            ?.optJSONObject(0)
                            ?.optString("text")
                            ?.toIntOrNull()
                        val trackNum = parsedIndex ?: (j + 1)
                        val trackExplicit = parseExplicitFromBadges(renderer.optJSONArray("badges")) ||
                            EXPLICIT_TITLE_REGEX.containsMatchIn(trackTitle)

                        candidateRows.add(
                            AlbumTrackRow(
                                videoId = videoId,
                                title = trackTitle,
                                durationMs = durationMs,
                                trackNumber = trackNum,
                                isExplicit = trackExplicit,
                                isConfirmedAtv = isConfirmedAtv,
                            )
                        )
                    }
                }
            }

            val atvNormTitles = candidateRows
                .filter { it.isConfirmedAtv }
                .mapNotNull { row -> SongMatcher.normalizeTitle(row.title).takeIf { it.isNotEmpty() } }
                .toSet()
            val albumYearInt = year?.toIntOrNull()
            val cleanAlbumId = browseId.takeIf { it.isNotBlank() }
            val cleanArtistId = artistId?.takeIf { it.isNotBlank() }
            val cleanAlbumTitle = title.ifBlank { null }

            for (row in candidateRows) {
                val normTitle = SongMatcher.normalizeTitle(row.title)
                if (!row.isConfirmedAtv && normTitle.isNotEmpty() && normTitle in atvNormTitles) {
                    continue
                }
                tracks.add(
                    OnlineTrack(
                        id = row.videoId,
                        title = row.title,
                        artist = artist,
                        album = cleanAlbumTitle,
                        durationMs = row.durationMs,
                        artworkUrl = coverUrl,
                        trackNumber = row.trackNumber,
                        year = albumYearInt,
                        isStudioTrack = row.isConfirmedAtv,
                        albumId = cleanAlbumId,
                        artistId = cleanArtistId,
                        isExplicit = row.isExplicit,
                    )
                )
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse album detail for %s", browseId)
        }

        return OnlineAlbumDetail(
            id = browseId,
            title = title.ifBlank { "Unknown Album" },
            artist = artist,
            year = year,
            coverUrl = coverUrl,
            tracks = tracks,
            artistId = artistId,
        )
    }

    /**
     * Prioritizes uncensored/explicit versions over clean or radio-edited versions of the same
     * song, removing redundant clean duplicates while keeping exclusive clean releases.
     */
    fun prioritizeExplicitTracks(tracks: List<OnlineTrack>): List<OnlineTrack> {
        if (tracks.size <= 1) return tracks

        fun baseTitle(rawTitle: String): String {
            val stripped = STRIP_EDITION_TAGS_REGEX.replace(rawTitle, " ").trim()
            return SongMatcher.normalizeTitle(stripped).ifBlank { SongMatcher.normalizeTitle(rawTitle) }
        }

        fun versionScore(track: OnlineTrack): Int {
            var score = 0
            if (track.isExplicit) score += 10
            if (track.isStudioTrack) score += 4
            if (CLEAN_TITLE_REGEX.containsMatchIn(track.title)) score -= 10
            return score
        }

        val bestBySignature = LinkedHashMap<String, OnlineTrack>()
        for (track in tracks) {
            val primaryArtist = SongMatcher.normalizeArtist(
                track.artist.split(",", "&", "feat.", "ft.").firstOrNull().orEmpty()
            )
            val signature = "${baseTitle(track.title)}|$primaryArtist"
            val existing = bestBySignature[signature]
            if (existing == null) {
                bestBySignature[signature] = track
            } else {
                val trackScore = versionScore(track)
                val existingScore = versionScore(existing)
                val preferNew = trackScore > existingScore ||
                    (trackScore == existingScore &&
                        trackMetadataCompletenessScore(track) > trackMetadataCompletenessScore(existing))
                bestBySignature[signature] = if (preferNew) {
                    mergeTrackMetadata(track, existing)
                } else {
                    mergeTrackMetadata(existing, track)
                }
            }
        }
        return bestBySignature.values.toList()
    }

    /**
     * Converts a duration string such as "3:25" or "1:02:15" into milliseconds.
     */
    fun parseDuration(durationStr: String): Long {
        val parts = durationStr.split(":")
        var seconds = 0L
        try {
            for (part in parts) {
                seconds = seconds * 60 + part.toLong()
            }
        } catch (_: NumberFormatException) {
            return 0L
        }
        return seconds * 1000L
    }

    /**
     * Upgrades Google/YouTube image thumbnail URLs to high-resolution square artwork.
     */
    fun upgradeArtworkResolution(url: String): String {
        return url.replace(UPGRADE_W_H_REGEX, "=w544-h544-l90-rj")
            .replace(UPGRADE_S_REGEX, "=s800")
    }

    /**
     * Produces a canonical deduplication key for image URLs by stripping query parameters and
     * Google thumbnail sizing suffixes (`=w...-h...`, `=s...`).
     */
    fun canonicalImageKey(url: String): String {
        val withoutQuery = url.trim().substringBefore('?')
        val strippedSize = withoutQuery
            .replace(STRIP_W_H_END_REGEX, "")
            .replace(STRIP_S_END_REGEX, "")
        return strippedSize.trimEnd('/').lowercase()
    }

    /**
     * Parses stream audio URLs from an InnerTube player response.
     */
    fun parseStreamUrl(playerJsonResponse: String, quality: AudioQuality): String? {
        return try {
            parseStreamUrl(JSONObject(playerJsonResponse), quality)
        } catch (e: Exception) {
            L.w(e, "Error parsing stream URL from player response")
            null
        }
    }

    internal fun parseStreamUrl(root: JSONObject, quality: AudioQuality): String? {
        try {
            val streamingData = root.optJSONObject("streamingData") ?: return null
            val adaptiveFormats = streamingData.optJSONArray("adaptiveFormats")

            var bestMp4Url: String? = null
            var bestMp4Bitrate = 0
            var bestFallbackUrl: String? = null
            var bestFallbackBitrate = 0

            if (adaptiveFormats != null) {
                for (i in 0 until adaptiveFormats.length()) {
                    val format = adaptiveFormats.getJSONObject(i)
                    val mimeType = format.optString("mimeType").lowercase()
                    if (!mimeType.startsWith("audio/")) continue

                    val url = format.optString("url")
                    if (url.isBlank()) continue

                    val bitrate = format.optInt("bitrate", 0)
                    val isMp4 = mimeType.startsWith("audio/mp4")

                    if (quality == AudioQuality.DATA_SAVER) {
                        if (isMp4) {
                            if (bestMp4Url == null || (bitrate in 45000..128000 && bitrate < bestMp4Bitrate)) {
                                bestMp4Url = url
                                bestMp4Bitrate = bitrate
                            }
                        } else if (bestFallbackUrl == null || (bitrate in 45000..128000 && bitrate < bestFallbackBitrate)) {
                            bestFallbackUrl = url
                            bestFallbackBitrate = bitrate
                        }
                    } else {
                        if (isMp4) {
                            if (bestMp4Url == null || bitrate > bestMp4Bitrate) {
                                bestMp4Url = url
                                bestMp4Bitrate = bitrate
                            }
                        } else if (bestFallbackUrl == null || bitrate > bestFallbackBitrate) {
                            bestFallbackUrl = url
                            bestFallbackBitrate = bitrate
                        }
                    }
                }
            }

            if (!bestMp4Url.isNullOrBlank()) {
                return bestMp4Url
            }
            if (!bestFallbackUrl.isNullOrBlank()) {
                return bestFallbackUrl
            }

            val formats = streamingData.optJSONArray("formats")
            if (formats != null) {
                for (i in 0 until formats.length()) {
                    val format = formats.getJSONObject(i)
                    val url = format.optString("url")
                    if (url.isNotBlank()) {
                        return url
                    }
                }
            }

            return null
        } catch (e: Exception) {
            L.w(e, "Error parsing stream URL from player response")
            return null
        }
    }

    /**
     * Parses stream audio URLs and duration/details from an InnerTube player response.
     */
    fun parseStreamInfo(playerJsonResponse: String, quality: AudioQuality): StreamInfo? {
        return try {
            parseStreamInfo(JSONObject(playerJsonResponse), quality)
        } catch (e: Exception) {
            L.w(e, "Error extracting stream details from player response")
            null
        }
    }

    internal fun parseStreamInfo(root: JSONObject, quality: AudioQuality): StreamInfo? {
        val streamUrl = parseStreamUrl(root, quality) ?: return null
        var durationMs = 0L
        var author: String? = null

        try {
            val videoDetails = root.optJSONObject("videoDetails")
            if (videoDetails != null) {
                val lengthSec = videoDetails.optString("lengthSeconds").toLongOrNull() ?: 0L
                durationMs = lengthSec * 1000L
                author = videoDetails.optString("author").takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            L.w(e, "Error extracting stream details from player response")
        }

        return StreamInfo(
            url = streamUrl,
            durationMs = durationMs,
            author = author
        )
    }

    /**
     * Cleans artist biography by removing external wiki/attribution trailers.
     */
    fun cleanArtistDescription(raw: String): String {
        return raw
            .replace(WIKI_TRAILER_REGEX, "")
            .replace(URL_PAREN_REGEX, "")
            .trim()
    }

    /**
     * Parses home feed data from YouTube Music browse responses (Home, Explore, and Charts),
     * excluding music video carousels and non-ATV tracks.
     */
    fun parseHomeFeed(
        homeJson: String?,
        exploreJson: String?,
        chartsJson: String?
    ): org.nov0caina.sounder.online.model.HomeFeedData {
        val trendingTracks = mutableListOf<OnlineTrack>()
        val quickPicks = mutableListOf<OnlineTrack>()
        val trendingAlbums = mutableListOf<OnlineAlbumSummary>()
        val popularArtists = mutableListOf<OnlineArtistSummary>()
        val seenTrackIds = mutableSetOf<String>()
        val seenAlbumIds = mutableSetOf<String>()
        val seenArtistIds = mutableSetOf<String>()

        // 1. Parse quick picks and trending tracks from FEmusic_home
        if (!homeJson.isNullOrBlank()) {
            try {
                val root = JSONObject(homeJson)
                val tabs = root.optJSONObject("contents")
                    ?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                if (tabs != null && tabs.length() > 0) {
                    val sections = tabs.getJSONObject(0)
                        .optJSONObject("tabRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("sectionListRenderer")
                        ?.optJSONArray("contents")
                    if (sections != null) {
                        for (i in 0 until sections.length()) {
                            val section = sections.getJSONObject(i)
                            val carousel = section.optJSONObject("musicCarouselShelfRenderer") ?: continue
                            val headerTitle = carousel.optJSONObject("header")
                                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                                ?.optJSONObject("title")
                                ?.optJSONArray("runs")
                                ?.optJSONObject(0)
                                ?.optString("text")
                            if (isVideoShelfHeader(headerTitle)) continue
                            val contents = carousel.optJSONArray("contents") ?: continue
                            for (j in 0 until contents.length()) {
                                val item = contents.getJSONObject(j)
                                val renderer = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                                val track = parseTrackItem(renderer)
                                if (track != null && seenTrackIds.add(track.id)) {
                                    if (quickPicks.size < 20) {
                                        quickPicks.add(track)
                                    } else {
                                        trendingTracks.add(track)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                L.w(e, "Error parsing FEmusic_home")
            }
        }

        // 2. Parse new / trending albums from FEmusic_explore
        if (!exploreJson.isNullOrBlank()) {
            try {
                val root = JSONObject(exploreJson)
                val tabs = root.optJSONObject("contents")
                    ?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                if (tabs != null && tabs.length() > 0) {
                    val sections = tabs.getJSONObject(0)
                        .optJSONObject("tabRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("sectionListRenderer")
                        ?.optJSONArray("contents")
                    if (sections != null) {
                        for (i in 0 until sections.length()) {
                            val section = sections.getJSONObject(i)
                            val carousel = section.optJSONObject("musicCarouselShelfRenderer") ?: continue
                            val headerTitle = carousel.optJSONObject("header")
                                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                                ?.optJSONObject("title")
                                ?.optJSONArray("runs")
                                ?.optJSONObject(0)
                                ?.optString("text")
                            if (isVideoShelfHeader(headerTitle)) continue
                            val contents = carousel.optJSONArray("contents") ?: continue
                            for (j in 0 until contents.length()) {
                                val item = contents.getJSONObject(j)
                                val twoRow = item.optJSONObject("musicTwoRowItemRenderer")
                                if (twoRow != null) {
                                    val browseId = twoRow.optJSONObject("navigationEndpoint")
                                        ?.optJSONObject("browseEndpoint")
                                        ?.optString("browseId") ?: ""
                                    if (browseId.startsWith("MPRE") && seenAlbumIds.add(browseId)) {
                                        val titleRuns = twoRow.optJSONObject("title")?.optJSONArray("runs")
                                        val albumTitle = if (titleRuns != null && titleRuns.length() > 0) {
                                            titleRuns.getJSONObject(0).optString("text")
                                        } else "Unknown Album"

                                        val subtitleRuns = twoRow.optJSONObject("subtitle")?.optJSONArray("runs")
                                        val subtitle = if (subtitleRuns != null) {
                                            (0 until subtitleRuns.length()).joinToString("") {
                                                subtitleRuns.getJSONObject(it).optString("text")
                                            }.trim()
                                        } else null
                                        val (parsedArtistId, parsedArtistFromEndpoint) =
                                            extractArtistBrowseInfo(subtitleRuns)
                                        val releaseTypeLabels = RELEASE_TYPE_LABELS
                                        val parsedArtistName = parsedArtistFromEndpoint ?: subtitleRuns?.let { runs ->
                                            (0 until runs.length())
                                                .map { idx -> runs.getJSONObject(idx).optString("text").trim() }
                                                .firstOrNull { text ->
                                                    text.isNotEmpty() &&
                                                        text != "•" &&
                                                        text != "·" &&
                                                        text.lowercase() !in releaseTypeLabels &&
                                                        !text.matches(FOUR_DIGIT_YEAR_REGEX)
                                                }
                                        }

                                        val thumbs = twoRow.optJSONObject("thumbnailRenderer")
                                            ?.optJSONObject("musicThumbnailRenderer")
                                            ?.optJSONObject("thumbnail")
                                            ?.optJSONArray("thumbnails")
                                        val thumbUrl = if (thumbs != null && thumbs.length() > 0) {
                                            upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
                                        } else null

                                        trendingAlbums.add(
                                            OnlineAlbumSummary(
                                                id = browseId,
                                                title = albumTitle,
                                                year = subtitle,
                                                coverUrl = thumbUrl,
                                                artistName = parsedArtistName,
                                                artistId = parsedArtistId,
                                            )
                                        )
                                    }
                                }

                                val respItem = item.optJSONObject("musicResponsiveListItemRenderer")
                                if (respItem != null) {
                                    val track = parseTrackItem(respItem)
                                    if (track != null && seenTrackIds.add(track.id)) {
                                        trendingTracks.add(track)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                L.w(e, "Error parsing FEmusic_explore")
            }
        }

        // 3. Parse popular artists from FEmusic_charts
        if (!chartsJson.isNullOrBlank()) {
            try {
                val root = JSONObject(chartsJson)
                val tabs = root.optJSONObject("contents")
                    ?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                if (tabs != null && tabs.length() > 0) {
                    val sections = tabs.getJSONObject(0)
                        .optJSONObject("tabRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("sectionListRenderer")
                        ?.optJSONArray("contents")
                    if (sections != null) {
                        for (i in 0 until sections.length()) {
                            val section = sections.getJSONObject(i)
                            val carousel = section.optJSONObject("musicCarouselShelfRenderer") ?: continue
                            val headerTitle = carousel.optJSONObject("header")
                                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                                ?.optJSONObject("title")
                                ?.optJSONArray("runs")
                                ?.optJSONObject(0)
                                ?.optString("text") ?: ""
                            if (isVideoShelfHeader(headerTitle)) continue

                            val isArtistsSection = headerTitle.contains("artista", ignoreCase = true) ||
                                headerTitle.contains("artist", ignoreCase = true)

                            val contents = carousel.optJSONArray("contents") ?: continue
                            for (j in 0 until contents.length()) {
                                val item = contents.getJSONObject(j)
                                val respItem = item.optJSONObject("musicResponsiveListItemRenderer") ?: continue

                                if (isArtistsSection) {
                                    val flexCols = respItem.optJSONArray("flexColumns") ?: continue
                                    val col0 = flexCols.optJSONObject(0)
                                        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                        ?.optJSONObject("text")
                                        ?.optJSONArray("runs")
                                    val artistName = col0?.optJSONObject(0)?.optString("text") ?: continue

                                    var browseId = respItem.optJSONObject("navigationEndpoint")
                                        ?.optJSONObject("browseEndpoint")
                                        ?.optString("browseId")
                                    if (browseId.isNullOrBlank()) {
                                        browseId = col0.optJSONObject(0)
                                            ?.optJSONObject("navigationEndpoint")
                                            ?.optJSONObject("browseEndpoint")
                                            ?.optString("browseId")
                                    }

                                    if (!browseId.isNullOrBlank() && seenArtistIds.add(browseId)) {
                                        val col1 = if (flexCols.length() > 1) {
                                            flexCols.optJSONObject(1)
                                                ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                                                ?.optJSONObject("text")
                                                ?.optJSONArray("runs")
                                                ?.optJSONObject(0)
                                                ?.optString("text")
                                        } else null

                                        val thumbs = respItem.optJSONObject("thumbnail")
                                            ?.optJSONObject("musicThumbnailRenderer")
                                            ?.optJSONObject("thumbnail")
                                            ?.optJSONArray("thumbnails")
                                        val avatar = if (thumbs != null && thumbs.length() > 0) {
                                            upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
                                        } else null

                                        popularArtists.add(
                                            OnlineArtistSummary(
                                                id = browseId,
                                                name = artistName,
                                                avatarUrl = avatar,
                                                subtitle = col1
                                            )
                                        )
                                    }
                                } else {
                                    val track = parseTrackItem(respItem)
                                    if (track != null && seenTrackIds.add(track.id)) {
                                        trendingTracks.add(track)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                L.w(e, "Error parsing FEmusic_charts")
            }
        }

        // If trending tracks list is empty, move some quick picks into trending
        val finalTrendingTracks = if (trendingTracks.isEmpty() && quickPicks.isNotEmpty()) {
            quickPicks.take(10)
        } else {
            trendingTracks
        }

        val prioritizedTrending = prioritizeExplicitTracks(finalTrendingTracks)
        val prioritizedQuickPicks = prioritizeExplicitTracks(quickPicks)

        return org.nov0caina.sounder.online.model.HomeFeedData(
            trendingTracks = prioritizedTrending,
            trendingAlbums = trendingAlbums,
            popularArtists = popularArtists,
            quickPicks = prioritizedQuickPicks
        )
    }

    /**
     * Parses YouTube Music `/youtubei/v1/next` Automix (`RDAMVM...`) radio responses and
     * continuations, strictly retaining official `ATV` audio tracks and rescuing `ATV`
     * counterparts from `playlistPanelVideoWrapperRenderer` when present.
     */
    fun parseWatchNextRadio(
        jsonString: String,
        excludeSeedVideoId: String? = null,
    ): Pair<List<OnlineTrack>, String?> {
        if (jsonString.isBlank()) return emptyList<OnlineTrack>() to null
        val tracks = mutableListOf<OnlineTrack>()
        val seenIds = mutableSetOf<String>()
        var nextToken: String? = null

        try {
            val root = JSONObject(jsonString)
            val watchNextRenderer = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            val panelRenderer = watchNextRenderer
                ?.optJSONObject("tabbedRenderer")
                ?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicQueueRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("playlistPanelRenderer")
                ?: watchNextRenderer
                    ?.optJSONObject("playlist")
                    ?.optJSONObject("playlistPanelRenderer")
                ?: root.optJSONObject("continuationContents")
                    ?.optJSONObject("playlistPanelContinuation")
                ?: return emptyList<OnlineTrack>() to null

            nextToken = extractRadioContinuationToken(panelRenderer)
            val contents = panelRenderer.optJSONArray("contents") ?: return emptyList<OnlineTrack>() to nextToken

            for (i in 0 until contents.length()) {
                val entry = contents.optJSONObject(i) ?: continue
                val panelVideo = resolveAtvPanelVideoRenderer(entry) ?: continue
                val track = parseWatchNextPanelVideo(panelVideo) ?: continue
                if (!excludeSeedVideoId.isNullOrBlank() && track.id == excludeSeedVideoId) continue
                if (seenIds.add(track.id)) {
                    tracks.add(track)
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse watch-next radio response")
        }

        return prioritizeExplicitTracks(tracks) to nextToken
    }

    private fun extractRadioContinuationToken(panelRenderer: JSONObject): String? {
        val continuations = panelRenderer.optJSONArray("continuations") ?: return null
        for (i in 0 until continuations.length()) {
            val contObj = continuations.optJSONObject(i) ?: continue
            val token = contObj.optJSONObject("nextRadioContinuationData")?.optString("continuation")
                ?.takeIf { it.isNotBlank() }
                ?: contObj.optJSONObject("nextContinuationData")?.optString("continuation")
                    ?.takeIf { it.isNotBlank() }
            if (!token.isNullOrBlank()) return token
        }
        return null
    }

    private fun resolveAtvPanelVideoRenderer(entry: JSONObject): JSONObject? {
        entry.optJSONObject("playlistPanelVideoRenderer")?.let { return it }
        val wrapper = entry.optJSONObject("playlistPanelVideoWrapperRenderer") ?: return null
        val primary = wrapper.optJSONObject("primaryRenderer")?.optJSONObject("playlistPanelVideoRenderer")
        val primaryType = primary?.let(::extractPanelMusicVideoType)
        if (primary != null && primaryType == MUSIC_VIDEO_TYPE_ATV) {
            return primary
        }
        val counterparts = wrapper.optJSONArray("counterpart")
        if (counterparts != null) {
            for (i in 0 until counterparts.length()) {
                val counterpart = counterparts.optJSONObject(i)
                    ?.optJSONObject("counterpartRenderer")
                    ?.optJSONObject("playlistPanelVideoRenderer")
                    ?: continue
                if (extractPanelMusicVideoType(counterpart) == MUSIC_VIDEO_TYPE_ATV) {
                    return counterpart
                }
            }
        }
        return primary
    }

    private fun extractPanelMusicVideoType(renderer: JSONObject): String? {
        val navWatch = renderer.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
        val menuWatch = renderer.optJSONObject("menu")
            ?.optJSONObject("menuRenderer")
            ?.optJSONArray("items")
            ?.let { items ->
                (0 until items.length()).firstNotNullOfOrNull { idx ->
                    items.optJSONObject(idx)
                        ?.optJSONObject("menuNavigationItemRenderer")
                        ?.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("watchEndpoint")
                }
            }
        return (navWatch ?: menuWatch)
            ?.optJSONObject("watchEndpointMusicSupportedConfigs")
            ?.optJSONObject("watchEndpointMusicConfig")
            ?.optString("musicVideoType")
            ?.takeIf { it.isNotBlank() }
    }

    private fun parseWatchNextPanelVideo(renderer: JSONObject): OnlineTrack? {
        val videoId = renderer.optString("videoId").takeIf { it.isNotBlank() }
            ?: renderer.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
                ?.takeIf { it.isNotBlank() }
            ?: return null

        val title = renderer.optJSONObject("title")
            ?.optJSONArray("runs")
            ?.let { runs -> (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }.trim() }
            ?.takeIf { it.isNotBlank() }
            ?: return null
        if (JUNK_TRACK_TITLE_REGEX.containsMatchIn(title)) return null

        val thumbnails = renderer.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val musicVideoType = extractPanelMusicVideoType(renderer)

        val artistRuns = mutableListOf<String>()
        val unclassifiedRuns = mutableListOf<String>()
        var artistId: String? = null
        var album: String? = null
        var albumId: String? = null
        var year: Int? = null

        val bylineRuns = renderer.optJSONObject("longBylineText")?.optJSONArray("runs")
            ?: renderer.optJSONObject("shortBylineText")?.optJSONArray("runs")
        val ignoredSeparators = IGNORED_BYLINE_SEPARATORS
        if (bylineRuns != null) {
            for (i in 0 until bylineRuns.length()) {
                val runObj = bylineRuns.optJSONObject(i) ?: continue
                val text = runObj.optString("text").trim()
                if (text.isEmpty() || text in ignoredSeparators || text.lowercase() in ignoredSeparators) continue

                val browseEndpoint = runObj.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                val bId = browseEndpoint?.optString("browseId").orEmpty()
                val pType = browseEndpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType")
                    .orEmpty()

                if (NON_ARTIST_PAGE_TYPES.contains(pType) || bId.startsWith("MPED") || bId.startsWith("MPSP")) {
                    return null
                }
                when {
                    pType == "MUSIC_PAGE_TYPE_ARTIST" || bId.startsWith("UC") -> {
                        if (artistId == null && bId.isNotBlank()) artistId = bId
                        artistRuns.add(text)
                    }
                    pType == "MUSIC_PAGE_TYPE_ALBUM" || bId.startsWith("MPRE") -> {
                        if (album == null) {
                            album = text
                            if (bId.isNotBlank()) albumId = bId
                        }
                    }
                    text.matches(FOUR_DIGIT_YEAR_REGEX) -> {
                        if (year == null) year = text.toIntOrNull()
                    }
                    NON_MUSIC_AUDIO_LABELS.contains(text.lowercase()) -> return null
                    else -> unclassifiedRuns.add(text)
                }
            }
        }

        val artist = artistRuns.joinToString(", ").ifBlank {
            unclassifiedRuns.firstOrNull().orEmpty()
        }
        if (artist.isBlank() || hasArtistMetricPart(artist)) return null
        val lowerArtist = artist.trim().lowercase()
        if (NON_MUSIC_AUDIO_LABELS.contains(lowerArtist) || lowerArtist == "show" || lowerArtist == "programa") {
            return null
        }

        if (albumId == null) albumId = extractMenuAlbumBrowseId(renderer)
        if (artistId == null) artistId = extractMenuArtistBrowseId(renderer)

        val badges = renderer.optJSONArray("badges")
        val hasExplicit = parseExplicitFromBadges(badges) || EXPLICIT_TITLE_REGEX.containsMatchIn(title)
        val hasVideoInTitle = isVideoTitle(title)
        val isAtv = when {
            !musicVideoType.isNullOrBlank() -> musicVideoType == MUSIC_VIDEO_TYPE_ATV
            hasVideoInTitle || isVideoThumbnail(thumbnails) -> false
            albumId?.startsWith("MPRE") == true -> true
            else -> false
        }
        if (!isAtv) return null

        val durationText = renderer.optJSONObject("lengthText")
            ?.optJSONArray("runs")
            ?.optJSONObject(0)
            ?.optString("text")
            ?.trim()
            .orEmpty()
        val durationMs = if (durationText.isNotEmpty()) parseDuration(durationText) else 0L

        val artworkUrl = if (thumbnails != null && thumbnails.length() > 0) {
            upgradeArtworkResolution(thumbnails.getJSONObject(thumbnails.length() - 1).optString("url"))
        } else null

        return OnlineTrack(
            id = videoId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            artworkUrl = artworkUrl,
            year = year,
            isStudioTrack = true,
            albumId = albumId,
            artistId = artistId,
            isExplicit = hasExplicit,
        )
    }

    /**
     * Parses YouTube Music's `FEmusic_moods_and_genres` browse payload into directory entries
     * pairing each mood/genre label with its `browseId` and `params`.
     */
    internal fun parseMoodsAndGenresDirectory(jsonString: String): List<MoodGenreEntry> {
        if (jsonString.isBlank()) return emptyList()
        val entries = mutableListOf<MoodGenreEntry>()
        val seenParams = HashSet<String>()
        try {
            val root = JSONObject(jsonString)
            val sections = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?: return emptyList()

            fun handleItem(item: JSONObject?) {
                val nav = item?.optJSONObject("musicNavigationButtonRenderer") ?: return
                val title = nav.optJSONObject("buttonText")
                    ?.optJSONArray("runs")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    ?.trim()
                    .orEmpty()
                val endpoint = nav.optJSONObject("clickCommand")?.optJSONObject("browseEndpoint") ?: return
                val browseId = endpoint.optString("browseId").trim()
                val params = endpoint.optString("params").trim()
                if (title.isNotEmpty() && browseId.isNotEmpty() && params.isNotEmpty() && seenParams.add("$browseId|$params")) {
                    entries.add(MoodGenreEntry(title = title, browseId = browseId, params = params))
                }
            }

            for (i in 0 until sections.length()) {
                val section = sections.optJSONObject(i) ?: continue
                section.optJSONObject("gridRenderer")?.optJSONArray("items")?.let { items ->
                    for (j in 0 until items.length()) handleItem(items.optJSONObject(j))
                }
                section.optJSONObject("musicCarouselShelfRenderer")?.optJSONArray("contents")?.let { items ->
                    for (j in 0 until items.length()) handleItem(items.optJSONObject(j))
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse FEmusic_moods_and_genres directory")
        }
        return entries
    }

    private fun normalizePlaylistBrowseId(rawBrowseId: String): String? {
        val trimmed = rawBrowseId.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("VL") -> trimmed
            trimmed.startsWith("RDCLAK") || trimmed.startsWith("PL") -> "VL$trimmed"
            else -> null
        }
    }

    /**
     * Parses a `FEmusic_moods_and_genres_category` browse response for official genre playlists,
     * `ATV` tracks, and verified music artists while skipping video shelves.
     */
    internal fun parseCategoryBrowsePayload(jsonString: String): CategoryBrowsePayload {
        if (jsonString.isBlank()) return CategoryBrowsePayload()
        val tracks = mutableListOf<OnlineTrack>()
        val artists = mutableListOf<OnlineArtistSummary>()
        val playlistIds = mutableListOf<String>()
        val playlists = mutableListOf<CategoryPlaylistRef>()
        val seenTrackIds = HashSet<String>()
        val seenArtistIds = HashSet<String>()
        val seenPlaylistIds = HashSet<String>()

        try {
            val root = JSONObject(jsonString)
            val sections = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?: return CategoryBrowsePayload()

            fun handleTwoRow(twoRow: JSONObject, isArtistShelf: Boolean, shelfHeader: String?) {
                val endpoint = twoRow.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: return
                val browseId = endpoint.optString("browseId").trim()
                val pageType = endpoint.optJSONObject("browseEndpointContextSupportedConfigs")
                    ?.optJSONObject("browseEndpointContextMusicConfig")
                    ?.optString("pageType")
                    .orEmpty()

                val title = twoRow.optJSONObject("title")?.optJSONArray("runs")?.let { runs ->
                    (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }.trim()
                }.orEmpty()
                if (title.isEmpty()) return

                if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || (isArtistShelf && browseId.startsWith("UC"))) {
                    if (browseId.isNotEmpty() && seenArtistIds.add(browseId)) {
                        val subtitleRuns = twoRow.optJSONObject("subtitle")?.optJSONArray("runs")
                        val subtitle = subtitleRuns?.let { runs ->
                            (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }.trim()
                        }?.takeIf { it.isNotEmpty() }
                        val thumbs = twoRow.optJSONObject("thumbnailRenderer")
                            ?.optJSONObject("musicThumbnailRenderer")
                            ?.optJSONObject("thumbnail")
                            ?.optJSONArray("thumbnails")
                        val avatar = if (thumbs != null && thumbs.length() > 0) {
                            upgradeArtworkResolution(thumbs.getJSONObject(thumbs.length() - 1).optString("url"))
                        } else null
                        if (!shouldDiscardArtistInParser(title, subtitle, pageType)) {
                            artists.add(OnlineArtistSummary(id = browseId, name = title, avatarUrl = avatar, subtitle = subtitle))
                        }
                    }
                    return
                }

                if (pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || browseId.startsWith("VL") || browseId.startsWith("RDCLAK") || browseId.startsWith("PL")) {
                    normalizePlaylistBrowseId(browseId)?.let { plId ->
                        if (seenPlaylistIds.add(plId)) {
                            playlistIds.add(plId)
                            playlists.add(CategoryPlaylistRef(browseId = plId, title = title, shelfHeader = shelfHeader))
                        }
                    }
                }
            }

            fun processContainerItems(items: JSONArray?, isArtistShelf: Boolean, shelfHeader: String? = null) {
                if (items == null) return
                for (j in 0 until items.length()) {
                    val item = items.optJSONObject(j) ?: continue
                    item.optJSONObject("musicTwoRowItemRenderer")?.let { handleTwoRow(it, isArtistShelf, shelfHeader) }
                    item.optJSONObject("musicResponsiveListItemRenderer")?.let { resp ->
                        if (isArtistShelf) {
                            val sizeBefore = artists.size
                            parseSearchListItem(resp, artists, seenArtistIds, tracks, seenTrackIds, isSongsOnlyContext = false)
                            if (artists.size == sizeBefore) {
                                // Track fallback if shelf mixed items
                                parseTrackItem(resp)?.let { tr -> if (seenTrackIds.add(tr.id)) tracks.add(tr) }
                            }
                        } else {
                            parseTrackItem(resp)?.let { tr -> if (seenTrackIds.add(tr.id)) tracks.add(tr) }
                        }
                    }
                }
            }

            for (i in 0 until sections.length()) {
                val section = sections.optJSONObject(i) ?: continue
                section.optJSONObject("musicCarouselShelfRenderer")?.let { shelf ->
                    val headerTitle = shelf.optJSONObject("header")
                        ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                        ?.optJSONObject("title")
                        ?.optJSONArray("runs")
                        ?.optJSONObject(0)
                        ?.optString("text")
                    if (!isVideoShelfHeader(headerTitle)) {
                        val isArtistShelf = headerTitle?.contains("artist", ignoreCase = true) == true
                        processContainerItems(shelf.optJSONArray("contents"), isArtistShelf, headerTitle)
                    }
                }
                section.optJSONObject("musicShelfRenderer")?.let { shelf ->
                    val headerTitle = shelf.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    if (!isVideoShelfHeader(headerTitle)) {
                        val isArtistShelf = headerTitle?.contains("artist", ignoreCase = true) == true
                        processContainerItems(shelf.optJSONArray("contents"), isArtistShelf, headerTitle)
                    }
                }
                section.optJSONObject("gridRenderer")?.let { grid ->
                    processContainerItems(grid.optJSONArray("items"), isArtistShelf = false, shelfHeader = null)
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse category browse payload")
        }

        return CategoryBrowsePayload(
            tracks = prioritizeExplicitTracks(tracks),
            artists = artists,
            playlistBrowseIds = playlistIds,
            playlists = playlists,
        )
    }

    /**
     * Parses tracks from a YouTube Music playlist browse response (`VL...` / `VLRDCLAK...`),
     * strictly enforcing `MUSIC_VIDEO_TYPE_ATV` and rejecting `OMV`/`UGC` video entries.
     */
    internal fun parsePlaylistBrowseTracks(jsonString: String): List<OnlineTrack> {
        if (jsonString.isBlank()) return emptyList()
        val tracks = mutableListOf<OnlineTrack>()
        val seenTrackIds = HashSet<String>()

        try {
            val root = JSONObject(jsonString)
            val contentsRoot = root.optJSONObject("contents") ?: return emptyList()
            val sectionArrays = listOfNotNull(
                contentsRoot.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONObject("secondaryContents")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents"),
                contentsRoot.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                    ?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents"),
            )

            for (sections in sectionArrays) {
                for (i in 0 until sections.length()) {
                    val section = sections.optJSONObject(i) ?: continue
                    val playlistShelf = section.optJSONObject("musicPlaylistShelfRenderer")
                        ?: section.optJSONObject("musicShelfRenderer")
                        ?: continue
                    val items = playlistShelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val renderer = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val track = parseTrackItem(renderer) ?: continue
                        if (seenTrackIds.add(track.id)) {
                            tracks.add(track)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to parse playlist browse tracks")
        }

        return prioritizeExplicitTracks(tracks)
    }
}
