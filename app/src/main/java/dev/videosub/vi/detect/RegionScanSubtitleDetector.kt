package dev.videosub.vi.detect

import android.content.Context
import dev.videosub.vi.pipeline.CueBox
import dev.videosub.vi.pipeline.DominantBand
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleDetector
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.SubtitleTrack
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * First-generation detector: it samples frames across the video, scores rows with [BandScorer] and
 * reports where text was at each sample. Observations that overlap vertically become one track, so a
 * caption that stays put for a while is one track and a caption that jumps starts another.
 *
 * Memory is the constraint that matters here: frames are decoded one at a time at 360 px wide, the
 * pixels are dropped as soon as their rows are scored, and only a per-channel histogram survives.
 * Holding 40 full frame buffers would be ~37 MB on a 576×1024 video and far more on a 4K one, which
 * is enough to be killed during analysis on a mid-range phone.
 */
class RegionScanSubtitleDetector(
    private val context: Context,
    private val onNote: (String) -> Unit = {},
) : SubtitleDetector {

    @Volatile
    private var priorBand: SubtitleBox? = null

    private val finder = TextBoxFinder { pixels, width, height ->
        val searchTop = (height * BandScorer.SEARCH_TOP_FRACTION).toInt()
        val scores = BandScorer.rowScores(pixels, width, height, searchTop, height)
        val search = BandScorer.search(scores, height)
        search.range?.let { rows ->
            val box = SubtitleBox(
                left = HORIZONTAL_MARGIN,
                right = 1f - HORIZONTAL_MARGIN,
                top = rows.first.toFloat() / height,
                bottom = (rows.last + 1).toFloat() / height,
            ).clampToFrame()
            val prior = priorBand
            val awayFromPrior = prior != null && box.verticalOverlap(prior) < PRIOR_OVERLAP
            if (awayFromPrior && search.peak < OFF_BAND_PEAK) null else box
        }
    }

    override fun boxFinder(): TextBoxFinder = finder

    override suspend fun detect(
        info: VideoInfo,
        onProgress: (Float) -> Unit,
        preview: Boolean,
    ): SubtitleTimeline = withContext(Dispatchers.IO) {
        if (info.durationMs <= 0L) return@withContext SubtitleTimeline()
        onNote("detect: opening retriever for ${info.width}x${info.height}, ${info.durationMs} ms")

        val sampleCount = if (preview) {
            PREVIEW_FRAMES.coerceAtMost((info.durationMs / 2000L).toInt().coerceAtLeast(MIN_PREVIEW_SAMPLES))
        } else {
            SAMPLE_FRAMES.coerceAtMost((info.durationMs / 2000L).toInt().coerceAtLeast(6))
        }
        val analysisWidth = if (preview) PREVIEW_WIDTH else ANALYSIS_WIDTH
        onNote("detect: " + if (preview) "preview scan, $sampleCount samples at $analysisWidth px" else "band scan")
        var sampleTimesRead = 0
        val observations = mutableListOf<CueBox>()
        val confidences = mutableListOf<Float>()
        val histogram = IntArray(HISTOGRAM_SIZE)
        var histogramTotal = 0
        var frameHeight = 0

        VideoFrameSource(context, info).use { source ->
            val times = source.sampleTimes(sampleCount)
            times.forEachIndexed { index, timeMs ->
                ensureActive()
                if (index == 0) onNote("detect: decoding first frame at ${timeMs} ms")
                val frame = source.frameAt(timeMs, targetWidth = analysisWidth)
                if (frame != null) {
                    try {
                        if (frameHeight == 0) frameHeight = frame.height
                        if (frame.height == frameHeight) {
                            val width = frame.width
                            val height = frame.height
                            val pixels = IntArray(width * height)
                            frame.getPixels(pixels, 0, width, 0, 0, width, height)
                            val searchTop = (height * BandScorer.SEARCH_TOP_FRACTION).toInt()
                            val scores = BandScorer.rowScores(pixels, width, height, searchTop, height)
                            val search = BandScorer.search(scores, height)
                            search.range?.let { rows ->
                                observations += CueBox(
                                    timeMs = timeMs,
                                    box = SubtitleBox(
                                        left = HORIZONTAL_MARGIN,
                                        right = 1f - HORIZONTAL_MARGIN,
                                        top = rows.first.toFloat() / height,
                                        bottom = (rows.last + 1).toFloat() / height,
                                    ),
                                )
                                confidences += BandScorer.bandConfidence(scores, rows)
                                histogramTotal += accumulateHistogram(histogram, pixels, width, rows.first, rows.last)
                            }
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                onProgress((index + 1).toFloat() / times.size.coerceAtLeast(1))

                // The review screen only needs where the captions roughly are. Once three samples in a
                // row agree, the remaining decodes buy nothing, and the person is waiting.
                if (preview && observations.size >= STABLE_PREVIEW_SAMPLES &&
                    scheduleStable(observations, STABLE_PREVIEW_SAMPLES)
                ) {
                    onNote("detect: preview stopped after ${index + 1}/$sampleCount samples, band is stable")
                    sampleTimesRead = index + 1
                    return@use
                }
            }
        }
        onNote("detect: ${observations.size}/$sampleTimesRead frames had a caption band")

        if (observations.isEmpty() || frameHeight == 0) {
            return@withContext SubtitleTimeline(analyzedFrames = sampleTimesRead)
        }

        val confidence = confidences.average().toFloat()
        // A sticker, handle or channel bug is tracked as readily as the caption. Keep the band that
        // holds the most screen time and drop the furniture before OCR and the renderer see it.
        val tracks = buildTracks(observations, info.durationMs)
        val kept = DominantBand.select(tracks)
        val keptBoxes = kept.flatMap { track -> track.boxes }
        if (kept.size != tracks.size) {
            onNote("detect: kept ${kept.size} of ${tracks.size} tracks, dropped ${tracks.size - kept.size} outside the caption band")
        }
        val band = medianBand(keptBoxes, histogram, histogramTotal, frameHeight, confidence)
        priorBand = SubtitleBox.fromBand(band)
        onNote(
            "detect: band ${"%.3f".format(band.top)}..${"%.3f".format(band.bottom)} " +
                "confidence ${"%.3f".format(confidence)}",
        )
        SubtitleTimeline(
            tracks = kept,
            fallbackBand = band,
            confidence = confidence,
            cueTracks = false,
            analyzedFrames = sampleTimesRead,
        )
    }

    /** True when the last [count] observations agree on where the caption is. */
    private fun scheduleStable(observations: List<CueBox>, count: Int): Boolean {
        if (observations.size < count) return false
        val recent = observations.takeLast(count)
        val first = recent.first().box
        return recent.all { entry ->
            entry.box.verticalOverlap(first) >= STABLE_PREVIEW_OVERLAP &&
                kotlin.math.abs(entry.box.top - first.top) <= STABLE_PREVIEW_DRIFT &&
                kotlin.math.abs(entry.box.bottom - first.bottom) <= STABLE_PREVIEW_DRIFT
        }
    }

    private fun buildTracks(observations: List<CueBox>, durationMs: Long): List<SubtitleTrack> {
        val halfInterval = (durationMs / observations.size.coerceAtLeast(1) / 2).coerceAtLeast(1)
        val groups = mutableListOf<MutableList<CueBox>>()
        for (observation in observations.sortedBy { it.timeMs }) {
            val current = groups.lastOrNull()
            val previous = current?.lastOrNull()
            if (previous != null && previous.box.verticalOverlap(observation.box) >= TRACK_OVERLAP) {
                current += observation
            } else {
                groups += mutableListOf(observation)
            }
        }
        return groups.map { group ->
            SubtitleTrack(
                startMs = (group.first().timeMs - halfInterval).coerceAtLeast(0),
                endMs = group.last().timeMs + halfInterval,
                boxes = group.toList(),
            )
        }
    }

    /** Adds the caption rows of one frame to the shared histogram; returns the pixels added. */
    private fun accumulateHistogram(
        histogram: IntArray,
        pixels: IntArray,
        width: Int,
        rowStart: Int,
        rowEnd: Int,
    ): Int {
        var added = 0
        for (y in rowStart..rowEnd) {
            val offset = y * width
            for (x in 0 until width) {
                val pixel = pixels[offset + x]
                if ((pixel ushr 24) < 16) continue
                histogram[(pixel shr 16) and 0xFF]++
                histogram[256 + ((pixel shr 8) and 0xFF)]++
                histogram[512 + (pixel and 0xFF)]++
                added++
            }
        }
        return added
    }

    private fun medianBand(
        observations: List<CueBox>,
        histogram: IntArray,
        histogramTotal: Int,
        frameHeight: Int,
        confidence: Float,
    ): SubtitleBand {
        val tops = observations.map { it.box.top }.sorted()
        val bottoms = observations.map { it.box.bottom }.sorted()
        val top = tops[tops.size / 2]
        val bottom = bottoms[bottoms.size / 2]
        return SubtitleBand(
            left = HORIZONTAL_MARGIN,
            right = 1f - HORIZONTAL_MARGIN,
            top = top,
            bottom = bottom.coerceAtLeast(top + 0.03f),
            maskColor = medianColor(histogram, histogramTotal),
            confidence = confidence,
        ).clampToFrame()
    }

    private fun medianColor(histogram: IntArray, total: Int): Int {
        if (total <= 0) return SubtitleBand.DEFAULT_MASK_COLOR
        fun median(offset: Int): Int {
            val target = total / 2
            var running = 0
            for (value in 0..255) {
                running += histogram[offset + value]
                if (running > target) return value
            }
            return 0
        }
        return (0xFF shl 24) or (median(0) shl 16) or (median(256) shl 8) or median(512)
    }

    private companion object {
        const val SAMPLE_FRAMES = 40
        const val ANALYSIS_WIDTH = 360

        /** The review screen's scan: few, small frames, and it stops as soon as the band settles. */
        const val PREVIEW_FRAMES = 24
        const val PREVIEW_WIDTH = 288
        const val MIN_PREVIEW_SAMPLES = 8
        const val STABLE_PREVIEW_SAMPLES = 3
        const val STABLE_PREVIEW_OVERLAP = 0.9f
        const val STABLE_PREVIEW_DRIFT = 0.015f
        const val HORIZONTAL_MARGIN = 0.01f
        const val TRACK_OVERLAP = 0.6f
        const val PRIOR_OVERLAP = 0.2f
        const val OFF_BAND_PEAK = 0.45f
        const val HISTOGRAM_SIZE = 3 * 256
    }
}
