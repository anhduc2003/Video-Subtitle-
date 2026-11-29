package dev.videosub.vi.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.videosub.vi.pipeline.OcrScript

/**
 * The recogniser seam: one prepared image in, text out.
 *
 * Everything above this line — choosing which frame to read, which rectangle to crop, how long a cue
 * runs, what to do with a blank read — is engine-independent. ML Kit is the shipped implementation;
 * a different engine (PP-OCR through ONNX Runtime, for instance) becomes a class implementing this
 * interface, one line in [MlKitSubtitleOcr]'s constructor, and nothing else.
 *
 * Implementations are called from several worker threads. `slot` names the worker, so an engine can
 * hand each worker its own client instead of sharing mutable state across threads.
 */
interface OcrEngine {

    /** What actually reads the crops, for the log and the result screen: `mlkit`, `pp-ocr-v6-tiny`, … */
    val id: String

    /** Scripts this engine can actually recognise; the UI offers these plus `AUTO`. */
    val scripts: List<OcrScript>

    /** False when the engine cannot start on this device (no Play Services, a broken install). */
    val isAvailable: Boolean

    /** Recognises the text in [image], which is already cropped and upscaled. Never throws. */
    suspend fun read(image: Bitmap, script: OcrScript, slot: Int = 0): String

    /**
     * Pays the one-off cost of loading models before the first crop, so the first cue is not the one
     * that waits for a session to be created. Engines that have nothing to load keep the default.
     */
    suspend fun warmup() {}
}

/**
 * ML Kit Text Recognition v2: one client per script and worker, created on first use.
 *
 * The clients hold a model each, so a second worker's client exists only when a run actually asks
 * for it. Latin and Chinese are bundled; adding Japanese, Korean or Devanagari is a dependency, an
 * [OcrScript] value, and one entry in [createClient].
 */
class MlKitOcrEngine(
    private val onNote: (String) -> Unit = {},
) : OcrEngine {

    override val id: String = "mlkit"

    private val clients = HashMap<Pair<OcrScript, Int>, TextRecognizer>()

    private val baseScripts: List<OcrScript> by lazy {
        BUNDLED.filter { script -> clientFor(script, 0) != null }
    }

    override val scripts: List<OcrScript> get() = baseScripts

    override val isAvailable: Boolean get() = baseScripts.isNotEmpty()

    override suspend fun read(image: Bitmap, script: OcrScript, slot: Int): String {
        val recognizer = clientFor(script, slot) ?: clientFor(OcrScript.LATIN, slot) ?: return ""
        return try {
            val result = recognizer.process(InputImage.fromBitmap(image, 0)).awaitResult()
            val separator = if (isCjk(script)) "" else " "
            result.textBlocks
                .flatMap { block -> block.lines.map { it.text } }
                .joinToString(separator)
        } catch (e: Exception) {
            ""
        }
    }

    private fun clientFor(script: OcrScript, slot: Int): TextRecognizer? = synchronized(clients) {
        clients[script to slot] ?: createClient(script)?.also { created ->
            clients[script to slot] = created
            if (slot == 0) onNote("mlkit client ready for $script")
        }
    }

    private fun createClient(script: OcrScript): TextRecognizer? = runCatching {
        when (script) {
            OcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
    }.getOrNull()

    private fun isCjk(script: OcrScript): Boolean = when (script) {
        OcrScript.CHINESE, OcrScript.JAPANESE, OcrScript.KOREAN -> true
        else -> false
    }

    private companion object {
        val BUNDLED = listOf(OcrScript.LATIN, OcrScript.CHINESE)
    }
}
