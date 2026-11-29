package dev.videosub.vi.detect

import kotlin.math.abs

/**
 * Pure scoring for "does this row of pixels look like burned-in subtitle glyphs?".
 *
 * Burned-in subtitles are overwhelmingly bright glyphs on a dark outline, drawn over arbitrary
 * footage. The primary score is therefore the density of pixels that are bright *and* sit within two
 * rows of a dark pixel at the same column: glyph interiors and their outline qualify, flat plates,
 * gradients and gap all score nothing. Long bright runs (a solid bar or a letterbox edge) are
 * suppressed, because glyph strokes are short. Horizontal gradient density is kept as a tie-breaker.
 *
 * Nothing here touches Android, so it is exercised directly by JVM tests and by an offline probe on
 * real extracted frames.
 */
object BandScorer {

    /**
     * The whole frame is searched: captions normally sit at the bottom, but a video can put them at
     * the top for a stretch, and the scoring is what tells glyphs apart from footage.
     */
    const val SEARCH_TOP_FRACTION = 0.02f

    private const val BRIGHT_THRESHOLD = 195
    private const val DARK_THRESHOLD = 70
    private const val OUTLINE_RADIUS = 2
    private const val OUTLINE_DENSITY_SATURATION = 0.10f
    private const val EDGE_DENSITY_SATURATION = 0.18f
    private const val LONG_RUN_FRACTION = 0.32f
    private const val LONG_RUN_PENALTY = 0.05f
    private const val TRANSITIONS_FOR_FULL_STRUCTURE = 4f

    private const val MIN_PEAK_SCORE = 0.15f
    private const val MEDIAN_GATE_FACTOR = 2.0f
    private const val MEDIAN_GATE_MARGIN = 0.03f

    fun luma(pixel: Int): Float {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    /** Per-row text-likeness for rows in [startRow, endRow). Scores are 0..1. */
    fun rowScores(
        pixels: IntArray,
        width: Int,
        height: Int,
        startRow: Int = 0,
        endRow: Int = height,
    ): FloatArray {
        require(width > 0 && height > 0) { "frame must have positive dimensions" }
        require(pixels.size >= width * height) { "pixel buffer smaller than $width x $height" }
        val from = startRow.coerceIn(0, height)
        val to = endRow.coerceIn(from, height)
        val scores = FloatArray(height)
        if (width < 8 || to <= from) return scores

        val brightness = FloatArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) brightness[rowOffset + x] = luma(pixels[rowOffset + x])
        }

        for (y in from until to) {
            val rowOffset = y * width
            val top = (y - OUTLINE_RADIUS).coerceAtLeast(0)
            val bottom = (y + OUTLINE_RADIUS).coerceAtMost(height - 1)

            var outlinePixels = 0
            var edges = 0
            var transitions = 0
            var longestBrightRun = 0
            var currentBrightRun = 0
            var previousBright = false

            for (x in 0 until width) {
                val value = brightness[rowOffset + x]
                val bright = value > BRIGHT_THRESHOLD

                if (bright) {
                    var darkNearby = false
                    for (sampleRow in top..bottom) {
                        if (sampleRow == y) continue
                        if (brightness[sampleRow * width + x] < DARK_THRESHOLD) {
                            darkNearby = true
                            break
                        }
                    }
                    if (darkNearby) outlinePixels++
                    currentBrightRun++
                    if (currentBrightRun > longestBrightRun) longestBrightRun = currentBrightRun
                } else {
                    currentBrightRun = 0
                }

                if (bright != previousBright) {
                    transitions++
                    previousBright = bright
                }
                if (x > 0 && abs(value - brightness[rowOffset + x - 1]) > EDGE_THRESHOLD) edges++
            }

            val outlineDensity = outlinePixels.toFloat() / width
            val structure = if (longestBrightRun > width * LONG_RUN_FRACTION) {
                LONG_RUN_PENALTY
            } else {
                (transitions / TRANSITIONS_FOR_FULL_STRUCTURE).coerceIn(0f, 1f)
            }
            val outlineScore = (outlineDensity / OUTLINE_DENSITY_SATURATION).coerceIn(0f, 1f)
            val edgeScore = (edges.toFloat() / width / EDGE_DENSITY_SATURATION).coerceIn(0f, 1f)
            scores[y] = 0.85f * outlineScore * structure + 0.15f * edgeScore
        }
        return scores
    }

    /** Element-wise mean of per-frame score profiles. */
    fun aggregate(frames: List<FloatArray>): FloatArray {
        if (frames.isEmpty()) return FloatArray(0)
        val height = frames.minOf { it.size }
        val aggregate = FloatArray(height)
        for (frame in frames) {
            for (y in 0 until height) aggregate[y] += frame[y]
        }
        for (y in 0 until height) aggregate[y] /= frames.size.toFloat()
        return aggregate
    }

    fun smoothed(scores: FloatArray, radius: Int = 2): FloatArray {
        if (radius <= 0) return scores.copyOf()
        val smoothed = FloatArray(scores.size)
        for (y in scores.indices) {
            var sum = 0f
            var count = 0
            for (offset in -radius..radius) {
                val index = y + offset
                if (index in scores.indices) {
                    sum += scores[index]
                    count++
                }
            }
            smoothed[y] = sum / count
        }
        return smoothed
    }

    data class BandSearch(
        val range: IntRange?,
        val peak: Float,
        val median: Float,
        val thresholdReached: Boolean,
    )

    /**
     * The densest contiguous text band in the search area, clamped to
     * [minHeightFraction]..[maxHeightFraction] of the frame height.
     *
     * The peak row sets the centre; the band grows through neighbouring rows that stay above a
     * fraction of the peak, closing gaps smaller than 2% of the frame so a two-line cue becomes one
     * band. A band must also stand clear of the frame's median row score, so busy footage with no
     * captions reports "nothing found" instead of producing garbage cues.
     */
    fun pickBand(
        scores: FloatArray,
        frameHeight: Int,
        searchTopFraction: Float = SEARCH_TOP_FRACTION,
        minHeightFraction: Float = 0.08f,
        maxHeightFraction: Float = 0.40f,
    ): IntRange? = search(scores, frameHeight, searchTopFraction, minHeightFraction, maxHeightFraction).range

    fun search(
        scores: FloatArray,
        frameHeight: Int,
        searchTopFraction: Float = SEARCH_TOP_FRACTION,
        minHeightFraction: Float = 0.08f,
        maxHeightFraction: Float = 0.40f,
    ): BandSearch {
        if (scores.isEmpty() || frameHeight <= 0) {
            return BandSearch(null, 0f, 0f, false)
        }
        val searchTop = (frameHeight * searchTopFraction).toInt().coerceIn(0, frameHeight - 1)
        val profile = smoothed(scores)

        var peakRow = -1
        var peak = 0f
        for (y in searchTop until minOf(frameHeight, profile.size)) {
            if (profile[y] > peak) {
                peak = profile[y]
                peakRow = y
            }
        }
        val median = median(profile, searchTop, minOf(frameHeight, profile.size))
        val thresholdReached = peak >= MIN_PEAK_SCORE && peak >= median * MEDIAN_GATE_FACTOR + MEDIAN_GATE_MARGIN
        if (peakRow < 0 || !thresholdReached) {
            return BandSearch(null, peak, median, thresholdReached)
        }

        val threshold = (peak * 0.32f).coerceAtLeast(MIN_PEAK_SCORE * 0.6f)
        val active = BooleanArray(profile.size) { profile[it] >= threshold }
        closeGaps(active, profile.size, gap = (frameHeight * 0.02f).toInt())
        active[peakRow] = true

        var top = peakRow
        var bottom = peakRow
        while (top - 1 >= searchTop && active[top - 1]) top--
        while (bottom + 1 < profile.size && active[bottom + 1]) bottom++

        val minHeight = (frameHeight * minHeightFraction).toInt().coerceAtLeast(4)
        val maxHeight = (frameHeight * maxHeightFraction).toInt().coerceAtLeast(minHeight)
        var height = bottom - top + 1
        if (height < minHeight) {
            val centre = (top + bottom) / 2
            top = centre - minHeight / 2
            height = minHeight
        }
        if (height > maxHeight) {
            val centre = (top + bottom) / 2
            top = centre - maxHeight / 2
            height = maxHeight
        }
        top = top.coerceIn(0, (frameHeight - height).coerceAtLeast(0))
        bottom = (top + height - 1).coerceAtMost(frameHeight - 1)
        if (bottom - top + 1 < minHeight) return BandSearch(null, peak, median, thresholdReached)
        return BandSearch(top..bottom, peak, median, thresholdReached)
    }

    private fun median(scores: FloatArray, from: Int, to: Int): Float {
        if (to <= from) return 0f
        val slice = FloatArray(to - from) { scores[from + it] }
        slice.sort()
        return slice[slice.size / 2]
    }

    private fun closeGaps(active: BooleanArray, height: Int, gap: Int) {
        if (gap <= 0) return
        var y = 0
        while (y < height) {
            if (active[y]) {
                y++
                continue
            }
            val gapStart = y
            while (y < height && !active[y]) y++
            val gapEnd = y
            val before = gapStart > 0 && active[gapStart - 1]
            val after = gapEnd < height && active[gapEnd]
            if (before && after && gapEnd - gapStart <= gap) {
                for (index in gapStart until gapEnd) active[index] = true
            }
        }
    }

    fun bandConfidence(scores: FloatArray, range: IntRange): Float {
        if (scores.isEmpty()) return 0f
        val from = range.first.coerceIn(0, scores.size - 1)
        val to = range.last.coerceIn(from, scores.size - 1)
        var sum = 0f
        for (y in from..to) sum += scores[y]
        return (sum / (to - from + 1)).coerceIn(0f, 1f)
    }

    /** Median colour of a packed-ARGB region: robust to bright text over a dark plate. */
    fun dominantColor(pixels: IntArray, regionStart: Int, regionEndExclusive: Int): Int {
        if (regionEndExclusive <= regionStart) return 0xFF000000.toInt()
        val reds = IntArray(256)
        val greens = IntArray(256)
        val blues = IntArray(256)
        var count = 0
        for (index in regionStart until minOf(regionEndExclusive, pixels.size)) {
            val pixel = pixels[index]
            if ((pixel ushr 24) < 16) continue
            reds[(pixel shr 16) and 0xFF]++
            greens[(pixel shr 8) and 0xFF]++
            blues[pixel and 0xFF]++
            count++
        }
        if (count == 0) return 0xFF000000.toInt()
        fun median(histogram: IntArray): Int {
            val target = count / 2
            var running = 0
            for (value in 0..255) {
                running += histogram[value]
                if (running > target) return value
            }
            return 0
        }
        return (0xFF shl 24) or (median(reds) shl 16) or (median(greens) shl 8) or median(blues)
    }

    private const val EDGE_THRESHOLD = 28
}
