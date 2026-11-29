package dev.videosub.vi.pipeline

/**
 * Stage contracts. Each package owns its implementation; the UI only ever talks to these, which is
 * what lets a later thread rewrite a stage without touching the others.
 */

sealed interface ProbeResult {
    data class Success(val info: VideoInfo) : ProbeResult
    data class Failure(val reason: ProbeFailure) : ProbeResult
}

enum class ProbeFailure { UNREADABLE, NO_VIDEO_TRACK, UNSUPPORTED_CODEC, EMPTY }

interface MediaProbe {
    suspend fun probe(uri: String): ProbeResult
}

/**
 * Finds where captions are. A video's captions move — between cues and inside one — so the detector
 * reports tracks of boxes over time, not a single band.
 *
 * The detector is expected to expose a cheap per-frame primitive as well: the OCR stage reuses it to
 * crop each sampled frame at that moment's caption box, so OCR follows the text instead of reading a
 * fixed rectangle. Swapping in a richer detector (a dedicated library, a neural model) means
 * implementing this interface and the finder; neither `ocr`, `render` nor `ui` changes.
 */
interface SubtitleDetector {
    /**
     * @param preview a sparse, fast pass for the review screen: the person is waiting to press Start,
     *   so a rough band and a few tracks are worth more than a complete cue map.
     */
    suspend fun detect(
        info: VideoInfo,
        onProgress: (Float) -> Unit = {},
        preview: Boolean = false,
    ): SubtitleTimeline

    fun boxFinder(): TextBoxFinder
}

/** Per-frame caption region, in frame fractions, over packed ARGB pixels. */
fun interface TextBoxFinder {
    fun findBox(pixels: IntArray, width: Int, height: Int): SubtitleBox?
}

/**
 * The writing system of the burned-in subtitles. [AUTO] asks the OCR stage to guess between the
 * recognisers it bundles; the rest pin one. Adding a script is: add the ML Kit dependency, add the
 * value here, add one registry entry — the selector and the pipeline then offer it.
 */
enum class OcrScript(val labelKey: String) {
    AUTO("auto"),
    LATIN("latin"),
    CHINESE("chinese"),
    JAPANESE("japanese"),
    KOREAN("korean"),
    DEVANAGARI("devanagari"),
}

data class OcrResult(
    val cues: List<Cue>,
    val sampledFrames: Int,
    val framesWithText: Int,
    /** The script actually used, after an [OcrScript.AUTO] guess. */
    val script: OcrScript = OcrScript.LATIN,
    /** Which recogniser read the crops: `pp-ocr-v6-tiny`, `pp-ocr-v6-small`, `mlkit`, … */
    val engineId: String = "",
)

interface SubtitleOcr {
    /** Scripts this build can actually recognise; the UI offers these plus [OcrScript.AUTO]. */
    val supportedScripts: List<OcrScript>

    suspend fun readCues(
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        script: OcrScript = OcrScript.AUTO,
        onProgress: (Float) -> Unit = {},
    ): OcrResult
}

/**
 * The translation seam. One implementation per backend; adding Gemini, Claude or Kiro is a new file
 * plus a registry entry, never a caller change.
 */
interface TranslationProvider {
    val id: String
    val displayName: String

    /** False when the backend cannot run yet (missing key, model not downloaded). */
    suspend fun isAvailable(): Boolean

    /** Warms the backend: downloads the on-device model, validates the endpoint. */
    suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit = {})

    suspend fun translate(lines: List<String>, targetLanguage: String): List<String>
}

interface VideoRenderer {
    suspend fun render(request: RenderRequest, onProgress: (Float) -> Unit = {}): RenderedVideo
}

/** Publishes an exported file where the person can find it again (MediaStore, share sheet). */
interface MediaPublisher {
    suspend fun publish(videoFile: String, displayName: String): PublishedVideo
}

/**
 * A translation backend as the UI sees it: identity and requirements, no implementation. Adding a
 * provider adds one entry to the registry and one `provider_<labelKey>` string; the settings sheet
 * renders it without a code change.
 */
data class ProviderOption(
    val id: String,
    val labelKey: String,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
    val supportsModel: Boolean,
    val isOffline: Boolean,
    /** Prefilled when the person has not overridden this provider's endpoint yet. */
    val defaultBaseUrl: String = "",
    val defaultModel: String = "",
    /** Optional `provider_hint_<hintKey>` string shown under the provider. */
    val hintKey: String = "",
)
