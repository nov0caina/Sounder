package org.nov0caina.sounder.image

import android.content.Context
import javax.inject.Inject
import javax.inject.Singleton
import org.nov0caina.sounder.util.NetworkUtil

/**
 * Centralized network eligibility gate for remote artist profile photo fetching.
 *
 * Currently permits fetching over any active network (Wi-Fi or cellular) and serves as the
 * single integration hook for a future global Offline Mode setting.
 */
@Singleton
open class ArtistCoverNetworkPolicy @Inject constructor() {
    internal var connectivityProvider: (Context) -> Boolean = { NetworkUtil.isConnected(it) }
    internal var offlineModeProvider: () -> Boolean = { false }

    open fun canFetchRemoteArtistCovers(context: Context): Boolean =
        canFetch(
            isConnected = connectivityProvider(context),
            isOfflineMode = offlineModeProvider(),
        )

    fun canFetch(
        isConnected: Boolean,
        isOfflineMode: Boolean = offlineModeProvider(),
    ): Boolean = !isOfflineMode && isConnected
}
