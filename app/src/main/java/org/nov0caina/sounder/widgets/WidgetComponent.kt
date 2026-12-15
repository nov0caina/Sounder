/*
 * Copyright (c) 2021 Auxio Project
 * WidgetComponent.kt is part of Auxio.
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
 
package org.nov0caina.sounder.widgets

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import coil3.request.ImageRequest
import coil3.request.transformations
import javax.inject.Inject
import org.nov0caina.sounder.R
import org.nov0caina.sounder.image.BitmapProvider
import org.nov0caina.sounder.image.ImageSettings
import org.nov0caina.sounder.image.coil.RoundedRectTransformation
import org.nov0caina.sounder.image.coil.SquareCropTransformation
import org.nov0caina.sounder.playback.state.PlaybackStateManager
import org.nov0caina.sounder.playback.state.Progression
import org.nov0caina.sounder.playback.state.QueueChange
import org.nov0caina.sounder.playback.state.RepeatMode
import org.nov0caina.sounder.ui.UISettings
import org.nov0caina.sounder.util.getDimenPixels
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A component that manages the "Now Playing" state. This is kept separate from the [WidgetProvider]
 * itself to prevent possible memory leaks and enable extension to more widgets in the future.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class WidgetComponent
private constructor(
    private val context: Context,
    private val imageSettings: ImageSettings,
    private val bitmapProvider: BitmapProvider,
    private val playbackManager: PlaybackStateManager,
    private val uiSettings: UISettings,
) : PlaybackStateManager.Listener, UISettings.Listener, ImageSettings.Listener {
    class Factory
    @Inject
    constructor(
        private val imageSettings: ImageSettings,
        private val bitmapProvider: BitmapProvider,
        private val playbackManager: PlaybackStateManager,
        private val uiSettings: UISettings,
    ) {
        fun create(context: Context) =
            WidgetComponent(context, imageSettings, bitmapProvider, playbackManager, uiSettings)
    }

    private val widgetProvider = WidgetProvider()
    private var lastSongUid: Music.UID? = null
    private var lastConfigKey: Int = 0
    private var cachedCoverBitmap: Bitmap? = null
    private var lastIsPlaying: Boolean? = null

    fun attach() {
        playbackManager.addListener(this)
        uiSettings.registerListener(this)
        imageSettings.registerListener(this)
    }

    /** Update [WidgetProvider] with the current playback state. */
    fun update() {
        if (WidgetUpdatePolicy.shouldSkipUpdate(WidgetProvider.hasActiveWidgets(context))) {
            clearCachedBitmap()
            return
        }

        val song = playbackManager.currentSong
        if (song == null) {
            clearCachedBitmap()
            lastIsPlaying = null
            L.d("No song, resetting widget")
            widgetProvider.update(context, uiSettings, null)
            return
        }

        // Note: Store these values here so they remain consistent once the bitmap is loaded.
        val isPlaying = playbackManager.progression.isPlaying
        lastIsPlaying = isPlaying
        val repeatMode = playbackManager.repeatMode
        val isShuffled = playbackManager.isShuffled
        val configKey =
            WidgetUpdatePolicy.computeConfigKey(
                forceSquareCovers = imageSettings.forceSquareCovers,
                roundMode = uiSettings.roundMode,
                sdkInt = Build.VERSION.SDK_INT,
            )

        val currentBitmap = cachedCoverBitmap
        if (
            WidgetUpdatePolicy.canReuseCachedBitmap(
                songUid = song.uid,
                cachedSongUid = lastSongUid,
                configKey = configKey,
                cachedConfigKey = lastConfigKey,
                hasLiveBitmap = currentBitmap != null && !currentBitmap.isRecycled,
            )
        ) {
            val state = PlaybackState(song, currentBitmap, isPlaying, repeatMode, isShuffled)
            widgetProvider.update(context, uiSettings, state)
            return
        }

        L.d("Updating widget with new playback state")
        bitmapProvider.load(
            song,
            object : BitmapProvider.Target {
                override fun onConfigRequest(builder: ImageRequest.Builder): ImageRequest.Builder {
                    val cornerRadius =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            // Android 12, always round the cover with the widget's inner radius
                            L.d("Using android 12 corner radius")
                            context.getDimenPixels(android.R.dimen.system_app_widget_inner_radius)
                        } else if (uiSettings.roundMode) {
                            // < Android 12, but the user still enabled round mode.
                            L.d("Using default corner radius")
                            context.getDimenPixels(R.dimen.m3_shape_corners_large)
                        } else {
                            // User did not enable round mode.
                            L.d("Using no corner radius")
                            0
                        }

                    val transformations = buildList {
                        if (imageSettings.forceSquareCovers) {
                            add(SquareCropTransformation.INSTANCE)
                        }
                        if (cornerRadius > 0) {
                            add(WidgetBitmapTransformation(15f))
                            add(RoundedRectTransformation(cornerRadius.toFloat()))
                        } else {
                            add(WidgetBitmapTransformation(3f))
                        }
                    }

                    return builder
                        .size(MAX_WIDGET_COVER_PX, MAX_WIDGET_COVER_PX)
                        .transformations(transformations)
                }

                override fun onCompleted(bitmap: Bitmap?) {
                    lastSongUid = song.uid
                    lastConfigKey = configKey
                    cachedCoverBitmap = bitmap
                    val state = PlaybackState(song, bitmap, isPlaying, repeatMode, isShuffled)
                    L.d("Bitmap loaded, uploading state $state")
                    widgetProvider.update(context, uiSettings, state)
                }
            },
        )
    }

    private fun clearCachedBitmap() {
        lastSongUid = null
        lastConfigKey = 0
        cachedCoverBitmap = null
    }

    /** Release this instance, preventing any further events from updating the widget instances. */
    fun release() {
        clearCachedBitmap()
        lastIsPlaying = null
        bitmapProvider.release()
        imageSettings.unregisterListener(this)
        playbackManager.removeListener(this)
        uiSettings.unregisterListener(this)
        if (WidgetProvider.hasActiveWidgets(context)) {
            widgetProvider.reset(context, uiSettings)
        }
    }

    // --- CALLBACKS ---

    // Respond to all major song or player changes that will affect the widget
    override fun onIndexMoved(index: Int) = update()

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        if (change.type == QueueChange.Type.SONG) {
            update()
        }
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) = update()

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) = update()

    override fun onProgressionChanged(progression: Progression) {
        if (WidgetUpdatePolicy.shouldRespondToProgression(lastIsPlaying, progression.isPlaying)) {
            update()
        }
    }

    override fun onRepeatModeChanged(repeatMode: RepeatMode) = update()

    // Respond to settings changes that will affect the widget
    override fun onRoundModeChanged() = update()

    override fun onImageSettingsChanged() = update()

    /**
     * A condensed form of the playback state that is safe to use in AppWidgets.
     *
     * @param song [PlaybackStateManager.currentSong]
     * @param cover A pre-loaded album cover [Bitmap] for [song].
     * @param cover A pre-loaded album cover [Bitmap] for [song], with rounded corners.
     * @param isPlaying [PlaybackStateManager.progression]
     * @param repeatMode [PlaybackStateManager.repeatMode]
     * @param isShuffled [PlaybackStateManager.isShuffled]
     */
    data class PlaybackState(
        val song: Song,
        val cover: Bitmap?,
        val isPlaying: Boolean,
        val repeatMode: RepeatMode,
        val isShuffled: Boolean,
    )

    internal companion object {
        const val MAX_WIDGET_COVER_PX = 512
    }
}

internal object WidgetUpdatePolicy {
    fun shouldSkipUpdate(hasActiveWidgets: Boolean): Boolean = !hasActiveWidgets

    fun shouldRespondToProgression(previousIsPlaying: Boolean?, currentIsPlaying: Boolean): Boolean =
        previousIsPlaying == null || previousIsPlaying != currentIsPlaying

    fun computeConfigKey(
        forceSquareCovers: Boolean,
        roundMode: Boolean,
        sdkInt: Int,
    ): Int =
        (if (forceSquareCovers) 1 else 0) or
            (if (roundMode) 2 else 0) or
            (if (sdkInt >= Build.VERSION_CODES.S) 4 else 0)

    fun <T> canReuseCachedBitmap(
        songUid: T?,
        cachedSongUid: T?,
        configKey: Int,
        cachedConfigKey: Int,
        hasLiveBitmap: Boolean,
    ): Boolean =
        hasLiveBitmap && songUid != null && songUid == cachedSongUid && configKey == cachedConfigKey
}
