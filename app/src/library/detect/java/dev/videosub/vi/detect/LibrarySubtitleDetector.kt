package dev.videosub.vi.detect

import android.content.Context
import dev.videosub.detect.Box
import dev.videosub.detect.CueTrack
import dev.videosub.detect.SubtitleTracker
import dev.videosub.detect.TrackerConfig
import dev.videosub.vi.pipeline.CueBox
import dev.videosub.vi.pipeline.InputLimits
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleDetector
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.SubtitleTrack
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The `libs/detect` tracker as a [SubtitleDetector]: it samples frames at the same cadence the OCR
 * stage reads them, feeds packed ARGB pixels to [SubtitleTracker], and turns the cue tracks it
 * emits into the app's fraction-of-frame vocabulary.
 *
 * The tracker follows a moving caption and suppresses logos and static watermarks, which is what
 * the built-in row scan cannot do. Its cue boxes *are* the per-frame truth for OCR: this adapter
 * deliberately reports no [TextBoxFinder], so the OCR stage reads boxes from the timeline instead of
 * guessing a second time on every frame.
 *
 * The review screen's preview scan stays on the row scan ([RegionScanSubtitleDetector]): that pass
 * is sparse (frames seconds apart), and the tracker's continuity and static suppression are built
 * for a dense stream.
 */
class LibrarySubtitleDetector(
    private val context: Context,
    private val lowRamDevice: () -> Boolean,
    private val onNote: (String) -> Unit = {},
) : SubtitleDetector {

    private val previewDetector = RegionScanSubtitleDetector(context, onNote)

    override fun boxFinder(): TextBoxFinder = TextBoxFinder { _, _, _ -> null }

    override suspend fun detect(
        info: VideoInfo,
        onProgress: (Float) -> Unit,
        preview: Boolean,
    ): SubtitleTimeline {
        if (preview) return previewDetector.detect(info, onProgress, preview = true)
        return withContext(Dispatchers.IO) { scan(info, onProgress) }
    }

    private suspend fun scan(info: VideoInfo, onProgress: (Float) -> Unit): SubtitleTimeline {
        if (info.durationMs <= 0L) return SubtitleTimeline()

        val plan = InputLimits.samplePlan(info.durationMs, lowRamDevice())
        val intervalMs = (1000.0 / plan.fps).roundToLong().coerceAtLeast(1L)
        val durationSeconds = info.durationMs / 1000.0
        val sampleCount = minOf(plan.maxSamples, (durationSeconds * plan.fps).toInt() + 1)
            .coerceAtLeast(1)
        val analysisWidth = InputLimits.detectionWidth(lowRamDevice())
        onNote("detect: library scan, $sampleCount samples at ${"%.2f".format(plan.fps)} fps, " +
            "analysis width $analysisWidth")

        val tracker = SubtitleTracker(
            TrackerConfig(
                sampleFps = plan.fps.roundToInt().coerceIn(1, 8),
                // The loop below already samples at that cadence; the tracker's own throttle would
                // only drop frames it was told to expect.
                throttleToSampleFps = false,
            ),
        )
        val cues = ArrayList<CueTrack>()
        var frameWidth = 0
        var frameHeight = 0
        var pixels = IntArray(0)

        VideoFrameSource(context, info).use { source ->
            for (index in 0 until sampleCount) {
                currentCoroutineContext().ensureActive()
                val timeMs = minOf(info.durationMs, intervalMs / 2 + index * intervalMs)
                val frame = source.frameAt(timeMs, targetWidth = analysisWidth)
                if (frame != null) {
                    try {
                        if (frameWidth == 0) {
                            frameWidth = frame.width
                            frameHeight = frame.height
                            pixels = IntArray(frameWidth * frameHeight)
                        }
                        if (frame.width == frameWidth && frame.height == frameHeight) {
                            frame.getPixels(pixels, 0, frameWidth, 0, 0, frameWidth, frameHeight)
                            cues += tracker.accept(pixels, frameWidth, frameHeight, timeMs)
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                onProgress((index + 1).toFloat() / sampleCount)
            }
        }
        cues += tracker.finish()

        val session = tracker.session()
        onNote(
            "detect: library found ${session.cuesEmitted} cues in ${session.framesAnalyzed}/" +
                "${session.framesSeen} frames, text frames ${"%.2f".format(session.textFrameRatio)}, " +
                "best score ${"%.2f".format(session.meanBestScore)}",
        )
        if (cues.isEmpty() || frameWidth <= 0 || frameHeight <= 0) return SubtitleTimeline()

        return timeline(cues, frameWidth, frameHeight, session.textFrameRatio, session)
    }

    private fun timeline(
        cues: List<CueTrack>,
        width: Int,
        height: Int,
        confidence: Float,
        session: dev.videosub.detect.SessionStats,
    ): SubtitleTimeline {
        fun normalized(box: Box): SubtitleBox = SubtitleBox(
            left = box.left.toFloat() / width,
            top = box.top.toFloat() / height,
            right = box.right.toFloat() / width,
            bottom = box.bottom.toFloat() / height,
        ).clampToFrame()

        val tracks = cues.map { cue ->
            SubtitleTrack(
                startMs = cue.startMs,
                endMs = cue.endMs,
                boxes = cue.boxes.map { sample -> CueBox(sample.timeMs, normalized(sample.box)) },
            )
        }
        return SubtitleTimeline(
            tracks = tracks,
            fallbackBand = medianBand(cues, width, height, confidence),
            confidence = confidence,
            // These tracks are complete cue windows, so OCR reads one frame per cue instead of
            // scanning every sampled frame again.
            cueTracks = true,
            analyzedFrames = session.framesAnalyzed.toInt(),
        )
    }

    /** The band the review screen starts from: the median caption position over the whole video. */
    private fun medianBand(
        cues: List<CueTrack>,
        width: Int,
        height: Int,
        confidence: Float,
    ): SubtitleBand {
        val tops = cues.map { it.stableBox.top }.sorted()
        val bottoms = cues.map { it.stableBox.bottom }.sorted()
        val middle = cues.size / 2
        val top = tops[middle].toFloat() / height
        val bottom = bottoms[middle].toFloat() / height
        return SubtitleBand(
            left = 0.02f,
            top = top,
            right = 0.98f,
            bottom = bottom.coerceAtLeast(top + SubtitleBand.MIN_HEIGHT_FRACTION),
            confidence = confidence,
        ).clampToFrame()
    }
}
