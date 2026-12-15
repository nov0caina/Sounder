package org.nov0caina.sounder.image.coil

import coil3.size.Dimension
import coil3.size.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailResizeInterceptorTest {

    @Test
    fun `quantizePx maps pixel dimensions to 180 360 and 544 buckets`() {
        assertEquals(180, ThumbnailUrlQuantizer.quantizePx(1))
        assertEquals(180, ThumbnailUrlQuantizer.quantizePx(180))
        assertEquals(360, ThumbnailUrlQuantizer.quantizePx(181))
        assertEquals(360, ThumbnailUrlQuantizer.quantizePx(360))
        assertEquals(544, ThumbnailUrlQuantizer.quantizePx(361))
        assertEquals(544, ThumbnailUrlQuantizer.quantizePx(1200))
    }

    @Test
    fun `rewrites googleusercontent w-h suffix while preserving crop and quality flags`() {
        val raw = "https://lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj"
        val small = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
            raw,
            Size(Dimension.Pixels(120), Dimension.Pixels(120)),
        )
        val medium = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
            raw,
            Size(Dimension.Pixels(280), Dimension.Pixels(280)),
        )
        val large = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
            raw,
            Size(Dimension.Pixels(600), Dimension.Pixels(600)),
        )

        assertEquals("https://lh3.googleusercontent.com/abc123=w180-h180-l90-rj", small)
        assertEquals("https://lh3.googleusercontent.com/abc123=w360-h360-l90-rj", medium)
        assertEquals("https://lh3.googleusercontent.com/abc123=w544-h544-l90-rj", large)
    }

    @Test
    fun `rewrites ggpht s-size suffix to matching bucket`() {
        val raw = "https://yt3.ggpht.com/artist_avatar=s900-c-k-c0x00ffffff-no-rj"
        val rewritten = ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
            raw,
            Size(Dimension.Pixels(320), Dimension.Pixels(320)),
        )

        assertEquals(
            "https://yt3.ggpht.com/artist_avatar=s360-c-k-c0x00ffffff-no-rj",
            rewritten,
        )
    }

    @Test
    fun `leaves original size undefined dimensions and non-google urls unchanged`() {
        val googleRaw = "https://lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj"
        val nonGoogleRaw = "https://cdn-images.dzcdn.net/images/artist/abc/500x500-000000-80-0-0.jpg?w=500"

        assertEquals(googleRaw, ThumbnailUrlQuantizer.rewriteIfGoogleUrl(googleRaw, Size.ORIGINAL))
        assertEquals(
            googleRaw,
            ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
                googleRaw,
                Size(Dimension.Undefined, Dimension.Undefined),
            ),
        )
        assertEquals(
            nonGoogleRaw,
            ThumbnailUrlQuantizer.rewriteIfGoogleUrl(
                nonGoogleRaw,
                Size(Dimension.Pixels(140), Dimension.Pixels(140)),
            ),
        )
    }
}
