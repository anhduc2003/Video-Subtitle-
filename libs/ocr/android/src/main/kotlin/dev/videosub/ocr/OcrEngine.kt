package dev.videosub.ocr

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the app codes against. One instance is one engine; every call goes off the caller's thread
 * and never touches the main thread internally.
 */
interface OcrEngine {
    val id: String
    suspend fun recognize(crop: Bitmap, script: Script): OcrResult
    fun close()
}

/** Visible state for a loading indicator: models take hundreds of milliseconds to map. */
sealed interface OcrEngineState {
    data object Idle : OcrEngineState
    data object Loading : OcrEngineState
    data class Ready(val engineId: String, val coldStartMs: Long) : OcrEngineState
    data class Failed(val message: String) : OcrEngineState
}

/** Reads model bytes out of `assets/`. Models are packaged at the assets root, not in a subfolder. */
class AssetModelSource(private val assets: android.content.res.AssetManager) : ModelSource {
    override fun open(name: String): ByteArray = assets.open(name).use { it.readBytes() }
}

/** Reads model bytes out of the private files directory, for models downloaded after install. */
class FileModelSource(private val dir: File) : ModelSource {
    override fun open(name: String): ByteArray = File(dir, name).readBytes()
    fun existsOnDisk(name: String): Boolean = File(dir, name).isFile
}

/**
 * Chains two sources: a downloaded model wins over the bundled one, so a per-script download (Korean)
 * can be dropped into `filesDir/ocr-models` and picked up with no code change.
 */
class OverlayModelSource(private val primary: ModelSource, private val fallback: ModelSource) : ModelSource {
    override fun open(name: String): ByteArray =
        try {
            primary.open(name)
        } catch (_: Exception) {
            fallback.open(name)
        }
}

/**
 * PP-OCR through ONNX Runtime, as an [OcrEngine].
 *
 * Build one on a worker thread — [create] is a suspend function that loads the detector and the
 * requested script's recogniser before returning, publishing [state] while it works:
 *
 * ```
 * val engine = PpOcrEngine.create(context, Script.CHINESE)   // Loading -> Ready
 * …engine.state.collect { … }                                // show "preparing OCR"
 * val result = engine.recognize(crop, Script.CHINESE)
 * ```
 */
class PpOcrEngine private constructor(
    override val id: String,
    private val pp: PpOcr,
    private val dispatcher: CoroutineDispatcher,
) : OcrEngine {

    private val _state = MutableStateFlow<OcrEngineState>(OcrEngineState.Idle)
    val state: StateFlow<OcrEngineState> = _state.asStateFlow()

    private val loaded = HashSet<Script>()

    /** Load another script's recogniser, e.g. when the user switches the subtitle language. */
    suspend fun preload(script: Script) = withContext(dispatcher) {
        pp.preload(script)
        synchronized(loaded) { loaded.add(script) }
    }

    fun isLoaded(script: Script): Boolean = synchronized(loaded) { script in loaded }

    override suspend fun recognize(crop: Bitmap, script: Script): OcrResult = withContext(dispatcher) {
        val pixels = IntArray(crop.width * crop.height)
        crop.getPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
        pp.recognize(RgbImage(crop.width, crop.height, pixels), script)
    }

    override fun close() {
        pp.close()
        _state.value = OcrEngineState.Idle
    }

    companion object {
        /**
         * Load the engine. Suspends; runs on [dispatcher]. The returned engine reports
         * [OcrEngineState.Ready] with how long the model load took.
         */
        suspend fun create(
            context: Context,
            script: Script = Script.CHINESE,
            models: EngineModels = EngineModels.v6Tiny,
            config: OcrConfig = OcrConfig(),
            detConfig: DetConfig = DetConfig(),
            recConfig: RecConfig = RecConfig(),
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
            intraOpThreads: Int = 0,
        ): PpOcrEngine = withContext(dispatcher) {
            val downloaded = FileModelSource(File(context.filesDir, "ocr-models").apply { mkdirs() })
            val source = OverlayModelSource(downloaded, AssetModelSource(context.assets))
            val started = System.nanoTime()
            val pp = PpOcr(source, models, dev.videosub.ocr.ort.OrtInference.factory(intraOpThreads), config, detConfig, recConfig)
            pp.preload(script)
            val engine = PpOcrEngine(engineId(models), pp, dispatcher)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            synchronized(engine.loaded) { engine.loaded.add(script) }
            engine._state.value = OcrEngineState.Ready(engine.id, elapsed)
            engine
        }

        private fun engineId(models: EngineModels): String = when (models) {
            EngineModels.v6Tiny -> "pp-ocr-v6-tiny"
            EngineModels.v6Small -> "pp-ocr-v6-small"
            else -> "pp-ocr-" + models.detFile.removeSuffix(".onnx").lowercase()
        }
    }
}
