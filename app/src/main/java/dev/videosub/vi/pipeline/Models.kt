package dev.videosub.vi.pipeline

/**
 * Everything the pipeline stages exchange. These types are the only vocabulary shared between
 * packages: `ui` drives them, `detect`/`ocr`/`translate`/`render`/`data` implement them, and no
 * stage imports another stage.
 */

data class VideoInfo(
    val uri: String,
    val displayName: String?,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val frameRate: Float,
    val sizeBytes: Long,
    val mimeType: String?,
    val rotationDegrees: Int = 0,
) {
    val aspectRatio: Float
        get() = if (height > 0) width.toFloat() / height.toFloat() else 16f / 9f

    /** True when the container stores the frame a quarter turn away from how it is shown. */
    val isQuarterTurn: Boolean
        get() = rotationDegrees % 180 != 0

    /** Pixel dimensions as stored in the stream (pre-rotation). */
    val codedWidth: Int
        get() = if (isQuarterTurn) height else width

    val codedHeight: Int
        get() = if (isQuarterTurn) width else height

    val readableDuration: String
        get() {
            val totalSeconds = durationMs / 1000
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            return if (minutes >= 60) {
                "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds)
            } else {
                "%d:%02d".format(minutes, seconds)
            }
        }
}

/**
 * A subtitle region expressed as fractions of the frame, so the same band survives rotation and
 * export at a different resolution. [top] is measured from the top of the upright frame.
 */
data class SubtitleBand(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val maskColor: Int = DEFAULT_MASK_COLOR,
    val confidence: Float = 0f,
) {
    val heightFraction: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val widthFraction: Float
        get() = (right - left).coerceAtLeast(0f)

    fun clampToFrame(): SubtitleBand {
        val newLeft = left.coerceIn(0f, 1f)
        val newRight = right.coerceIn(0f, 1f)
        val newTop = top.coerceIn(0f, 1f)
        val newBottom = bottom.coerceIn(0f, 1f)
        if (newRight - newLeft < 0.05f || newBottom - newTop < 0.02f) return default()
        return copy(left = newLeft, right = newRight, top = newTop, bottom = newBottom)
    }

    companion object {
        const val DEFAULT_MASK_COLOR: Int = 0xFF000000.toInt()
        /** Height bounds from the phase-1 brief: 8% to 40% of the frame. */
        const val MIN_HEIGHT_FRACTION: Float = 0.08f
        const val MAX_HEIGHT_FRACTION: Float = 0.40f

        fun default(): SubtitleBand = SubtitleBand(
            left = 0.02f,
            top = 1f - MAX_HEIGHT_FRACTION - 0.02f,
            right = 0.98f,
            bottom = 0.98f,
        )

        fun band(top: Float, bottom: Float): SubtitleBand =
            SubtitleBand(left = 0.02f, top = top, right = 0.98f, bottom = bottom)
    }
}

/**
 * A rectangle in frame fractions. Burned-in captions move between cues and sometimes during one, so
 * the box is sampled every time the picture is looked at (see [CueBox]) rather than fixed per video.
 */
data class SubtitleBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val centerY: Float
        get() = (top + bottom) / 2f

    fun clampToFrame(): SubtitleBox = SubtitleBox(
        left = left.coerceIn(0f, 1f),
        right = right.coerceIn(0f, 1f),
        top = top.coerceIn(0f, 1f),
        bottom = bottom.coerceIn(0f, 1f),
    ).let { if (it.width < 0.05f || it.height < 0.02f) default() else it }

    /** Vertical overlap relative to the shorter box; 1 means one fully contains the other. */
    fun verticalOverlap(other: SubtitleBox): Float {
        val overlap = minOf(bottom, other.bottom) - maxOf(top, other.top)
        val shorter = minOf(height, other.height).coerceAtLeast(0.0001f)
        return (overlap / shorter).coerceIn(0f, 1f)
    }

    fun toBand(maskColor: Int = SubtitleBand.DEFAULT_MASK_COLOR): SubtitleBand =
        SubtitleBand(left, top, right, bottom, maskColor)

    companion object {
        fun default(): SubtitleBox = SubtitleBand.default().let {
            SubtitleBox(it.left, it.top, it.right, it.bottom)
        }

        fun fromBand(band: SubtitleBand): SubtitleBox =
            SubtitleBox(band.left, band.top, band.right, band.bottom)
    }
}

/** One observation of where the caption was at [timeMs]. */
data class CueBox(val timeMs: Long, val box: SubtitleBox)

/**
 * One timed subtitle line: the recognised source text and, once translated, the Vietnamese, plus
 * where the original text sat while the cue was on screen.
 */
data class Cue(
    val startMs: Long,
    val endMs: Long,
    val sourceText: String,
    val translatedText: String? = null,
    val boxes: List<CueBox> = emptyList(),
) {
    val durationMs: Long
        get() = endMs - startMs

    fun displayText(): String = translatedText?.takeIf { it.isNotBlank() } ?: sourceText

    fun isActiveAt(positionMs: Long): Boolean = positionMs >= startMs && positionMs < endMs

    /** The caption box at [timeMs], holding the nearest earlier observation. */
    fun boxAt(timeMs: Long): SubtitleBox? = lastBoxAtOrBefore(boxes, timeMs)
}

/** A run of observations that belong together: the caption did not jump. */
data class SubtitleTrack(
    val startMs: Long,
    val endMs: Long,
    val boxes: List<CueBox>,
) {
    fun boxAt(timeMs: Long): SubtitleBox? = lastBoxAtOrBefore(boxes, timeMs)
}

/**
 * What the detector found across the video: caption tracks over time (the primary truth for the
 * renderer), a fallback band for moments nothing was found, and a confidence for the UI.
 */
data class SubtitleTimeline(
    val tracks: List<SubtitleTrack> = emptyList(),
    val fallbackBand: SubtitleBand? = null,
    val confidence: Float = 0f,
    /**
     * True when [tracks] are complete cue segments — each one is a caption that was on screen for a
     * stretch of time — rather than sparse observations from a band scan. The OCR stage reads one
     * frame per track when this is true, and falls back to its own frame scan when it is not.
     */
    val cueTracks: Boolean = false,
    /** Frames the detector actually decoded for this timeline, for the run's timing breakdown. */
    val analyzedFrames: Int = 0,
) {
    fun boxAt(timeMs: Long): SubtitleBox? = tracks
        .firstOrNull { timeMs >= it.startMs && timeMs < it.endMs }
        ?.boxAt(timeMs)

    /** Every box observed inside a cue's window, so the renderer can follow it frame by frame. */
    fun boxesIn(startMs: Long, endMs: Long): List<CueBox> = tracks
        .flatMap { it.boxes }
        .filter { it.timeMs in startMs..endMs }
        .sortedBy { it.timeMs }
}

private fun lastBoxAtOrBefore(boxes: List<CueBox>, timeMs: Long): SubtitleBox? {
    if (boxes.isEmpty()) return null
    var candidate: CueBox? = null
    for (entry in boxes) {
        if (entry.timeMs <= timeMs) candidate = entry else break
    }
    return (candidate ?: boxes.first()).box
}

enum class PipelineStage {
    ANALYZING,
    READING_SUBTITLES,
    TRANSLATING,
    RENDERING,
}

/** Weight of each stage in the single percentage the UI shows, summing to 100. */
enum class StageWeight(val stage: PipelineStage, val span: Int) {
    ANALYZING(PipelineStage.ANALYZING, 8),
    READING_SUBTITLES(PipelineStage.READING_SUBTITLES, 40),
    TRANSLATING(PipelineStage.TRANSLATING, 16),
    RENDERING(PipelineStage.RENDERING, 36);

    companion object {
        fun startPercent(stage: PipelineStage): Int {
            var offset = 0
            for (weight in entries) {
                if (weight.stage == stage) return offset
                offset += weight.span
            }
            return offset
        }

        fun overall(stage: PipelineStage, stageFraction: Float): Int {
            val weight = entries.first { it.stage == stage }
            val clamped = stageFraction.coerceIn(0f, 1f)
            return (startPercent(stage) + weight.span * clamped).toInt().coerceIn(0, 100)
        }
    }
}

data class StageProgress(
    val stage: PipelineStage,
    val percent: Int,
    val detail: String? = null,
)

enum class MaskStyle { SOLID, BLUR }

data class RenderRequest(
    val info: VideoInfo,
    val band: SubtitleBand,
    val cues: List<Cue>,
    val maskStyle: MaskStyle,
    val outputDirectory: String,
)

data class RenderedVideo(
    val filePath: String,
    val durationMs: Long,
    val sizeBytes: Long,
)

data class PublishedVideo(
    val uri: String,
    val displayName: String,
    val sizeBytes: Long,
)

/**
 * Wall clock for one stage of a run. The person feels the sum, so the app shows the parts: where a
 * minute went is a fact, not a guess.
 *
 * @property label `probe`, `preview`, `detect`, `ocr`, `translate` or `render`.
 * @property frames frames decoded for this stage, 0 for stages that do not decode video.
 */
data class StageTiming(
    val label: String,
    val elapsedMs: Long,
    val frames: Int = 0,
)

/** The outcome of a full run: what was read, what it became, and where it was saved. */
data class ProcessResult(
    val info: VideoInfo,
    val band: SubtitleBand,
    val cues: List<Cue>,
    val rendered: RenderedVideo,
    val published: PublishedVideo,
    val timings: List<StageTiming> = emptyList(),
    /** The recogniser that actually read this run's crops, never a guess and never silent. */
    val ocrEngine: String = "",
)
