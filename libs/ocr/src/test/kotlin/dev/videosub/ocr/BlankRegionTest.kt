package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlankRegionTest {

    @Test
    fun `a uniform image has no texture`() {
        val metrics = BlankRegion.metrics(TestFrames.image(64, 32, 0xFF303030.toInt()))
        assertEquals(0f, metrics.laplacianVariance)
        assertEquals(0, metrics.brightPixels)
    }

    @Test
    fun `the laplacian variance matches the analytic value on a single spike`() {
        // 3x3, all zero but the centre. The 4-neighbour Laplacian with BORDER_REFLECT_101 gives
        // -1020 at the centre and 510 at each edge centre; variance over 9 pixels is 218355.56.
        val pixels = IntArray(9) { 0xFF000000.toInt() }
        pixels[4] = 0xFFFFFFFF.toInt()
        val metrics = BlankRegion.metrics(RgbImage(3, 3, pixels))
        assertEquals(218355.56f, metrics.laplacianVariance, 1f)
    }

    @Test
    fun `flat sky is blank`() {
        assertTrue(BlankRegion.isBlank(TestFrames.image(160, 80, 0xFFC8C8C8.toInt())))
        // Near-uniform, as a real sky is after compression: a slow wash, a couple of levels apart.
        val sky = RgbImage(
            160,
            80,
            IntArray(160 * 80) { i -> if ((i % 160) / 16 % 2 == 0) 0xFFC8C8C8.toInt() else 0xFFCACACA.toInt() },
        )
        assertTrue(BlankRegion.isBlank(sky))
    }

    @Test
    fun `a black frame is blank`() {
        assertTrue(BlankRegion.isBlank(TestFrames.image(160, 80, 0xFF000000.toInt())))
    }

    @Test
    fun `a single glyph is kept`() {
        val crop = TestFrames.singleGlyph(160, 80, glyphPixels = 60)
        val metrics = BlankRegion.metrics(crop)
        assertTrue(metrics.brightPixels >= 20, "expected a real glyph, got ${metrics.brightPixels} bright pixels")
        assertFalse(BlankRegion.isBlank(metrics))
    }

    @Test
    fun `the glyph guard keeps a pixel-count caption and drops a four-pixel blob`() {
        // The guard's floor is 20 bright pixels. On the left, 24 pixels in a 640x400 crop: the ratio
        // is under 1e-4, the count is over the floor, and it is kept. On the right, a 4x4 blob is
        // under both floors and its texture dilutes to a variance of 21 in 256,000 pixels, so it is
        // blank — the honest boundary of the rule rather than a promise it cannot keep.
        val kept = BlankRegion.metrics(TestFrames.singleGlyph(640, 400, glyphPixels = 24))
        assertTrue(kept.brightRatio <= BlankRegion.GLYPH_MIN_RATIO)
        assertTrue(kept.brightPixels >= BlankRegion.GLYPH_MIN_PIXELS)
        assertFalse(BlankRegion.isBlank(kept))

        val dropped = BlankRegion.metrics(TestFrames.singleGlyph(640, 400, glyphPixels = 16))
        assertTrue(dropped.brightPixels < BlankRegion.GLYPH_MIN_PIXELS)
        assertTrue(dropped.laplacianVariance < BlankRegion.EMPTY_VARIANCE)
        assertTrue(BlankRegion.isBlank(dropped))
    }

    @Test
    fun `dark textured scenery is not blank`() {
        // No bright pixel at all, but the frame has texture: a recogniser would find no text, yet the
        // guard below the flat test must not call it empty on brightness alone.
        val busy = RgbImage(
            128,
            64,
            IntArray(128 * 64) { if ((it / 128 + it % 128) % 3 == 0) 0xFF404040.toInt() else 0xFF080808.toInt() },
        )
        val metrics = BlankRegion.metrics(busy)
        assertEquals(0, metrics.brightPixels)
        assertTrue(metrics.laplacianVariance >= BlankRegion.EMPTY_VARIANCE)
        assertFalse(BlankRegion.isBlank(metrics))
    }

    @Test
    fun `a dark flat frame is blank even with texture under the flat threshold`() {
        val almostFlat = RgbImage(128, 64, IntArray(128 * 64) { if (it % 61 == 0) 0xFF0A0A0A.toInt() else 0xFF050505.toInt() })
        val metrics = BlankRegion.metrics(almostFlat)
        assertTrue(metrics.brightPixels == 0)
        assertTrue(metrics.laplacianVariance < BlankRegion.EMPTY_VARIANCE)
        assertTrue(BlankRegion.isBlank(metrics))
    }

    @Test
    fun `a mostly bright textured frame is blank`() {
        // A lit wall with slow camera drift: bright everywhere and flat, which is background, not text.
        val wall = RgbImage(
            128,
            64,
            IntArray(128 * 64) { i ->
                if ((i % 128) / 16 % 2 == 0) 0xFFEDEDED.toInt() else 0xFFEFEFEF.toInt()
            },
        )
        val metrics = BlankRegion.metrics(wall)
        assertTrue(metrics.brightRatio > BlankRegion.FLAT_BRIGHT_RATIO)
        assertTrue(metrics.laplacianVariance < BlankRegion.FLAT_VARIANCE)
        assertTrue(BlankRegion.isBlank(metrics))
    }

    @Test
    fun `a tiny crop does not crash the laplacian`() {
        assertEquals(0f, BlankRegion.metrics(RgbImage(1, 1, intArrayOf(0xFF000000.toInt()))).laplacianVariance)
        val row = BlankRegion.metrics(TestFrames.image(8, 1, 0xFF000000.toInt()))
        assertEquals(0f, row.laplacianVariance)
    }
}
