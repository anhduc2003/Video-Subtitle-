package dev.videosub.vi.ui.model

import androidx.compose.ui.graphics.ImageBitmap

/**
 * What the screens draw. The flow's real state lives in [dev.videosub.vi.ui.ScreenState] and in the
 * pipeline's models; these plain types are the screens' input, which keeps every screen a pure
 * function of its data — including in a screenshot test, where no view model exists at all.
 */

data class RecentItem(
    val id: String,
    val title: String,
    val duration: String,
    val detail: String,
    val thumbnail: ImageBitmap? = null,
)

data class CrashNotice(
    val summary: String,
)

data class HomeData(
    val recents: List<RecentItem> = emptyList(),
    /** True when no video has been processed yet; the recents block becomes an explanation. */
    val isEmpty: Boolean = recents.isEmpty(),
    val privacyNote: String,
    val crash: CrashNotice? = null,
)

/** A choice in a chip row or a sheet. [hint] explains what picking it means. */
data class Choice(
    val id: String,
    val label: String,
    val hint: String? = null,
    val badge: String? = null,
    /** True when picking this one needs an endpoint or a key before it can run. */
    val needsSetup: Boolean = false,
)

enum class BandState { DETECTED, DETECTING, MISSING }

enum class ReviewProblemKind { API_KEY, NO_SUBTITLES, TRANSLATION, RENDER, GENERIC }

data class ReviewProblem(val kind: ReviewProblemKind, val title: String, val message: String)

data class CueRow(
    val index: Int,
    val time: String,
    val text: String,
)

data class ReviewData(
    val videoName: String,
    val duration: String,
    val resolution: String,
    val size: String,
    val aspectRatio: Float,
    val preview: ImageBitmap? = null,
    val bandLeft: Float,
    val bandTop: Float,
    val bandRight: Float,
    val bandBottom: Float,
    val bandState: BandState,
    val languages: List<Choice>,
    val selectedLanguageId: String,
    val engine: Choice,
    val engines: List<Choice> = listOf(engine),
    val problem: ReviewProblem? = null,
    val estimate: String,
    val canStart: Boolean,
    /** What the detection pass found, so the person knows the size of what they are starting. */
    val coverage: String? = null,
    /** What the detection pass will cost, before the person commits to it. */
    val detectionEstimate: String? = null,
)

data class ProcessingData(
    val videoName: String,
    val percent: Int,
    val stageTitle: String,
    val stageIndex: Int,
    val steps: List<String>,
    val cueRead: Int,
    val cueTotal: Int,
    val elapsed: String,
    val remaining: String?,
)

data class ResultFailure(
    val title: String,
    val message: String,
    val log: String,
)

data class ResultData(
    val videoName: String,
    val before: ImageBitmap? = null,
    val after: ImageBitmap? = null,
    val aspectRatio: Float,
    val size: String,
    val duration: String,
    val cueCount: Int,
    val savedLabel: String?,
    /** "Lưu vào máy" until the file is in the gallery, then "Mở video": the same button, honest both times. */
    val primaryLabel: String = "",
    /** Every translated line, so the person can check the work without watching the whole video. */
    val cues: List<CueRow> = emptyList(),
    /**
     * Wall-clock per pipeline stage, in the order they ran. Already labelled and formatted, so the
     * screen never touches a pipeline type; empty when the run reported none.
     */
    val timings: List<StageTimingRow> = emptyList(),
    /**
     * The recogniser that actually read the crops, already labelled in Vietnamese, or null when the
     * run did not report one. A fallback has to be visible, never silent.
     */
    val ocrEngine: String? = null,
    val selectedCue: Int = 0,
    val failure: ResultFailure? = null,
)

/** One stage's wall clock, labelled and formatted: "Tìm vùng 2.1s". */
data class StageTimingRow(
    val label: String,
    val value: String,
)

/** A screen that exists because something stopped the flow. */
data class FailureData(
    val title: String,
    val message: String,
    val primaryLabel: String,
    val secondaryLabel: String? = null,
)
