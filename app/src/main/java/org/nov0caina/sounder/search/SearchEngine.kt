/*
 * Copyright (c) 2023 Auxio Project
 * SearchEngine.kt is part of Auxio.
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
 
package org.nov0caina.sounder.search

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Normalizer
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.nov0caina.sounder.list.sort.Sort
import org.nov0caina.sounder.music.MusicType
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.music.resolveName
import org.nov0caina.sounder.music.resolveNames
import org.nov0caina.sounder.online.recommendation.OnDeviceAffinityEngine
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name
import timber.log.Timber as L

/**
 * Bounded integer (`0..4`) personal listening & favorite affinity hints used exclusively
 * for sub-integer tie-breaking within the same lexical match tier in local search.
 */
data class LocalAffinityWeights(
    val songBonusByKey: Map<String, Int> = emptyMap(),
    val artistBonusByNormName: Map<String, Int> = emptyMap(),
    val albumBonusByNormKey: Map<String, Int> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = songBonusByKey.isEmpty() && artistBonusByNormName.isEmpty() && albumBonusByNormKey.isEmpty()

    companion object {
        val EMPTY = LocalAffinityWeights()
    }
}

/**
 * Implements the fuzzy-ish searching algorithm used in the search view.
 *
 * @author Alexander Capehart
 */
interface SearchEngine {
    /**
     * Begin a search.
     *
     * @param items The items to search over.
     * @param query The query to search for.
     * @return A list of items filtered by the given query.
     */
    suspend fun search(items: Items, query: String): Items

    /**
     * Begin a search with optional bounded personal affinity tie-breakers.
     */
    suspend fun search(
        items: Items,
        query: String,
        affinityWeights: LocalAffinityWeights,
    ): Items = search(items, query)

    /**
     * Search a cached `(library, savedAlbums)` snapshot filtered by [filters] with pre-sorted,
     * pre-normalized corpus caching and cooperative cancellation.
     */
    suspend fun search(
        library: Library,
        savedAlbums: List<Album>,
        filters: Set<MusicType>,
        query: String,
        affinityWeights: LocalAffinityWeights = LocalAffinityWeights.EMPTY,
    ): Items {
        val items =
            if (filters.isNotEmpty()) {
                Items(
                    songs = if (MusicType.SONGS in filters) DEFAULT_SORT.songs(library.songs) else null,
                    albums =
                        if (MusicType.ALBUMS in filters) {
                            DEFAULT_SORT.albums(savedAlbums.ifEmpty { library.albums.toList() })
                        } else {
                            null
                        },
                    artists = if (MusicType.ARTISTS in filters) DEFAULT_SORT.artists(library.artists) else null,
                    genres = if (MusicType.GENRES in filters) DEFAULT_SORT.genres(library.genres) else null,
                    playlists = if (MusicType.PLAYLISTS in filters) DEFAULT_SORT.playlists(library.playlists) else null,
                )
            } else {
                Items(
                    songs = DEFAULT_SORT.songs(library.songs),
                    albums = DEFAULT_SORT.albums(savedAlbums.ifEmpty { library.albums.toList() }),
                    artists = DEFAULT_SORT.artists(library.artists),
                    genres = DEFAULT_SORT.genres(library.genres),
                    playlists = DEFAULT_SORT.playlists(library.playlists),
                )
            }
        return search(items, query, affinityWeights)
    }

    /**
     * Input/output data to use with [SearchEngine].
     *
     * @param songs A list of [Song]s, null if empty.
     * @param albums A list of [Album]s, null if empty.
     * @param artists A list of [Artist]s, null if empty.
     * @param genres A list of [Genre]s, null if empty.
     * @param playlists A list of [Playlist], null if empty.
     */
    data class Items(
        val songs: Collection<Song>? = null,
        val albums: Collection<Album>? = null,
        val artists: Collection<Artist>? = null,
        val genres: Collection<Genre>? = null,
        val playlists: Collection<Playlist>? = null,
    )

    private companion object {
        val DEFAULT_SORT = Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)
    }
}

internal class IndexedSearchCorpus(
    val songs: List<IndexedSong>,
    val albums: List<IndexedAlbum>,
    val artists: List<IndexedArtist>,
    val genres: List<IndexedGeneric<Genre>>,
    val playlists: List<IndexedGeneric<Playlist>>,
) {
    class IndexedSong(
        val item: Song,
        val resolvedName: String,
        val sortName: String?,
        val normalizedNoPunctName: String,
        val preparedName: FuzzySearchMatcher.PreparedCandidate,
        val preparedSortName: FuzzySearchMatcher.PreparedCandidate?,
        val preparedArtists: FuzzySearchMatcher.PreparedCandidate,
        val preparedAlbum: FuzzySearchMatcher.PreparedCandidate,
        val preparedPathName: FuzzySearchMatcher.PreparedCandidate?,
        val trackAffinityKey: String,
        val artistNormNames: List<String>,
    )

    class IndexedAlbum(
        val item: Album,
        val resolvedName: String,
        val sortName: String?,
        val normalizedNoPunctName: String,
        val preparedName: FuzzySearchMatcher.PreparedCandidate,
        val preparedSortName: FuzzySearchMatcher.PreparedCandidate?,
        val albumAffinityKey: String,
        val primaryArtistNorm: String,
    )

    class IndexedArtist(
        val item: Artist,
        val resolvedName: String,
        val sortName: String?,
        val normalizedNoPunctName: String,
        val preparedName: FuzzySearchMatcher.PreparedCandidate,
        val preparedSortName: FuzzySearchMatcher.PreparedCandidate?,
        val artistNormName: String,
    )

    class IndexedGeneric<T : Music>(
        val item: T,
        val resolvedName: String,
        val sortName: String?,
        val normalizedNoPunctName: String,
        val preparedName: FuzzySearchMatcher.PreparedCandidate,
        val preparedSortName: FuzzySearchMatcher.PreparedCandidate?,
    )

    companion object {
        private val CORPUS_SORT = Sort(Sort.Mode.ByName, Sort.Direction.ASCENDING)

        fun build(
            library: Library,
            savedAlbums: List<Album>,
            resolveName: (Name) -> String,
            resolvePlaylistName: (Playlist) -> String,
            resolveNames: (List<Music>) -> String,
        ): IndexedSearchCorpus {
            val indexedSongs = CORPUS_SORT.songs(library.songs).map { song ->
                val resolved = resolveName(song.name)
                val sort = song.name.sort
                val artistJoined = resolveNames(song.artists)
                val artistNorms = song.artists.map { artist ->
                    SongMatcher.normalizeArtist(resolveName(artist.name))
                }
                IndexedSong(
                    item = song,
                    resolvedName = resolved,
                    sortName = sort,
                    normalizedNoPunctName = SearchEngineImpl.normalizeNoPunct(resolved),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolved),
                    preparedSortName = sort?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                    preparedArtists = FuzzySearchMatcher.prepareCandidate(artistJoined),
                    preparedAlbum = FuzzySearchMatcher.prepareCandidate(resolveName(song.album.name)),
                    preparedPathName = song.path.name?.let(FuzzySearchMatcher::prepareCandidate),
                    trackAffinityKey = OnDeviceAffinityEngine.trackAffinityKey(resolved, artistJoined),
                    artistNormNames = artistNorms,
                )
            }

            val rawAlbums = savedAlbums.ifEmpty { library.albums.toList() }
            val indexedAlbums = CORPUS_SORT.albums(rawAlbums).map { album ->
                val resolved = resolveName(album.name)
                val sort = (album.name as? Name.Known)?.sort
                val primaryArtistNorm = SongMatcher.normalizeArtist(resolveNames(album.artists))
                IndexedAlbum(
                    item = album,
                    resolvedName = resolved,
                    sortName = sort,
                    normalizedNoPunctName = SearchEngineImpl.normalizeNoPunct(resolved),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolved),
                    preparedSortName = sort?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                    albumAffinityKey = "${SongMatcher.normalizeTitle(resolved)}|$primaryArtistNorm",
                    primaryArtistNorm = primaryArtistNorm,
                )
            }

            val indexedArtists = CORPUS_SORT.artists(library.artists).map { artist ->
                val resolved = resolveName(artist.name)
                val sort = (artist.name as? Name.Known)?.sort
                IndexedArtist(
                    item = artist,
                    resolvedName = resolved,
                    sortName = sort,
                    normalizedNoPunctName = SearchEngineImpl.normalizeNoPunct(resolved),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolved),
                    preparedSortName = sort?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                    artistNormName = SongMatcher.normalizeArtist(resolved),
                )
            }

            val indexedGenres = CORPUS_SORT.genres(library.genres).map { genre ->
                val resolved = resolveName(genre.name)
                val sort = (genre.name as? Name.Known)?.sort
                IndexedGeneric(
                    item = genre,
                    resolvedName = resolved,
                    sortName = sort,
                    normalizedNoPunctName = SearchEngineImpl.normalizeNoPunct(resolved),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolved),
                    preparedSortName = sort?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                )
            }

            val indexedPlaylists = CORPUS_SORT.playlists(library.playlists).map { playlist ->
                val resolved = resolvePlaylistName(playlist)
                val sort = playlist.name.sort
                IndexedGeneric(
                    item = playlist,
                    resolvedName = resolved,
                    sortName = sort,
                    normalizedNoPunctName = SearchEngineImpl.normalizeNoPunct(resolved),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolved),
                    preparedSortName = sort?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                )
            }

            return IndexedSearchCorpus(
                songs = indexedSongs,
                albums = indexedAlbums,
                artists = indexedArtists,
                genres = indexedGenres,
                playlists = indexedPlaylists,
            )
        }
    }
}

class SearchEngineImpl
internal constructor(
    private val resolveName: (Name) -> String,
    private val resolvePlaylistName: (Playlist) -> String,
    private val resolveNames: (List<Music>) -> String,
) : SearchEngine {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        resolveName = { it.resolve(context) },
        resolvePlaylistName = { it.resolveName(context) },
        resolveNames = { it.resolveNames(context) },
    )

    private data class CachedCorpus(
        val library: Library,
        val savedAlbums: List<Album>,
        val corpus: IndexedSearchCorpus,
    )

    @Volatile
    private var cachedCorpus: CachedCorpus? = null
    private val corpusLock = Any()

    internal var corpusBuildCount: Int = 0
        private set

    internal fun getOrBuildCorpus(library: Library, savedAlbums: List<Album>): IndexedSearchCorpus {
        cachedCorpus?.let { cached ->
            if (cached.library === library && cached.savedAlbums === savedAlbums) {
                return cached.corpus
            }
        }
        return synchronized(corpusLock) {
            cachedCorpus?.let { cached ->
                if (cached.library === library && cached.savedAlbums === savedAlbums) {
                    return@synchronized cached.corpus
                }
            }
            val built =
                IndexedSearchCorpus.build(
                    library = library,
                    savedAlbums = savedAlbums,
                    resolveName = resolveName,
                    resolvePlaylistName = resolvePlaylistName,
                    resolveNames = resolveNames,
                )
            corpusBuildCount += 1
            cachedCorpus = CachedCorpus(library, savedAlbums, built)
            built
        }
    }

    override suspend fun search(items: SearchEngine.Items, query: String): SearchEngine.Items =
        search(items, query, LocalAffinityWeights.EMPTY)

    override suspend fun search(
        items: SearchEngine.Items,
        query: String,
        affinityWeights: LocalAffinityWeights,
    ): SearchEngine.Items {
        L.d("Launching search for $query")
        val preparedQuery = FuzzySearchMatcher.prepareQuery(query)
        val hasSongAffinity =
            affinityWeights.songBonusByKey.isNotEmpty() || affinityWeights.artistBonusByNormName.isNotEmpty()
        val hasAlbumAffinity =
            affinityWeights.albumBonusByNormKey.isNotEmpty() || affinityWeights.artistBonusByNormName.isNotEmpty()
        val hasArtistAffinity = affinityWeights.artistBonusByNormName.isNotEmpty()

        return SearchEngine.Items(
            songs =
                items.songs?.searchListImpl(
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = { song ->
                        val artistScore =
                            FuzzySearchMatcher.scoreMatch(
                                FuzzySearchMatcher.prepareCandidate(resolveNames(song.artists)),
                                preparedQuery,
                            )
                        val albumScore =
                            FuzzySearchMatcher.scoreMatch(
                                FuzzySearchMatcher.prepareCandidate(resolveName(song.album.name)),
                                preparedQuery,
                            )
                        val pathScore =
                            song.path.name?.let {
                                FuzzySearchMatcher.scoreMatch(
                                    FuzzySearchMatcher.prepareCandidate(it),
                                    preparedQuery,
                                )
                            } ?: 0
                        maxOf(
                            if (artistScore > 0) artistScore - 5 else 0,
                            if (albumScore > 0) albumScore - 10 else 0,
                            if (pathScore > 0) pathScore - 15 else 0,
                        )
                    },
                    affinityLookup =
                        if (!hasSongAffinity) {
                            { 0 }
                        } else {
                            { song ->
                                val title = resolveName(song.name)
                                val artistJoined = resolveNames(song.artists)
                                val trackKey = OnDeviceAffinityEngine.trackAffinityKey(title, artistJoined)
                                val directBonus = affinityWeights.songBonusByKey[trackKey] ?: 0
                                if (directBonus > 0) {
                                    directBonus
                                } else {
                                    val maxArtistBonus =
                                        song.artists.maxOfOrNull { artist ->
                                            val norm = SongMatcher.normalizeArtist(resolveName(artist.name))
                                            affinityWeights.artistBonusByNormName[norm] ?: 0
                                        } ?: 0
                                    maxArtistBonus.coerceAtMost(3)
                                }
                            }
                        },
                ),
            albums =
                items.albums?.searchListImpl(
                    query = query,
                    preparedQuery = preparedQuery,
                    affinityLookup =
                        if (!hasAlbumAffinity) {
                            { 0 }
                        } else {
                            { album ->
                                val titleNorm = SongMatcher.normalizeTitle(resolveName(album.name))
                                val primaryArtistNorm = SongMatcher.normalizeArtist(resolveNames(album.artists))
                                val albumKey = "$titleNorm|$primaryArtistNorm"
                                val directBonus = affinityWeights.albumBonusByNormKey[albumKey] ?: 0
                                if (directBonus > 0) {
                                    directBonus
                                } else {
                                    (affinityWeights.artistBonusByNormName[primaryArtistNorm] ?: 0).coerceAtMost(2)
                                }
                            }
                        },
                ),
            artists =
                items.artists?.searchListImpl(
                    query = query,
                    preparedQuery = preparedQuery,
                    affinityLookup =
                        if (!hasArtistAffinity) {
                            { 0 }
                        } else {
                            { artist ->
                                val norm = SongMatcher.normalizeArtist(resolveName(artist.name))
                                affinityWeights.artistBonusByNormName[norm] ?: 0
                            }
                        },
                ),
            genres = items.genres?.searchListImpl(query, preparedQuery),
            playlists = items.playlists?.searchListImpl(query, preparedQuery),
        )
    }

    override suspend fun search(
        library: Library,
        savedAlbums: List<Album>,
        filters: Set<MusicType>,
        query: String,
        affinityWeights: LocalAffinityWeights,
    ): SearchEngine.Items {
        currentCoroutineContext().ensureActive()
        L.d("Launching indexed corpus search for $query")
        val corpus = getOrBuildCorpus(library, savedAlbums)
        val preparedQuery = FuzzySearchMatcher.prepareQuery(query)
        val allCategories = filters.isEmpty()
        val hasSongAffinity =
            affinityWeights.songBonusByKey.isNotEmpty() || affinityWeights.artistBonusByNormName.isNotEmpty()
        val hasAlbumAffinity =
            affinityWeights.albumBonusByNormKey.isNotEmpty() || affinityWeights.artistBonusByNormName.isNotEmpty()
        val hasArtistAffinity = affinityWeights.artistBonusByNormName.isNotEmpty()

        return SearchEngine.Items(
            songs =
                if (allCategories || MusicType.SONGS in filters) {
                    searchCorpusSongs(corpus.songs, query, preparedQuery, affinityWeights, hasSongAffinity)
                } else {
                    null
                },
            albums =
                if (allCategories || MusicType.ALBUMS in filters) {
                    searchCorpusAlbums(corpus.albums, query, preparedQuery, affinityWeights, hasAlbumAffinity)
                } else {
                    null
                },
            artists =
                if (allCategories || MusicType.ARTISTS in filters) {
                    searchCorpusArtists(corpus.artists, query, preparedQuery, affinityWeights, hasArtistAffinity)
                } else {
                    null
                },
            genres =
                if (allCategories || MusicType.GENRES in filters) {
                    searchCorpusGeneric(corpus.genres, query, preparedQuery)
                } else {
                    null
                },
            playlists =
                if (allCategories || MusicType.PLAYLISTS in filters) {
                    searchCorpusGeneric(corpus.playlists, query, preparedQuery)
                } else {
                    null
                },
        )
    }

    private suspend fun searchCorpusSongs(
        songs: List<IndexedSearchCorpus.IndexedSong>,
        query: String,
        preparedQuery: FuzzySearchMatcher.PreparedQuery,
        affinityWeights: LocalAffinityWeights,
        hasSongAffinity: Boolean,
    ): List<Song>? {
        val scored = ArrayList<Pair<Song, Double>>()
        for (idx in songs.indices) {
            if ((idx and 31) == 0) currentCoroutineContext().ensureActive()
            val entry = songs[idx]
            val totalScore =
                computePreparedScore(
                    resolvedName = entry.resolvedName,
                    sortName = entry.sortName,
                    normalizedNoPunctName = entry.normalizedNoPunctName,
                    preparedName = entry.preparedName,
                    preparedSortName = entry.preparedSortName,
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = {
                        val artistScore = FuzzySearchMatcher.scoreMatch(entry.preparedArtists, preparedQuery)
                        val albumScore = FuzzySearchMatcher.scoreMatch(entry.preparedAlbum, preparedQuery)
                        val pathScore = entry.preparedPathName?.let {
                            FuzzySearchMatcher.scoreMatch(it, preparedQuery)
                        } ?: 0
                        maxOf(
                            if (artistScore > 0) artistScore - 5 else 0,
                            if (albumScore > 0) albumScore - 10 else 0,
                            if (pathScore > 0) pathScore - 15 else 0,
                        )
                    },
                    affinityBonus = {
                        if (!hasSongAffinity) {
                            0
                        } else {
                            val directBonus = affinityWeights.songBonusByKey[entry.trackAffinityKey] ?: 0
                            if (directBonus > 0) {
                                directBonus
                            } else {
                                var maxArtist = 0
                                for (norm in entry.artistNormNames) {
                                    val b = affinityWeights.artistBonusByNormName[norm] ?: 0
                                    if (b > maxArtist) maxArtist = b
                                }
                                maxArtist.coerceAtMost(3)
                            }
                        }
                    },
                )
            if (totalScore > 0.0) scored.add(entry.item to totalScore)
        }
        return finalizeScored(scored)
    }

    private suspend fun searchCorpusAlbums(
        albums: List<IndexedSearchCorpus.IndexedAlbum>,
        query: String,
        preparedQuery: FuzzySearchMatcher.PreparedQuery,
        affinityWeights: LocalAffinityWeights,
        hasAlbumAffinity: Boolean,
    ): List<Album>? {
        val scored = ArrayList<Pair<Album, Double>>()
        for (idx in albums.indices) {
            if ((idx and 31) == 0) currentCoroutineContext().ensureActive()
            val entry = albums[idx]
            val totalScore =
                computePreparedScore(
                    resolvedName = entry.resolvedName,
                    sortName = entry.sortName,
                    normalizedNoPunctName = entry.normalizedNoPunctName,
                    preparedName = entry.preparedName,
                    preparedSortName = entry.preparedSortName,
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = { 0 },
                    affinityBonus = {
                        if (!hasAlbumAffinity) {
                            0
                        } else {
                            val directBonus = affinityWeights.albumBonusByNormKey[entry.albumAffinityKey] ?: 0
                            if (directBonus > 0) {
                                directBonus
                            } else {
                                (affinityWeights.artistBonusByNormName[entry.primaryArtistNorm] ?: 0)
                                    .coerceAtMost(2)
                            }
                        }
                    },
                )
            if (totalScore > 0.0) scored.add(entry.item to totalScore)
        }
        return finalizeScored(scored)
    }

    private suspend fun searchCorpusArtists(
        artists: List<IndexedSearchCorpus.IndexedArtist>,
        query: String,
        preparedQuery: FuzzySearchMatcher.PreparedQuery,
        affinityWeights: LocalAffinityWeights,
        hasArtistAffinity: Boolean,
    ): List<Artist>? {
        val scored = ArrayList<Pair<Artist, Double>>()
        for (idx in artists.indices) {
            if ((idx and 31) == 0) currentCoroutineContext().ensureActive()
            val entry = artists[idx]
            val totalScore =
                computePreparedScore(
                    resolvedName = entry.resolvedName,
                    sortName = entry.sortName,
                    normalizedNoPunctName = entry.normalizedNoPunctName,
                    preparedName = entry.preparedName,
                    preparedSortName = entry.preparedSortName,
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = { 0 },
                    affinityBonus = {
                        if (!hasArtistAffinity) 0
                        else affinityWeights.artistBonusByNormName[entry.artistNormName] ?: 0
                    },
                )
            if (totalScore > 0.0) scored.add(entry.item to totalScore)
        }
        return finalizeScored(scored)
    }

    private suspend fun <T : Music> searchCorpusGeneric(
        entries: List<IndexedSearchCorpus.IndexedGeneric<T>>,
        query: String,
        preparedQuery: FuzzySearchMatcher.PreparedQuery,
    ): List<T>? {
        val scored = ArrayList<Pair<T, Double>>()
        for (idx in entries.indices) {
            if ((idx and 31) == 0) currentCoroutineContext().ensureActive()
            val entry = entries[idx]
            val totalScore =
                computePreparedScore(
                    resolvedName = entry.resolvedName,
                    sortName = entry.sortName,
                    normalizedNoPunctName = entry.normalizedNoPunctName,
                    preparedName = entry.preparedName,
                    preparedSortName = entry.preparedSortName,
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = { 0 },
                    affinityBonus = { 0 },
                )
            if (totalScore > 0.0) scored.add(entry.item to totalScore)
        }
        return finalizeScored(scored)
    }

    private fun <T> finalizeScored(scored: ArrayList<Pair<T, Double>>): List<T>? {
        if (scored.isEmpty()) return null
        scored.sortByDescending { it.second }
        return scored.map { it.first }
    }

    /**
     * Search a given [Music] collection using exact, normalized, and typo-tolerant matching,
     * ranking higher-relevance matches first while lazily evaluating fallbacks and affinity.
     */
    private suspend inline fun <T : Music> Collection<T>.searchListImpl(
        query: String,
        preparedQuery: FuzzySearchMatcher.PreparedQuery,
        crossinline fallbackScore: (T) -> Int = { 0 },
        crossinline affinityLookup: (T) -> Int = { 0 },
    ): List<T>? {
        val scored = ArrayList<Pair<T, Double>>()
        var idx = 0
        for (item in this) {
            if ((idx and 31) == 0) currentCoroutineContext().ensureActive()
            idx++
            val name = item.name
            val resolvedName = (item as? Playlist)?.let(resolvePlaylistName) ?: resolveName(name)
            val sortName = (name as? Name.Known)?.sort
            val totalScore =
                computePreparedScore(
                    resolvedName = resolvedName,
                    sortName = sortName,
                    normalizedNoPunctName = normalizeNoPunct(resolvedName),
                    preparedName = FuzzySearchMatcher.prepareCandidate(resolvedName),
                    preparedSortName = sortName?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                    query = query,
                    preparedQuery = preparedQuery,
                    fallbackScore = { fallbackScore(item) },
                    affinityBonus = { affinityLookup(item) },
                )
            if (totalScore > 0.0) scored.add(item to totalScore)
        }
        return finalizeScored(scored)
    }

    internal companion object {
        /**
         * Converts the output of [Normalizer] to remove any junk characters added by its
         * replacements, alongside punctuation.
         */
        val NORMALIZE_POST_PROCESSING_REGEX by lazy {
            Regex("(\\p{InCombiningDiacriticalMarks}+)|(\\p{Punct})")
        }

        internal fun normalizeNoPunct(text: String): String =
            NORMALIZE_POST_PROCESSING_REGEX.replace(
                Normalizer.normalize(text, Normalizer.Form.NFKD),
                "",
            )

        internal inline fun computePreparedScore(
            resolvedName: String,
            sortName: String?,
            normalizedNoPunctName: String,
            preparedName: FuzzySearchMatcher.PreparedCandidate,
            preparedSortName: FuzzySearchMatcher.PreparedCandidate?,
            query: String,
            preparedQuery: FuzzySearchMatcher.PreparedQuery,
            fallbackScore: () -> Int,
            affinityBonus: () -> Int,
        ): Double {
            val primaryScore =
                when {
                    resolvedName.equals(query, ignoreCase = true) -> 105
                    resolvedName.startsWith(query, ignoreCase = true) -> 98
                    resolvedName.contains(query, ignoreCase = true) -> 95
                    else -> {
                        val sortScore =
                            if (!sortName.isNullOrBlank()) {
                                if (sortName.contains(query, ignoreCase = true)) {
                                    90
                                } else if (preparedSortName != null) {
                                    FuzzySearchMatcher.scoreMatch(preparedSortName, preparedQuery)
                                } else {
                                    FuzzySearchMatcher.scoreMatch(sortName, query)
                                }
                            } else {
                                0
                            }
                        val normScore =
                            if (normalizedNoPunctName.contains(query, ignoreCase = true)) 88 else 0
                        maxOf(
                            FuzzySearchMatcher.scoreMatch(preparedName, preparedQuery),
                            sortScore,
                            normScore,
                        )
                    }
                }

            val baseScore =
                if (primaryScore >= 95) {
                    primaryScore
                } else {
                    maxOf(primaryScore, fallbackScore())
                }
            if (baseScore <= 0) return 0.0
            return baseScore.toDouble() + (affinityBonus().coerceIn(0, 4) * 0.2)
        }

        internal fun computeLocalSearchItemScore(
            resolvedName: String,
            sortName: String?,
            query: String,
            fallbackScore: Int = 0,
            affinityBonus: Int = 0,
        ): Double =
            computePreparedScore(
                resolvedName = resolvedName,
                sortName = sortName,
                normalizedNoPunctName = normalizeNoPunct(resolvedName),
                preparedName = FuzzySearchMatcher.prepareCandidate(resolvedName),
                preparedSortName = sortName?.takeIf { it.isNotBlank() }?.let(FuzzySearchMatcher::prepareCandidate),
                query = query,
                preparedQuery = FuzzySearchMatcher.prepareQuery(query),
                fallbackScore = { fallbackScore },
                affinityBonus = { affinityBonus },
            )
    }
}
