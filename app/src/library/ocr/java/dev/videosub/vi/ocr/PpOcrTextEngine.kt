package dev.videosub.vi.ocr

import android.content.Context
import android.graphics.Bitmap
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.BuildConfig
import dev.videosub.ocr.EngineModels
import dev.videosub.ocr.OcrSettings
import dev.videosub.ocr.OcrEngine as LibraryEngine
import dev.videosub.ocr.OcrResult as LibraryResult
import dev.videosub.ocr.PpOcrEngine
import dev.videosub.ocr.Script
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** PP-OCR through ONNX Runtime, as the app's [OcrEngine]. */
class PpOcrTextEngine(
    private val context: Context,
    private val onNote: (String) -> Unit = {},
) : OcrEngine {

    private val mutex = Mutex()

    @Volatile
    private var engine: PpOcrEngine? = null

    @Volatile
    private var unavailable = false

    /**
     * The id of the recogniser that actually answers, in the two names the result screen knows
     * (`pp-ocr-v6-tiny`, `pp-ocr-v6-small`). The library's engine id names the whole tier list —
     * `pp-ocr-v6-bundled+v6-accurate` — which is true but useless to a person, and would hide which
     * tier read the video.
     */
    override val id: String
        get() = uiEngineId(engine?.activeModel(Script.CHINESE))

    /** Which detector and recogniser actually answer, e.g. `v6-accurate:PP-OCRv6_rec_small.onnx`. */
    fun activeModel(): String? = engine?.activeModel(Script.CHINESE)

    /** The recogniser last seen on a crop, so a mid-run change is logged once instead of per crop. */
    @Volatile
    private var lastModelId: String? = null

    override val scripts: List<OcrScript> = listOf(
        OcrScript.LATIN,
        OcrScript.CHINESE,
        OcrScript.JAPANESE,
    )

    override val isAvailable: Boolean
        get() = !unavailable

    override suspend fun warmup() {
        ensureEngine(Script.CHINESE)
    }

    override suspend fun read(image: Bitmap, script: OcrScript, slot: Int): String {
        val mapped = script.toLibrary() ?: return ""
        val loaded = ensureEngine(mapped) ?: return ""
        return try {
            // PpOcr keeps one detector session per engine and its ONNX sessions are not documented as
            // thread-safe, so the calls are serialised here; decoding and cropping still run in
            // parallel on the workers.
            val result = mutex.withLock { loaded.recognize(image, mapped) }
            if (result.modelId.isNotEmpty() && result.modelId != lastModelId) {
                lastModelId = result.modelId
                onNote("pp-ocr reading with ${result.modelId}")
            }
            result.text
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            unavailable = true
            onNote("pp-ocr failed: ${failure.javaClass.simpleName}: ${failure.message}")
            ""
        }
    }

    /** The library engine, for the A/B runner. Null until something has been read. */
    fun libraryEngine(): LibraryEngine? = engine

    /**
     * Re-resolve the tier after a model was installed or removed. The engine resolves its models when
     * it is created, so without this the person downloads 21 MB and keeps reading the bundled tier
     * until the next run.
     */
    suspend fun reloadModels() {
        val existing = engine ?: return
        try {
            existing.reload(Script.CHINESE)
            onNote("pp-ocr reloaded: ${existing.activeModel(Script.CHINESE)}")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onNote("pp-ocr reload failed (${failure.javaClass.simpleName}: ${failure.message}); the run keeps its tier")
        }
    }

    private suspend fun ensureEngine(script: Script): PpOcrEngine? {
        engine?.let { existing ->
            if (existing.isLoaded(script)) return existing
            return runCatching { existing.preload(script); existing }.getOrElse { failure ->
                unavailable = true
                onNote("pp-ocr could not load $script: ${failure.javaClass.simpleName}: ${failure.message}")
                null
            }
        }
        if (unavailable) return null
        return mutex.withLock {
            engine ?: runCatching {
                PpOcrEngine.create(
                    context = context,
                    script = script,
                    models = modelSet(),
                    policy = OcrSettings(context).policy,
                ).also { created ->
                    // The library throws when no tier resolves, so reaching this line means a
                    // recogniser answered; naming it is what makes the tier visible in the log.
                    onNote("pp-ocr ready: ${created.id}, ${created.state.value}, model ${created.activeModel(script)}")
                }
            }.getOrElse { failure ->
                unavailable = true
                onNote(
                    "pp-ocr failed to load (${failure.javaClass.simpleName}: ${failure.message}); " +
                        "the run continues on ML Kit",
                )
                null
            }.also { created -> engine = created }
        }
    }

    /** Map the library's active tier onto the id the result screen and the log already use. */
    private fun uiEngineId(model: String?): String = when {
        model == null || model == "none" -> "pp-ocr"
        model.startsWith("v6-accurate") || model.startsWith("v6-small") -> "pp-ocr-v6-small"
        model.startsWith("v6-bundled") || model.startsWith("v6-tiny") || model.startsWith("v6-hybrid") ->
            "pp-ocr-v6-tiny"
        else -> "pp-ocr"
    }

    /**
     * Which model set the app ships: the bundled tier plus the downloaded accurate one, which is what
     * makes the installer's download change the engine with no rebuild. `-PocrModelSet=small` still
     * bundles the accurate set for a build that must not depend on a download at all.
     */
    private fun modelSet(): EngineModels = when (BuildConfig.OCR_MODEL_SET) {
        // The bundled tier pinned: det_small + rec_tiny, which is exactly what the APK carries.
        "tiny" -> EngineModels.v6Hybrid
        // The accurate set bundled; only valid when its 31 MB of weights are in assets.
        "small" -> EngineModels.v6Small
        else -> EngineModels.v6BundledWithAccurateUpgrade
    }
}

/** The app's script enum to the library's. Null for a script the bundled models cannot read. */
internal fun OcrScript.toLibrary(): Script? = when (this) {
    OcrScript.CHINESE -> Script.CHINESE
    OcrScript.LATIN -> Script.LATIN
    OcrScript.JAPANESE -> Script.JAPANESE
    OcrScript.KOREAN -> Script.KOREAN
    OcrScript.DEVANAGARI -> null
    OcrScript.AUTO -> Script.CHINESE
}

/** The library's script back to the app's, for the A/B bridge. */
internal fun Script.toEditor(): OcrScript = when (this) {
    Script.CHINESE -> OcrScript.CHINESE
    Script.LATIN -> OcrScript.LATIN
    Script.JAPANESE -> OcrScript.JAPANESE
    Script.KOREAN -> OcrScript.KOREAN
}
