/*
 * Copyright (c) 2023 Auxio Project
 * MusicRepository.kt is part of Auxio.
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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.nov0caina.sounder.R
import org.nov0caina.sounder.image.PlaylistCoverManager
import org.nov0caina.sounder.image.covers.SettingCovers
import org.nov0caina.sounder.music.MusicRepository.IndexingWorker
import org.nov0caina.sounder.music.shim.WriteOnlyMutableCache
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackDao
import org.nov0caina.sounder.online.db.OnlinePlaylistTrackEntity
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.oxycblt.musikr.Config
import org.oxycblt.musikr.IndexingProgress
import org.oxycblt.musikr.Interpretation
import org.oxycblt.musikr.Library
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Musikr
import org.oxycblt.musikr.MutableLibrary
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.Storage
import org.oxycblt.musikr.cache.MutableCache
import org.oxycblt.musikr.playlist.db.StoredPlaylists
import org.oxycblt.musikr.tag.interpret.Naming
import org.oxycblt.musikr.tag.interpret.Separators
import timber.log.Timber as L

/**
 * Primary manager of music information and loading.
 *
 * Music information is loaded in-memory by this repository using an [IndexingWorker]. Changes in
 * music (loading) can be reacted to with [UpdateListener] and [IndexingListener].
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Switch listeners to set when you can confirm there are no order-dependent listener
 *   configurations
 */
interface MusicRepository {
    /** The current library */
    val library: Library?

    /** The current state of music loading. Null if no load has occurred yet. */
    val indexingState: IndexingState?

    /**
     * Add an [UpdateListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addUpdateListener(listener: UpdateListener)

    /**
     * Remove an [UpdateListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [UpdateListener] to remove.
     */
    fun removeUpdateListener(listener: UpdateListener)

    /**
     * Add an [IndexingListener] to receive updates from this instance.
     *
     * @param listener The [UpdateListener] to add.
     */
    fun addIndexingListener(listener: IndexingListener)

    /**
     * Remove an [IndexingListener] such that it does not receive any further updates from this
     * instance.
     *
     * @param listener The [IndexingListener] to remove.
     */
    fun removeIndexingListener(listener: IndexingListener)

    /**
     * Register an [IndexingWorker] to handle loading operations. Will do nothing if one is already
     * registered.
     *
     * @param worker The [IndexingWorker] to register.
     */
    fun registerWorker(worker: IndexingWorker)

    /**
     * Unregister an [IndexingWorker] and drop any work currently being done by it. Does nothing if
     * given [IndexingWorker] is not the currently registered instance.
     *
     * @param worker The [IndexingWorker] to unregister.
     */
    fun unregisterWorker(worker: IndexingWorker)

    /**
     * Generically search for the [Music] associated with the given [Music.UID]. Note that this
     * method is much slower that type-specific find implementations, so this should only be used if
     * the type of music being searched for is entirely unknown.
     *
     * @param uid The [Music.UID] to search for.
     * @return The expected [Music] information, or null if it could not be found.
     */
    fun find(uid: Music.UID): Music?

    /**
     * Create a new [Playlist] of the given [Song]s.
     *
     * @param name The name of the new [Playlist].
     * @param songs The songs to populate the new [Playlist] with.
     */
    suspend fun createPlaylist(name: String, songs: List<Song>)

    /**
     * Rename a [Playlist].
     *
     * @param playlist The [Playlist] to rename.
     * @param name The name of the new [Playlist].
     */
    suspend fun renamePlaylist(playlist: Playlist, name: String)

    /**
     * Delete a [Playlist].
     *
     * @param playlist The playlist to delete.
     */
    suspend fun deletePlaylist(playlist: Playlist)

    /**
     * Add the given [Song]s to a [Playlist].
     *
     * @param songs The [Song]s to add to the [Playlist].
     * @param playlist The [Playlist] to add to.
     */
    suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist)

    /**
     * Update the [Song]s of a [Playlist].
     *
     * @param playlist The [Playlist] to update.
     * @param songs The new [Song]s to be contained in the [Playlist].
     */
    suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>)

    /**
     * Retrieve any un-downloaded online tracks belonging to a playlist.
     *
     * @param playlistName Name of the playlist.
     * @return List of [OnlineSong] instances recorded for this playlist.
     */
    fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong>

    /**
     * Convenience overload resolving [playlist]'s name to retrieve its recorded online tracks.
     */
    fun getOnlineTracksForPlaylist(playlist: Playlist): List<OnlineSong> = emptyList()

    /**
     * Ensures [songs] are recorded as online playlist tracks for [playlistName] without creating
     * duplicates, used before deleting local downloaded files so tracks stay in the playlist.
     */
    suspend fun ensureOnlineTracksForPlaylist(playlistName: String, songs: List<OnlineSong>) {}

    /**
     * Optimistically remove deleted [Song]s from the in-memory [library] and immediately notify
     * active listeners on the main thread before background re-indexing finishes.
     *
     * @param songUids The [Music.UID]s of the deleted [Song]s.
     */
    fun pruneDeletedSongs(songUids: Set<Music.UID>)

    /**
     * Request that a music loading operation is started by the current [IndexingWorker]. Does
     * nothing if one is not available.
     *
     * @param withCache Whether to load with the music cache or not.
     */
    fun requestIndex(withCache: Boolean)

    /**
     * Request a coalesced/debounced music loading operation so rapid filesystem mutations
     * (e.g., batch deletion or album downloads) settle into a single re-index pass.
     *
     * @param withCache Whether to load with the music cache or not.
     */
    fun requestDebouncedIndex(withCache: Boolean = true) = requestIndex(withCache)

    /**
     * Load the music library. Any prior loads will be canceled.
     *
     * @param worker The [IndexingWorker] to perform the work with.
     * @param withCache Whether to load with the music cache or not.
     * @return The top-level music loading [Job] started.
     */
    suspend fun index(worker: IndexingWorker, withCache: Boolean)

    /** A listener for changes to the stored music information. */
    interface UpdateListener {
        /**
         * Called when a change to the stored music information occurs.
         *
         * @param changes The [Changes] that have occurred.
         */
        fun onMusicChanges(changes: Changes)
    }

    /**
     * Flags indicating which kinds of music information changed.
     *
     * @param deviceLibrary Whether the current songs/albums/artists/genres has changed.
     * @param userLibrary Whether the current playlists have changed.
     */
    data class Changes(val deviceLibrary: Boolean, val userLibrary: Boolean)

    /** A listener for events in the music loading process. */
    interface IndexingListener {
        /** Called when the music loading state changed. */
        fun onIndexingStateChanged()
    }

    /** A persistent worker that can load music in the background. */
    interface IndexingWorker {
        /**
         * Request that the music loading process ([index]) should be started. Any prior loads
         * should be canceled.
         *
         * @param withCache Whether to use the music cache when loading.
         */
        fun requestIndex(withCache: Boolean)

        /**
         * Request a debounced music loading operation, coalescing rapid filesystem updates.
         *
         * @param withCache Whether to use the music cache when loading.
         */
        fun requestDebouncedIndex(withCache: Boolean = true) = requestIndex(withCache)
    }
}

/**
 * Represents the current state of the music loader.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface IndexingState {
    /**
     * Music loading is on-going.
     *
     * @param progress The current progress of the music loading.
     */
    data class Indexing(val progress: IndexingProgress) : IndexingState

    /**
     * Music loading has completed.
     *
     * @param error If music loading has failed, the error that occurred will be here. Otherwise, it
     *   will be null.
     */
    data class Completed(val error: Exception?) : IndexingState
}

class MusicRepositoryImpl
internal constructor(
    private val context: Context?,
    private val cache: MutableCache,
    private val storedPlaylists: StoredPlaylists?,
    private val settingCovers: SettingCovers,
    private val musicSettings: MusicSettings,
    private val onlinePlaylistTrackDao: OnlinePlaylistTrackDao,
    autoLoadOnlineCache: Boolean,
) : MusicRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cache: MutableCache,
        storedPlaylists: StoredPlaylists,
        settingCovers: SettingCovers,
        musicSettings: MusicSettings,
        onlinePlaylistTrackDao: OnlinePlaylistTrackDao,
    ) : this(
        context = context,
        cache = cache,
        storedPlaylists = storedPlaylists,
        settingCovers = settingCovers,
        musicSettings = musicSettings,
        onlinePlaylistTrackDao = onlinePlaylistTrackDao,
        autoLoadOnlineCache = true,
    )

    @Volatile private var onlineTracksCache: Map<String, List<OnlineSong>> = emptyMap()
    private val updateListeners = CopyOnWriteArrayList<MusicRepository.UpdateListener>()
    private val indexingListeners = CopyOnWriteArrayList<MusicRepository.IndexingListener>()
    private val workerLock = Any()
    private val libraryLock = Any()
    private val indexingStateLock = Any()
    private val playlistMutex = Mutex()
    @Volatile private var indexingWorker: IndexingWorker? = null

    init {
        if (autoLoadOnlineCache) {
            CoroutineScope(Dispatchers.IO).launch {
                loadOnlineTracksIntoCache()
            }
        }
    }

    internal suspend fun loadOnlineTracksIntoCache(uriParser: (String) -> Uri = Uri::parse) {
        try {
            val onlineTracks = onlinePlaylistTrackDao.getAll()
            if (onlineTracks.isNotEmpty()) {
                val rebuilt = buildOnlineTracksMap(onlineTracks, uriParser)
                playlistMutex.withLock {
                    if (onlineTracksCache.isEmpty()) {
                        onlineTracksCache = rebuilt
                    } else {
                        val merged = HashMap(rebuilt)
                        for ((k, v) in onlineTracksCache) {
                            val existing = merged[k]
                            if (existing != null) {
                                val existingIds = existing.mapTo(HashSet(existing.size)) { it.onlineTrack.id }
                                merged[k] = existing + v.filter { it.onlineTrack.id !in existingIds }
                            } else {
                                merged[k] = v
                            }
                        }
                        onlineTracksCache = merged
                    }
                }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to load online tracks cache on startup")
        }
    }

    internal fun buildOnlineTracksMap(
        onlineTracks: List<OnlinePlaylistTrackEntity>,
        uriParser: (String) -> Uri = Uri::parse,
    ): Map<String, List<OnlineSong>> {
        if (onlineTracks.isEmpty()) return emptyMap()
        val tracksByPlaylist = onlineTracks.groupBy { it.playlistName }
        val result = HashMap<String, List<OnlineSong>>(tracksByPlaylist.size)
        for ((pName, tracks) in tracksByPlaylist) {
            val key = pName.lowercase(java.util.Locale.ROOT)
            val onlineSongs = tracks.map { track ->
                val onlineTrack = OnlineTrack(
                    id = track.trackId,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationMs = track.durationMs,
                    artworkUrl = track.artworkUrl
                )
                OnlineSong(
                    onlineTrack,
                    uriParser("https://www.youtube.com/watch?v=${track.trackId}")
                )
            }
            val existing = result[key]
            result[key] =
                if (existing == null) {
                    onlineSongs
                } else {
                    val seenIds = existing.mapTo(HashSet(existing.size)) { it.onlineTrack.id }
                    existing + onlineSongs.filter { it.onlineTrack.id !in seenIds }
                }
        }
        return result
    }

    @Volatile override var library: MutableLibrary? = null
    @Volatile private var previousCompletedState: IndexingState.Completed? = null
    @Volatile private var currentIndexingState: IndexingState? = null
    @Volatile private var lastProgressEmitNs: Long = 0L
    override val indexingState: IndexingState?
        get() = currentIndexingState ?: previousCompletedState

    override fun addUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Adding $listener to update listeners")
        updateListeners.add(listener)
        listener.onMusicChanges(MusicRepository.Changes(deviceLibrary = true, userLibrary = true))
    }

    override fun removeUpdateListener(listener: MusicRepository.UpdateListener) {
        L.d("Removing $listener to update listeners")
        if (!updateListeners.remove(listener)) {
            L.w("Update listener $listener was not added prior, cannot remove")
        }
    }

    override fun addIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Adding $listener to indexing listeners")
        indexingListeners.add(listener)
        listener.onIndexingStateChanged()
    }

    override fun removeIndexingListener(listener: MusicRepository.IndexingListener) {
        L.d("Removing $listener from indexing listeners")
        if (!indexingListeners.remove(listener)) {
            L.w("Indexing listener $listener was not added prior, cannot remove")
        }
    }

    override fun registerWorker(worker: IndexingWorker) {
        synchronized(workerLock) {
            if (indexingWorker != null) {
                L.w("Worker is already registered")
                return
            }
            L.d("Registering worker $worker")
            indexingWorker = worker
        }
    }

    override fun unregisterWorker(worker: IndexingWorker) {
        synchronized(workerLock) {
            if (indexingWorker !== worker) {
                L.w("Given worker did not match current worker")
                return
            }
            L.d("Unregistering worker $worker")
            indexingWorker = null
        }
        synchronized(indexingStateLock) { currentIndexingState = null }
    }

    override fun find(uid: Music.UID): Music? {
        val current = library ?: return null
        return current.run {
            findSong(uid)
                ?: findAlbum(uid)
                ?: findArtist(uid)
                ?: findGenre(uid)
                ?: findPlaylist(uid)
        }
    }

    private fun Playlist.resolveNameSafe(): String = context?.let { name.resolve(it) } ?: name.raw

    override fun getOnlineTracksForPlaylist(playlist: Playlist): List<OnlineSong> =
        getOnlineTracksForPlaylist(playlist.resolveNameSafe())

    override fun getOnlineTracksForPlaylist(playlistName: String): List<OnlineSong> {
        val keys = mutableSetOf(playlistName.lowercase(java.util.Locale.ROOT))
        val ctx = context
        val isFav =
            MusicViewModel.FAVORITES_ALIASES.contains(playlistName.trim().lowercase(java.util.Locale.ROOT)) ||
                (ctx != null &&
                    runCatching { MusicViewModel.isFavoritesPlaylistName(ctx, playlistName) }.getOrDefault(false))
        if (isFav) {
            keys.addAll(MusicViewModel.FAVORITES_ALIASES)
            if (ctx != null) {
                runCatching { ctx.getString(R.string.lbl_favorites_playlist) }
                    .getOrNull()
                    ?.let { keys.add(it.lowercase(java.util.Locale.ROOT)) }
                runCatching { ctx.getString(R.string.lbl_favorite) }
                    .getOrNull()
                    ?.let { keys.add(it.lowercase(java.util.Locale.ROOT)) }
            }
        }
        val snapshot = onlineTracksCache
        val result = mutableListOf<OnlineSong>()
        val seenIds = mutableSetOf<String>()
        for (k in keys) {
            snapshot[k]?.let { list ->
                for (song in list) {
                    if (seenIds.add(song.onlineTrack.id)) {
                        result.add(song)
                    }
                }
            }
        }
        return result
    }

    private suspend fun saveOnlineTracksLocked(playlistName: String, songs: List<Song>) {
        val key = playlistName.lowercase(java.util.Locale.ROOT)
        val currentMap = onlineTracksCache
        val existingList = currentMap[key].orEmpty()
        val updatedList = existingList.toMutableList()
        val existingIds = existingList.mapTo(HashSet(existingList.size)) { it.onlineTrack.id }
        var changed = false
        try {
            for (song in songs) {
                if (song is OnlineSong) {
                    if (existingIds.add(song.onlineTrack.id)) {
                        updatedList.add(song)
                        changed = true
                    }
                    val track = song.onlineTrack
                    onlinePlaylistTrackDao.insertOrUpdate(
                        OnlinePlaylistTrackEntity(
                            playlistName = playlistName,
                            songUid = song.uid.toString(),
                            trackId = track.id,
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            durationMs = track.durationMs,
                            artworkUrl = track.artworkUrl
                        )
                    )
                }
            }
            if (changed) {
                onlineTracksCache = HashMap(currentMap).apply { put(key, updatedList) }
            }
        } catch (e: Exception) {
            L.w(e, "Failed to persist online track metadata")
        }
    }

    override suspend fun ensureOnlineTracksForPlaylist(playlistName: String, songs: List<OnlineSong>) {
        if (songs.isEmpty()) return
        val added =
            playlistMutex.withLock {
                val key = playlistName.lowercase(java.util.Locale.ROOT)
                val existingIds =
                    onlineTracksCache[key].orEmpty().mapTo(HashSet()) { it.onlineTrack.id }
                val missing = songs.filter { it.onlineTrack.id !in existingIds }
                if (missing.isEmpty()) {
                    false
                } else {
                    saveOnlineTracksLocked(playlistName, missing)
                    true
                }
            }
        if (added) {
            withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
        }
    }

    override suspend fun createPlaylist(name: String, songs: List<Song>) {
        val updated =
            playlistMutex.withLock {
                val currentLibrary = synchronized(libraryLock) { library ?: return }
                L.d("Creating playlist $name with ${songs.size} songs")
                saveOnlineTracksLocked(name, songs)
                val newLibrary = currentLibrary.createPlaylist(name, songs)
                synchronized(libraryLock) { this.library = newLibrary }
                true
            }
        if (updated) {
            withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
        }
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String) {
        playlistMutex.withLock {
            val currentLibrary = synchronized(libraryLock) { library ?: return }
            L.d("Renaming $playlist to $name")
            val oldResolvedName = playlist.resolveNameSafe()
            val oldKey = oldResolvedName.lowercase(java.util.Locale.ROOT)
            val newKey = name.lowercase(java.util.Locale.ROOT)
            if (oldKey != newKey) {
                val currentMap = onlineTracksCache
                currentMap[oldKey]?.let { moved ->
                    onlineTracksCache =
                        HashMap(currentMap).apply {
                            remove(oldKey)
                            put(newKey, moved)
                        }
                }
                context?.let { PlaylistCoverManager.renameCover(it, oldResolvedName, name) }
            }
            if (oldResolvedName != name) {
                val newLibrary = currentLibrary.renamePlaylist(playlist, name)
                synchronized(libraryLock) { this.library = newLibrary }
            }
        }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun deletePlaylist(playlist: Playlist) {
        playlistMutex.withLock {
            val currentLibrary = synchronized(libraryLock) { library ?: return }
            L.d("Deleting $playlist")
            val resolvedName = playlist.resolveNameSafe()
            val key = resolvedName.lowercase(java.util.Locale.ROOT)
            val currentMap = onlineTracksCache
            if (key in currentMap) {
                onlineTracksCache = HashMap(currentMap).apply { remove(key) }
            }
            context?.let { PlaylistCoverManager.deleteCover(it, resolvedName) }
            try {
                onlinePlaylistTrackDao.deleteForPlaylist(resolvedName)
            } catch (e: Exception) {
                L.w(e, "Failed to clean up online playlist tracks for deleted playlist")
            }
            val newLibrary = currentLibrary.deletePlaylist(playlist)
            synchronized(libraryLock) { this.library = newLibrary }
        }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun addToPlaylist(songs: List<Song>, playlist: Playlist) {
        playlistMutex.withLock {
            val currentLibrary = synchronized(libraryLock) { library ?: return }
            L.d("Adding ${songs.size} songs to $playlist")
            saveOnlineTracksLocked(playlist.resolveNameSafe(), songs)
            val newLibrary = currentLibrary.addToPlaylist(playlist, songs)
            synchronized(libraryLock) { this.library = newLibrary }
        }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>) {
        playlistMutex.withLock {
            val currentLibrary = synchronized(libraryLock) { library ?: return }
            L.d("Rewriting $playlist with ${songs.size} songs")
            val playlistName = playlist.resolveNameSafe()
            val key = playlistName.lowercase(java.util.Locale.ROOT)
            val currentMap = onlineTracksCache
            if (key in currentMap) {
                onlineTracksCache = HashMap(currentMap).apply { remove(key) }
            }
            try {
                onlinePlaylistTrackDao.deleteForPlaylist(playlistName)
                saveOnlineTracksLocked(playlistName, songs)
            } catch (e: Exception) {
                L.w(e, "Failed to update online playlist tracks on rewrite")
            }
            val newLibrary = currentLibrary.rewritePlaylist(playlist, songs)
            synchronized(libraryLock) { this.library = newLibrary }
        }
        withContext(Dispatchers.Main) { dispatchLibraryChange(device = false, user = true) }
    }

    override fun pruneDeletedSongs(songUids: Set<Music.UID>) {
        if (songUids.isEmpty()) return
        val deviceChanged: Boolean
        val userChanged: Boolean
        synchronized(libraryLock) {
            val current = library ?: return
            deviceChanged = current.songs.any { it.uid in songUids }
            userChanged =
                current.playlists.any { playlist -> playlist.songs.any { it.uid in songUids } }
            if (!deviceChanged && !userChanged) return
            L.d("Optimistically pruning ${songUids.size} deleted song(s) from library")
            library = PrunedMutableLibrary.prune(current, songUids)
        }
        dispatchLibraryChange(device = deviceChanged, user = userChanged)
    }

    override fun requestIndex(withCache: Boolean) {
        L.d("Requesting index operation [cache=$withCache]")
        synchronized(workerLock) { indexingWorker }?.requestIndex(withCache)
    }

    override fun requestDebouncedIndex(withCache: Boolean) {
        L.d("Requesting debounced index operation [cache=$withCache]")
        synchronized(workerLock) { indexingWorker }?.requestDebouncedIndex(withCache)
    }

    override suspend fun index(worker: IndexingWorker, withCache: Boolean) {
        L.d("Begin index [cache=$withCache]")
        try {
            indexImpl(withCache)
        } catch (e: CancellationException) {
            // Got cancelled, propagate upwards to top-level co-routine.
            L.d("Loading routine was cancelled")
            throw e
        } catch (e: Exception) {
            // Music loading process failed due to something we have not handled.
            L.e("Music indexing failed")
            L.e(e.stackTraceToString())
            emitIndexingCompletion(e)
        }
    }

    private suspend fun indexImpl(withCache: Boolean) {
        L.d("Index requested, initializing")
        // Obtain configuration information
        val separators = Separators.from(musicSettings.separators)
        L.d("Separators: $separators")
        val nameFactory =
            if (musicSettings.intelligentSorting) {
                Naming.intelligent()
            } else {
                Naming.simple()
            }
        L.d("Names: $nameFactory")
        val currentRevision = musicSettings.revision
        val newRevision = currentRevision?.takeIf { withCache } ?: UUID.randomUUID()
        L.d("Revisions: cur=$currentRevision, new=$newRevision")
        val cache = if (withCache) cache else WriteOnlyMutableCache(cache)
        L.d("Cache: $cache")
        val appContext = requireNotNull(context) { "MusicRepositoryImpl requires Context for indexing" }
        val playlistsStore = requireNotNull(storedPlaylists) { "MusicRepositoryImpl requires StoredPlaylists for indexing" }
        val covers = settingCovers.mutate(appContext, newRevision)
        L.d("Covers: $covers")
        val fs = SounderCompositeFS.from(appContext, musicSettings)
        L.d("FS: $fs")
        val storage = Storage(cache, covers, playlistsStore)
        val interpretation = Interpretation(nameFactory, separators)
        val config = Config(fs, storage, interpretation)
        L.d("Running index...")
        lastProgressEmitNs = 0L
        val start = System.currentTimeMillis()
        val result = Musikr.new(appContext, config).run(::emitIndexingProgress)
        L.d("Index finished in ${System.currentTimeMillis() - start}ms")
        // Music loading completed, update the revision right now so we re-use this work
        // later.
        L.d("Revisioning from $currentRevision -> $newRevision")
        musicSettings.revision = newRevision
        // Deliver the library to the rest of the app
        // This will more or less block until all required item translation and
        // cleanup finishes.
        L.d("Emitting new library")
        var initialLibrary = result.library
        try {
            val onlineTracks = onlinePlaylistTrackDao.getAll()
            val nextOnlineCache = buildOnlineTracksMap(onlineTracks)
            if (onlineTracks.isNotEmpty()) {
                val tracksByPlaylist = onlineTracks.groupBy { it.playlistName }
                for ((pName, _) in tracksByPlaylist) {
                    val key = pName.lowercase(java.util.Locale.ROOT)
                    val onlineSongs = nextOnlineCache[key].orEmpty()
                    val isFav = MusicViewModel.isFavoritesPlaylistName(appContext, pName)
                    val matchingLibPlaylist = initialLibrary.playlists.find {
                        (isFav && MusicViewModel.isFavoritesPlaylistName(appContext, it.name.resolve(appContext))) ||
                        it.name.resolve(appContext).equals(pName, ignoreCase = true)
                    }
                    if (matchingLibPlaylist != null) {
                        val missingOnlineSongs = onlineSongs.filter { os ->
                            matchingLibPlaylist.songs.none { it.uid.toString() == os.uid.toString() }
                        }
                        if (missingOnlineSongs.isNotEmpty()) {
                            initialLibrary = initialLibrary.addToPlaylist(matchingLibPlaylist, missingOnlineSongs)
                        }
                    } else {
                        if (onlineSongs.isNotEmpty()) {
                            initialLibrary = initialLibrary.createPlaylist(pName, onlineSongs)
                        }
                    }
                }
            }
            playlistMutex.withLock { onlineTracksCache = nextOnlineCache }
        } catch (e: Exception) {
            L.w(e, "Failed to restore online playlist tracks")
        }
        emitLibrary(initialLibrary)
        // Clean up old data that is now impossible for the app to be using.
        L.d("Cleanup")
        result.cleanup()
        // Finish up loading.
        L.d("Indexing complete")
        emitIndexingCompletion(null)
    }

    private suspend fun emitIndexingProgress(progress: IndexingProgress) {
        yield()
        if (progress is IndexingProgress.Songs) {
            val isBoundary =
                (progress.loaded == 0 && progress.explored == 0) ||
                    (progress.explored > 0 && progress.loaded == progress.explored)
            val nowNs = System.nanoTime()
            if (!isBoundary && nowNs - lastProgressEmitNs < PROGRESS_EMIT_INTERVAL_NS) {
                return
            }
            lastProgressEmitNs = nowNs
        }
        synchronized(indexingStateLock) {
            currentIndexingState = IndexingState.Indexing(progress)
        }
        for (listener in indexingListeners) {
            listener.onIndexingStateChanged()
        }
    }

    private suspend fun emitLibrary(newLibrary: MutableLibrary) {
        val deviceLibraryChanged: Boolean
        val userLibraryChanged: Boolean
        synchronized(libraryLock) {
            val wasPruned = this.library is PrunedMutableLibrary
            deviceLibraryChanged =
                this.library?.songs != newLibrary.songs ||
                    this.library?.albums != newLibrary.albums ||
                    this.library?.artists != newLibrary.artists ||
                    this.library?.genres != newLibrary.genres
            userLibraryChanged = this.library?.playlists != newLibrary.playlists
            if (!deviceLibraryChanged && !userLibraryChanged) {
                if (wasPruned) {
                    this.library = newLibrary
                }
                L.d("Library has not changed, skipping update")
                return
            }

            this.library = newLibrary
        }

        // Consumers expect their updates to be on the main thread (notably PlaybackService),
        // so switch to it outside any repository locks.
        withContext(Dispatchers.Main) {
            dispatchLibraryChange(deviceLibraryChanged, userLibraryChanged)
        }
    }

    private suspend fun emitIndexingCompletion(error: Exception?) {
        yield()
        lastProgressEmitNs = 0L
        synchronized(indexingStateLock) {
            previousCompletedState = IndexingState.Completed(error)
            currentIndexingState = null
            L.d("Dispatching completion state [error=$error]")
        }
        for (listener in indexingListeners) {
            listener.onIndexingStateChanged()
        }
    }

    private fun dispatchLibraryChange(device: Boolean, user: Boolean) {
        val changes = MusicRepository.Changes(device, user)
        L.d("Dispatching library change [changes=$changes]")
        for (listener in updateListeners) {
            listener.onMusicChanges(changes)
        }
    }

    private companion object {
        const val PROGRESS_EMIT_INTERVAL_NS = 150_000_000L
    }
}
