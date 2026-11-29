package dev.videosub.vi.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the scoring on synthetic frames: a flat background plus either glyph-like speckle or
 * shapes that only look busy from a distance. The speckle pattern varies by row and column the way
 * real strokes do, which is what the dark-outline rule keys on.
 */
class BandScorerTest {

    private val width = 240
    private val height = 400

    @Test
    fun `finds a band where text rows are`() {
        val frame = syntheticFrame(300, 330)
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        val band = BandScorer.pickBand(scores, height)

        assertNotNull(band)
        assertTrue("band starts at ${band!!.first}", band.first in 265..305)
        assertTrue("band ends at ${band.last}", band.last in 325..355)
        val fraction = (band.last - band.first + 1).toFloat() / height
        assertTrue("height $fraction", fraction >= 0.08f - 0.005f)
        assertTrue("height $fraction", fraction <= 0.40f + 0.005f)
    }

    @Test
    fun `two stacked lines become one band`() {
        val frame = IntArray(width * height) { BACKGROUND }
        for (y in 300 until 316) paintRow(frame, y)
        for (y in 322 until 338) paintRow(frame, y)
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        val band = BandScorer.pickBand(scores, height)

        assertNotNull(band)
        assertTrue("band ${band!!.first}..${band.last}", band.first <= 302)
        assertTrue("band ${band.first}..${band.last}", band.last >= 336)
    }

    @Test
    fun `a flat frame has no band`() {
        val frame = IntArray(width * height) { BACKGROUND }
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        assertNull(BandScorer.pickBand(scores, height))
    }

    @Test
    fun `a solid bar is not mistaken for text`() {
        val frame = IntArray(width * height) { BACKGROUND }
        for (y in 300 until 340) {
            for (x in 40 until 200) frame[y * width + x] = BRIGHT
        }
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        assertNull(BandScorer.pickBand(scores, height))
    }

    @Test
    fun `a smooth gradient produces no band`() {
        val frame = IntArray(width * height) { index ->
            val shade = (40 + (index / width) * 100 / height).coerceIn(0, 255)
            (0xFF shl 24) or (shade shl 16) or (shade shl 8) or shade
        }
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        assertNull(BandScorer.pickBand(scores, height))
    }

    @Test
    fun `detected band height is clamped to the brief's range`() {
        val frame = syntheticFrame(340, 352)
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        val band = BandScorer.pickBand(scores, height)
        assertNotNull(band)
        val rows = band!!.last - band.first + 1
        assertTrue("rows=$rows", rows >= (height * 0.08f).toInt() - 1)
        assertTrue("rows=$rows", rows <= (height * 0.40f).toInt() + 1)
    }

    @Test
    fun `search reports why nothing was found`() {
        val frame = IntArray(width * height) { BACKGROUND }
        val scores = BandScorer.rowScores(frame, width, height, 220, height)
        val search = BandScorer.search(scores, height)
        assertNull(search.range)
        assertTrue(search.peak < 0.15f)
    }

    @Test
    fun `a lone bright dot above the search area is ignored`() {
        val frame = IntArray(width * height) { BACKGROUND }
        for (y in 100 until 130) paintRow(frame, y)
        val scores = BandScorer.rowScores(frame, width, height, (height * 0.40f).toInt(), height)
        assertNull(BandScorer.pickBand(scores, height))
    }

    @Test
    fun `aggregation averages the frames`() {
        val merged = BandScorer.aggregate(listOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f)))
        assertEquals(0.5f, merged[0], 0.0001f)
        assertEquals(0.5f, merged[1], 0.0001f)
        assertEquals(0f, merged[2], 0.0001f)
    }

    @Test
    fun `dominant colour is the median of the region, ignoring bright text`() {
        val pixels = IntArray(1000) { 0xFF101010.toInt() }
        for (index in 0 until 200) pixels[index] = 0xFFFFFFFF.toInt()
        assertEquals(0x101010 or (0xFF shl 24), BandScorer.dominantColor(pixels, 0, pixels.size))
    }

    private fun paintRow(frame: IntArray, y: Int) {
        for (x in 30 until width - 30) {
            if ((x * 31 + y * 17) % 7 < 3) frame[y * width + x] = BRIGHT
        }
    }

    private fun syntheticFrame(top: Int, bottom: Int): IntArray {
        val frame = IntArray(width * height) { BACKGROUND }
        for (y in top until bottom) paintRow(frame, y)
        return frame
    }

    private companion object {
        const val BACKGROUND = 0xFF1A1A1A.toInt()
        const val BRIGHT = 0xFFF2F2F2.toInt()
    }
}
