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

    /**
     * [modelId] names the tier that answers now, e.g. `v6-bundled:PP-OCRv6_rec_tiny.onnx` or
     * `v6-accurate:PP-OCRv6_rec_small.onnx`. Show it or log it: an engine that silently changes
     * underneath the app is a bug that looks like success.
     */
    data class Ready(val engineId: String, val coldStartMs: Long, val modelId: String) : OcrEngineState
    data class Failed(val message: String) : OcrEngineState
}

/**
 * The stored preference that moves the default without a rebuild.
 *
 * `AUTO` uses the accurate model when it is installed and the bundled one otherwise; `FAST` pins the
 * bundled engine, which is the lever for "his device numbers say the accurate model is too slow".
 * Backed by SharedPreferences, so a debug screen (or `adb shell run-as … `) can flip it and the next
 * engine start honours it.
 */
class OcrSettings(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("ocr", Context.MODE_PRIVATE)

    var policy: ModelPolicy
        get() = prefs.getString(KEY_POLICY, null)
            ?.let { runCatching { ModelPolicy.valueOf(it) }.getOrNull() }
            ?: ModelPolicy.AUTO
        set(value) {
            prefs.edit().putString(KEY_POLICY, value.name).apply()
        }

    /** True when an accurate model is on disk, for a settings screen or a one-off prompt. */
    fun accurateModelInstalled(): Boolean =
        File(appContext.filesDir, "ocr-models/PP-OCRv6_rec_small.onnx").isFile

    companion object {
        const val KEY_POLICY = "ocr.model_policy"
    }
}

/** Reads model bytes out of `assets/`. Models are packaged at the assets root, not in a subfolder. */
class AssetModelSource(private val assets: android.content.res.AssetManager) : ModelSource {
    override fun open(name: String): ByteArray = assets.open(name).use { it.readBytes() }
    override fun exists(name: String): Boolean = try {
        assets.open(name).close()
        true
    } catch (_: java.io.IOException) {
        false
    }
}

/** Reads model bytes out of the private files directory, for models downloaded after install. */
class FileModelSource(private val dir: File) : ModelSource {
    override fun open(name: String): ByteArray = File(dir, name).readBytes()
    override fun exists(name: String): Boolean = File(dir, name).isFile
}

/**
 * Chains two sources: a downloaded model wins over the bundled one, so a per-script download (the
 * accurate Chinese recogniser) is picked up with no code change once [ModelInstaller] has put it in
 * place.
 */
class OverlayModelSource(private val primary: ModelSource, private val fallback: ModelSource) : ModelSource {
    override fun open(name: String): ByteArray =
        try {
            primary.open(name)
        } catch (_: Exception) {
            fallback.open(name)
        }

    override fun exists(name: String): Boolean = primary.exists(name) || fallback.exists(name)
}

/**
 * PP-OCR through ONNX Runtime, as an [OcrEngine].
 *
 * Build one on a worker thread — [create] is a suspend function that resolves the best installed
 * tier, loads it, and publishes [state] while it works:
 *
 * ```
 * val engine = PpOcrEngine.create(context, Script.CHINESE)   // Loading -> Ready(modelId)
 * engine.state.collect { … }                                 // show which model answers
 * val result = engine.recognize(crop, Script.CHINESE)        // result.modelId says it per crop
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

    /** Which detector and recogniser answered for [script], e.g. `v6-bundled:PP-OCRv6_rec_tiny.onnx`. */
    fun activeModel(script: Script = Script.CHINESE): String = pp.activeModelId(script)

    val policy: ModelPolicy get() = pp.policy

    /** Load another script's recogniser, e.g. when the user switches the subtitle language. */
    suspend fun preload(script: Script) = withContext(dispatcher) {
        pp.preload(script)
        synchronized(loaded) { loaded.add(script) }
    }

    /**
     * Call after [ModelInstaller] installs or removes a model: re-resolves the tier and loads it if
     * it changed, so an install takes effect without recreating the engine.
     */
    suspend fun reload(script: Script = Script.CHINESE) = withContext(dispatcher) {
        val before = pp.activeModelId(script)
        pp.reload(script)
        val after = pp.activeModelId(script)
        if (after != before && after != "none") {
            pp.preload(script)
            synchronized(loaded) { loaded.add(script) }
        }
        _state.value = OcrEngineState.Ready(id, (state.value as? OcrEngineState.Ready)?.coldStartMs ?: 0L, after)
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
         * [OcrEngineState.Ready] with how long the model load took and which model answers.
         *
         * [policy] defaults to the stored [OcrSettings.policy], so moving the default between the
         * bundled and accurate models is a preference change, not a rebuild.
         */
        suspend fun create(
            context: Context,
            script: Script = Script.CHINESE,
            models: EngineModels = EngineModels.v6BundledWithAccurateUpgrade,
            policy: ModelPolicy = OcrSettings(context).policy,
            config: OcrConfig = OcrConfig(),
            detConfig: DetConfig = DetConfig(),
            recConfig: RecConfig = RecConfig(),
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
            intraOpThreads: Int = 0,
        ): PpOcrEngine = withContext(dispatcher) {
            val downloaded = FileModelSource(File(context.filesDir, "ocr-models").apply { mkdirs() })
            val source = OverlayModelSource(downloaded, AssetModelSource(context.assets))
            val started = System.nanoTime()
            val pp = PpOcr(source, models, dev.videosub.ocr.ort.OrtInference.factory(intraOpThreads), config, detConfig, recConfig, policy)
            pp.preload(script)
            val engine = PpOcrEngine(engineId(models), pp, dispatcher)
            val elapsed = (System.nanoTime() - started) / 1_000_000
            synchronized(engine.loaded) { engine.loaded.add(script) }
            engine._state.value = OcrEngineState.Ready(engine.id, elapsed, pp.activeModelId(script))
            engine
        }

        private fun engineId(models: EngineModels): String =
            "pp-ocr-" + models.tiers.joinToString("+") { it.id }
    }
}
