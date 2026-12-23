package org.nov0caina.sounder.playback.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

class PlaybackStateManagerRecoveryTest {

    private class FakeCommand(
        val tag: String,
        override val song: Song? = null,
        override val parent: MusicParent? = null,
        override val queue: List<Song> = emptyList(),
        override val shuffled: Boolean = false,
    ) : PlaybackCommand

    private class RecordingStateHolder : PlaybackStateHolder {
        val newPlaybackCommands = mutableListOf<PlaybackCommand>()
        val handledDeferred = mutableListOf<DeferredPlayback>()
        var applySavedStateCalls = 0
        var queueToResolve: RawQueue = RawQueue.nil()

        override val progression: Progression = Progression.nil()
        override val repeatMode: RepeatMode = RepeatMode.NONE
        override val parent: MusicParent? = null
        override val audioSessionId: Int = 0
        override fun resolveQueue(): RawQueue = queueToResolve
        override fun newPlayback(command: PlaybackCommand) {
            newPlaybackCommands.add(command)
        }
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
        override fun removeSongs(songUids: Set<Music.UID>) {}
        override fun shuffled(shuffled: Boolean) {}
        override fun handleDeferred(action: DeferredPlayback): Boolean {
            handledDeferred.add(action)
            return true
        }
        override fun applySavedState(
            parent: MusicParent?,
            rawQueue: RawQueue,
            positionMs: Long,
            repeatMode: RepeatMode,
            ack: StateAck.NewPlayback?,
        ) {
            applySavedStateCalls += 1
        }
        override fun endSession() {}
        override fun reset(ack: StateAck.NewPlayback) {}
    }

    @Test
    fun hasStateHolder_tracksRegistrationLifecycle() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()

        assertFalse(manager.hasStateHolder)
        manager.registerStateHolder(holder)
        assertTrue(manager.hasStateHolder)
        manager.unregisterStateHolder(holder)
        assertFalse(manager.hasStateHolder)
    }

    @Test
    fun playWhileDetached_queuesAndExecutesOnRegisterStateHolder() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()
        val cmd = FakeCommand("track-1")

        manager.play(cmd)
        assertTrue(holder.newPlaybackCommands.isEmpty())

        manager.registerStateHolder(holder)
        assertEquals(1, holder.newPlaybackCommands.size)
        assertSame(cmd, holder.newPlaybackCommands.single())
    }

    @Test
    fun playWhileDetached_replacesEarlierPendingCommand() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()
        val first = FakeCommand("track-1")
        val second = FakeCommand("track-2")

        manager.play(first)
        manager.play(second)
        manager.registerStateHolder(holder)

        assertEquals(1, holder.newPlaybackCommands.size)
        assertSame(second, holder.newPlaybackCommands.single())
    }

    @Test
    fun pendingCommand_takesPrecedenceOverDeferredRestoreState() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()
        val cmd = FakeCommand("fresh-tap")

        manager.playDeferred(DeferredPlayback.RestoreState(play = false))
        manager.play(cmd)
        manager.registerStateHolder(holder)
        manager.requestAction(holder)

        assertEquals(1, holder.newPlaybackCommands.size)
        assertSame(cmd, holder.newPlaybackCommands.single())
        assertTrue(holder.handledDeferred.isEmpty())
        assertEquals(0, holder.applySavedStateCalls)
    }

    @Test
    fun endSessionWhileDetached_clearsPendingCommand() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()

        manager.play(FakeCommand("stale"))
        manager.endSession()
        manager.registerStateHolder(holder)

        assertTrue(holder.newPlaybackCommands.isEmpty())
    }

    @Test
    fun playNextAndAddToQueueWhileIdleAndDetached_queuePlaybackForAttach() {
        val manager = PlaybackStateManagerImpl()
        val holder = RecordingStateHolder()

        manager.addToQueue(emptyList())
        manager.registerStateHolder(holder)

        assertEquals(1, holder.newPlaybackCommands.size)
    }
}
