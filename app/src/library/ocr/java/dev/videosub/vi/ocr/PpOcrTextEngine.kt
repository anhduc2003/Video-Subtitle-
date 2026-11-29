package dev.videosub.vi.ocr

import android.content.Context
import android.graphics.Bitmap
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.BuildConfig
import dev.videosub.ocr.EngineModels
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

    /** The id of the model set in use, so the log and the result screen can name what read the crops. */
    override val id: String
        get() = engine?.id ?: "pp-ocr-${modelSet()}"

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
            mutex.withLock { loaded.recognize(image, mapped).text }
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
                PpOcrEngine.create(context = context, script = script, models = modelSet()).also { created ->
                    onNote("pp-ocr ready: ${created.id}, ${created.state.value}")
                    engine = created
                }
            }.getOrElse { failure ->
                unavailable = true
                onNote(
                    "pp-ocr failed to load (${failure.javaClass.simpleName}: ${failure.message}); " +
                        "the run continues on ML Kit",
                )
                null
            }
        }
    }

    /**
     * Which model set the app ships, switchable at build time and not in code: `-PocrModelSet=small`
     * bundles the accurate set instead of the tiny one.
     */
    private fun modelSet(): EngineModels =
        if (BuildConfig.OCR_MODEL_SET == "small") EngineModels.v6Small else EngineModels.v6Tiny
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
