package org.nov0caina.sounder.online.exclusion

import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.ExcludedRecommendationType
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.util.SongMatcher

/**
 * Pure, immutable cascading filter evaluated against locally persisted [ExcludedRecommendationEntity]
 * entries. Handles exact identifier matches as well as normalized title/artist attribution matching
 * across SONG, ALBUM, and ARTIST exclusion hierarchies.
 */
class RecommendationExclusionFilter(
    private val entities: List<ExcludedRecommendationEntity>,
) {
    private val byEntryKey: Map<String, ExcludedRecommendationEntity>
    private val excludedSongIds: Set<String>
    private val excludedSongTitleArtist: Set<Pair<String, String>>
    private val excludedSongByIdOrKey: Map<String, ExcludedRecommendationEntity>

    private val excludedAlbumIds: Set<String>
    private val excludedAlbumTitleArtist: Set<Pair<String, String>>
    private val excludedAlbumTitlesOnly: Set<String>
    private val excludedAlbumByIdOrKey: Map<String, ExcludedRecommendationEntity>

    private val excludedArtistIds: Set<String>
    private val excludedArtistNormNames: Set<String>
    private val excludedArtistByIdOrKey: Map<String, ExcludedRecommendationEntity>

    init {
        val keyMap = HashMap<String, ExcludedRecommendationEntity>(entities.size)
        val songIds = HashSet<String>()
        val songPairs = HashSet<Pair<String, String>>()
        val songEntityMap = HashMap<String, ExcludedRecommendationEntity>()

        val albumIds = HashSet<String>()
        val albumPairs = HashSet<Pair<String, String>>()
        val albumTitles = HashSet<String>()
        val albumEntityMap = HashMap<String, ExcludedRecommendationEntity>()

        val artistIds = HashSet<String>()
        val artistNames = HashSet<String>()
        val artistEntityMap = HashMap<String, ExcludedRecommendationEntity>()

        for (entity in entities) {
            keyMap[entity.entryKey] = entity
            val id = entity.itemId.trim()
            val normTitle = SongMatcher.normalizeTitle(entity.title)
            val normSubtitle = SongMatcher.normalizeArtist(entity.subtitle)

            when (entity.recommendationType) {
                ExcludedRecommendationType.SONG -> {
                    if (id.isNotEmpty()) {
                        songIds.add(id)
                        songEntityMap[id] = entity
                    }
                    if (normTitle.isNotEmpty()) {
                        songPairs.add(normTitle to normSubtitle)
                        songEntityMap["$normTitle|$normSubtitle"] = entity
                    }
                }

                ExcludedRecommendationType.ALBUM -> {
                    if (id.isNotEmpty()) {
                        albumIds.add(id)
                        albumEntityMap[id] = entity
                    }
                    if (normTitle.isNotEmpty()) {
                        if (normSubtitle.isNotEmpty()) {
                            albumPairs.add(normTitle to normSubtitle)
                            albumEntityMap["$normTitle|$normSubtitle"] = entity
                        } else {
                            albumTitles.add(normTitle)
                            albumEntityMap["$normTitle|"] = entity
                        }
                    }
                }

                ExcludedRecommendationType.ARTIST -> {
                    if (id.isNotEmpty()) {
                        artistIds.add(id)
                        artistEntityMap[id] = entity
                    }
                    val normArtist = SongMatcher.normalizeArtist(entity.title)
                    if (normArtist.isNotEmpty()) {
                        artistNames.add(normArtist)
                        artistEntityMap["name:$normArtist"] = entity
                    }
                }
            }
        }

        byEntryKey = keyMap
        excludedSongIds = songIds
        excludedSongTitleArtist = songPairs
        excludedSongByIdOrKey = songEntityMap

        excludedAlbumIds = albumIds
        excludedAlbumTitleArtist = albumPairs
        excludedAlbumTitlesOnly = albumTitles
        excludedAlbumByIdOrKey = albumEntityMap

        excludedArtistIds = artistIds
        excludedArtistNormNames = artistNames
        excludedArtistByIdOrKey = artistEntityMap
    }

    val isEmpty: Boolean
        get() = entities.isEmpty()

    fun isArtistExcluded(artistId: String?, artistName: String?): Boolean {
        if (isEmpty) return false
        val trimmedId = artistId?.trim().orEmpty()
        if (trimmedId.isNotEmpty() && trimmedId in excludedArtistIds) return true
        if (excludedArtistNormNames.isEmpty() || artistName.isNullOrBlank()) return false

        val fullNorm = SongMatcher.normalizeArtist(artistName)
        if (fullNorm.isNotEmpty() && fullNorm in excludedArtistNormNames) return true

        val tokens = splitArtistCredits(artistName)
        for (token in tokens) {
            val normToken = SongMatcher.normalizeArtist(token)
            if (normToken.isNotEmpty() && normToken in excludedArtistNormNames) {
                return true
            }
        }
        return false
    }

    fun isSeedArtistExcluded(artistName: String, artistId: String? = null): Boolean =
        isArtistExcluded(artistId, artistName)

    fun isAlbumExcluded(
        albumId: String?,
        title: String?,
        artistName: String?,
        artistId: String? = null,
    ): Boolean {
        if (isEmpty) return false
        val trimmedId = albumId?.trim().orEmpty()
        if (trimmedId.isNotEmpty() && trimmedId in excludedAlbumIds) return true
        if (isArtistExcluded(artistId, artistName)) return true

        val normTitle = SongMatcher.normalizeTitle(title)
        if (normTitle.isEmpty()) return false
        if (normTitle in excludedAlbumTitlesOnly) return true

        val normArtist = SongMatcher.normalizeArtist(artistName)
        if (normArtist.isNotEmpty() && (normTitle to normArtist) in excludedAlbumTitleArtist) {
            return true
        }
        val tokens = splitArtistCredits(artistName)
        for (token in tokens) {
            val normToken = SongMatcher.normalizeArtist(token)
            if (normToken.isNotEmpty() && (normTitle to normToken) in excludedAlbumTitleArtist) {
                return true
            }
        }
        return false
    }

    fun isAlbumExcluded(album: OnlineAlbumSummary): Boolean =
        isAlbumExcluded(
            albumId = album.id,
            title = album.title,
            artistName = album.artistName,
            artistId = album.artistId,
        )

    fun isTrackExcluded(track: OnlineTrack): Boolean {
        if (isEmpty) return false
        val trimmedId = track.id.trim()
        if (trimmedId.isNotEmpty() && trimmedId in excludedSongIds) return true

        val normTitle = SongMatcher.normalizeTitle(track.title)
        val normArtist = SongMatcher.normalizeArtist(track.artist)
        if (normTitle.isNotEmpty()) {
            if ((normTitle to normArtist) in excludedSongTitleArtist) return true
            if ((normTitle to "") in excludedSongTitleArtist) return true
        }

        if (isAlbumExcluded(track.albumId, track.album, track.artist, track.artistId)) {
            return true
        }
        if (isArtistExcluded(track.artistId, track.artist)) {
            return true
        }
        return false
    }

    fun findDirectSongExclusion(track: OnlineTrack): ExcludedRecommendationEntity? {
        if (isEmpty) return null
        val key = ExcludedRecommendationEntity.songKey(track.id, track.title, track.artist)
        byEntryKey[key]?.let { return it }
        val trimmedId = track.id.trim()
        if (trimmedId.isNotEmpty()) {
            excludedSongByIdOrKey[trimmedId]?.let { return it }
        }
        val normTitle = SongMatcher.normalizeTitle(track.title)
        val normArtist = SongMatcher.normalizeArtist(track.artist)
        return excludedSongByIdOrKey["$normTitle|$normArtist"]
    }

    fun findDirectAlbumExclusion(album: OnlineAlbumSummary): ExcludedRecommendationEntity? {
        if (isEmpty) return null
        val key = ExcludedRecommendationEntity.albumKey(album.id, album.title, album.artistName)
        byEntryKey[key]?.let { return it }
        val trimmedId = album.id.trim()
        if (trimmedId.isNotEmpty()) {
            excludedAlbumByIdOrKey[trimmedId]?.let { return it }
        }
        val normTitle = SongMatcher.normalizeTitle(album.title)
        val normArtist = SongMatcher.normalizeArtist(album.artistName)
        return excludedAlbumByIdOrKey["$normTitle|$normArtist"]
            ?: excludedAlbumByIdOrKey["$normTitle|"]
    }

    fun findDirectArtistExclusion(artist: OnlineArtistSummary): ExcludedRecommendationEntity? {
        if (isEmpty) return null
        val key = ExcludedRecommendationEntity.artistKey(artist.id, artist.name)
        byEntryKey[key]?.let { return it }
        val trimmedId = artist.id.trim()
        if (trimmedId.isNotEmpty()) {
            excludedArtistByIdOrKey[trimmedId]?.let { return it }
        }
        val normName = SongMatcher.normalizeArtist(artist.name)
        return excludedArtistByIdOrKey["name:$normName"]
    }

    fun filterTracks(tracks: List<OnlineTrack>): List<OnlineTrack> =
        if (isEmpty) tracks else tracks.filterNot(::isTrackExcluded)

    fun filterAlbums(albums: List<OnlineAlbumSummary>): List<OnlineAlbumSummary> =
        if (isEmpty) albums else albums.filterNot(::isAlbumExcluded)

    fun filterArtists(artists: List<OnlineArtistSummary>): List<OnlineArtistSummary> =
        if (isEmpty) artists else artists.filterNot { isArtistExcluded(it.id, it.name) }

    companion object {
        val EMPTY = RecommendationExclusionFilter(emptyList())

        private val ARTIST_CREDIT_SEPARATORS =
            Regex("""(?i)\s*(?:,|&|•|\+|/|\bfeat\.?\b|\bft\.?\b|\bwith\b|\bvs\.?\b|\bx\b)\s*""")

        private fun splitArtistCredits(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(ARTIST_CREDIT_SEPARATORS)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }
    }
}
