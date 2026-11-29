package org.nov0caina.sounder.playback.state

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

class PlaybackStateManagerQueueRemovalTest {

    private fun fakeSongUid(seed: String): Music.UID {
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray())
        return Music.UID.fromString("uss$uuid")!!
    }

    private class RecordingStateHolder : PlaybackStateHolder {
        val removedBatches = mutableListOf<Set<Music.UID>>()

        override val progression: Progression = Progression.nil()
        override val repeatMode: RepeatMode = RepeatMode.NONE
        override val parent: MusicParent? = null
        override val audioSessionId: Int = 0
        override fun resolveQueue(): RawQueue = RawQueue.nil()
        override fun newPlayback(command: PlaybackCommand) {}
        override fun playing(playing: Boolean) {}
        override fun seekTo(positionMs: Long) {}
        override fun repeatMode(repeatMode: RepeatMode) {}
        override fun next() {}
        override fun prev() {}
        override fun goto(index: Int) {}
        override fun playNext(songs: List<Song>, ack: StateAck.PlayNext) {}
        override fun addToQueue(songs: List<Song>, ack: StateAck.AddToQueue) {}
        override fun move(from: Int, to: Int, ack: StateAck.Move) {}
        override fun remove(at: Int, ack: StateAck.Remove) {}
        override fun removeSongs(songUids: Set<Music.UID>) {
            removedBatches.add(songUids)
        }
        override fun shuffled(shuffled: Boolean) {}
        override fun handleDeferred(action: DeferredPlayback): Boolean = false
        override fun applySavedState(
            parent: MusicParent?,
            rawQueue: RawQueue,
            positionMs: Long,
            repeatMode: RepeatMode,
            ack: StateAck.NewPlayback?,
        ) {}
        override fun endSession() {}
        override fun reset(ack: StateAck.NewPlayback) {}
    }

    @Test
    fun removeSongs_delegatesNonEmptyUidsAndSkipsEmptySet() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()
        manager.registerStateHolder(holder)

        manager.removeSongs(emptySet())
        assertTrue(holder.removedBatches.isEmpty())

        val uids = setOf(fakeSongUid("track-1"), fakeSongUid("track-2"))
        manager.removeSongs(uids)
        assertEquals(listOf(uids), holder.removedBatches)
    }

    @Test
    fun ackPlaybackHalted_notifiesListenersWithErrorType() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()
        manager.registerStateHolder(holder)

        val received = mutableListOf<PlaybackError>()
        manager.addListener(
            object : PlaybackStateManager.Listener {
                override fun onPlaybackError(error: PlaybackError) {
                    received.add(error)
                }
            }
        )

        manager.ack(holder, StateAck.PlaybackHalted(PlaybackError.MISSING_LOCAL_FILE))
        manager.ack(holder, StateAck.PlaybackHalted(PlaybackError.UNPLAYABLE_QUEUE))

        assertEquals(
            listOf(PlaybackError.MISSING_LOCAL_FILE, PlaybackError.UNPLAYABLE_QUEUE),
            received,
        )
    }
}
