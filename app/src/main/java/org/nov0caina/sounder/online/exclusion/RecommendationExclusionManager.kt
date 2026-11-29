package org.nov0caina.sounder.online.exclusion

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.nov0caina.sounder.online.db.ExcludedRecommendationDao
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.model.OnlineAlbumSummary
import org.nov0caina.sounder.online.model.OnlineArtistSummary
import org.nov0caina.sounder.online.model.OnlineTrack

/**
 * Application-scoped manager exposing reactive excluded recommendation items, the compiled
 * [RecommendationExclusionFilter], and atomic toggle/restore/undo operations backed by Room.
 */
@Singleton
class RecommendationExclusionManager @Inject constructor(
    private val dao: ExcludedRecommendationDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val excludedItems: StateFlow<List<ExcludedRecommendationEntity>> =
        dao.observeAll()
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val filter: StateFlow<RecommendationExclusionFilter> =
        excludedItems
            .map { RecommendationExclusionFilter(it) }
            .stateIn(scope, SharingStarted.Eagerly, RecommendationExclusionFilter.EMPTY)

    val count: StateFlow<Int> =
        excludedItems
            .map { it.size }
            .stateIn(scope, SharingStarted.Eagerly, 0)

    suspend fun excludeTrack(track: OnlineTrack): ExcludedRecommendationEntity {
        val entity = ExcludedRecommendationEntity.fromTrack(track)
        dao.insert(entity)
        return entity
    }

    suspend fun excludeAlbum(album: OnlineAlbumSummary): ExcludedRecommendationEntity {
        val entity = ExcludedRecommendationEntity.fromAlbum(album)
        dao.insert(entity)
        return entity
    }

    suspend fun excludeArtist(artist: OnlineArtistSummary): ExcludedRecommendationEntity {
        val entity = ExcludedRecommendationEntity.fromArtist(artist)
        dao.insert(entity)
        return entity
    }

    suspend fun restore(entryKey: String) {
        dao.deleteByKey(entryKey)
    }

    suspend fun insertEntity(entity: ExcludedRecommendationEntity) {
        dao.insert(entity)
    }

    suspend fun clearAll() {
        dao.clearAll()
    }

    suspend fun toggleTrackExclusion(track: OnlineTrack): Pair<Boolean, ExcludedRecommendationEntity> {
        val existing = filter.value.findDirectSongExclusion(track)
        return if (existing != null) {
            dao.deleteByKey(existing.entryKey)
            false to existing
        } else {
            val entity = ExcludedRecommendationEntity.fromTrack(track)
            dao.insert(entity)
            true to entity
        }
    }

    suspend fun toggleAlbumExclusion(
        album: OnlineAlbumSummary,
    ): Pair<Boolean, ExcludedRecommendationEntity> {
        val existing = filter.value.findDirectAlbumExclusion(album)
        return if (existing != null) {
            dao.deleteByKey(existing.entryKey)
            false to existing
        } else {
            val entity = ExcludedRecommendationEntity.fromAlbum(album)
            dao.insert(entity)
            true to entity
        }
    }

    suspend fun toggleArtistExclusion(
        artist: OnlineArtistSummary,
    ): Pair<Boolean, ExcludedRecommendationEntity> {
        val existing = filter.value.findDirectArtistExclusion(artist)
        return if (existing != null) {
            dao.deleteByKey(existing.entryKey)
            false to existing
        } else {
            val entity = ExcludedRecommendationEntity.fromArtist(artist)
            dao.insert(entity)
            true to entity
        }
    }

    fun toggleTrackExclusionAsync(
        track: OnlineTrack,
        onComplete: (Boolean, ExcludedRecommendationEntity) -> Unit,
    ) {
        scope.launch {
            val result = toggleTrackExclusion(track)
            withContext(Dispatchers.Main) {
                onComplete(result.first, result.second)
            }
        }
    }

    fun toggleAlbumExclusionAsync(
        album: OnlineAlbumSummary,
        onComplete: (Boolean, ExcludedRecommendationEntity) -> Unit,
    ) {
        scope.launch {
            val result = toggleAlbumExclusion(album)
            withContext(Dispatchers.Main) {
                onComplete(result.first, result.second)
            }
        }
    }

    fun toggleArtistExclusionAsync(
        artist: OnlineArtistSummary,
        onComplete: (Boolean, ExcludedRecommendationEntity) -> Unit,
    ) {
        scope.launch {
            val result = toggleArtistExclusion(artist)
            withContext(Dispatchers.Main) {
                onComplete(result.first, result.second)
            }
        }
    }

    fun revertToggleAsync(wasExcludedNow: Boolean, entity: ExcludedRecommendationEntity) {
        scope.launch {
            if (wasExcludedNow) {
                dao.deleteByKey(entity.entryKey)
            } else {
                dao.insert(entity)
            }
        }
    }
}
