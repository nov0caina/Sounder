package org.nov0caina.sounder.playback.service

import android.net.TestUri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineSong
import org.nov0caina.sounder.online.model.OnlineTrack
import org.nov0caina.sounder.playback.ActionMode
import org.nov0caina.sounder.playback.PlaySong
import org.nov0caina.sounder.playback.PlaybackSettings
import org.nov0caina.sounder.playback.replaygain.ReplayGainAudioProcessor
import org.nov0caina.sounder.playback.replaygain.ReplayGainMode
import org.nov0caina.sounder.playback.replaygain.ReplayGainPreAmp
import org.nov0caina.sounder.playback.state.DeferredPlayback
import org.nov0caina.sounder.playback.state.PlaybackCommand
import org.nov0caina.sounder.playback.state.PlaybackStateHolder
import org.nov0caina.sounder.playback.state.PlaybackStateManagerImpl
import org.nov0caina.sounder.playback.state.Progression
import org.nov0caina.sounder.playback.state.RawQueue
import org.nov0caina.sounder.playback.state.RepeatMode
import org.nov0caina.sounder.playback.state.StateAck
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song

@OptIn(UnstableApi::class)
class ReplayGainAndDeduplicationTest {

    private class SingleSongStateHolder(private val song: Song) : PlaybackStateHolder {
        override val progression: Progression = Progression.nil()
        override val repeatMode: RepeatMode = RepeatMode.NONE
        override val parent: MusicParent? = null
        override val audioSessionId: Int = 0
        override fun resolveQueue(): RawQueue = RawQueue(listOf(song), listOf(0), 0)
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
        override fun removeSongs(songUids: Set<Music.UID>) {}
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

    private class MutablePlaybackSettings(
        override var replayGainPreAmp: ReplayGainPreAmp = ReplayGainPreAmp(0f, 0f),
        override var replayGainMode: ReplayGainMode = ReplayGainMode.OFF,
    ) : PlaybackSettings {
        override val barAction: ActionMode = ActionMode.NEXT
        override val headsetAutoplay: Boolean = false
        override val playInListWith: PlaySong = PlaySong.FromAll
        override val inParentPlaybackMode: PlaySong? = null
        override val keepShuffle: Boolean = false
        override val rewindWithPrev: Boolean = false
        override val pauseOnRepeat: Boolean = false
        override val rememberPause: Boolean = false
        override val exitOnTaskRemoval: Boolean = false
        override fun registerListener(listener: PlaybackSettings.Listener) {}
        override fun unregisterListener(listener: PlaybackSettings.Listener) {}
    }

    @Test
    fun trackPlaybackRecordDeduplicator_skipsDuplicateReadyRecordUnlessDurationNewlyResolved() {
        val deduplicator = ExoPlaybackStateHolder.TrackPlaybackRecordDeduplicator()

        // First transition with known duration -> record
        assertTrue(deduplicator.shouldRecord("vid1", mediaItemHash = 101, durationMs = 210_000L))
        // Subsequent STATE_READY for same item -> deduplicated
        assertFalse(deduplicator.shouldRecord("vid1", mediaItemHash = 101, durationMs = 210_000L))

        // Transition with initially unknown duration -> record once
        assertTrue(deduplicator.shouldRecord("vid2", mediaItemHash = 102, durationMs = 0L))
        // STATE_READY resolves positive duration -> allow single duration update
        assertTrue(deduplicator.shouldRecord("vid2", mediaItemHash = 102, durationMs = 195_000L))
        // Second STATE_READY (e.g., after pause/resume or seek) -> deduplicated
        assertFalse(deduplicator.shouldRecord("vid2", mediaItemHash = 102, durationMs = 195_000L))

        // Same videoId re-queued as distinct MediaItem instance -> allowed
        assertTrue(deduplicator.shouldRecord("vid2", mediaItemHash = 202, durationMs = 195_000L))

        // After reset() -> same item records again cleanly
        deduplicator.reset()
        assertTrue(deduplicator.shouldRecord("vid2", mediaItemHash = 202, durationMs = 195_000L))
    }

    @Test
    fun replayGainAudioProcessor_updatesVolatileGainWithoutFlushingAndScalesSamplesSafely() {
        val song = OnlineSong(
            OnlineTrack("rg1", "Test Song", "Artist", null, 180_000L, null),
            TestUri.parse("sounder://stream/rg1"),
        )
        val manager = PlaybackStateManagerImpl()
        val holder = SingleSongStateHolder(song)
        manager.registerStateHolder(holder)
        manager.ack(holder, StateAck.NewPlayback)

        val settings = MutablePlaybackSettings()
        val processor = ReplayGainAudioProcessor(manager, settings)

        val format = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        @Suppress("DEPRECATION")
        processor.flush()

        fun processSample(inputSample: Short): Short {
            val input = ByteBuffer.allocateDirect(2).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(inputSample)
                .apply { flip() }
            processor.queueInput(input)
            val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
            return out.getShort()
        }

        // Default gain = 1.0f -> pass-through without modification
        assertEquals(10_000.toShort(), processSample(10_000))

        // Attenuate via without-gain pre-amp (-6.0206 dB ~= 0.5x) without calling Main-thread flush()
        settings.replayGainPreAmp = ReplayGainPreAmp(with = 0f, without = -6.0206f)
        processor.onReplayGainSettingsChanged()
        val halved = processSample(10_000).toInt()
        assertTrue("Expected ~5000 after -6dB attenuation, got $halved", halved in 4990..5010)

        // Positive boost clamps cleanly at Short.MAX_VALUE / Short.MIN_VALUE
        settings.replayGainPreAmp = ReplayGainPreAmp(with = 0f, without = 12f)
        processor.onReplayGainSettingsChanged()
        assertEquals(Short.MAX_VALUE, processSample(20_000))
        assertEquals(Short.MIN_VALUE, processSample((-20_000).toShort()))
    }
}
