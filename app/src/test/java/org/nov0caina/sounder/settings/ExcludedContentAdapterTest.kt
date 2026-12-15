package org.nov0caina.sounder.settings

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.nov0caina.sounder.online.db.ExcludedRecommendationType

class ExcludedContentAdapterTest {

    @Test
    fun shapeCache_reusesCachedInstancesPerCategoryAndRadius() {
        val cache = ExcludedContentShapeCache()

        val artistShape1 = cache.resolve(ExcludedRecommendationType.ARTIST, 12f)
        val artistShape2 = cache.resolve(ExcludedRecommendationType.ARTIST, 24f)
        assertSame(artistShape1, artistShape2)

        val songShape1 = cache.resolve(ExcludedRecommendationType.SONG, 16f)
        val albumShape1 = cache.resolve(ExcludedRecommendationType.ALBUM, 16f)
        assertSame(songShape1, albumShape1)

        val songShapeDifferentRadius = cache.resolve(ExcludedRecommendationType.SONG, 24f)
        assertNotSame(songShape1, songShapeDifferentRadius)
    }
}
