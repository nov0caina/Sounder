/*
 * Copyright (c) 2025 Auxio Project
 * MediaStore.kt is part of Auxio.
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
 
package org.oxycblt.musikr.fs.mediastore

import android.content.Context
import android.net.Uri
import android.provider.MediaStore as AOSPMediaStore
import androidx.core.database.getStringOrNull
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.oxycblt.musikr.fs.AddedMs
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.FS
import org.oxycblt.musikr.fs.FSUpdate
import org.oxycblt.musikr.fs.File
import org.oxycblt.musikr.fs.Location
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.path.MediaStorePathInterpreter
import org.oxycblt.musikr.fs.path.VolumeManager
import org.oxycblt.musikr.fs.saf.contentResolverSafe
import org.oxycblt.musikr.fs.saf.useQuery
import org.oxycblt.musikr.fs.track.LocationObserver
import org.oxycblt.musikr.util.tryAsyncWith

/**
 * MediaStore implementation of [FS] that queries the Android MediaStore database for audio files
 * and yields them as [File] instances.
 */
class MediaStore
private constructor(
    private val context: Context,
    private val volumeManager: VolumeManager,
    private val query: Query,
) : FS {
    private val pathInterpreterFactory = MediaStorePathInterpreter.Factory.from(volumeManager)

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun explore(files: Channel<File>): Deferred<Result<Unit>> = coroutineScope {
        tryAsyncWith(files, Dispatchers.IO) { channel ->
            val projection = BASE_PROJECTION + pathInterpreterFactory.projection
            val args = mutableListOf<String>()
            val exemptSelector =
                if (
                    query.exemptSounderSubpath &&
                        (query.excludeNonMusic || query.excludeShortAudio)
                ) {
                    val sounderPaths =
                        volumeManager.getVolumes().map { volume ->
                            Path(volume, Components.parseUnix("Music/Sounder"))
                        }
                    pathInterpreterFactory.createSelector(sounderPaths)
                } else {
                    null
                }
            var selector =
                MediaStoreAudioFilter.buildSqlSelection(
                    excludeNonMusic = query.excludeNonMusic,
                    excludeShortAudio = query.excludeShortAudio,
                    minDurationMs = query.minDurationMs,
                    exemptSqlClause = exemptSelector?.template,
                )
            if (exemptSelector != null) {
                args.addAll(exemptSelector.args)
            }

            // Handle include/exclude directories
            when (query.mode) {
                FilterMode.INCLUDE -> {
                    val pathsToFilter = if (query.filtered.isEmpty()) {
                        // By default, strictly scope to Music/Sounder across all available volumes
                        volumeManager.getVolumes().map { volume ->
                            Path(volume, Components.parseUnix("Music/Sounder"))
                        }
                    } else {
                        query.filtered.map { it.path }
                    }
                    val pathSelector = pathInterpreterFactory.createSelector(pathsToFilter)
                    if (pathSelector != null) {
                        selector += " AND (${pathSelector.template})"
                        args.addAll(pathSelector.args)
                    }
                }
                FilterMode.EXCLUDE -> {
                    val pathSelector =
                        pathInterpreterFactory.createSelector(query.filtered.map { it.path })
                    if (pathSelector != null) {
                        selector += " AND NOT (${pathSelector.template})"
                        args.addAll(pathSelector.args)
                    }
                }
            }

            context.contentResolverSafe.useQuery(
                AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selector,
                args.toTypedArray(),
            ) { cursor ->
                val pathInterpreter = pathInterpreterFactory.wrap(cursor)
                val idIndex = cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns._ID)
                val dataIndex = cursor.getColumnIndex(AOSPMediaStore.Audio.AudioColumns.DATA)
                val mimeTypeIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.MIME_TYPE)
                val sizeIndex = cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.SIZE)
                val dateAddedIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.DATE_ADDED)
                val dateModifiedIndex =
                    cursor.getColumnIndexOrThrow(AOSPMediaStore.Audio.AudioColumns.DATE_MODIFIED)

                while (cursor.moveToNext()) {
                    val path = pathInterpreter.extract() ?: continue
                    val dirComponents = path.directory.components
                    if (
                        query.excludeVoiceNotes &&
                            !MediaStoreAudioFilter.isSounderPath(dirComponents) &&
                            MediaStoreAudioFilter.isVoiceNoteOrRecorderPath(dirComponents.unixString)
                    ) {
                        continue
                    }
                    if (
                        query.excludeNonMusic &&
                            !MediaStoreAudioFilter.isSounderPath(dirComponents) &&
                            MediaStoreAudioFilter.isSystemTonePath(dirComponents.unixString)
                    ) {
                        continue
                    }

                    // Verify that the file physically exists on storage to avoid indexing ghost files
                    val rawDataPath =
                        if (dataIndex != -1) cursor.getStringOrNull(dataIndex) else null
                    val physicalExists =
                        if (rawDataPath != null) {
                            java.io.File(rawDataPath).exists()
                        } else {
                            val volComp = path.volume.components?.toString()
                            volComp == null ||
                                java.io.File("/$volComp", path.components.toString()).exists()
                        }
                    if (!physicalExists) {
                        continue
                    }

                    val id = cursor.getLong(idIndex)
                    val uri =
                        Uri.withAppendedPath(
                            AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id.toString(),
                        )

                    val mimeType = cursor.getStringOrNull(mimeTypeIndex) ?: "audio/*"
                    val size = cursor.getLong(sizeIndex)
                    val dateAdded = cursor.getLong(dateAddedIndex) * 1000 // Convert to milliseconds
                    val dateModified =
                        cursor.getLong(dateModifiedIndex) * 1000 // Convert to milliseconds

                    // Create file with empty deferred parent
                    val deviceFile =
                        File(
                            uri = uri,
                            path = path,
                            modifiedMs = dateModified,
                            mimeType = mimeType,
                            size = size,
                            addedMs = ForwardDateAdded(dateAdded),
                            parent = null,
                        )

                    channel.send(deviceFile)
                }
            }
        }
    }

    override fun track(): Flow<FSUpdate> = callbackFlow {
        val observer =
            LocationObserver(context, AOSPMediaStore.Audio.Media.EXTERNAL_CONTENT_URI) {
                trySend(FSUpdate.LocationChanged(null))
            }
        awaitClose { observer.release() }
    }

    data class Query(
        val mode: FilterMode,
        val filtered: List<Location.Unopened>,
        val excludeNonMusic: Boolean,
        val excludeVoiceNotes: Boolean = true,
        val excludeShortAudio: Boolean = true,
        val minDurationMs: Long = MediaStoreAudioFilter.DEFAULT_MIN_DURATION_MS,
        val exemptSounderSubpath: Boolean = false,
    )

    enum class FilterMode {
        INCLUDE,
        EXCLUDE,
    }

    private class ForwardDateAdded(val dateAdded: Long) : AddedMs {
        override suspend fun resolve() = dateAdded
    }

    companion object {
        fun from(context: Context, query: Query) =
            MediaStore(
                context = context,
                volumeManager = VolumeManager.from(context),
                query = query,
            )

        /** The base projection that works across all versions of android. */
        private val BASE_PROJECTION =
            arrayOf(
                AOSPMediaStore.Audio.AudioColumns._ID,
                AOSPMediaStore.Audio.AudioColumns.DATE_ADDED,
                AOSPMediaStore.Audio.AudioColumns.DATE_MODIFIED,
                AOSPMediaStore.Audio.AudioColumns.SIZE,
                AOSPMediaStore.Audio.AudioColumns.MIME_TYPE,
                AOSPMediaStore.Audio.AudioColumns.DATA,
            )
    }
}
