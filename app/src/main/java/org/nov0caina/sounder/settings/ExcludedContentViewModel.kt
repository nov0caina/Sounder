package org.nov0caina.sounder.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.nov0caina.sounder.online.db.ExcludedRecommendationEntity
import org.nov0caina.sounder.online.db.ExcludedRecommendationType
import org.nov0caina.sounder.online.exclusion.RecommendationExclusionManager

enum class ExcludedContentFilter {
    ALL,
    SONG,
    ALBUM,
    ARTIST,
}

data class ExcludedContentState(
    val allCount: Int = 0,
    val songCount: Int = 0,
    val albumCount: Int = 0,
    val artistCount: Int = 0,
    val activeFilter: ExcludedContentFilter = ExcludedContentFilter.ALL,
    val filteredItems: List<ExcludedRecommendationEntity> = emptyList(),
)

@HiltViewModel
class ExcludedContentViewModel @Inject constructor(
    private val exclusionManager: RecommendationExclusionManager,
) : ViewModel() {

    private val _activeFilter = MutableStateFlow(ExcludedContentFilter.ALL)

    val state: StateFlow<ExcludedContentState> =
        combine(exclusionManager.excludedItems, _activeFilter) { items, filter ->
            buildState(items, filter)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ExcludedContentState())

    fun setFilter(filter: ExcludedContentFilter) {
        _activeFilter.value = filter
    }

    fun restoreItem(entity: ExcludedRecommendationEntity) {
        viewModelScope.launch {
            exclusionManager.restore(entity.entryKey)
        }
    }

    fun reExcludeItem(entity: ExcludedRecommendationEntity) {
        viewModelScope.launch {
            exclusionManager.insertEntity(entity)
        }
    }

    fun restoreAll() {
        viewModelScope.launch {
            exclusionManager.clearAll()
        }
    }

    companion object {
        internal fun filterExcludedItems(
            items: List<ExcludedRecommendationEntity>,
            filter: ExcludedContentFilter,
        ): List<ExcludedRecommendationEntity> =
            when (filter) {
                ExcludedContentFilter.ALL -> items
                ExcludedContentFilter.SONG ->
                    items.filter { it.recommendationType == ExcludedRecommendationType.SONG }
                ExcludedContentFilter.ALBUM ->
                    items.filter { it.recommendationType == ExcludedRecommendationType.ALBUM }
                ExcludedContentFilter.ARTIST ->
                    items.filter { it.recommendationType == ExcludedRecommendationType.ARTIST }
            }

        internal fun buildState(
            items: List<ExcludedRecommendationEntity>,
            filter: ExcludedContentFilter,
        ): ExcludedContentState {
            var songs = 0
            var albums = 0
            var artists = 0
            for (item in items) {
                when (item.recommendationType) {
                    ExcludedRecommendationType.SONG -> songs++
                    ExcludedRecommendationType.ALBUM -> albums++
                    ExcludedRecommendationType.ARTIST -> artists++
                }
            }
            return ExcludedContentState(
                allCount = items.size,
                songCount = songs,
                albumCount = albums,
                artistCount = artists,
                activeFilter = filter,
                filteredItems = filterExcludedItems(items, filter),
            )
        }
    }
}
