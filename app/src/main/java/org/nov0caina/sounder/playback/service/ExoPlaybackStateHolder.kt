/*
 * Copyright (c) 2024 Auxio Project
 * ExoPlaybackStateHolder.kt is part of Auxio.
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
 
package org.nov0caina.sounder.playback.service

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.nov0caina.sounder.image.ImageSettings
import org.nov0caina.sounder.music.MusicRepository
import org.nov0caina.sounder.online.cache.RoutingCacheDataSourceFactory
import org.nov0caina.sounder.online.cache.StreamingCacheManager
import org.nov0caina.sounder.online.download.DownloadManager
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.repository.OnlineMusicRepository
import org.nov0caina.sounder.util.NetworkUtil
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.playback.persist.PersistenceRepository
import org.nov0caina.sounder.playback.replaygain.ReplayGainAudioProcessor
import org.nov0caina.sounder.playback.state.DeferredPlayback
import org.nov0caina.sounder.playback.state.PlaybackCommand
import org.nov0caina.sounder.playback.state.PlaybackError
import org.nov0caina.sounder.playback.state.PlaybackStateHolder
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.nov0caina.sounder.playback.state.Progression
import org.nov0caina.sounder.playback.state.RawQueue
import org.nov0caina.sounder.playback.state.RepeatMode
import org.nov0caina.sounder.playback.state.ShuffleMode
import org.nov0caina.sounder.playback.state.StateAck
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

@OptIn(UnstableApi::class)
class ExoPlaybackStateHolder(
    private val context: Context,
    private val player: ExoPlayer,
    private val playbackManager: PlaybackStateManager,
    private val persistenceRepository: PersistenceRepository,
    private val playbackSettings: PlaybackSettings,
    private val commandFactory: PlaybackCommand.Factory,
    private val replayGainProcessor: ReplayGainAudioProcessor,
    private val musicRepository: MusicRepository,
    private val imageSettings: ImageSettings,
    private val streamingCacheManager: StreamingCacheManager,
    private val onlineMusicRepository: dagger.Lazy<OnlineMusicRepository>? = null,
    private val downloadManager: DownloadManager? = null,
    private val dataSourceFactory: DataSource.Factory? = null,
) :
    PlaybackStateHolder,
    Player.Listener,
    MusicRepository.UpdateListener,
    PlaybackSettings.Listener,
    ImageSettings.Listener {
    private val saveJob = Job()
    private val saveScope = CoroutineScope(Dispatchers.IO + saveJob)
    private val restoreScope = CoroutineScope(Dispatchers.IO + saveJob)
    private var currentSaveJob: Job? = null
    private var onlineRetryJob: Job? = null
    private var lookaheadJob: Job? = null
    @Volatile
    private var activeCacheWriter: CacheWriter? = null
    private val trackRecordDeduplicator = TrackPlaybackRecordDeduplicator()
    private var retryingTrackId: String? = null
    private var retryAttemptsForTrack: Int = 0
    private var isRetryingOnlineTrack: Boolean = false
    private var openAudioEffectSession = false
    private var consecutiveErrorCount = 0
    private var missingFileRefreshRequested = false

    var sessionOngoing = false
        private set

    fun attach() {
        playbackManager.registerStateHolder(this)
        musicRepository.addUpdateListener(this)
        player.addListener(this)
        replayGainProcessor.attach()
        playbackSettings.registerListener(this)
        imageSettings.registerListener(this)
    }

    fun release() {
        cancelOnlineRetry(resetCounter = true)
        cancelLookaheadAndPrebuffer()
        trackRecordDeduplicator.reset()
        saveJob.cancel()
        playbackManager.unregisterStateHolder(this)
        musicRepository.removeUpdateListener(this)
        player.removeListener(this)
        replayGainProcessor.release()
        imageSettings.unregisterListener(this)
        playbackSettings.unregisterListener(this)
        player.release()
    }

    override var parent: MusicParent? = null
        private set

    override val progression: Progression
        get() {
            val mediaItem = player.currentMediaItem ?: return Progression.nil()
            val song = mediaItem.song
            val playerDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            if (playerDuration != null && song is OnlineSong && song.durationMs <= 0L) {
                song.durationMs = playerDuration
                mediaItem.mediaMetadata.extras?.putLong("durationMs", playerDuration)
            }
            val duration = song?.durationMs?.takeIf { it > 0 }
                ?: playerDuration
                ?: mediaItem.mediaMetadata.extras?.getLong("durationMs")?.takeIf { it > 0 }
                ?: Long.MAX_VALUE
            val clampedPosition = player.currentPosition.coerceAtLeast(0).coerceAtMost(duration)
            val isBuffering =
                isRetryingOnlineTrack || computeIsBuffering(player.playWhenReady, player.playbackState)
            return Progression.from(player.playWhenReady, player.isPlaying, clampedPosition, isBuffering)
        }

    override val repeatMode
        get() =
            when (val repeatMode = player.repeatMode) {
                Player.REPEAT_MODE_OFF -> RepeatMode.NONE
                Player.REPEAT_MODE_ONE -> RepeatMode.TRACK
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                else -> throw IllegalStateException("Unknown repeat mode: $repeatMode")
            }

    override val audioSessionId: Int
        get() = player.audioSessionId

    override fun resolveQueue(): RawQueue {
        val heap = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
        val songs = heap.mapNotNull { it.song }
        if (songs.isEmpty() && musicRepository.library == null) {
            // No queue and no library, cannot do anything.
            return RawQueue(emptyList(), emptyList(), 0)
        }
        val shuffledMapping =
            if (player.shuffleModeEnabled) {
                player.unscrambleQueueIndices()
            } else {
                emptyList()
            }
        return RawQueue(songs, shuffledMapping, player.currentMediaItemIndex)
    }

    override fun handleDeferred(action: DeferredPlayback): Boolean {
        val library =
            musicRepository.library?.takeIf { !it.empty() }
                // No library, cannot do anything.
                ?: return false

        when (action) {
            // Restore state -> Start a new restoreState job
            is DeferredPlayback.RestoreState -> {
                L.d("Restoring playback state")
                restoreScope.launch {
                    val state = persistenceRepository.readState()
                    withContext(Dispatchers.Main) {
                        if (state != null) {
                            // Apply the saved state on the main thread to prevent code expecting
                            // state updates on the main thread from crashing.
                            playbackManager.applySavedState(state, false)
                            if (action.play) {
                                playbackManager.playing(true)
                            }
                        } else if (action.fallback != null) {
                            playbackManager.playDeferred(action.fallback)
                        }
                    }
                }
            }
            // Shuffle all -> Start new playback from all songs
            is DeferredPlayback.ShuffleAll -> {
                L.d("Shuffling all tracks")
                playbackManager.play(
                    requireNotNull(commandFactory.all(ShuffleMode.ON)) {
                        "Invalid playback parameters"
                    }
                )
            }
            // Open -> Try to find the Song for the given file and then play it from all songs
            is DeferredPlayback.Open -> {
                L.d("Opening specified file")
                val appContext = context.applicationContext
                val uri = action.uri
                restoreScope.launch {
                    val matchedSong = try {
                        appContext.contentResolver
                            .query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                                null,
                                null,
                                null,
                            )
                            ?.use { cursor ->
                                val displayNameIndex =
                                    cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                                val sizeIndex = cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)
                                if (cursor.moveToFirst()) {
                                    val displayName = cursor.getString(displayNameIndex)
                                    val size = cursor.getLong(sizeIndex)
                                    library.songs.find {
                                        it.path.name == displayName && it.size == size
                                    }
                                } else {
                                    null
                                }
                            }
                    } catch (e: Exception) {
                        L.w(e, "Failed resolving opened URI %s", uri)
                        null
                    }
                    if (matchedSong != null) {
                        withContext(Dispatchers.Main) {
                            val command =
                                requireNotNull(
                                    commandFactory.songFromAll(matchedSong, ShuffleMode.IMPLICIT)
                                ) {
                                    "Invalid playback command"
                                }
                            playbackManager.play(command)
                        }
                    }
                }
            }
        }

        return true
    }

    override fun playing(playing: Boolean) {
        player.playWhenReady = playing
    }

    override fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
        deferSave()
        // Ack handled w/ExoPlayer events
    }

    override fun repeatMode(repeatMode: RepeatMode) {
        player.repeatMode =
            when (repeatMode) {
                RepeatMode.NONE -> Player.REPEAT_MODE_OFF
                RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                RepeatMode.TRACK -> Player.REPEAT_MODE_ONE
            }
        updatePauseOnRepeat()
        playbackManager.ack(this, StateAck.RepeatModeChanged)
        deferSave()
    }

    override fun newPlayback(command: PlaybackCommand) {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        parent = command.parent
        player.shuffleModeEnabled = command.shuffled
        player.setMediaItems(command.queue.map { it.buildMediaItem() })
        val startIndex =
            command.song
                ?.let { song ->
                    val idx = command.queue.indexOf(song)
                    if (idx != -1) idx else command.queue.indexOfFirst { it.uid.toString() == song.uid.toString() }
                }
                ?.let { if (it == -1) 0 else it }
        if (command.shuffled) {
            player.setShuffleOrder(BetterShuffleOrder(command.queue.size, startIndex ?: -1))
        }
        val target = startIndex ?: player.currentTimeline.getFirstWindowIndex(command.shuffled)
        player.seekTo(target, C.TIME_UNSET)
        player.prepare()
        player.play()
        playbackManager.ack(this, StateAck.NewPlayback)
        deferSave()
    }

    override fun shuffled(shuffled: Boolean) {
        player.setShuffleModeEnabled(shuffled)
        if (player.shuffleModeEnabled) {
            // Have to manually refresh the shuffle seed and anchor it to the new current songs
            player.setShuffleOrder(
                BetterShuffleOrder(player.mediaItemCount, player.currentMediaItemIndex)
            )
        }
        playbackManager.ack(this, StateAck.QueueReordered)
        deferSave()
    }

    override fun next() {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        // Replicate the old pseudo-circular queue behavior when no repeat option is implemented.
        // Basically, you can't skip back and wrap around the queue, but you can skip forward and
        // wrap around the queue, albeit playback will be paused.
        if (player.repeatMode == Player.REPEAT_MODE_ALL || player.hasNextMediaItem()) {
            player.seekToNext()
            if (!playbackSettings.rememberPause) {
                player.play()
            }
        } else {
            player.seekTo(
                player.currentTimeline.getFirstWindowIndex(player.shuffleModeEnabled),
                C.TIME_UNSET,
            )
            // TODO: Dislike the UX implications of this, I feel should I bite the bullet
            //  and switch to dynamic skip enable/disable?
            if (!playbackSettings.rememberPause) {
                player.pause()
            }
        }
        playbackManager.ack(this, StateAck.IndexMoved)
        deferSave()
    }

    override fun prev() {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        if (playbackSettings.rewindWithPrev) {
            player.seekToPrevious()
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            player.seekTo(0)
        }
        if (!playbackSettings.rememberPause) {
            player.play()
        }
        playbackManager.ack(this, StateAck.IndexMoved)
        deferSave()
    }

    override fun goto(index: Int) {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        val trueIndex =
            if (!player.shuffleModeEnabled) {
                if (index !in 0 until player.mediaItemCount) {
                    return
                }
                index
            } else {
                val indices = player.unscrambleQueueIndices()
                if (index !in indices.indices) {
                    return
                }
                indices[index]
            }
        player.seekTo(trueIndex, C.TIME_UNSET) // Handles remaining custom logic
        if (!playbackSettings.rememberPause) {
            player.play()
        }
        playbackManager.ack(this, StateAck.IndexMoved)
        deferSave()
    }

    override fun playNext(songs: List<Song>, ack: StateAck.PlayNext) {
        val currTimeline = player.currentTimeline
        val nextIndex =
            if (currTimeline.isEmpty) {
                C.INDEX_UNSET
            } else {
                currTimeline.getNextWindowIndex(
                    player.currentMediaItemIndex,
                    Player.REPEAT_MODE_OFF,
                    player.shuffleModeEnabled,
                )
            }

        if (nextIndex == C.INDEX_UNSET) {
            player.addMediaItems(songs.map { it.buildMediaItem() })
        } else {
            player.addMediaItems(nextIndex, songs.map { it.buildMediaItem() })
        }
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun addToQueue(songs: List<Song>, ack: StateAck.AddToQueue) {
        player.addMediaItems(songs.map { it.buildMediaItem() })
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun move(from: Int, to: Int, ack: StateAck.Move) {
        val shuffleIndices =
            if (player.shuffleModeEnabled) player.unscrambleQueueIndices() else null
        val moved =
            executeShiftMove(
                from = from,
                to = to,
                itemCount = player.mediaItemCount,
                shuffleIndices = shuffleIndices,
                moveMediaItem = player::moveMediaItem,
            )
        if (!moved) return
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun remove(at: Int, ack: StateAck.Remove) {
        val trueIndex =
            if (!player.shuffleModeEnabled) {
                if (at !in 0 until player.mediaItemCount) {
                    return
                }
                at
            } else {
                val indices = player.unscrambleQueueIndices()
                if (at !in indices.indices) {
                    return
                }
                indices[at]
            }
        val songWillChange = player.currentMediaItemIndex == trueIndex
        player.removeMediaItem(trueIndex)
        if (songWillChange && !playbackSettings.rememberPause) {
            player.play()
        }
        playbackManager.ack(this, ack)
        deferSave()
    }

    override fun removeSongs(songUids: Set<Music.UID>) {
        if (songUids.isEmpty() || player.mediaItemCount == 0) return
        val indicesToRemove =
            (0 until player.mediaItemCount).filter { idx ->
                player.getMediaItemAt(idx).song?.uid in songUids
            }
        if (indicesToRemove.isEmpty()) return

        val currentRemoved = player.currentMediaItemIndex in indicesToRemove
        if (indicesToRemove.size >= player.mediaItemCount) {
            cancelOnlineRetry(resetCounter = true)
            consecutiveErrorCount = 0
            missingFileRefreshRequested = false
            parent = null
            player.stop()
            player.playWhenReady = false
            player.setMediaItems(emptyList())
            playbackManager.ack(this, StateAck.NewPlayback)
            endSession()
            return
        }

        for (idx in indicesToRemove.asReversed()) {
            player.removeMediaItem(idx)
        }
        if (currentRemoved) {
            cancelOnlineRetry(resetCounter = true)
            player.pause()
        }
        playbackManager.ack(this, StateAck.NewPlayback)
        deferSave()
    }

    override fun applySavedState(
        parent: MusicParent?,
        rawQueue: RawQueue,
        positionMs: Long,
        repeatMode: RepeatMode,
        ack: StateAck.NewPlayback?,
    ) {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        var sendNewPlaybackEvent = false
        var shouldSeek = false
        if (this.parent != parent) {
            this.parent = parent
            sendNewPlaybackEvent = true
        }
        if (rawQueue != resolveQueue()) {
            player.setMediaItems(rawQueue.heap.map { it.buildMediaItem() })
            if (rawQueue.isShuffled) {
                player.shuffleModeEnabled = true
                player.setShuffleOrder(BetterShuffleOrder(rawQueue.shuffledMapping.toIntArray()))
            } else {
                player.shuffleModeEnabled = false
            }
            player.seekTo(rawQueue.heapIndex, C.TIME_UNSET)
            player.prepare()
            player.pause()
            sendNewPlaybackEvent = true
            shouldSeek = true
        }

        repeatMode(repeatMode)
        // See if we differ by more than a second. This allows us to avoid a meaningless seek
        // in the case of a "tight restore" (i.e music was reloaded).
        // In the case that this is a false positive, it's not very percievable (at least compared
        // to skipping when updating the library).
        // TODO: Introduce a better state management system rather than do something finicky like
        // this.
        if (shouldSeek || abs(player.currentPosition - positionMs) > 1000L) {
            player.seekTo(positionMs)
        }

        if (sendNewPlaybackEvent) {
            ack?.let { playbackManager.ack(this, it) }
        }
    }

    override fun endSession() {
        // This session has ended, so we need to reset this flag for when the next
        // session starts.
        playbackManager.playing(false)
        save {
            // User could feasibly start playing again if they were fast enough, so
            // we need to avoid stopping the foreground state if that's the case.
            if (!playbackManager.progression.isPlaying) {
                sessionOngoing = false
                playbackManager.ack(this, StateAck.SessionEnded)
            }
        }
    }

    override fun reset(ack: StateAck.NewPlayback) {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount = 0
        missingFileRefreshRequested = false
        player.setMediaItems(listOf())
        playbackManager.ack(this, ack)
        deferSave()
    }

    // --- PLAYER OVERRIDES ---

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        super.onPlayWhenReadyChanged(playWhenReady, reason)

        if (player.playWhenReady) {
            // Mark that we have started playing so that the notification can now be posted.
            L.d("Player has started playing")
            sessionOngoing = true
            if (!openAudioEffectSession) {
                // Convention to start an audioeffect session on play/pause rather than
                // start/stop
                L.d("Opening audio effect session")
                broadcastAudioEffectAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                openAudioEffectSession = true
            }
        } else if (openAudioEffectSession) {
            // Make sure to close the audio session when we stop playback.
            L.d("Closing audio effect session")
            broadcastAudioEffectAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            openAudioEffectSession = false
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        super.onPlaybackStateChanged(playbackState)

        if (playbackState == Player.STATE_READY) {
            cancelOnlineRetry(resetCounter = true)
            consecutiveErrorCount = 0
            missingFileRefreshRequested = false
            val mediaItem = player.currentMediaItem
            val song = mediaItem?.song
            if (song is OnlineSong && mediaItem.localConfiguration?.uri?.scheme != "file") {
                val resolvedDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
                    ?: song.durationMs
                if (trackRecordDeduplicator.shouldRecord(song.onlineTrack.id, System.identityHashCode(mediaItem), resolvedDuration)) {
                    streamingCacheManager.recordTrackPlayback(
                        song.onlineTrack.copy(durationMs = resolvedDuration)
                    )
                }
            }
            scheduleRollingLookahead()
        } else if (playbackState == Player.STATE_ENDED) {
            streamingCacheManager.refreshCacheMetrics()
            if (player.repeatMode == Player.REPEAT_MODE_OFF) {
                goto(0)
                player.pause()
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        super.onMediaItemTransition(mediaItem, reason)

        cancelLookaheadAndPrebuffer()

        val song = mediaItem?.song
        val newTrackId = (song as? OnlineSong)?.onlineTrack?.id
        if (newTrackId != retryingTrackId) {
            cancelOnlineRetry(resetCounter = true)
        }
        if (song is OnlineSong && mediaItem.localConfiguration?.uri?.scheme != "file") {
            if (trackRecordDeduplicator.shouldRecord(song.onlineTrack.id, System.identityHashCode(mediaItem), song.durationMs)) {
                streamingCacheManager.recordTrackPlayback(song.onlineTrack)
            }
        }

        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            playbackManager.ack(this, StateAck.IndexMoved)
            deferSave()
        }
    }

    private fun cancelLookaheadAndPrebuffer() {
        activeCacheWriter?.cancel()
        activeCacheWriter = null
        lookaheadJob?.cancel()
        lookaheadJob = null
    }

    private fun scheduleRollingLookahead() {
        val repo = onlineMusicRepository?.get() ?: return
        val orderedIndices = player.unscrambleQueueIndices()
        val currentIdx = player.currentMediaItemIndex
        val upcomingIndices = selectLookaheadTimelineIndices(orderedIndices, currentIdx, LOOKAHEAD_RESOLVE_COUNT)
        if (upcomingIndices.isEmpty()) {
            cancelLookaheadAndPrebuffer()
            return
        }
        val upcomingTracks = upcomingIndices.mapNotNull { idx ->
            if (idx !in 0 until player.mediaItemCount) return@mapNotNull null
            val mediaItem = player.getMediaItemAt(idx)
            val song = mediaItem.song as? OnlineSong ?: return@mapNotNull null
            if (mediaItem.localConfiguration?.uri?.scheme == "file") return@mapNotNull null
            song.onlineTrack
        }.filter { track ->
            track.id.isNotBlank() &&
                downloadManager?.isDownloaded(track.id) != true &&
                !streamingCacheManager.isTrackFullyCached(track.id)
        }

        cancelLookaheadAndPrebuffer()
        if (upcomingTracks.isEmpty()) return

        lookaheadJob = saveScope.launch {
            var immediatePrebufferUrl: String? = null
            var immediateTrack: org.nov0caina.sounder.online.model.OnlineTrack? = null
            for ((index, track) in upcomingTracks.withIndex()) {
                ensureActive()
                try {
                    val info = repo.resolveStreamInfo(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artist,
                    )
                    if (index == 0 && info != null && info.url.isNotBlank()) {
                        immediatePrebufferUrl = info.url
                        immediateTrack = track
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.d(e, "Lookahead stream resolve skipped for %s", track.id)
                }
            }

            ensureActive()
            val targetUrl = immediatePrebufferUrl ?: return@launch
            val targetTrack = immediateTrack ?: return@launch
            if (downloadManager?.isDownloaded(targetTrack.id) == true ||
                streamingCacheManager.isTrackFullyCached(targetTrack.id)
            ) {
                return@launch
            }
            val cacheDataSource = (dataSourceFactory as? RoutingCacheDataSourceFactory)?.createCacheDataSource()
                ?: return@launch
            val spec = DataSpec.Builder()
                .setUri(Uri.parse(targetUrl))
                .setKey(StreamingCacheManager.cacheKeyFor(targetTrack.id))
                .setPosition(0L)
                .setLength(PREBUFFER_BYTES)
                .build()
            val writer = CacheWriter(cacheDataSource, spec, null, null)
            activeCacheWriter = writer
            try {
                ensureActive()
                writer.cache()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.d(e, "Lookahead pre-buffer skipped for %s", targetTrack.id)
            } finally {
                if (activeCacheWriter === writer) {
                    activeCacheWriter = null
                }
            }
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        super.onEvents(player, events)

        // So many actions trigger progression changes that it becomes easier just to handle it
        // in an ExoPlayer callback anyway. This doesn't really cause issues anywhere.
        if (
            events.containsAny(
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
            )
        ) {
            val mediaItem = player.currentMediaItem
            val song = mediaItem?.song
            val playerDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            if (playerDuration != null && song is OnlineSong && song.durationMs <= 0L) {
                song.durationMs = playerDuration
                mediaItem.mediaMetadata.extras?.putLong("durationMs", playerDuration)
            }
            L.d("Player state changed, must synchronize state")
            playbackManager.ack(this, StateAck.ProgressionChanged)
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        L.e(error, "Player error occurred")
        val mediaItem = player.currentMediaItem
        val song = mediaItem?.song
        val failedIndex = player.currentMediaItemIndex
        val currentUri = mediaItem?.localConfiguration?.uri
        val scheme = currentUri?.scheme?.lowercase()
        val isOnlineStreamTrack =
            song is OnlineSong && scheme !in setOf("file", "content", "android.resource")

        val repoProvider = onlineMusicRepository
        if (isOnlineStreamTrack && repoProvider != null) {
            val onlineSong = song as OnlineSong
            val videoId = onlineSong.onlineTrack.id
            if (retryingTrackId != videoId) {
                retryingTrackId = videoId
                retryAttemptsForTrack = 0
            }
            if (
                PlaybackErrorPolicy.shouldRetryCurrentOnlineTrack(
                    isOnlineStreamTrack = true,
                    isNetworkConnected = NetworkUtil.isConnected(context),
                    retryAttemptSoFar = retryAttemptsForTrack,
                    error = error,
                )
            ) {
                retryAttemptsForTrack++
                val attempt = retryAttemptsForTrack
                val upstreamFailure = PlaybackErrorPolicy.extractUpstreamHttpFailure(error)
                val mediaItemUrl = currentUri?.toString()
                val resumePosMs = player.currentPosition.coerceAtLeast(0L)
                val shouldResume = player.playWhenReady || !playbackSettings.rememberPause
                isRetryingOnlineTrack = true
                playbackManager.ack(this, StateAck.ProgressionChanged)

                onlineRetryJob?.cancel()
                onlineRetryJob = restoreScope.launch {
                    if (attempt >= 2) {
                        delay(500L)
                    }
                    val repo = repoProvider.get()
                    val failedUrl = PlaybackErrorPolicy.resolveFailedStreamUrl(
                        upstreamUrl = upstreamFailure.url,
                        lastResolvedUrl = repo.getLastResolvedStreamUrl(videoId),
                        mediaItemUrl = mediaItemUrl,
                    )
                    if (upstreamFailure.responseCode == 403) {
                        repo.reportStreamClientFailure(failedUrl, upstreamFailure.responseCode)
                    }
                    repo.evictStreamCache(videoId)
                    streamingCacheManager.invalidateCachedAudio(videoId)
                    val freshInfo = try {
                        repo.resolveFreshStreamInfo(
                            trackId = videoId,
                            title = onlineSong.onlineTrack.title,
                            artist = onlineSong.onlineTrack.artist,
                            failedUrl = failedUrl,
                            attempt = attempt,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        L.w(e, "Fresh stream resolution failed on retry %d for %s", attempt, videoId)
                        null
                    }
                    withContext(Dispatchers.Main) {
                        val activeSong = player.currentMediaItem?.song as? OnlineSong
                        if (!isRetryingOnlineTrack ||
                            player.currentMediaItemIndex != failedIndex ||
                            activeSong?.onlineTrack?.id != videoId
                        ) {
                            return@withContext
                        }
                        isRetryingOnlineTrack = false
                        if (freshInfo != null && freshInfo.url.isNotBlank()) {
                            val resolvedDuration = if (onlineSong.onlineTrack.durationMs > 0L) {
                                onlineSong.onlineTrack.durationMs
                            } else {
                                freshInfo.durationMs
                            }
                            val updatedSong = OnlineSong(
                                onlineSong.onlineTrack.copy(durationMs = resolvedDuration),
                                Uri.parse(freshInfo.url),
                            )
                            val refreshedItem = updatedSong.buildMediaItem()
                            player.replaceMediaItem(failedIndex, refreshedItem)
                            player.seekTo(
                                failedIndex,
                                if (resumePosMs > 1_000L) resumePosMs else C.TIME_UNSET,
                            )
                            player.prepare()
                            if (shouldResume) {
                                player.play()
                            }
                            playbackManager.ack(this@ExoPlaybackStateHolder, StateAck.ProgressionChanged)
                        } else {
                            handleUnrecoverablePlayerError(error)
                        }
                    }
                }
                return
            }
        }

        handleUnrecoverablePlayerError(error)
    }

    private fun handleUnrecoverablePlayerError(error: PlaybackException) {
        cancelOnlineRetry(resetCounter = true)
        consecutiveErrorCount++
        val action =
            PlaybackErrorPolicy.evaluate(
                consecutiveErrors = consecutiveErrorCount,
                queueSize = player.mediaItemCount,
                hasNextMediaItem = player.hasNextMediaItem(),
                repeatModeAll = player.repeatMode == Player.REPEAT_MODE_ALL,
            )
        when (action) {
            PlaybackErrorAction.SKIP_NEXT -> {
                player.seekToNextMediaItem()
                player.prepare()
                if (!playbackSettings.rememberPause) {
                    player.play()
                }
                playbackManager.ack(this, StateAck.IndexMoved)
                deferSave()
            }
            PlaybackErrorAction.HALT -> {
                val isMissingLocalFile = PlaybackErrorPolicy.isMissingLocalFileError(error)
                consecutiveErrorCount = 0
                player.stop()
                player.playWhenReady = false
                playbackManager.ack(this, StateAck.ProgressionChanged)
                if (isMissingLocalFile && !missingFileRefreshRequested) {
                    missingFileRefreshRequested = true
                    musicRepository.requestIndex(true)
                }
                playbackManager.ack(
                    this,
                    StateAck.PlaybackHalted(
                        if (isMissingLocalFile) {
                            PlaybackError.MISSING_LOCAL_FILE
                        } else {
                            PlaybackError.UNPLAYABLE_QUEUE
                        }
                    ),
                )
            }
        }
    }

    private fun cancelOnlineRetry(resetCounter: Boolean = true) {
        onlineRetryJob?.cancel()
        onlineRetryJob = null
        isRetryingOnlineTrack = false
        if (resetCounter) {
            retryingTrackId = null
            retryAttemptsForTrack = 0
        }
    }

    private fun broadcastAudioEffectAction(event: String) {
        L.d("Broadcasting AudioEffect event: $event")
        context.sendBroadcast(
            Intent(event)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        )
    }

    // --- MUSICREPOSITORY METHODS ---

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary && musicRepository.library?.takeIf { !it.empty() } != null) {
            // We now have a library, see if we have anything we need to do.
            L.d("Library obtained, requesting action")
            playbackManager.requestAction(this)
        }
    }

    // --- PLAYBACKSETTINGS OVERRIDES ---

    override fun onPauseOnRepeatChanged() {
        super.onPauseOnRepeatChanged()
        updatePauseOnRepeat()
    }

    private fun updatePauseOnRepeat() {
        player.pauseAtEndOfMediaItems =
            player.repeatMode == Player.REPEAT_MODE_ONE && playbackSettings.pauseOnRepeat
    }

    private fun save(cb: () -> Unit) {
        saveJob {
            if (sessionOngoing) {
                persistenceRepository.saveState(playbackManager.toSavedState())
            }
            withContext(Dispatchers.Main) { cb() }
        }
    }

    private fun deferSave() {
        saveJob {
            L.d("Waiting for save buffer")
            delay(SAVE_BUFFER.milliseconds)
            yield()
            L.d("Committing saved state")
            if (sessionOngoing) {
                persistenceRepository.saveState(playbackManager.toSavedState())
            }
        }
    }

    private fun saveJob(block: suspend () -> Unit) {
        currentSaveJob?.let {
            L.d("Discarding prior save job")
            it.cancel()
        }
        currentSaveJob = saveScope.launch { block() }
    }

    private fun Song.buildMediaItem(): MediaItem {
        var itemUri = uri
        var customCacheKey: String? = null
        if (this is OnlineSong) {
            val localPath = downloadManager?.getDownloadedFilePath(onlineTrack.id)
            if (!localPath.isNullOrBlank()) {
                itemUri = Uri.fromFile(File(localPath))
            } else {
                customCacheKey = StreamingCacheManager.cacheKeyFor(onlineTrack.id)
                if (streamingCacheManager.isTrackFullyCached(onlineTrack.id)) {
                    itemUri = Uri.parse("sounder://stream/${onlineTrack.id}")
                }
            }
        }
        val extras = android.os.Bundle().apply {
            putLong("durationMs", durationMs)
        }
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setUri(itemUri)
            .apply { if (customCacheKey != null) setCustomCacheKey(customCacheKey) }
            .setMediaMetadata(metadata)
            .setTag(this)
            .build()
    }

    private val MediaItem.song: Song?
        get() = this.localConfiguration?.tag as? Song?

    private fun Player.unscrambleQueueIndices(): List<Int> {
        val timeline = currentTimeline
        return unscrambleTimelineIndices(
            windowCount = timeline.windowCount,
            shuffleModeEnabled = shuffleModeEnabled,
            firstWindowIndex = { timeline.getFirstWindowIndex(shuffleModeEnabled) },
            nextWindowIndex = { idx ->
                timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, shuffleModeEnabled)
            },
        )
    }

    class Factory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val playbackManager: PlaybackStateManager,
        private val persistenceRepository: PersistenceRepository,
        private val playbackSettings: PlaybackSettings,
        private val commandFactory: PlaybackCommand.Factory,
        private val mediaSourceFactory: MediaSource.Factory,
        private val replayGainProcessor: ReplayGainAudioProcessor,
        private val musicRepository: MusicRepository,
        private val imageSettings: ImageSettings,
        private val streamingCacheManager: StreamingCacheManager,
        private val onlineMusicRepository: dagger.Lazy<OnlineMusicRepository>,
        private val downloadManager: DownloadManager,
        private val dataSourceFactory: DataSource.Factory,
    ) {
        fun create(): ExoPlaybackStateHolder {
            // Prioritize hardware/platform MediaCodec first, with FFmpeg immediately second as software fallback
            val audioRenderer = RenderersFactory { handler, _, audioListener, _, _ ->
                arrayOf<BaseRenderer>(
                    MediaCodecAudioRenderer(
                        context,
                        MediaCodecSelector.DEFAULT,
                        handler,
                        audioListener,
                        DefaultAudioSink.Builder(context)
                            .setAudioProcessors(arrayOf(replayGainProcessor))
                            .build(),
                    ),
                    FfmpegAudioRenderer(handler, audioListener, replayGainProcessor),
                )
            }

            val loadControl =
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        MIN_BUFFER_MS,
                        MAX_BUFFER_MS,
                        BUFFER_FOR_PLAYBACK_MS,
                        BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                    )
                    .setBackBuffer(BACK_BUFFER_MS, false)
                    .build()

            val exoPlayer =
                ExoPlayer.Builder(context, audioRenderer)
                    .setLoadControl(loadControl)
                    .setMediaSourceFactory(mediaSourceFactory)
                    // Enable automatic WakeLock support
                    .setWakeMode(C.WAKE_MODE_LOCAL)
                    .setAudioAttributes(
                        // Signal that we are a music player.
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                            .build(),
                        true,
                    )
                    .build()

            return ExoPlaybackStateHolder(
                context,
                exoPlayer,
                playbackManager,
                persistenceRepository,
                playbackSettings,
                commandFactory,
                replayGainProcessor,
                musicRepository,
                imageSettings,
                streamingCacheManager,
                onlineMusicRepository,
                downloadManager,
                dataSourceFactory,
            )
        }
    }

    internal class TrackPlaybackRecordDeduplicator {
        private var lastRecordedKey: String? = null
        private var lastDurationMs: Long = 0L

        @Synchronized
        fun shouldRecord(trackId: String, mediaItemHash: Int, durationMs: Long): Boolean {
            if (trackId.isBlank()) return false
            val key = "$trackId#$mediaItemHash"
            if (key == lastRecordedKey) {
                if (durationMs > 0L && lastDurationMs <= 0L) {
                    lastDurationMs = durationMs
                    return true
                }
                return false
            }
            lastRecordedKey = key
            lastDurationMs = durationMs.coerceAtLeast(0L)
            return true
        }

        @Synchronized
        fun reset() {
            lastRecordedKey = null
            lastDurationMs = 0L
        }
    }

    companion object {
        private const val SAVE_BUFFER = 5000L
        internal const val MIN_BUFFER_MS = 15_000
        internal const val MAX_BUFFER_MS = 50_000
        internal const val BUFFER_FOR_PLAYBACK_MS = 600
        internal const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 1_500
        internal const val BACK_BUFFER_MS = 15_000
        internal const val LOOKAHEAD_RESOLVE_COUNT = 2
        internal const val PREBUFFER_BYTES = 384L * 1024L

        internal fun selectLookaheadTimelineIndices(
            orderedIndices: List<Int>,
            currentTimelineIndex: Int,
            limit: Int = LOOKAHEAD_RESOLVE_COUNT,
        ): List<Int> {
            if (limit <= 0 || orderedIndices.isEmpty()) return emptyList()
            val pos = orderedIndices.indexOf(currentTimelineIndex)
            if (pos < 0 || pos + 1 >= orderedIndices.size) return emptyList()
            return orderedIndices.subList(pos + 1, minOf(orderedIndices.size, pos + 1 + limit)).toList()
        }

        /**
         * Returns true only when ExoPlayer intends to play and is explicitly in [Player.STATE_BUFFERING],
         * excluding transient audio-focus pauses where [Player.STATE_READY] remains active.
         */
        internal fun computeIsBuffering(playWhenReady: Boolean, playbackState: Int): Boolean =
            playWhenReady && playbackState == Player.STATE_BUFFERING

        /**
         * Resolves queue indices in O(1) identity order when unshuffled or O(N) linear forward
         * traversal when shuffled, avoiding O(N^2) front-of-list insertions.
         */
        internal fun unscrambleTimelineIndices(
            windowCount: Int,
            shuffleModeEnabled: Boolean,
            firstWindowIndex: () -> Int,
            nextWindowIndex: (Int) -> Int,
        ): List<Int> {
            if (windowCount <= 0) {
                return emptyList()
            }
            if (!shuffleModeEnabled) {
                return List(windowCount) { it }
            }
            val queue = ArrayList<Int>(windowCount)
            var idx = firstWindowIndex()
            while (idx != C.INDEX_UNSET && queue.size < windowCount) {
                queue.add(idx)
                idx = nextWindowIndex(idx)
            }
            return queue
        }

        /**
         * Performs a true shift-preserving reorder across both unshuffled and shuffled queues.
         * Unshuffled queues use a single `moveMediaItem(from, to)` shift; shuffled queues preserve
         * ExoPlayer's immutable `ShuffleOrder` by executing sequential adjacent timeline swaps
         * along [shuffleIndices] from [from] to [to].
         */
        internal fun executeShiftMove(
            from: Int,
            to: Int,
            itemCount: Int,
            shuffleIndices: List<Int>?,
            moveMediaItem: (fromIndex: Int, toIndex: Int) -> Unit,
        ): Boolean {
            if (from == to || itemCount <= 1) return false
            if (shuffleIndices == null) {
                if (from !in 0 until itemCount || to !in 0 until itemCount) {
                    return false
                }
                moveMediaItem(from, to)
                return true
            }

            if (from !in shuffleIndices.indices || to !in shuffleIndices.indices) {
                return false
            }

            fun swapTimelineSlots(a: Int, b: Int) {
                if (a > b) {
                    moveMediaItem(a, b)
                    moveMediaItem(b + 1, a)
                } else if (b > a) {
                    moveMediaItem(a, b)
                    moveMediaItem(b - 1, a)
                }
            }

            if (from < to) {
                for (step in from until to) {
                    swapTimelineSlots(shuffleIndices[step], shuffleIndices[step + 1])
                }
            } else {
                for (step in from downTo to + 1) {
                    swapTimelineSlots(shuffleIndices[step], shuffleIndices[step - 1])
                }
            }
            return true
        }
    }
}
