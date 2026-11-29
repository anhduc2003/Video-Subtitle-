package dev.videosub.vi.ui

import android.graphics.Bitmap
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.PipelineStage
import dev.videosub.vi.pipeline.ProcessResult
import dev.videosub.vi.pipeline.SubtitleBand
import dev.videosub.vi.pipeline.VideoInfo

/** The four states of the one flow: pick -> review -> process -> result. */
sealed interface ScreenState {

    data object Picking : ScreenState

    data class Preparing(val name: String? = null) : ScreenState

    data class Review(
        val info: VideoInfo,
        val preview: Bitmap?,
        val band: SubtitleBand?,
        val detecting: Boolean,
        val script: OcrScript = OcrScript.AUTO,
        val autoBandFailed: Boolean = false,
        val problem: ReviewProblem? = null,
        val coverage: Coverage? = null,
    ) : ScreenState

    data class Processing(
        val info: VideoInfo,
        val band: SubtitleBand,
        val stage: PipelineStage,
        val percent: Int,
        val cueRead: Int = 0,
        val cueTotal: Int = 0,
        val elapsedMs: Long = 0L,
    ) : ScreenState

    data class Result(
        val result: ProcessResult,
        val before: Bitmap? = null,
        val after: Bitmap? = null,
        val selectedCue: Int = 0,
    ) : ScreenState

    /** The render stage failed: the flow ends on the result screen, in its error state. */
    data class ExportFailed(
        val info: VideoInfo,
        val message: String,
        val log: String,
    ) : ScreenState

    data class Failed(val failure: LoadFailure) : ScreenState
}

/** How much of the file the detector actually found captions in. */
data class Coverage(val captionRuns: Int, val firstMs: Long, val lastMs: Long)

/** Why a chosen file never reached the review screen. */
enum class LoadFailure { UNREADABLE, NO_VIDEO_TRACK, UNSUPPORTED_CODEC, EMPTY, NO_ACCESS, UNKNOWN }

enum class ReviewProblem {
    NO_SUBTITLES,
    API_KEY_MISSING,
    TRANSLATION_FAILED,
    RENDER_FAILED,
    NO_ACCESS,
    GENERIC,
}

enum class UiNotice { SRT_SAVED, SRT_FAILED, SHARE_UNSUPPORTED, CANCELLED, SAVED }

/**
 * The seam the processing screen needs and no pipeline stage owns today: how many lines have been
 * read out of how many.
 *
 * The pipeline calls these from its own progress callbacks (any thread; the view model only stores
 * values). Until it does, the screen shows "Đang chuẩn bị" instead of a number it cannot know — it
 * never invents a count.
 */
interface ProcessingTelemetry {
    fun onCueProgress(read: Int, total: Int)
}
