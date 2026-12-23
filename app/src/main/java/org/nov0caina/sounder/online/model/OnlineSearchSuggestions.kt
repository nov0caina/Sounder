package org.nov0caina.sounder.online.model

/**
 * Single text segment in a predictive search suggestion, preserving bold emphasis returned by
 * InnerTube's `searchSuggestionRenderer`.
 */
data class SearchSuggestionRun(
    val text: String,
    val isBold: Boolean = false,
)

/**
 * Predicted text query returned by online search suggestions.
 */
data class SearchQuerySuggestion(
    val query: String,
    val runs: List<SearchSuggestionRun> = emptyList(),
)

/**
 * Direct music entity shortcut returned alongside predictive text queries.
 */
sealed interface OnlineSearchSuggestionEntity {
    val stableId: String

    data class Artist(val artist: OnlineArtistSummary) : OnlineSearchSuggestionEntity {
        override val stableId: String = "artist:${artist.id}"
    }

    data class Song(val track: OnlineTrack) : OnlineSearchSuggestionEntity {
        override val stableId: String = "song:${track.id}"
    }

    data class Album(val album: OnlineAlbumSummary) : OnlineSearchSuggestionEntity {
        override val stableId: String = "album:${album.id}"
    }
}

/**
 * Composite payload of predictive text completions and filtered direct music entity shortcuts.
 */
data class OnlineSearchSuggestions(
    val queries: List<SearchQuerySuggestion> = emptyList(),
    val entities: List<OnlineSearchSuggestionEntity> = emptyList(),
) {
    val isEmpty: Boolean
        get() = queries.isEmpty() && entities.isEmpty()

    companion object {
        val EMPTY = OnlineSearchSuggestions()
    }
}
