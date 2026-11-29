package dev.videosub.ocr

/*
 * Ported from CapCap — https://github.com/notepower2k1/CapCap (Apache-2.0),
 * `app/ocr_processor.py`: `_is_blank_region`.
 *
 * Re-expressed in Kotlin: the technique, not the code. Attribution and the full licence notice
 * are in libs/ocr/THIRD-PARTY.md.
 */

/**
 * Decides whether a subtitle crop holds nothing worth recognising.
 *
 * The naive version — "too few bright pixels, so skip" — throws away exactly the frames a short-video
 * pipeline cannot afford to lose: a one-character interjection (嗯, 啊, 人), a single digit, a lone
 * glyph that lasts two frames. On a 1080p crop those captions are still 20-50 bright pixels, but on a
 * small crop they can be ten. Dropping them silently deletes a cue.
 *
 * The test therefore runs in two stages.
 *
 * 1. A *flat* test: an image with almost no gradient at all is sky, a wall, or a black frame, so it is
 *    blank whatever its brightness — but only when it is also either fully dark or mostly bright, so
 *    a dark frame with one lit line of text is not mistaken for empty.
 * 2. A *glyph guard*: below the flat test, only an image with essentially no bright pixel and no
 *    texture counts as blank. Anything with a single identifiable stroke survives to recognition.
 *
 * Both stages are calibrated on the source project's corpus and kept here as named constants so a
 * caller can see and, if needed, change the trade they encode.
 */
object BlankRegion {

    /** Grey level above which a pixel counts as potential caption text. */
    const val BRIGHT_LEVEL = 170

    /** Variance under which an image has no texture worth reading. */
    const val FLAT_VARIANCE = 10.0

    /** Above this fraction of bright pixels, a flat image is overexposed background, not a caption. */
    const val FLAT_BRIGHT_RATIO = 0.40

    /** One glyph of a small crop is at least this many bright pixels. */
    const val GLYPH_MIN_PIXELS = 20

    /** Any bright pixel at all above this fraction is a glyph candidate. */
    const val GLYPH_MIN_RATIO = 0.0001

    /** Variance under which a crop with no bright pixel is still blank. */
    const val EMPTY_VARIANCE = 25.0

    /** Bright-pixel count, bright-pixel fraction and Laplacian variance of one crop. */
    data class Metrics(val brightPixels: Int, val brightRatio: Float, val laplacianVariance: Float)

    fun metrics(crop: RgbImage): Metrics {
        val width = crop.width
        val height = crop.height
        val gray = IntArray(crop.pixels.size)
        var bright = 0
        for (i in gray.indices) {
            val p = crop.pixels[i]
            val y = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
            gray[i] = y
            if (y > BRIGHT_LEVEL) bright++
        }
        return Metrics(bright, bright.toFloat() / gray.size, laplacianVariance(gray, width, height))
    }

    fun isBlank(crop: RgbImage): Boolean = isBlank(metrics(crop))

    fun isBlank(metrics: Metrics): Boolean {
        val flat = metrics.laplacianVariance < FLAT_VARIANCE &&
            (metrics.brightPixels == 0 || metrics.brightRatio > FLAT_BRIGHT_RATIO)
        if (flat) return true
        if (metrics.brightRatio > GLYPH_MIN_RATIO || metrics.brightPixels >= GLYPH_MIN_PIXELS) return false
        return metrics.laplacianVariance < EMPTY_VARIANCE
    }

    /**
     * Population variance of the 4-neighbour Laplacian, `[[0,1,0],[1,-4,1],[0,1,0]]`, with
     * OpenCV's `BORDER_REFLECT_101` at the edges: 1-2-3-4 against 2-1-2-3, so a uniform border does
     * not invent an edge that the recognition step would then have to ignore.
     */
    private fun laplacianVariance(gray: IntArray, width: Int, height: Int): Float {
        if (width < 2 || height < 2) return 0f
        val n = gray.size
        var sum = 0.0
        var sumSquares = 0.0
        for (y in 0 until height) {
            val up = reflect101(y - 1, height) * width
            val down = reflect101(y + 1, height) * width
            val row = y * width
            for (x in 0 until width) {
                val centre = gray[row + x]
                val lap = gray[up + x] + gray[down + x] +
                    gray[row + reflect101(x - 1, width)] + gray[row + reflect101(x + 1, width)] -
                    4 * centre
                sum += lap
                sumSquares += lap.toDouble() * lap
            }
        }
        val mean = sum / n
        return (sumSquares / n - mean * mean).toFloat().coerceAtLeast(0f)
    }

    private fun reflect101(index: Int, size: Int): Int = when {
        index < 0 -> -index
        index >= size -> 2 * size - 2 - index
        else -> index
    }
}
