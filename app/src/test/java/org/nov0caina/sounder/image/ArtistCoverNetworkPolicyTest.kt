package org.nov0caina.sounder.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistCoverNetworkPolicyTest {

    @Test
    fun canFetch_permitsAnyConnectedNetworkUnlessOfflineModeIsEnabled() {
        val policy = ArtistCoverNetworkPolicy()

        // Any active internet connection (Wi-Fi or cellular) is allowed today
        assertTrue(policy.canFetch(isConnected = true, isOfflineMode = false))

        // Disconnected device is denied
        assertFalse(policy.canFetch(isConnected = false, isOfflineMode = false))

        // Future global Offline Mode disables remote fetches even when connected
        assertFalse(policy.canFetch(isConnected = true, isOfflineMode = true))

        policy.offlineModeProvider = { true }
        assertFalse(policy.canFetch(isConnected = true))
    }
}
