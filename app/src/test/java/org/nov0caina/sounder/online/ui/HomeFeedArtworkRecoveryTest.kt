package org.nov0caina.sounder.online.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.nov0caina.sounder.online.model.OnlineTrack

class HomeFeedArtworkRecoveryTest {

    private fun track(
        id: String = "local-uuid-1",
        title: String = "Midnight Echo",
        artist: String = "The Waves",
        artworkUrl: String? = null,
        localCoverPath: String? = null,
    ) = OnlineTrack(
        id = id,
        title = title,
        artist = artist,
        album = "Deleted Album",
        durationMs = 210_000L,
        artworkUrl = artworkUrl,
        localCoverPath = localCoverPath,
    )

    @Test
    fun sanitizeTrackArtwork_clearsDeadLocalUrisAndPreservesValidOnes() {
        val deadCoverProviderTrack = track(
            artworkUrl = "content://org.nov0caina.sounder.image.CoverProvider/covers/mcs%3Adead",
            localCoverPath = "/storage/emulated/0/Music/Deleted/cover.jpg",
        )
        val sanitizedDead = HomeFeedViewModel.sanitizeTrackArtwork(
            track = deadCoverProviderTrack,
            isLocalPathAvailable = { false },
            isArtworkUriAvailable = { false },
        )
        assertNull(sanitizedDead.artworkUrl)
        assertNull(sanitizedDead.localCoverPath)

        val validRemoteTrack = track(artworkUrl = "https://lh3.googleusercontent.com/cover.jpg")
        val sanitizedRemote = HomeFeedViewModel.sanitizeTrackArtwork(
            track = validRemoteTrack,
            isLocalPathAvailable = { false },
            isArtworkUriAvailable = { it.startsWith("https://") },
        )
        assertEquals("https://lh3.googleusercontent.com/cover.jpg", sanitizedRemote.artworkUrl)

        val mixedTrack = track(
            artworkUrl = "content://org.nov0caina.sounder.image.CoverProvider/covers/mcs%3Adead",
            localCoverPath = "/cache/covers/valid.jpg",
        )
        val sanitizedMixed = HomeFeedViewModel.sanitizeTrackArtwork(
            track = mixedTrack,
            isLocalPathAvailable = { it == "/cache/covers/valid.jpg" },
            isArtworkUriAvailable = { false },
        )
        assertNull(sanitizedMixed.artworkUrl)
        assertEquals("/cache/covers/valid.jpg", sanitizedMixed.localCoverPath)
    }

    @Test
    fun selectCatalogAndOnlineMatches_requireRemoteUrlAndStrictSongMatch() {
        val target = track(id = "uuid-local", title = "Sunset Boulevard", artist = "Luna Nova")
        val unrelated = track(
            id = "yt-999",
            title = "Different Track",
            artist = "Another Artist",
            artworkUrl = "https://lh3.googleusercontent.com/wrong.jpg",
        )
        val deadLocalCandidate = track(
            id = "uuid-local",
            title = "Sunset Boulevard",
            artist = "Luna Nova",
            artworkUrl = "content://org.nov0caina.sounder.image.CoverProvider/covers/mcs%3Adead",
        )
        val matched = track(
            id = "yt-123",
            title = "Sunset Boulevard (Official Audio)",
            artist = "Luna Nova",
            artworkUrl = "https://lh3.googleusercontent.com/right.jpg",
        )

        assertNull(HomeFeedViewModel.selectBestOnlineArtworkMatch(target, listOf(unrelated, deadLocalCandidate)))
        assertEquals(
            "https://lh3.googleusercontent.com/right.jpg",
            HomeFeedViewModel.selectBestOnlineArtworkMatch(target, listOf(unrelated, deadLocalCandidate, matched)),
        )
        assertEquals(
            "https://lh3.googleusercontent.com/right.jpg",
            HomeFeedViewModel.selectCatalogArtworkMatch(target, listOf(deadLocalCandidate, matched)),
        )
    }

    @Test
    fun collectTracksMissingArtwork_coversAllFourSurfacesAndDeduplicates() {
        val qaMissing = track(id = "qa1", title = "Song QA", artist = "Artist A")
        val qaValid = track(id = "qa2", title = "Song Valid", artist = "Artist A", artworkUrl = "https://ok/1.jpg")
        val qpMissing = track(id = "qp1", title = "Song QP", artist = "Artist B")
        val qpDupOfQa = track(id = "qp2", title = "song qa", artist = "artist a")
        val topTrendMissing = track(id = "tt1", title = "Song TopTrend", artist = "Artist C")
        val heroMissing = track(id = "hero1", title = "Song Hero", artist = "Artist D")

        val collected = HomeFeedViewModel.collectTracksMissingArtwork(
            quickAccess = listOf(qaMissing, qaValid),
            quickPicks = listOf(qpMissing, qpDupOfQa),
            topTrends = listOf(topTrendMissing),
            heroTrack = heroMissing,
        )

        assertEquals(
            listOf("Song QA", "Song QP", "Song TopTrend", "Song Hero"),
            collected.map { it.title },
        )
    }

    @Test
    fun attemptTracker_allowsRetryAfterTransientFailureOrOfflineCompletion() {
        val tracker = ArtworkLookupAttemptTracker()
        val key = "midnight echo|the waves"

        // First attempt starts
        assertTrue(tracker.tryBegin(key))
        // Duplicate concurrent attempt is deduplicated
        assertFalse(tracker.tryBegin(key))

        // Transient exception releases the key for retry
        tracker.onFailed(key)
        assertFalse(tracker.isTracked(key))
        assertTrue(tracker.tryBegin(key))

        // Empty result while offline also releases the key so reconnection retries
        tracker.onCompleted(key, resolved = false, isConnected = false)
        assertFalse(tracker.isTracked(key))
        assertTrue(tracker.tryBegin(key))

        // Completed while online (no match in catalog) stays tracked so we don't spam InnerTube
        tracker.onCompleted(key, resolved = false, isConnected = true)
        assertTrue(tracker.isTracked(key))
        assertFalse(tracker.tryBegin(key))
    }

    @Test
    fun onlineTrackAdapter_isTrackPrefixDetectsArtworkChangesOnPrefixRows() {
        val original = listOf(
            track(id = "t1", title = "One", artworkUrl = null),
            track(id = "t2", title = "Two", artworkUrl = "https://ok/2.jpg"),
        )
        val expandedSamePrefix = original + listOf(
            track(id = "t3", title = "Three", artworkUrl = "https://ok/3.jpg"),
        )
        val expandedWithRecoveredArtwork = listOf(
            track(id = "t1", title = "One", artworkUrl = "https://recovered/1.jpg"),
            track(id = "t2", title = "Two", artworkUrl = "https://ok/2.jpg"),
            track(id = "t3", title = "Three", artworkUrl = "https://ok/3.jpg"),
        )

        assertTrue(OnlineTrackAdapter.isTrackPrefix(original, expandedSamePrefix))
        assertFalse(OnlineTrackAdapter.isTrackPrefix(original, expandedWithRecoveredArtwork))
    }

    @Test
    fun heroSpotlightCoverBinding_rebindsWhenArtworkUrlOrLocalCoverChanges() {
        val missingCoverTrack = track(id = "hero-1", artworkUrl = null)
        val recoveredTrack = track(id = "hero-1", artworkUrl = "https://lh3.googleusercontent.com/hero.jpg")

        val initialKey = HeroSpotlightCoverBinding.coverKey(missingCoverTrack, localCoverFile = null)
        val recoveredKey = HeroSpotlightCoverBinding.coverKey(recoveredTrack, localCoverFile = null)

        assertEquals("placeholder", initialKey)
        assertEquals("url:https://lh3.googleusercontent.com/hero.jpg", recoveredKey)

        // Identical track + badge + cover key -> skip rebind
        assertTrue(
            HeroSpotlightCoverBinding.isSameHero(
                trackId = "hero-1",
                badgeResId = 42,
                coverKey = initialKey,
                lastTrackId = "hero-1",
                lastBadgeResId = 42,
                lastCoverKey = initialKey,
            )
        )
        // Same track + badge, but newly recovered artworkUrl -> MUST rebind
        assertFalse(
            HeroSpotlightCoverBinding.isSameHero(
                trackId = "hero-1",
                badgeResId = 42,
                coverKey = recoveredKey,
                lastTrackId = "hero-1",
                lastBadgeResId = 42,
                lastCoverKey = initialKey,
            )
        )
    }
}
