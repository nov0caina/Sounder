/*
 * Copyright (c) 2021 Auxio Project
 * MusicViewModel.kt is part of Auxio.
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
 
package org.nov0caina.sounder.music

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.R
import org.nov0caina.sounder.image.PlaylistCoverManager
import org.nov0caina.sounder.list.ListSettings
import org.nov0caina.sounder.music.locations.LocationMode
import org.nov0caina.sounder.online.OnlineSettings
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.util.Event
import org.nov0caina.sounder.util.MutableEvent
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.mediastore.MediaStore
import org.oxycblt.musikr.fs.mediastore.MusicFolderScanner
import org.oxycblt.musikr.playlist.ExportConfig
import org.oxycblt.musikr.playlist.ExternalPlaylistManager
import timber.log.Timber as L

/**
 * A [ViewModel] providing data specific to the music loading process.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@HiltViewModel
class MusicViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val listSettings: ListSettings,
    private val musicRepository: MusicRepository,
    private val musicSettings: MusicSettings,
    private val onlineSettings: OnlineSettings,
    private val downloadManager: DownloadManager,
) : ViewModel(), MusicRepository.UpdateListener, MusicRepository.IndexingListener {
    private val externalPlaylistManager = ExternalPlaylistManager.from(context)

    private val _indexingState = MutableStateFlow<IndexingState?>(null)

    /** The current music loading state, or null if no loading is going on. */
    val indexingState: StateFlow<IndexingState?> = _indexingState

    /** [Statistics] about the last completed music load. */
    val statistics: StateFlow<Statistics?>
        field = MutableStateFlow<Statistics?>(null)

    private val _favoriteSongUids = MutableStateFlow<Set<Music.UID>>(emptySet())

    /** The set of [Music.UID]s currently in the Favoritos playlist. */
    val favoriteSongUids: StateFlow<Set<Music.UID>> = _favoriteSongUids

    /**
     * A [PlaylistDecision] command that is awaiting a view capable of responding to it. Null if
     * none currently.
     */
    val playlistDecision: Event<PlaylistDecision>
        field = MutableEvent<PlaylistDecision>()

    val playlistMessage: Event<PlaylistMessage>
        field = MutableEvent<PlaylistMessage>()

    val deviceScanMessage: Event<Int>
        field = MutableEvent<Int>()

    companion object {
        const val FAVORITES_NAME = "Likes"

        val FAVORITES_ALIASES = setOf(
            "likes",
            "liked",
            "liked songs",
            "favorites",
            "favorite",
            "favourites",
            "favourite",
            "favoritos",
            "favorito",
            "favoris",
            "favoriten",
            "preferiti",
            "ulubione",
            "избранное",
            "вибране",
            "me gusta",
            "canciones que te gustan",
            "tus me gusta"
        )

        fun isFavoritesPlaylistName(context: Context, name: String): Boolean {
            val trimmed = name.trim()
            if (FAVORITES_ALIASES.contains(trimmed.lowercase(java.util.Locale.ROOT))) return true
            if (trimmed.equals(context.getString(R.string.lbl_favorite), ignoreCase = true)) return true
            if (trimmed.equals(context.getString(R.string.lbl_favorites_playlist), ignoreCase = true)) return true
            return false
        }

        fun resolvePlaylistDisplayName(context: Context, rawName: String): String {
            return if (isFavoritesPlaylistName(context, rawName)) {
                context.getString(R.string.lbl_favorites_playlist)
            } else {
                rawName
            }
        }
    }

    init {
        musicRepository.addUpdateListener(this)
        musicRepository.addIndexingListener(this)
        musicRepository.library?.let { updateFavorites(it) }
    }

    override fun onCleared() {
        musicRepository.removeUpdateListener(this)
        musicRepository.removeIndexingListener(this)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        val library = musicRepository.library
        if (library != null) {
            updateFavorites(library)
        }
        if (!changes.deviceLibrary) return
        if (library == null) return
        statistics.value =
            Statistics(
                library.songs.size,
                library.albums.size,
                library.artists.size,
                library.genres.size,
                library.songs.sumOf { it.durationMs },
                library.songs.sumOf { it.size },
            )
        L.d("Updated statistics: ${statistics.value}")
    }

    private fun isFavoritesPlaylistName(name: String): Boolean =
        isFavoritesPlaylistName(context, name)

    private fun findFavoritesPlaylist(library: Library): Playlist? {
        return library.playlists.find { isFavoritesPlaylistName(it.name.resolve(context)) }
    }

    fun getFavoritesPlaylist(): Playlist? {
        val lib = musicRepository.library ?: return null
        return findFavoritesPlaylist(lib)
    }

    suspend fun getOrCreateFavoritesPlaylist(): Playlist? {
        val lib = musicRepository.library ?: return null
        val existing = findFavoritesPlaylist(lib)
        if (existing != null) return existing
        val onlineFavs = musicRepository.getOnlineTracksForPlaylist(FAVORITES_NAME)
        musicRepository.createPlaylist(FAVORITES_NAME, onlineFavs)
        return musicRepository.library?.let { findFavoritesPlaylist(it) }
    }

    fun getFavoritesSongs(): List<Song> {
        val lib = musicRepository.library ?: return emptyList()
        val favPlaylist = findFavoritesPlaylist(lib)
        val playlistName = favPlaylist?.name?.resolve(context) ?: FAVORITES_NAME
        val onlineTracks = musicRepository.getOnlineTracksForPlaylist(playlistName)
        val combined = (favPlaylist?.songs ?: emptyList()) + onlineTracks
        return SongMatcher.deduplicateSongs(combined, context)
    }

    private var favoritesJob: kotlinx.coroutines.Job? = null

    private fun updateFavorites(library: Library) {
        favoritesJob?.cancel()
        favoritesJob =
            viewModelScope.launch(Dispatchers.Default) {
                val favPlaylist = findFavoritesPlaylist(library)
                val playlistName = favPlaylist?.name?.resolve(context) ?: FAVORITES_NAME
                val onlineFavs = musicRepository.getOnlineTracksForPlaylist(playlistName)
                val allSongs =
                    SongMatcher.deduplicateSongs(
                        (favPlaylist?.songs ?: emptyList()) + onlineFavs,
                        context,
                    )
                val allUids = HashSet<Music.UID>(allSongs.size * 2)
                for (song in allSongs) {
                    allUids.add(song.uid)
                }
                val onlineByTitle = HashMap<String, MutableList<OnlineSong>>(onlineFavs.size)
                for (online in onlineFavs) {
                    val normTitle = SongMatcher.normalizeTitle(online.name.resolve(context))
                    if (normTitle.isNotEmpty()) {
                        onlineByTitle.getOrPut(normTitle) { ArrayList(1) }.add(online)
                    }
                }
                for (song in allSongs) {
                    if (song is OnlineSong) {
                        downloadManager.findSongInLibrary(song.onlineTrack)?.let { localSong ->
                            allUids.add(localSong.uid)
                        }
                    } else {
                        val normTitle = SongMatcher.normalizeTitle(song.name.resolve(context))
                        val candidates = if (normTitle.isNotEmpty()) onlineByTitle[normTitle] else null
                        if (!candidates.isNullOrEmpty()) {
                            val songTitle = song.name.resolve(context)
                            val songArtist = song.artists.resolveNames(context)
                            val matchingOnline =
                                candidates.firstOrNull { online ->
                                    SongMatcher.matches(
                                        songTitle,
                                        songArtist,
                                        online.name.resolve(context),
                                        online.artists.resolveNames(context),
                                    )
                                }
                            matchingOnline?.let { allUids.add(it.uid) }
                        }
                    }
                }
                _favoriteSongUids.value = allUids
            }
    }

    fun isFavorite(song: Song): Boolean {
        if (_favoriteSongUids.value.contains(song.uid)) return true
        val currentFavs = getFavoritesSongs()
        val songTitle = song.name.resolve(context)
        val songArtist = song.artists.resolveNames(context)
        return currentFavs.any { fav ->
            fav.uid == song.uid ||
                (song is OnlineSong && fav is OnlineSong && song.onlineTrack.id == fav.onlineTrack.id) ||
                SongMatcher.matches(fav.name.resolve(context), fav.artists.resolveNames(context), songTitle, songArtist)
        }
    }

    fun toggleFavorite(song: Song, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val lib = musicRepository.library ?: return@launch
            val favPlaylist = findFavoritesPlaylist(lib)
            val isCurrentlyFav = isFavorite(song)

            if (favPlaylist == null) {
                _favoriteSongUids.value = _favoriteSongUids.value + song.uid
                withContext(Dispatchers.Main) { onResult?.invoke(true) }
                musicRepository.createPlaylist(FAVORITES_NAME, listOf(song))
                if (song is OnlineSong && onlineSettings.autoDownloadFavorites) {
                    if (!downloadManager.isDownloaded(song.onlineTrack.id)) {
                        downloadManager.enqueue(song.onlineTrack)
                    }
                }
            } else {
                val playlistName = favPlaylist.name.resolve(context)
                val allCurrentSongs = SongMatcher.deduplicateSongs(
                    favPlaylist.songs + musicRepository.getOnlineTracksForPlaylist(playlistName),
                    context
                )
                val songTitle = song.name.resolve(context)
                val songArtist = song.artists.resolveNames(context)

                fun matchesThisSong(other: Song): Boolean {
                    return other.uid == song.uid ||
                        (song is OnlineSong && other is OnlineSong && song.onlineTrack.id == other.onlineTrack.id) ||
                        SongMatcher.matches(other.name.resolve(context), other.artists.resolveNames(context), songTitle, songArtist)
                }

                if (isCurrentlyFav) {
                    val matchingUids = allCurrentSongs.filter(::matchesThisSong).map { it.uid }.toSet() + song.uid
                    _favoriteSongUids.value = _favoriteSongUids.value - matchingUids
                    withContext(Dispatchers.Main) { onResult?.invoke(false) }
                    val remaining = allCurrentSongs.filterNot(::matchesThisSong)
                    musicRepository.rewritePlaylist(favPlaylist, remaining)
                } else {
                    _favoriteSongUids.value = _favoriteSongUids.value + song.uid
                    withContext(Dispatchers.Main) { onResult?.invoke(true) }
                    musicRepository.addToPlaylist(listOf(song), favPlaylist)
                    if (song is OnlineSong && onlineSettings.autoDownloadFavorites) {
                        if (!downloadManager.isDownloaded(song.onlineTrack.id)) {
                            downloadManager.enqueue(song.onlineTrack)
                        }
                    }
                }
            }
        }
    }

    fun removeFromPlaylist(song: Song, playlist: Playlist) {
        viewModelScope.launch(Dispatchers.IO) {
            val playlistName = playlist.name.resolve(context)
            val allCurrentSongs = SongMatcher.deduplicateSongs(
                playlist.songs + musicRepository.getOnlineTracksForPlaylist(playlistName),
                context
            )
            val songTitle = song.name.resolve(context)
            val songArtist = song.artists.resolveNames(context)
            val remaining = allCurrentSongs.filterNot { other ->
                other.uid == song.uid ||
                    (song is OnlineSong && other is OnlineSong && song.onlineTrack.id == other.onlineTrack.id) ||
                    SongMatcher.matches(other.name.resolve(context), other.artists.resolveNames(context), songTitle, songArtist)
            }
            musicRepository.rewritePlaylist(playlist, remaining)
            playlistMessage.put(PlaylistMessage.DeleteSuccess)
        }
    }

    override fun onIndexingStateChanged() {
        _indexingState.value = musicRepository.indexingState
    }

    /**
     * Optimistically remove deleted [Song]s from the in-memory library immediately so UI lists
     * reflect deletions before background indexing completes.
     */
    fun pruneDeletedSongs(songUids: Set<Music.UID>) {
        if (songUids.isEmpty()) return
        musicRepository.pruneDeletedSongs(songUids)
    }

    /** Requests that the music library should be re-loaded while leveraging the cache. */
    fun refresh() {
        L.d("Refreshing library")
        musicRepository.requestIndex(true)
    }

    /**
     * Requests a debounced library refresh while leveraging the cache so rapid batch edits
     * settle before re-indexing begins.
     */
    fun refreshDebounced() {
        L.d("Requesting debounced library refresh")
        musicRepository.requestDebouncedIndex(true)
    }

    /** Requests that the music library be re-loaded without the cache. */
    fun rescan() {
        L.d("Rescanning library")
        musicRepository.requestIndex(false)
    }

    /**
     * Create a new generic [Playlist].
     *
     * @param name The name of the new [Playlist]. If null, the user will be prompted for one.
     * @param songs The [Song]s to be contained in the new playlist.
     * @param reason The reason why a new playlist is being created. For all intensive purposes, you
     *   do not need to specify this.
     */
    fun createPlaylist(
        name: String? = null,
        songs: List<Song> = listOf(),
        reason: PlaylistDecision.New.Reason = PlaylistDecision.New.Reason.NEW,
        coverUri: Uri? = null,
    ) {
        if (name != null) {
            L.d("Creating $name with ${songs.size} songs]")
            viewModelScope.launch(Dispatchers.IO) {
                if (coverUri != null) {
                    PlaylistCoverManager.saveCoverFromUri(context, name, coverUri)
                }
                musicRepository.createPlaylist(name, songs)
                val message =
                    when (reason) {
                        PlaylistDecision.New.Reason.NEW -> PlaylistMessage.NewPlaylistSuccess
                        PlaylistDecision.New.Reason.ADD -> PlaylistMessage.AddSuccess
                        PlaylistDecision.New.Reason.IMPORT -> PlaylistMessage.ImportSuccess
                    }
                playlistMessage.put(message)
            }
        } else {
            L.d("Launching creation dialog for ${songs.size} songs")
            org.nov0caina.sounder.music.decision.PlaylistPickerViewModel.pendingOnlineSongs = songs
            playlistDecision.put(PlaylistDecision.New(songs, null, reason))
        }
    }

    /**
     * Import a playlist from a file [Uri]. Errors pushed to [playlistMessage].
     *
     * @param uri The [Uri] of the file to import. If null, the user will be prompted with a file
     *   picker.
     * @param target The [Playlist] to import to. If null, a new playlist will be created. Note the
     *   [Playlist] will not be renamed to the name of the imported playlist.
     * @see ExternalPlaylistManager
     */
    fun importPlaylist(uri: Uri? = null, target: Playlist? = null) {
        if (uri != null) {
            viewModelScope.launch(Dispatchers.IO) {
                val importedPlaylist = externalPlaylistManager.import(uri)
                if (importedPlaylist == null) {
                    L.e("Could not import playlist")
                    playlistMessage.put(PlaylistMessage.ImportFailed)
                    return@launch
                }

                val library = musicRepository.library ?: return@launch
                val songs =
                    importedPlaylist.paths.mapNotNull {
                        it.firstNotNullOfOrNull(library::findSongByPath)
                    }

                if (songs.isEmpty()) {
                    L.e("No songs found")
                    playlistMessage.put(PlaylistMessage.ImportFailed)
                    return@launch
                }

                if (target !== null) {
                    if (importedPlaylist.name != null && importedPlaylist.name != target.name.raw) {
                        playlistDecision.put(
                            PlaylistDecision.Rename(
                                target,
                                importedPlaylist.name,
                                songs,
                                PlaylistDecision.Rename.Reason.IMPORT,
                            )
                        )
                    } else {
                        musicRepository.rewritePlaylist(target, songs)
                        playlistMessage.put(PlaylistMessage.ImportSuccess)
                    }
                } else {
                    playlistDecision.put(
                        PlaylistDecision.New(
                            songs,
                            importedPlaylist.name,
                            PlaylistDecision.New.Reason.IMPORT,
                        )
                    )
                }
            }
        } else {
            L.d("Launching import picker")
            playlistDecision.put(PlaylistDecision.Import(target))
        }
    }

    /**
     * Export a [Playlist] to a file [Uri]. Errors pushed to [playlistMessage].
     *
     * @param playlist The [Playlist] to export.
     * @param uri The [Uri] to export to. If null, the user will be prompted for one.
     */
    fun exportPlaylist(playlist: Playlist, uri: Uri? = null, config: ExportConfig? = null) {
        if (uri != null && config != null) {
            L.d("Exporting playlist to $uri")
            viewModelScope.launch(Dispatchers.IO) {
                if (externalPlaylistManager.export(playlist, uri, config)) {
                    playlistMessage.put(PlaylistMessage.ExportSuccess)
                } else {
                    playlistMessage.put(PlaylistMessage.ExportFailed)
                }
            }
        } else {
            L.d("Launching export dialog")
            playlistDecision.put(PlaylistDecision.Export(playlist))
        }
    }

    /**
     * Rename the given playlist.
     *
     * @param playlist The [Playlist] to rename,
     * @param name The new name of the [Playlist]. If null, the user will be prompted for a name.
     * @param applySongs The songs to apply to the playlist after renaming. If empty, no songs will
     *   be applied. This argument is internal and does not need to be specified in normal use.
     * @param reason The reason why the playlist is being renamed. This argument is internal and
     *   does not need to be specified in normal use.
     */
    fun renamePlaylist(
        playlist: Playlist,
        name: String? = null,
        applySongs: List<Song> = listOf(),
        reason: PlaylistDecision.Rename.Reason = PlaylistDecision.Rename.Reason.ACTION,
        coverUri: Uri? = null,
        removeCover: Boolean = false,
    ) {
        if (name != null) {
            L.d("Renaming $playlist to $name (coverUri=$coverUri, removeCover=$removeCover)")
            viewModelScope.launch(Dispatchers.IO) {
                val oldResolvedName = playlist.name.resolve(context)
                if (removeCover) {
                    PlaylistCoverManager.deleteCover(context, oldResolvedName)
                    PlaylistCoverManager.deleteCover(context, name)
                }
                if (coverUri != null) {
                    PlaylistCoverManager.saveCoverFromUri(context, oldResolvedName, coverUri)
                }
                musicRepository.renamePlaylist(playlist, name)
                if (applySongs.isNotEmpty()) {
                    musicRepository.rewritePlaylist(playlist, applySongs)
                }
                val message =
                    when (reason) {
                        PlaylistDecision.Rename.Reason.ACTION -> PlaylistMessage.RenameSuccess
                        PlaylistDecision.Rename.Reason.IMPORT -> PlaylistMessage.ImportSuccess
                    }
                playlistMessage.put(message)
            }
        } else {
            L.d("Launching rename dialog for $playlist")
            playlistDecision.put(PlaylistDecision.Rename(playlist, null, applySongs, reason))
        }
    }

    /**
     * Delete a [Playlist].
     *
     * @param playlist The playlist to delete.
     * @param rude Whether to immediately delete the playlist or prompt the user first. This should
     *   be false at almost all times. This argument is internal and does not need to be specified
     *   in normal use.
     */
    fun deletePlaylist(playlist: Playlist, rude: Boolean = false) {
        if (rude) {
            L.d("Deleting $playlist")
            viewModelScope.launch(Dispatchers.IO) {
                musicRepository.deletePlaylist(playlist)
                playlistMessage.put(PlaylistMessage.DeleteSuccess)
            }
        } else {
            L.d("Launching deletion dialog for $playlist")
            playlistDecision.put(PlaylistDecision.Delete(playlist))
        }
    }

    /**
     * Add a [Song] to a [Playlist].
     *
     * @param song The [Song] to add to the [Playlist].
     * @param playlist The [Playlist] to add to. If null, the user will be prompted for one.
     */
    fun addToPlaylist(song: Song, playlist: Playlist? = null) {
        L.d("Adding $song to playlist")
        addToPlaylist(listOf(song), playlist)
    }

    /**
     * Add an [Album] to a [Playlist].
     *
     * @param album The [Album] to add to the [Playlist].
     * @param playlist The [Playlist] to add to. If null, the user will be prompted for one.
     */
    fun addToPlaylist(album: Album, playlist: Playlist? = null) {
        L.d("Adding $album to playlist")
        addToPlaylist(listSettings.albumSongSort.songs(album.songs), playlist)
    }

    /**
     * Add an [Artist] to a [Playlist].
     *
     * @param artist The [Artist] to add to the [Playlist].
     * @param playlist The [Playlist] to add to. If null, the user will be prompted for one.
     */
    fun addToPlaylist(artist: Artist, playlist: Playlist? = null) {
        L.d("Adding $artist to playlist")
        addToPlaylist(listSettings.artistSongSort.songs(artist.songs), playlist)
    }

    /**
     * Add a [Genre] to a [Playlist].
     *
     * @param genre The [Genre] to add to the [Playlist].
     * @param playlist The [Playlist] to add to. If null, the user will be prompted for one.
     */
    fun addToPlaylist(genre: Genre, playlist: Playlist? = null) {
        L.d("Adding $genre to playlist")
        addToPlaylist(listSettings.genreSongSort.songs(genre.songs), playlist)
    }

    /**
     * Add [Song]s to a [Playlist].
     *
     * @param songs The [Song]s to add to the [Playlist].
     * @param playlist The [Playlist] to add to. If null, the user will be prompted for one.
     */
    fun addToPlaylist(songs: List<Song>, playlist: Playlist? = null) {
        if (playlist != null) {
            L.d("Adding ${songs.size} songs to $playlist")
            viewModelScope.launch(Dispatchers.IO) {
                musicRepository.addToPlaylist(songs, playlist)
                playlistMessage.put(PlaylistMessage.AddSuccess)
            }
        } else {
            L.d("Launching addition dialog for songs=${songs.size}")
            org.nov0caina.sounder.music.decision.PlaylistPickerViewModel.pendingOnlineSongs = songs
            playlistDecision.put(PlaylistDecision.Add(songs))
        }
    }

    /**
     * Discover authentic local music folders (omitting voice notes, ringtones, alarms,
     * notifications, and clips shorter than 30 seconds) and trigger indexing immediately.
     */
    fun scanAndIndexDeviceMusic() {
        viewModelScope.launch(Dispatchers.IO) {
            val currentQuery = musicSettings.mediaStoreQuery
            val discovered =
                MusicFolderScanner.from(context)
                    .scan(
                        excludeNonMusic = currentQuery.excludeNonMusic,
                        excludeVoiceNotes = currentQuery.excludeVoiceNotes,
                        excludeShortAudio = currentQuery.excludeShortAudio,
                    )
            if (discovered.isEmpty()) {
                L.d("No authentic music folders found during device scan")
                deviceScanMessage.put(R.string.lng_no_music_folders_found)
                return@launch
            }

            val nonSounderLocations =
                discovered.filterNot { it.isSounderManaged }.map { it.location }
            musicSettings.mediaStoreQuery =
                MediaStore.Query(
                    mode = MediaStore.FilterMode.INCLUDE,
                    filtered = nonSounderLocations,
                    excludeNonMusic = currentQuery.excludeNonMusic,
                    excludeVoiceNotes = currentQuery.excludeVoiceNotes,
                    excludeShortAudio = currentQuery.excludeShortAudio,
                )
            musicSettings.locationMode = LocationMode.MEDIA_STORE
            deviceScanMessage.put(R.string.msg_scanning_device_music)
            musicSettings.forceLocationUpdate()
        }
    }

    /**
     * Non-manipulated statistics bound the last successful music load.
     *
     * @param songs The amount of [Song]s that were loaded.
     * @param albums The amount of [Album]s that were created.
     * @param artists The amount of [Artist]s that were created.
     * @param genres The amount of [Genre]s that were created.
     * @param durationMs The total duration of all songs in the library, in milliseconds.
     */
    data class Statistics(
        val songs: Int,
        val albums: Int,
        val artists: Int,
        val genres: Int,
        val durationMs: Long,
        val totalSizeBytes: Long,
    )
}

/**
 * Navigation command for when a [Playlist] must have some operation performed on it by the user.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface PlaylistDecision {
    /**
     * Navigate to a dialog that allows a user to pick a name for a new [Playlist].
     *
     * @param songs The [Song]s to contain in the new [Playlist].
     * @param template An existing playlist name that should be editable in the opened dialog. If
     *   null, a placeholder should be created and shown as a hint instead.
     * @param reason The reason why a new playlist is being created. For all intensive purposes, you
     *   do not need to specify this.
     */
    data class New(val songs: List<Song>, val template: String?, val reason: Reason) :
        PlaylistDecision {
        enum class Reason {
            NEW,
            ADD,
            IMPORT,
        }
    }

    /**
     * Navigate to a file picker to import a playlist from.
     *
     * @param target The [Playlist] to import to. If null, then the file imported will create a new
     *   playlist.
     */
    data class Import(val target: Playlist?) : PlaylistDecision

    /**
     * Navigate to a dialog that allows a user to rename an existing [Playlist].
     *
     * @param playlist The playlist to act on.
     */
    data class Rename(
        val playlist: Playlist,
        val template: String?,
        val applySongs: List<Song>,
        val reason: Reason,
    ) : PlaylistDecision {
        enum class Reason {
            ACTION,
            IMPORT,
        }
    }

    /**
     * Navigate to a dialog that allows the user to export a [Playlist].
     *
     * @param playlist The [Playlist] to export.
     */
    data class Export(val playlist: Playlist) : PlaylistDecision

    /**
     * Navigate to a dialog that confirms the deletion of an existing [Playlist].
     *
     * @param playlist The playlist to act on.
     */
    data class Delete(val playlist: Playlist) : PlaylistDecision

    /**
     * Navigate to a dialog that allows the user to add [Song]s to a [Playlist].
     *
     * @param songs The [Song]s to add to the chosen [Playlist].
     */
    data class Add(val songs: List<Song>) : PlaylistDecision
}

sealed interface PlaylistMessage {
    val stringRes: Int

    data object NewPlaylistSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_created
    }

    data object ImportSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_imported
    }

    data object ImportFailed : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.err_import_failed
    }

    data object RenameSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_renamed
    }

    data object DeleteSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_deleted
    }

    data object AddSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_added
    }

    data object ExportSuccess : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.lng_playlist_exported
    }

    data object ExportFailed : PlaylistMessage {
        override val stringRes: Int
            get() = R.string.err_export_failed
    }
}
