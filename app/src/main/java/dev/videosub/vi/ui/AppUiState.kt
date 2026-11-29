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

    data object Preparing : ScreenState

    data class Review(
        val info: VideoInfo,
        val preview: Bitmap?,
        val band: SubtitleBand?,
        val detecting: Boolean,
        val script: OcrScript = OcrScript.AUTO,
        val autoBandFailed: Boolean = false,
        val problem: ReviewProblem? = null,
    ) : ScreenState

    data class Processing(
        val info: VideoInfo,
        val band: SubtitleBand,
        val stage: PipelineStage,
        val percent: Int,
    ) : ScreenState

    data class Result(val result: ProcessResult) : ScreenState

    data class Failed(val failure: LoadFailure) : ScreenState
}

enum class LoadFailure { UNREADABLE, NO_VIDEO_TRACK, UNSUPPORTED_CODEC, EMPTY, UNKNOWN }

enum class ReviewProblem {
    NO_SUBTITLES,
    API_KEY_MISSING,
    TRANSLATION_FAILED,
    RENDER_FAILED,
    GENERIC,
}

enum class UiNotice { SRT_SAVED, SRT_FAILED, SHARE_UNSUPPORTED, CANCELLED }
