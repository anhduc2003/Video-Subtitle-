package dev.videosub.vi.pipeline

import java.io.File
import kotlin.math.roundToInt

open class PipelineException(
    val stage: PipelineStage,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class NoSubtitlesFoundException(val sampledFrames: Int) : PipelineException(
    PipelineStage.READING_SUBTITLES,
    "No readable subtitle text was found in the selected band",
)

class VideoTooLargeException(val problem: InputLimits.Problem) : PipelineException(
    PipelineStage.ANALYZING,
    "Input is beyond what this device should attempt: $problem",
)

class OcrEngineUnavailableException(cause: Throwable? = null) : PipelineException(
    PipelineStage.READING_SUBTITLES,
    "The on-device text recogniser could not be started",
    cause,
)

class TranslationUnavailableException(message: String, cause: Throwable? = null) : PipelineException(
    PipelineStage.TRANSLATING,
    message,
    cause,
)

class UnsupportedVideoException(val probeFailure: ProbeFailure) : PipelineException(
    PipelineStage.ANALYZING,
    "Video cannot be read: $probeFailure",
)

data class ProcessRequest(
    val info: VideoInfo,
    val band: SubtitleBand,
    val provider: TranslationProvider,
    val maskStyle: MaskStyle,
    val targetLanguage: String = TARGET_LANGUAGE,
    val script: OcrScript = OcrScript.AUTO,
    /**
     * Lines read out of lines total, for the processing screen's counter: the UI hands its own
     * telemetry in here. A run without it behaves exactly as before.
     *
     * The OCR stage can only know a total once it has read every sample, so the count starts as
     * `0 / total` when reading ends and advances as the lines are translated.
     */
    val cueProgress: ((read: Int, total: Int) -> Unit)? = null,
) {
    companion object {
        const val TARGET_LANGUAGE: String = "vi"
    }
}

/**
 * The one place the stage callbacks become the UI's percentage.
 *
 * The detector and the OCR stage both report once per sampled frame — thousands of times for a long
 * video, each one a new screen state if it were passed straight through. Ten updates a second is
 * more than a person can read, and it keeps the processing screen from being rewritten while the ring
 * is animating. A stage change and the last update of each stage always go through, so a stage can
 * never end on a stale number, and the percentage never goes backwards.
 */
private class ProgressThrottle(
    private val sink: (StageProgress) -> Unit,
    private val minIntervalMs: Long = 100L,
) {
    private var lastStage: PipelineStage? = null
    private var lastPercent = -1
    private var lastDetail: String? = null
    private var lastEmitMs = 0L

    @Synchronized
    fun emit(
        stage: PipelineStage,
        fraction: Float,
        detail: String? = null,
        force: Boolean = false,
    ) {
        val percent = StageWeight.overall(stage, fraction).coerceAtLeast(lastPercent)
        val now = System.currentTimeMillis()
        val stageChanged = stage != lastStage
        val changed = percent > lastPercent || detail != lastDetail
        if (!force && !stageChanged && (!changed || now - lastEmitMs < minIntervalMs)) return
        lastStage = stage
        lastPercent = percent
        lastDetail = detail
        lastEmitMs = now
        sink(StageProgress(stage, percent, detail))
    }
}

/**
 * The state machine's engine: analyzing -> reading subtitles -> translating -> rendering -> publish.
 * It reports one monotonic percentage built from fixed stage weights, so the UI never has to know
 * how the stages divide the work.
 *
 * The detector's tracks and the OCR stage's per-sample boxes are combined here: every cue leaves with
 * the boxes where its original text actually was, which is what lets the renderer follow a caption
 * that moves.
 */
class TranslationPipeline(
    private val probe: MediaProbe,
    private val detector: SubtitleDetector,
    private val ocr: SubtitleOcr,
    private val renderer: VideoRenderer,
    private val publisher: MediaPublisher,
    private val workDirectory: () -> File,
    private val lowRamDevice: () -> Boolean = { false },
    private val onStageEntered: (PipelineStage) -> Unit = {},
    private val onFailure: (PipelineStage, Throwable, VideoInfo) -> Unit = { _, _, _ -> },
    private val onJobStarted: (VideoInfo) -> Unit = {},
    private val onJobFinished: () -> Unit = {},
    /** The stage wall clocks of a finished run: session log, and the result screen's breakdown. */
    private val onTimings: (List<StageTiming>) -> Unit = {},
) {

    suspend fun inspect(uri: String): VideoInfo = try {
        when (val result = probe.probe(uri)) {
            is ProbeResult.Success -> result.info
            is ProbeResult.Failure -> throw UnsupportedVideoException(result.reason)
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        if (failure is UnsupportedVideoException) throw failure
        if (failure is Error) System.gc()
        throw UnsupportedVideoException(ProbeFailure.UNREADABLE)
    }

    /** Used by the review screen: where the captions are, at a sparse sampling. */
    suspend fun detectTimeline(
        info: VideoInfo,
        onProgress: (Float) -> Unit = {},
    ): SubtitleTimeline = try {
        val startedAt = System.currentTimeMillis()
        detector.detect(info, onProgress, preview = true).also { timeline ->
            onTimings(
                listOf(
                    StageTiming(
                        label = "preview",
                        elapsedMs = System.currentTimeMillis() - startedAt,
                        frames = timeline.analyzedFrames,
                    ),
                ),
            )
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        onFailure(PipelineStage.ANALYZING, failure, info)
        if (failure is Error) System.gc()
        // The review screen can live without a timeline: the person still gets the fallback band
        // and a message, instead of the process dying during a preview scan.
        SubtitleTimeline()
    }

    suspend fun process(
        request: ProcessRequest,
        onProgress: (StageProgress) -> Unit,
    ): ProcessResult = try {
        run(request, onProgress)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        onFailure(currentStage, failure, request.info)
        onJobFinished()
        // An OutOfMemoryError or a StackOverflowError would otherwise escape the caller's
        // `catch (Exception)` and kill the process. Free what we can, then report it as a stage
        // failure the UI can show.
        if (failure is Error) System.gc()
        throw if (failure is PipelineException) {
            failure
        } else {
            PipelineException(
                currentStage,
                "${failure.javaClass.simpleName}: ${failure.message.orEmpty().take(200)}",
                failure,
            )
        }
    }

    @Volatile
    private var currentStage: PipelineStage = PipelineStage.ANALYZING

    private fun enter(stage: PipelineStage) {
        currentStage = stage
        onStageEntered(stage)
    }

    private suspend fun run(
        request: ProcessRequest,
        onProgress: (StageProgress) -> Unit,
    ): ProcessResult {
        val progress = ProgressThrottle(onProgress)
        val timings = mutableListOf<StageTiming>()
        enter(PipelineStage.ANALYZING)
        progress.emit(PipelineStage.ANALYZING, 0f, force = true)
        val probeStartedAt = System.currentTimeMillis()
        val info = inspect(request.info.uri)
        timings += StageTiming("probe", System.currentTimeMillis() - probeStartedAt)
        // Recorded before the first frame is decoded: a run killed by the system leaves a trace.
        onJobStarted(info)
        InputLimits.problem(info, lowRamDevice())?.let { throw VideoTooLargeException(it) }
        val fallbackBand = request.band.clampToFrame()

        // Warm the translation backend: on-device downloads its models here, a cloud provider no-ops.
        try {
            request.provider.prepare(request.targetLanguage) { fraction ->
                progress.emit(PipelineStage.ANALYZING, 0.3f + 0.3f * fraction.coerceIn(0f, 1f))
            }
        } catch (unavailable: Exception) {
            if (unavailable is kotlinx.coroutines.CancellationException) throw unavailable
            throw TranslationUnavailableException(
                "The translation backend is not ready: ${unavailable.message ?: unavailable.javaClass.simpleName}",
                unavailable,
            )
        }

        val detectStartedAt = System.currentTimeMillis()
        val detected = detector.detect(info, onProgress = { fraction ->
            progress.emit(PipelineStage.ANALYZING, 0.6f + 0.4f * fraction.coerceIn(0f, 1f))
        })
        val detectMs = System.currentTimeMillis() - detectStartedAt
        timings += StageTiming("detect", detectMs, detected.analyzedFrames)
        // The band the person adjusted is the fallback when detection finds nothing at a moment.
        val timeline = detected.copy(fallbackBand = detected.fallbackBand ?: fallbackBand)
        progress.emit(PipelineStage.ANALYZING, 1f, force = true)
        // A cue detector knows the line total before OCR starts, so the counter can move while the
        // recogniser works instead of waiting for the last frame.
        var cueTotal = if (timeline.cueTracks) timeline.tracks.size else 0
        if (cueTotal > 0) request.cueProgress?.invoke(0, cueTotal)

        // Reading subtitles: the OCR stage crops each frame at that frame's caption box.
        enter(PipelineStage.READING_SUBTITLES)
        val ocrStartedAt = System.currentTimeMillis()
        val ocrResult = ocr.readCues(info, timeline, detector.boxFinder(), request.script) { fraction ->
            progress.emit(PipelineStage.READING_SUBTITLES, fraction)
            if (cueTotal > 0) {
                val read = (fraction.coerceIn(0f, 1f) * cueTotal).roundToInt().coerceIn(0, cueTotal)
                request.cueProgress?.invoke(read, cueTotal)
            }
        }
        timings += StageTiming("ocr", System.currentTimeMillis() - ocrStartedAt, ocrResult.sampledFrames)
        progress.emit(PipelineStage.READING_SUBTITLES, 1f, force = true)
        if (ocrResult.cues.isEmpty()) throw NoSubtitlesFoundException(ocrResult.sampledFrames)
        if (cueTotal == 0) cueTotal = ocrResult.cues.size
        request.cueProgress?.invoke(cueTotal, cueTotal)

        // Translating.
        enter(PipelineStage.TRANSLATING)
        val translateStartedAt = System.currentTimeMillis()
        val runner = TranslationRunner(request.provider)
        val translatedLines = runner.translate(
            ocrResult.cues.map { it.sourceText },
            request.targetLanguage,
        ) { fraction ->
            progress.emit(PipelineStage.TRANSLATING, fraction)
        }
        timings += StageTiming("translate", System.currentTimeMillis() - translateStartedAt)
        val cues = ocrResult.cues.mapIndexed { index, cue ->
            cue.copy(
                translatedText = translatedLines.getOrNull(index),
                boxes = cue.boxes.ifEmpty {
                    timeline.boxesIn(cue.startMs, cue.endMs).ifEmpty {
                        listOf(CueBox(cue.startMs, SubtitleBox.fromBand(fallbackBand)))
                    }
                },
            )
        }

        // Rendering.
        enter(PipelineStage.RENDERING)
        val renderStartedAt = System.currentTimeMillis()
        val rendered = renderer.render(
            RenderRequest(
                info = info,
                band = fallbackBand,
                cues = cues,
                maskStyle = request.maskStyle,
                outputDirectory = workDirectory().absolutePath,
            ),
        ) { fraction ->
            progress.emit(PipelineStage.RENDERING, fraction)
        }

        timings += StageTiming("render", System.currentTimeMillis() - renderStartedAt)
        val published = publisher.publish(rendered.filePath, outputName(info))
        onJobFinished()
        progress.emit(PipelineStage.RENDERING, 1f, force = true)
        onTimings(timings)
        return ProcessResult(
            info = info,
            band = fallbackBand,
            cues = cues,
            rendered = rendered,
            published = published,
            timings = timings.toList(),
            ocrEngine = ocrResult.engineId,
        )
    }

    private fun outputName(info: VideoInfo): String {
        val base = info.displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "video"
        return "${base}_vi.mp4"
    }
}
