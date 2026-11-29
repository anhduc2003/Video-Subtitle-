package dev.videosub.vi.pipeline

import java.io.File

open class PipelineException(
    val stage: PipelineStage,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

class NoSubtitlesFoundException(val sampledFrames: Int) : PipelineException(
    PipelineStage.READING_SUBTITLES,
    "No readable subtitle text was found in the selected band",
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
) {
    companion object {
        const val TARGET_LANGUAGE: String = "vi"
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
) {

    suspend fun inspect(uri: String): VideoInfo = when (val result = probe.probe(uri)) {
        is ProbeResult.Success -> result.info
        is ProbeResult.Failure -> throw UnsupportedVideoException(result.reason)
    }

    /** Used by the review screen: where the captions are, at a sparse sampling. */
    suspend fun detectTimeline(
        info: VideoInfo,
        onProgress: (Float) -> Unit = {},
    ): SubtitleTimeline = detector.detect(info, onProgress)

    suspend fun process(
        request: ProcessRequest,
        onProgress: (StageProgress) -> Unit,
    ): ProcessResult {
        onProgress(StageProgress(PipelineStage.ANALYZING, StageWeight.overall(PipelineStage.ANALYZING, 0f)))
        val info = inspect(request.info.uri)
        val fallbackBand = request.band.clampToFrame()

        // Warm the translation backend: on-device downloads its models here, a cloud provider no-ops.
        request.provider.prepare(request.targetLanguage) { fraction ->
            onProgress(
                StageProgress(
                    PipelineStage.ANALYZING,
                    StageWeight.overall(PipelineStage.ANALYZING, 0.3f + 0.3f * fraction.coerceIn(0f, 1f)),
                ),
            )
        }
        val detected = detector.detect(info) { fraction ->
            onProgress(
                StageProgress(
                    PipelineStage.ANALYZING,
                    StageWeight.overall(PipelineStage.ANALYZING, 0.6f + 0.4f * fraction.coerceIn(0f, 1f)),
                ),
            )
        }
        // The band the person adjusted is the fallback when detection finds nothing at a moment.
        val timeline = detected.copy(fallbackBand = detected.fallbackBand ?: fallbackBand)
        onProgress(StageProgress(PipelineStage.ANALYZING, StageWeight.overall(PipelineStage.ANALYZING, 1f)))

        // Reading subtitles: the OCR stage crops each frame at that frame's caption box.
        val ocrResult = ocr.readCues(info, timeline, detector.boxFinder(), request.script) { fraction ->
            onProgress(
                StageProgress(
                    PipelineStage.READING_SUBTITLES,
                    StageWeight.overall(PipelineStage.READING_SUBTITLES, fraction),
                ),
            )
        }
        if (ocrResult.cues.isEmpty()) throw NoSubtitlesFoundException(ocrResult.sampledFrames)

        // Translating.
        val runner = TranslationRunner(request.provider)
        val translatedLines = runner.translate(
            ocrResult.cues.map { it.sourceText },
            request.targetLanguage,
        ) { fraction ->
            onProgress(
                StageProgress(
                    PipelineStage.TRANSLATING,
                    StageWeight.overall(PipelineStage.TRANSLATING, fraction),
                ),
            )
        }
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
        val rendered = renderer.render(
            RenderRequest(
                info = info,
                band = fallbackBand,
                cues = cues,
                maskStyle = request.maskStyle,
                outputDirectory = workDirectory().absolutePath,
            ),
        ) { fraction ->
            onProgress(
                StageProgress(
                    PipelineStage.RENDERING,
                    StageWeight.overall(PipelineStage.RENDERING, fraction),
                ),
            )
        }

        val published = publisher.publish(rendered.filePath, outputName(info))
        onProgress(StageProgress(PipelineStage.RENDERING, 100))
        return ProcessResult(info, fallbackBand, cues, rendered, published)
    }

    private fun outputName(info: VideoInfo): String {
        val base = info.displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "video"
        return "${base}_vi.mp4"
    }
}
