package dev.videosub.detect

/** Pixel rectangle in frame coordinates; right/bottom exclusive. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** One text line found in a single frame. */
data class TextBlock(val box: Box, val score: Float)

/** A subtitle visible over a stretch of time; its position may move. */
data class TimedBox(val timeMs: Long, val box: Box)

data class CueTrack(
    val startMs: Long,
    val endMs: Long,
    /** Sampled boxes, ascending time — the mask and the text placement follow these. */
    val boxes: List<TimedBox>,
    /** Union of boxes, padded, for OCR cropping. */
    val stableBox: Box,
) {
    val durationMs: Long get() = endMs - startMs
}

data class TrackerConfig(
    val sampleFps: Int = 4,
    val minCueMs: Long = 300,
    val maxGapMs: Long = 200,
    val minBoxWidthPx: Int = 24,
    val minBoxHeightPx: Int = 10,
    val motionTolerancePx: Int = 48,
    val maxLinesPerCue: Int = 3,
    /** Luma above which a pixel can be glyph body. */
    val brightLuma: Int = 195,
    /** Luma below which a pixel counts as outline/background. */
    val darkLuma: Int = 70,
    /** A bright pixel joins the text mask when a dark pixel is within this radius (rows and columns). */
    val outlineRadiusPx: Int = 2,
    /** Minimum horizontal+vertical luma step for a pixel to count as an edge. */
    val edgeThreshold: Int = 45,
    /** Blocks scoring below this are dropped before cue association. */
    val minScore: Float = 0.34f,
    /** Frames arriving closer together than 1/sampleFps (with 20% slack) are skipped. */
    val throttleToSampleFps: Boolean = true,
    /** A region whose content has not changed for this long is treated as a graphic and suppressed. */
    val staticSuppressMs: Long = 6000,
    /** Cell size of the static-content map. */
    val staticCellPx: Int = 16,
    /** A region whose text mask is present in this share of all frames is treated as an overlay. */
    val staticPresenceRatio: Float = 0.85f,
    /** Frames needed before [staticPresenceRatio] is applied. */
    val staticMinFrames: Int = 24,
    /** Two stacked lines belong to one cue when the gap is below this many line heights. */
    val lineMergeRatios: Float = 1.5f,
    /** Mean absolute grid-signature difference (0..255) below which two blocks show the same text. */
    val contentTolerance: Float = 26f,
    /** Padding added around [CueTrack.stableBox], as a share of the box height. */
    val stableBoxPaddingRatio: Float = 0.18f,
)

/** What the tracker saw in the last frame it analysed. */
data class FrameStats(
    val timeMs: Long,
    /** False when the frame was skipped by the sample-rate throttle. */
    val analyzed: Boolean,
    /** Text blocks that survived scoring and static suppression. */
    val blocks: List<TextBlock>,
    /** Blocks found before suppression, including logo/overlay candidates. */
    val candidateBlocks: Int,
    /** Blocks dropped because their region is static. */
    val suppressedBlocks: Int,
    val textPixels: Int,
) {
    val bestScore: Float get() = blocks.maxOfOrNull { it.score } ?: 0f
    val subtitleLike: Boolean get() = blocks.isNotEmpty()

    companion object {
        val EMPTY = FrameStats(0L, false, emptyList(), 0, 0, 0)
    }
}

/** Whole-stream view, for the "no readable subtitles found" message. */
data class SessionStats(
    val framesSeen: Long,
    val framesAnalyzed: Long,
    val framesWithText: Long,
    val cuesEmitted: Int,
    val meanBestScore: Float,
) {
    /** Share of analysed frames that carried at least one subtitle-like block. */
    val textFrameRatio: Float
        get() = if (framesAnalyzed == 0L) 0f else framesWithText.toFloat() / framesAnalyzed
}

/**
 * Box shown at [timeMs]: the last sampled box at or before it (the sampler runs at
 * [TrackerConfig.sampleFps], so boxes are up to one sample interval stale).
 */
fun CueTrack.boxAt(timeMs: Long): Box {
    if (boxes.isEmpty()) return stableBox
    if (timeMs <= boxes[0].timeMs) return boxes[0].box
    for (i in boxes.indices.reversed()) {
        if (boxes[i].timeMs <= timeMs) return boxes[i].box
    }
    return boxes[boxes.size - 1].box
}
