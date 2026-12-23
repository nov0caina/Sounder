/*
 * Copyright (c) 2021 Auxio Project
 * PlaybackViewModel.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.nov0caina.sounder.SounderPlaybackService
import org.nov0caina.sounder.list.ListSettings
import org.nov0caina.sounder.list.adapter.UpdateInstructions
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.music.resolve
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.online.ui.OnlinePlaybackJobCoordinator
import org.nov0caina.sounder.playback.state.DeferredPlayback
import org.nov0caina.sounder.playback.state.PlaybackCommand
import org.nov0caina.sounder.playback.state.PlaybackError
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.nov0caina.sounder.playback.state.Progression
import org.nov0caina.sounder.playback.state.QueueChange
import org.nov0caina.sounder.playback.state.RepeatMode
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.util.Event
import org.nov0caina.sounder.util.MutableEvent
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.util.SongMatcher
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Genre
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * An [ViewModel] that provides a safe UI frontend for the current playback state.
 *
 * @author Alexander Capehart (OxygenCobalt)
 *
 * TODO: Debug subtle backwards movement of position on pause
 */
@HiltViewModel
class PlaybackViewModel
@Inject
constructor(
    private val playbackManager: PlaybackStateManager,
    private val playbackSettings: PlaybackSettings,
    private val commandFactory: PlaybackCommand.Factory,
    private val listSettings: ListSettings,
    @ApplicationContext private val context: Context,
    private val downloadManager: DownloadManager,
    private val onlineMusicRepository: OnlineMusicRepository,
    private val musicRepository: MusicRepository,
    private val streamingCacheManager: StreamingCacheManager,
    private val playbackHistoryTracker: PlaybackHistoryTracker,
) : ViewModel(), PlaybackStateManager.Listener, PlaybackSettings.Listener {
    private data class ProgressionTickState(
        val seq: Long,
        val progression: Progression,
    )

    private var progressionSeq = 0L
    private val playbackJobCoordinator = OnlinePlaybackJobCoordinator()
    private val currentProgression =
        MutableStateFlow(ProgressionTickState(0L, Progression.nil()))

    /** The currently playing song. */
    val song: StateFlow<Song?>
        field = MutableStateFlow<Song?>(null)

    private val _parent = MutableStateFlow<MusicParent?>(null)
    /** The [MusicParent] currently being played. Null if playback is occurring from all songs. */
    val parent: StateFlow<MusicParent?> = _parent

    /** Whether playback is ongoing or paused. */
    val isPlaying: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** Whether ExoPlayer is actively buffering before audio advances. */
    val isBuffering: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** The current position, in deci-seconds (1/10th of a second). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val positionDs: StateFlow<Long> =
        currentProgression
            .flatMapLatest { state -> progressionPositionFlow(state.progression) }
            .flowOn(Dispatchers.Default)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 500L),
                initialValue = 0L,
            )

    /** The current [RepeatMode]. */
    val repeatMode: StateFlow<RepeatMode>
        field = MutableStateFlow(RepeatMode.NONE)

    /** Whether the queue is shuffled or not. */
    val isShuffled: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /** The current secondary action to show alongside the play button in the playback bar. */
    val currentBarAction: StateFlow<ActionMode>
        field = MutableStateFlow(playbackSettings.barAction)

    /**
     * A [OpenPanel] command that is awaiting a view capable of responding to it. Null if none
     * currently.
     */
    val openPanel: Event<OpenPanel>
        field = MutableEvent<OpenPanel>()

    private val _pagerQueue = MutableStateFlow(PagerQueue(listOf(), 0))
    /** The current queue in a special bundled format suitable for the cover ViewPager2. */
    val pagerQueue: StateFlow<PagerQueue> = _pagerQueue

    /** Specialized ViewPager2-friendly queue commands */
    val pagerCommand: Event<PagerCommand>
        field = MutableEvent<PagerCommand>()

    /**
     * A [PlaybackDecision] command that is awaiting a view capable of responding to it. Null if
     * none currently.
     */
    val playbackDecision: Event<PlaybackDecision>
        field = MutableEvent<PlaybackDecision>()

    /** Event emitted when playback of an un-downloaded online track cannot start because offline. */
    val offlinePlaybackWarning: Event<Unit>
        field = MutableEvent<Unit>()

    /** Event emitted when playback halts after unrecoverable queue or file errors. */
    val playbackError: Event<PlaybackError>
        field = MutableEvent<PlaybackError>()

    /**
     * The current audio session ID of the internal player. Null if no audio player is available.
     */
    val currentAudioSessionId: Int?
        get() = playbackManager.currentAudioSessionId

    /** Whether [SounderPlaybackService] currently has an active state holder attached. */
    val isPlaybackServiceAttached: Boolean
        get() = playbackManager.hasStateHolder

    private fun ensurePlaybackServiceRunning() {
        if (!playbackManager.hasStateHolder) {
            L.d("Playback service detached, starting SounderPlaybackService")
            SounderPlaybackService.startFromActivity(context)
        }
    }

    init {
        playbackManager.addListener(this)
        playbackSettings.registerListener(this)
    }

    override fun onCleared() {
        playbackManager.removeListener(this)
        playbackSettings.unregisterListener(this)
    }

    private fun emitPagerCommand(update: UpdateInstructions?, scroll: Int?) {
        val existing = pagerCommand.flow.value
        val mergedUpdate =
            when {
                existing?.update == null -> update
                update == null -> existing.update
                else -> UpdateInstructions.Replace(0)
            }
        val mergedScroll = scroll ?: existing?.scroll
        pagerCommand.put(PagerCommand(update = mergedUpdate, scroll = mergedScroll))
    }

    override fun onIndexMoved(index: Int) {
        L.d("Index moved, updating current song")
        emitProgressionState(playbackManager.progression)
        song.value = playbackManager.currentSong
        playbackHistoryTracker.onSongOrStateChanged(song.value, isPlaying.value)

        emitPagerCommand(update = null, scroll = index)
        _pagerQueue.value = _pagerQueue.value.copy(index = index)
    }

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        // Other types of queue changes preserve the current song.
        if (change.type == QueueChange.Type.SONG) {
            L.d("Queue changed, updating current song")
            song.value = playbackManager.currentSong
            playbackHistoryTracker.onSongOrStateChanged(song.value, isPlaying.value)
        }

        emitPagerCommand(
            update = change.instructions,
            scroll = index.takeIf { change.type != QueueChange.Type.MAPPING },
        )
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        L.d("Queue completely changed, updating current song")
        this.isShuffled.value = isShuffled

        emitPagerCommand(update = UpdateInstructions.Replace(0), scroll = index)
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        L.d("New playback started, updating playback information")
        song.value = playbackManager.currentSong
        _parent.value = parent
        this.isShuffled.value = isShuffled
        playbackHistoryTracker.onSongOrStateChanged(song.value, isPlaying.value)

        emitPagerCommand(update = UpdateInstructions.Replace(0), scroll = index)
        _pagerQueue.value = PagerQueue(queue = queue, index = index)
    }

    override fun onProgressionChanged(progression: Progression) {
        L.d("Player state changed, updating progression state")
        isPlaying.value = progression.isPlaying
        isBuffering.value = progression.isBuffering
        playbackHistoryTracker.onSongOrStateChanged(song.value, progression.isPlaying)
        emitProgressionState(progression)
    }

    private fun emitProgressionState(progression: Progression) {
        currentProgression.value = ProgressionTickState(++progressionSeq, progression)
    }

    override fun onRepeatModeChanged(repeatMode: RepeatMode) {
        this.repeatMode.value = repeatMode
    }

    override fun onPlaybackError(error: PlaybackError) {
        (playbackError as MutableEvent<PlaybackError>).put(error)
    }

    override fun onBarActionChanged() {
        currentBarAction.value = playbackSettings.barAction
    }

    // --- PLAYING FUNCTIONS ---

    private fun filterPlayablePlaylistSongs(songs: List<Song>): List<Song> {
        if (NetworkUtil.isConnected(context)) {
            return songs
        }
        return songs.filter { song ->
            if (song is OnlineSong) {
                downloadManager.isDownloaded(song.onlineTrack.id) ||
                    streamingCacheManager.isTrackFullyCached(song.onlineTrack.id)
            } else {
                true
            }
        }
    }

    fun play(song: Song, with: PlaySong) {
        L.d("Playing $song with $with")
        if (song is OnlineSong && song.uri.toString().contains("watch?v=")) {
            playbackJobCoordinator.cancelBackgroundWork()
            val localPath = downloadManager.getDownloadedFilePath(song.onlineTrack.id)
            if (localPath != null) {
                val localSong = OnlineSong(
                    song.onlineTrack,
                    Uri.fromFile(File(localPath)),
                    track = song.track,
                    disc = song.disc,
                    parentAlbumProvider = { song.album },
                )
                playWithImpl(localSong, with, ShuffleMode.IMPLICIT)
                return
            }
            if (streamingCacheManager.isTrackFullyCached(song.onlineTrack.id)) {
                val cachedSong = OnlineSong(
                    song.onlineTrack,
                    Uri.parse("sounder://stream/${song.onlineTrack.id}"),
                    track = song.track,
                    disc = song.disc,
                    parentAlbumProvider = { song.album },
                )
                playWithImpl(cachedSong, with, ShuffleMode.IMPLICIT)
                return
            }
            if (!NetworkUtil.isConnected(context)) {
                L.w("Cannot play un-downloaded online song offline: %s", song.onlineTrack.title)
                (offlinePlaybackWarning as MutableEvent<Unit>).put(Unit)
                return
            }
            onlineMusicRepository.cacheTrack(song.onlineTrack)
            playWithImpl(song, with, ShuffleMode.IMPLICIT)
            return
        }
        playWithImpl(song, with, ShuffleMode.IMPLICIT)
    }

    fun playExplicit(song: Song, with: PlaySong) {
        playWithImpl(song, with, ShuffleMode.OFF)
    }

    fun shuffleExplicit(song: Song, with: PlaySong) {
        playWithImpl(song, with, ShuffleMode.ON)
    }

    /** Shuffle all songs in the music library. */
    fun shuffleAll() {
        L.d("Shuffling all songs")
        playFromAllImpl(null, ShuffleMode.ON)
    }

    /**
     * Play a [Song] from one of it's [Artist]s.
     *
     * @param song The [Song] to play.
     * @param artist The [Artist] to play from. Must be linked to the [Song]. If null, the user will
     *   be prompted on what artist to play. Defaults to null.
     */
    fun playFromArtist(song: Song, artist: Artist? = null) {
        playFromArtistImpl(song, artist, ShuffleMode.IMPLICIT)
    }

    /**
     * Play a [Song] from one of it's [Genre]s.
     *
     * @param song The [Song] to play.
     * @param genre The [Genre] to play from. Must be linked to the [Song]. If null, the user will
     *   be prompted on what artist to play. Defaults to null.
     */
    fun playFromGenre(song: Song, genre: Genre? = null) {
        playFromGenreImpl(song, genre, ShuffleMode.IMPLICIT)
    }

    private fun playWithImpl(song: Song, with: PlaySong, shuffle: ShuffleMode) {
        when (with) {
            is PlaySong.FromAll -> playFromAllImpl(song, shuffle)
            is PlaySong.FromAlbum -> playFromAlbumImpl(song, shuffle)
            is PlaySong.FromArtist -> playFromArtistImpl(song, with.which, shuffle)
            is PlaySong.FromGenre -> playFromGenreImpl(song, with.which, shuffle)
            is PlaySong.FromPlaylist -> playFromPlaylistImpl(song, with.which, shuffle)
            is PlaySong.ByItself -> playItselfImpl(song, shuffle)
        }
    }

    private fun playItselfImpl(song: Song, shuffle: ShuffleMode) {
        ensurePlaybackServiceRunning()
        playbackManager.play(
            requireNotNull(commandFactory.song(song, shuffle)) {
                "Invalid playback parameters [$song $shuffle]"
            }
        )
    }

    private fun playFromAllImpl(song: Song?, shuffle: ShuffleMode) {
        val params =
            if (song != null) {
                commandFactory.songFromAll(song, shuffle)
            } else {
                commandFactory.all(shuffle)
            }

        playImpl(params)
    }

    private fun playFromAlbumImpl(song: Song, shuffle: ShuffleMode) {
        L.d("Playing $song from album")
        playImpl(commandFactory.songFromAlbum(song, shuffle))
    }

    private fun playFromArtistImpl(song: Song, artist: Artist?, shuffle: ShuffleMode) {
        val params = commandFactory.songFromArtist(song, artist, shuffle)
        if (params != null) {
            ensurePlaybackServiceRunning()
            playbackManager.play(params)
            return
        }
        L.d(
            "Cannot use given artist parameter for $song [$artist from ${song.artists}], showing choice dialog"
        )
        startPlaybackDecision(PlaybackDecision.PlayFromArtist(song))
    }

    private fun playFromGenreImpl(song: Song, genre: Genre?, shuffle: ShuffleMode) {
        val params = commandFactory.songFromGenre(song, genre, shuffle)
        if (params != null) {
            ensurePlaybackServiceRunning()
            playbackManager.play(params)
            return
        }
        L.d(
            "Cannot use given genre parameter for $song [$genre from ${song.genres}], showing choice dialog"
        )
        startPlaybackDecision(PlaybackDecision.PlayFromArtist(song))
    }

    private fun playFromPlaylistImpl(song: Song, playlist: Playlist, shuffle: ShuffleMode) {
        L.d("Playing $song from $playlist")
        val playlistName = playlist.name.resolve(context)
        val onlineTracks = musicRepository.getOnlineTracksForPlaylist(playlistName)
        val allSongs = SongMatcher.deduplicateSongs(playlist.songs + onlineTracks, context)
        val playable = filterPlayablePlaylistSongs(allSongs)

        val matchingSong = playable.find { it.uid.toString() == song.uid.toString() }
        if (matchingSong == null) {
            L.w("Selected song is not playable offline")
            return
        }

        if (song is OnlineSong && song.uri.toString().contains("watch?v=")) {
            playbackJobCoordinator.cancelBackgroundWork()
            val localPath = downloadManager.getDownloadedFilePath(song.onlineTrack.id)
            if (localPath != null) {
                val localSong = OnlineSong(song.onlineTrack, Uri.fromFile(File(localPath)))
                val queue = playable.map { if (it.uid.toString() == song.uid.toString()) localSong else it }
                playImpl(commandFactory.songFromPlaylist(localSong, playlist, queue, shuffle))
                return
            }
            if (streamingCacheManager.isTrackFullyCached(song.onlineTrack.id)) {
                val cachedSong = OnlineSong(song.onlineTrack, Uri.parse("sounder://stream/${song.onlineTrack.id}"))
                val queue = playable.map { if (it.uid.toString() == song.uid.toString()) cachedSong else it }
                playImpl(commandFactory.songFromPlaylist(cachedSong, playlist, queue, shuffle))
                return
            }
            if (!NetworkUtil.isConnected(context)) {
                L.w("Cannot play un-downloaded online song offline: %s", song.onlineTrack.title)
                (offlinePlaybackWarning as MutableEvent<Unit>).put(Unit)
                return
            }
            onlineMusicRepository.cacheTrack(song.onlineTrack)
            val queue = playable.map { if (it.uid.toString() == song.uid.toString()) song else it }
            playImpl(commandFactory.songFromPlaylist(song, playlist, queue, shuffle))
            val onlineQueueTracks = playable.mapNotNull { (it as? OnlineSong)?.onlineTrack }
            playbackJobCoordinator.scheduleTrackPrefetch(
                scope = viewModelScope,
                tracks = onlineQueueTracks,
                currentTrackId = song.onlineTrack.id,
                downloadManager = downloadManager,
                streamingCacheManager = streamingCacheManager,
                repository = onlineMusicRepository,
            )
            return
        }

        val targetSong = if (song is OnlineSong && !song.uri.toString().contains("watch?v=")) song else matchingSong
        val queue = playable.map { if (it.uid.toString() == targetSong.uid.toString()) targetSong else it }
        playImpl(commandFactory.songFromPlaylist(targetSong, playlist, queue, shuffle))
    }

    private fun startPlaybackDecision(decision: PlaybackDecision) {
        val existing = playbackDecision.flow.value
        if (existing != null) {
            L.d("Already handling decision $existing, ignoring $decision")
            return
        }
        playbackDecision.put(decision)
    }

    /**
     * Play an [Album].
     *
     * @param album The [Album] to play.
     */
    fun play(album: Album) {
        L.d("Playing $album")
        playImpl(commandFactory.album(album, ShuffleMode.OFF))
    }

    /**
     * Shuffle an [Album].
     *
     * @param album The [Album] to shuffle.
     */
    fun shuffle(album: Album) {
        L.d("Shuffling $album")
        playImpl(commandFactory.album(album, ShuffleMode.ON))
    }

    /**
     * Play an [Artist].
     *
     * @param artist The [Artist] to play.
     */
    fun play(artist: Artist) {
        L.d("Playing $artist")
        playImpl(commandFactory.artist(artist, ShuffleMode.OFF))
    }

    /**
     * Shuffle an [Artist].
     *
     * @param artist The [Artist] to shuffle.
     */
    fun shuffle(artist: Artist) {
        L.d("Shuffling $artist")
        playImpl(commandFactory.artist(artist, ShuffleMode.ON))
    }

    /**
     * Play a [Genre].
     *
     * @param genre The [Genre] to play.
     */
    fun play(genre: Genre) {
        L.d("Playing $genre")
        playImpl(commandFactory.genre(genre, ShuffleMode.OFF))
    }

    /**
     * Shuffle a [Genre].
     *
     * @param genre The [Genre] to shuffle.
     */
    fun shuffle(genre: Genre) {
        L.d("Shuffling $genre")
        playImpl(commandFactory.genre(genre, ShuffleMode.ON))
    }

    /**
     * Play a [Playlist].
     *
     * @param playlist The [Playlist] to play.
     */
    fun play(playlist: Playlist) {
        L.d("Playing $playlist")
        val playlistName = playlist.name.resolve(context)
        val onlineTracks = musicRepository.getOnlineTracksForPlaylist(playlistName)
        val allSongs = SongMatcher.deduplicateSongs(playlist.songs + onlineTracks, context)
        val playable = filterPlayablePlaylistSongs(allSongs)
        if (playable.isEmpty()) {
            L.w("No offline playable songs in playlist")
            return
        }
        val firstSong = playable.first()
        playFromPlaylistImpl(firstSong, playlist, ShuffleMode.OFF)
    }

    /**
     * Shuffle a [Playlist].
     *
     * @param playlist The [Playlist] to shuffle.
     */
    fun shuffle(playlist: Playlist) {
        L.d("Shuffling $playlist")
        val playlistName = playlist.name.resolve(context)
        val onlineTracks = musicRepository.getOnlineTracksForPlaylist(playlistName)
        val allSongs = SongMatcher.deduplicateSongs(playlist.songs + onlineTracks, context)
        val playable = filterPlayablePlaylistSongs(allSongs)
        if (playable.isEmpty()) {
            L.w("No offline playable songs in playlist")
            return
        }
        val firstSong = playable.random()
        playFromPlaylistImpl(firstSong, playlist, ShuffleMode.ON)
    }

    /**
     * Play a list of [Song]s starting at a specific [Song] in that queue.
     *
     * @param song The [Song] to start playing from, or null for the beginning.
     * @param queue The list of [Song]s to enqueue.
     * @param shuffle The [ShuffleMode] to apply.
     */
    fun play(song: Song?, queue: List<Song>, shuffle: ShuffleMode = ShuffleMode.IMPLICIT) {
        L.d("Playing $song with custom queue of ${queue.size} songs")
        playbackJobCoordinator.cancelBackgroundWork()
        if (song is OnlineSong && song.uri.toString().let { !it.startsWith("file:") }) {
            val isLocal = downloadManager.isDownloaded(song.onlineTrack.id)
            val isCached = streamingCacheManager.isTrackFullyCached(song.onlineTrack.id)
            if (!isLocal && !isCached && !NetworkUtil.isConnected(context)) {
                L.w("Cannot play un-downloaded online song offline: %s", song.onlineTrack.title)
                (offlinePlaybackWarning as MutableEvent<Unit>).put(Unit)
                return
            }
        }
        playImpl(commandFactory.songFromQueue(song, queue, shuffle))
    }

    /**
     * Play a list of [Song]s.
     *
     * @param songs The [Song]s to play.
     */
    fun play(songs: List<Song>) {
        L.d("Playing ${songs.size} songs")
        playImpl(commandFactory.songs(songs, ShuffleMode.OFF))
    }

    /**
     * Shuffle a list of [Song]s.
     *
     * @param songs The [Song]s to shuffle.
     */
    fun shuffle(songs: List<Song>) {
        L.d("Shuffling ${songs.size} songs")
        playImpl(commandFactory.songs(songs, ShuffleMode.ON))
    }

    private fun playImpl(command: PlaybackCommand?) {
        ensurePlaybackServiceRunning()
        playbackManager.play(requireNotNull(command) { "Invalid playback parameters" })
    }

    /**
     * Start the given [DeferredPlayback] to be completed eventually. This can be used to enqueue a
     * playback action at startup to then occur when the music library is fully loaded.
     *
     * @param action The [DeferredPlayback] to perform eventually.
     */
    fun playDeferred(action: DeferredPlayback) {
        L.d("Starting action $action")
        playbackManager.playDeferred(action)
    }

    // --- PLAYER FUNCTIONS ---

    /**
     * Seek to the given position in the currently playing [Song].
     *
     * @param positionDs The position to seek to, in deci-seconds (1/10th of a second).
     */
    fun seekTo(positionDs: Long) {
        L.d("Seeking to ${positionDs}ds")
        playbackManager.seekTo(positionDs.dsToMs())
    }

    /** Step back by 10 seconds in the current song. */
    fun stepBackwards() {
        L.d("Stepping back 10 seconds")
        val currentPositionMs = playbackManager.progression.calculateElapsedPositionMs()
        val newPositionMs = (currentPositionMs - 10000).coerceAtLeast(0)
        playbackManager.seekTo(newPositionMs)
    }

    /** Step forward by 10 seconds in the current song. */
    fun stepForward() {
        L.d("Stepping forward 10 seconds")
        val currentPositionMs = playbackManager.progression.calculateElapsedPositionMs()
        val currentSong = playbackManager.currentSong
        if (currentSong != null) {
            val newPositionMs =
                (currentPositionMs + STEP_INCREMENT).coerceAtMost(currentSong.durationMs)
            playbackManager.seekTo(newPositionMs)
        }
    }

    // --- QUEUE FUNCTIONS ---

    /** Skip to the next [Song]. */
    fun next() {
        L.d("Skipping to next song")
        playbackManager.next()
    }

    /** Skip to the previous [Song]. */
    fun prev() {
        L.d("Skipping to previous song")
        playbackManager.prev()
    }

    /**
     * Add a [Song] to the top of the queue.
     *
     * @param song The [Song] to add.
     */
    fun playNext(song: Song) {
        L.d("Playing $song next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(song)
    }

    /**
     * Add a [Album] to the top of the queue.
     *
     * @param album The [Album] to add.
     */
    fun playNext(album: Album) {
        L.d("Playing $album next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(listSettings.albumSongSort.songs(album.songs))
    }

    /**
     * Add a [Artist] to the top of the queue.
     *
     * @param artist The [Artist] to add.
     */
    fun playNext(artist: Artist) {
        L.d("Playing $artist next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(listSettings.artistSongSort.songs(artist.songs))
    }

    /**
     * Add a [Genre] to the top of the queue.
     *
     * @param genre The [Genre] to add.
     */
    fun playNext(genre: Genre) {
        L.d("Playing $genre next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(listSettings.genreSongSort.songs(genre.songs))
    }

    /**
     * Add a [Playlist] to the top of the queue.
     *
     * @param playlist The [Playlist] to add.
     */
    fun playNext(playlist: Playlist) {
        L.d("Playing $playlist next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(playlist.songs)
    }

    /**
     * Add [Song]s to the top of the queue.
     *
     * @param songs The [Song]s to add.
     */
    fun playNext(songs: List<Song>) {
        L.d("Playing ${songs.size} songs next")
        ensurePlaybackServiceRunning()
        playbackManager.playNext(songs)
    }

    /**
     * Add a [Song] to the end of the queue.
     *
     * @param song The [Song] to add.
     */
    fun addToQueue(song: Song) {
        L.d("Adding $song to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(song)
    }

    /**
     * Add a [Album] to the end of the queue.
     *
     * @param album The [Album] to add.
     */
    fun addToQueue(album: Album) {
        L.d("Adding $album to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(listSettings.albumSongSort.songs(album.songs))
    }

    /**
     * Add a [Artist] to the end of the queue.
     *
     * @param artist The [Artist] to add.
     */
    fun addToQueue(artist: Artist) {
        L.d("Adding $artist to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(listSettings.artistSongSort.songs(artist.songs))
    }

    /**
     * Add a [Genre] to the end of the queue.
     *
     * @param genre The [Genre] to add.
     */
    fun addToQueue(genre: Genre) {
        L.d("Adding $genre to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(listSettings.genreSongSort.songs(genre.songs))
    }

    /**
     * Add a [Playlist] to the end of the queue.
     *
     * @param playlist The [Playlist] to add.
     */
    fun addToQueue(playlist: Playlist) {
        L.d("Adding $playlist to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(playlist.songs)
    }

    /**
     * Add [Song]s to the end of the queue.
     *
     * @param songs The [Song]s to add.
     */
    fun addToQueue(songs: List<Song>) {
        L.d("Adding ${songs.size} songs to queue")
        ensurePlaybackServiceRunning()
        playbackManager.addToQueue(songs)
    }

    // --- STATUS FUNCTIONS ---

    /** Pauses active playback if currently playing. */
    fun pause() {
        if (playbackManager.progression.isPlaying) {
            L.d("Pausing playback")
            playbackManager.playing(false)
        }
    }

    /** Ends the current playback session and releases player resources. */
    fun endSession() {
        L.d("Ending playback session")
        playbackManager.endSession()
    }

    /** Removes all songs matching [songUids] from the active playback queue. */
    fun removeSongsFromQueue(songUids: Set<Music.UID>) {
        if (songUids.isEmpty()) return
        L.d("Removing ${songUids.size} deleted songs from queue")
        playbackManager.removeSongs(songUids)
    }

    /** Toggle [isPlaying] (i.e from playing to paused) */
    fun togglePlaying() {
        L.d("Toggling playing state")
        ensurePlaybackServiceRunning()
        playbackManager.playing(!playbackManager.progression.isPlaying)
    }

    /** Toggle [isShuffled] (ex. from on to off) */
    fun toggleShuffled() {
        L.d("Toggling shuffled state")
        playbackManager.shuffled(!playbackManager.isShuffled)
    }

    /**
     * Toggle [repeatMode] (ex. from [RepeatMode.NONE] to [RepeatMode.TRACK])
     *
     * @see RepeatMode.increment
     */
    fun toggleRepeatMode() {
        L.d("Toggling repeat mode")
        playbackManager.repeatMode(playbackManager.repeatMode.increment())
    }

    // --- UI CONTROL ---

    /** Open the main panel, closing all other panels. */
    fun openMain() = openImpl(OpenPanel.MAIN)

    /** Open the playback panel, closing the queue panel if needed. */
    fun openPlayback() = openImpl(OpenPanel.PLAYBACK)

    /**
     * Open the queue panel, assuming that it exists in the current layout, is collapsed, and with
     * the playback panel already being expanded.
     */
    fun openQueue() = openImpl(OpenPanel.QUEUE)

    private fun openImpl(panel: OpenPanel) {
        val existing = openPanel.flow.value
        if (existing != null) {
            L.d("Already opening $existing, ignoring opening $panel")
            return
        }
        openPanel.put(panel)
    }

    internal companion object {
        private const val STEP_INCREMENT = 10000 // ms

        fun progressionPositionFlow(
            progression: Progression,
            tickDelayMs: Long = 100L,
        ): Flow<Long> = flow {
            emit(progression.calculateElapsedPositionMs().msToDs())
            if (progression.isAdvancing) {
                while (true) {
                    delay(tickDelayMs.milliseconds)
                    emit(progression.calculateElapsedPositionMs().msToDs())
                }
            }
        }
    }
}

data class PagerQueue(val queue: List<Song>, val index: Int)

data class PagerCommand(val update: UpdateInstructions?, val scroll: Int?)

/**
 * Command for controlling the main playback panel UI.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
enum class OpenPanel {
    /** Open the main view, collapsing all other panels. */
    MAIN,
    /** Open the playback panel, collapsing the queue panel if applicable. */
    PLAYBACK,
    /**
     * Open the queue panel, assuming that it exists in the current layout, is collapsed, and with
     * the playback panel already being expanded. Do nothing if these conditions are not met.
     */
    QUEUE,
}

/**
 * Command for opening decision dialogs when playback from a [Song] is ambiguous.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
sealed interface PlaybackDecision {
    /** The [Song] currently attempting to be played from. */
    val song: Song

    /** Navigate to a dialog to determine which [Artist] a [Song] should be played from. */
    class PlayFromArtist(override val song: Song) : PlaybackDecision

    /** Navigate to a dialog to determine which [Genre] a [Song] should be played from. */
    class PlayFromGenre(override val song: Song) : PlaybackDecision
}
