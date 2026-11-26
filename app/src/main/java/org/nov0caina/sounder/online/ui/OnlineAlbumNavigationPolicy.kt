package org.nov0caina.sounder.online.ui

import org.nov0caina.sounder.R

/**
 * Decides whether tapping the artist attribution inside [OnlineAlbumFragment] should pop back
 * cleanly to an immediately preceding [OnlineArtistFragment] instead of pushing a duplicate
 * artist destination onto the back stack.
 */
internal fun shouldPopToPreviousArtist(
    previousDestinationId: Int?,
    previousArtistId: String?,
    previousArtistName: String?,
    targetArtistId: String?,
    targetArtistName: String?,
    onlineArtistDestinationId: Int = R.id.online_artist_fragment,
): Boolean {
    if (previousDestinationId != onlineArtistDestinationId) return false

    val normalizedPrevId = previousArtistId?.trim().orEmpty()
    val normalizedTargetId = targetArtistId?.trim().orEmpty()
    if (normalizedPrevId.isNotEmpty() && normalizedTargetId.isNotEmpty()) {
        return normalizedPrevId == normalizedTargetId
    }

    val normalizedPrevName = previousArtistName?.trim()?.lowercase().orEmpty()
    val normalizedTargetName = targetArtistName?.trim()?.lowercase().orEmpty()
    return normalizedPrevName.isNotEmpty() && normalizedPrevName == normalizedTargetName
}
