package dev.videosub.vi.detect

import android.content.Context
import dev.videosub.vi.pipeline.CueBox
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
 * Deliberately simple. It exists to give the review screen something to show and the OCR stage a
 * per-frame crop primitive; a richer detector replaces it by implementing [SubtitleDetector] and
 * nothing else changes.
 */
class RegionScanSubtitleDetector(private val context: Context) : SubtitleDetector {

    /**
     * The band the sparse pass settled on. The per-frame finder prefers boxes near it: a frame whose
     * only text-like region is scene content (a name tag, a phone screen) is rejected unless the
     * signal is strong, which is what keeps a caption that jumps to the top from being ignored.
     */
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
    ): SubtitleTimeline = withContext(Dispatchers.IO) {
        if (info.durationMs <= 0L) return@withContext SubtitleTimeline()
        val sampleCount = SAMPLE_FRAMES.coerceAtMost((info.durationMs / 2000L).toInt().coerceAtLeast(6))
        val observations = mutableListOf<CueBox>()
        val confidences = mutableListOf<Float>()
        val frames = mutableListOf<FrameSample>()
        var frameHeight = 0

        VideoFrameSource(context, info).use { source ->
            val times = source.sampleTimes(sampleCount)
            times.forEachIndexed { index, timeMs ->
                ensureActive()
                val frame = source.frameAt(timeMs, targetWidth = ANALYSIS_WIDTH)
                if (frame != null) {
                    val pixels = IntArray(frame.width * frame.height)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    if (frameHeight == 0) frameHeight = frame.height
                    if (frame.height == frameHeight) {
                        val searchTop = (frameHeight * BandScorer.SEARCH_TOP_FRACTION).toInt()
                        val scores = BandScorer.rowScores(
                            pixels = pixels,
                            width = frame.width,
                            height = frameHeight,
                            startRow = searchTop,
                            endRow = frameHeight,
                        )
                        val search = BandScorer.search(scores, frameHeight)
                        search.range?.let { rows ->
                            observations += CueBox(
                                timeMs = timeMs,
                                box = SubtitleBox(
                                    left = HORIZONTAL_MARGIN,
                                    right = 1f - HORIZONTAL_MARGIN,
                                    top = rows.first.toFloat() / frameHeight,
                                    bottom = (rows.last + 1).toFloat() / frameHeight,
                                ),
                            )
                            confidences += BandScorer.bandConfidence(scores, rows)
                            frames += FrameSample(pixels, frame.width, rows)
                        }
                    }
                    frame.recycle()
                }
                onProgress((index + 1).toFloat() / times.size.coerceAtLeast(1))
            }
        }

        if (observations.isEmpty() || frameHeight == 0) return@withContext SubtitleTimeline()

        val confidence = confidences.average().toFloat()
        val band = medianBand(observations, frames, frameHeight, confidence)
        priorBand = SubtitleBox.fromBand(band)
        SubtitleTimeline(
            tracks = buildTracks(observations, info.durationMs),
            fallbackBand = band,
            confidence = confidences.average().toFloat(),
        )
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

    private fun medianBand(
        observations: List<CueBox>,
        frames: List<FrameSample>,
        frameHeight: Int,
        confidence: Float,
    ): SubtitleBand {
        val tops = observations.map { it.box.top }.sorted()
        val bottoms = observations.map { it.box.bottom }.sorted()
        val top = tops[tops.size / 2]
        val bottom = bottoms[bottoms.size / 2]
        val rows = (top * frameHeight).toInt()..((bottom * frameHeight).toInt() - 1)
        val maskColor = dominantColor(frames, rows, frameHeight)
        return SubtitleBand(
            left = HORIZONTAL_MARGIN,
            right = 1f - HORIZONTAL_MARGIN,
            top = top,
            bottom = bottom.coerceAtLeast(top + 0.03f),
            maskColor = maskColor,
            confidence = confidence,
        ).clampToFrame()
    }

    private fun dominantColor(frames: List<FrameSample>, rows: IntRange, frameHeight: Int): Int {
        if (frames.isEmpty()) return SubtitleBand.DEFAULT_MASK_COLOR
        val width = frames.first().width
        val start = rows.first.coerceIn(0, frameHeight - 1) * width
        val end = (rows.last + 1).coerceIn(1, frameHeight) * width
        val combined = IntArray(width * (end - start).coerceAtLeast(1) * frames.size)
        var offset = 0
        for (frame in frames) {
            for (index in start until minOf(end, frame.pixels.size)) {
                if (offset < combined.size) combined[offset++] = frame.pixels[index]
            }
        }
        return BandScorer.dominantColor(combined, 0, offset)
    }

    private class FrameSample(val pixels: IntArray, val width: Int, val rows: IntRange)

    private companion object {
        const val SAMPLE_FRAMES = 40
        const val ANALYSIS_WIDTH = 360
        const val HORIZONTAL_MARGIN = 0.01f
        const val TRACK_OVERLAP = 0.6f
        const val PRIOR_OVERLAP = 0.2f
        const val OFF_BAND_PEAK = 0.45f
    }
}
