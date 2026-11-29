package dev.videosub.ocr

import kotlin.math.max

/** Where model bytes and dictionaries come from: a directory on the JVM, an asset manager on Android. */
interface ModelSource {
    /** Returns the bytes of [name], or throws if the model is not present. */
    fun open(name: String): ByteArray

    fun exists(name: String): Boolean = try {
        open(name)
        true
    } catch (_: Exception) {
        false
    }
}

class DirectoryModelSource(private val dir: java.io.File) : ModelSource {
    override fun open(name: String): ByteArray = java.io.File(dir, name).readBytes()
}

/** Models sit at the classpath root, which is how `sourceSets.resources` packages ../models. */
class ClasspathModelSource(private val prefix: String = "/") : ModelSource {
    override fun open(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("$prefix$name")
            ?: throw IllegalStateException("model $name is not on the classpath under $prefix")
        return stream.use { it.readBytes() }
    }
}

/** Builds one inference session from model bytes. Supplied by the platform module. */
fun interface InferenceFactory {
    fun create(modelBytes: ByteArray): Inference
}

/** Which recogniser and dictionary a script needs. */
data class ScriptModel(val modelFile: String, val dictFile: String)

/**
 * The model set an engine was built from. PP-OCRv6's multilingual recogniser covers simplified and
 * traditional Chinese, Japanese and Latin in one 18708-entry dictionary, so it is a single file for
 * three scripts; Korean is a separate recogniser because Hangul is not in that dictionary.
 */
class EngineModels(
    val detFile: String,
    val scripts: Map<Script, ScriptModel>,
    val clsFile: String? = null,
) {
    companion object {
        /** PP-OCRv6 det_tiny + rec_tiny: 6.3 MB of model weights, the smallest set that reads Chinese. */
        val v6Tiny = EngineModels(
            detFile = "PP-OCRv6_det_tiny.onnx",
            scripts = mapOf(
                Script.CHINESE to ScriptModel("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"),
                Script.LATIN to ScriptModel("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"),
                Script.JAPANESE to ScriptModel("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"),
            ),
        )

        /** PP-OCRv6 det_small + rec_small: 31.2 MB, the accurate set. */
        val v6Small = EngineModels(
            detFile = "PP-OCRv6_det_small.onnx",
            scripts = mapOf(
                Script.CHINESE to ScriptModel("PP-OCRv6_rec_small.onnx", "pp-ocrv6_rec_small_dict.txt"),
                Script.LATIN to ScriptModel("PP-OCRv6_rec_small.onnx", "pp-ocrv6_rec_small_dict.txt"),
                Script.JAPANESE to ScriptModel("PP-OCRv6_rec_small.onnx", "pp-ocrv6_rec_small_dict.txt"),
            ),
        )
    }
}

data class OcrConfig(
    val useDet: Boolean = true,
    val useCls: Boolean = false,
    val minLineConfidence: Float = 0f,
    val maxLines: Int = 8,
    /** Rotate a crop that came out taller than it is wide, as PP-OCR does for vertical text. */
    val rotateTallCrops: Boolean = true,
)

/** One recognition with its stage breakdown: what a benchmark needs, and what a debug screen shows. */
data class OcrRun(
    val lines: List<OcrLine>,
    val detMs: Long,
    val recMs: Long,
    val cropCount: Int,
    val totalMs: Long,
)

/**
 * The whole engine: detector, optional orientation classifier, and one recogniser per script.
 *
 * Sessions are built lazily and only once each. Loading a model takes hundreds of milliseconds and
 * some memory, so [preload] exists for the app to warm the engine on a background dispatcher while
 * the UI shows a "preparing OCR" state; a call that needs a script nobody preloaded will load it on
 * the calling thread, which is why the Android adapter always calls in from a worker.
 */
class PpOcr(
    private val source: ModelSource,
    private val models: EngineModels,
    private val factory: InferenceFactory,
    private val config: OcrConfig = OcrConfig(),
    private val detConfig: DetConfig = DetConfig(),
    private val recConfig: RecConfig = RecConfig(),
) : AutoCloseable {

    private val det: TextDetector? by lazy {
        if (!config.useDet) null else TextDetector(factory.create(source.open(models.detFile)), detConfig)
    }
    private val cls: TextClassifier? by lazy {
        val file = models.clsFile
        if (!config.useCls || file == null) null else TextClassifier(factory.create(source.open(file)))
    }
    private val recognizers = HashMap<Script, TextRecognizer>()

    @Synchronized
    private fun recognizer(script: Script): TextRecognizer {
        recognizers[script]?.let { return it }
        val spec = models.scripts[script]
            ?: throw IllegalStateException(
                "no recogniser bundled for $script; model download for this script is not installed"
            )
        val dict = OcrDictionary.fromText(String(source.open(spec.dictFile), Charsets.UTF_8))
        val created = TextRecognizer(factory.create(source.open(spec.modelFile)), dict, recConfig)
        recognizers[script] = created
        return created
    }

    /** True when this script's sessions are already in memory. Cheap enough for a UI state check. */
    @Synchronized
    fun isLoaded(script: Script): Boolean = recognizers.containsKey(script)

    /** Build the sessions for [script] now, on the calling thread. Call it off the main thread. */
    fun preload(script: Script) {
        recognizer(script)
        det
        cls
    }

    fun recognize(image: RgbImage, script: Script = Script.CHINESE): OcrResult {
        val run = run(image, script)
        return OcrResult(run.lines, run.totalMs)
    }

    fun run(image: RgbImage, script: Script = Script.CHINESE): OcrRun {
        val started = System.nanoTime()
        val rec = recognizer(script)
        val quads = det?.detect(image) ?: emptyList()
        val detMs = (System.nanoTime() - started) / 1_000_000

        val recStart = System.nanoTime()
        val lines = ArrayList<OcrLine>()
        var cropCount = 0
        if (det == null) {
            // no detector: the crop is assumed to be one line already
            cropCount = 1
            readCrop(image, rec)?.let { lines.add(it) }
        } else {
            for (quad in quads) {
                if (lines.size >= config.maxLines) break
                var crop = ImageOps.perspectiveCrop(image, quad.corners) ?: continue
                if (config.rotateTallCrops && crop.height.toFloat() / crop.width >= 1.5f) {
                    crop = ImageOps.rotate90Ccw(crop)
                }
                crop = cls?.upright(crop) ?: crop
                cropCount++
                val line = readCrop(crop, rec) ?: continue
                if (line.text.isNotBlank() && line.confidence >= config.minLineConfidence) lines.add(line)
            }
        }
        val recMs = (System.nanoTime() - recStart) / 1_000_000
        return OcrRun(lines, detMs, recMs, cropCount, max(1, (System.nanoTime() - started) / 1_000_000))
    }

    private fun readCrop(crop: RgbImage, rec: TextRecognizer): OcrLine? {
        if (crop.width < 4 || crop.height < 4) return null
        return rec.recognize(crop)
    }

    override fun close() {
        recognizers.values.forEach { it.close() }
        recognizers.clear()
        runCatching { det?.close() }
        runCatching { cls?.close() }
    }
}

/**
 * The 0/180-degree text-line classifier. Subtitle crops are upright by construction, so the engine
 * ships with it off; it is here because the same pipeline reads full frames for other callers.
 */
class TextClassifier(private val session: Inference, private val threshold: Float = 0.9f) : AutoCloseable {

    fun upright(crop: RgbImage): RgbImage {
        val ratio = 192f / 48f
        val resizedW = minOf((48 * crop.width.toFloat() / crop.height).toInt().coerceAtLeast(1), 192)
        val resized = ImageOps.resizeBilinear(crop, resizedW, 48)
        val tensor = FloatArray(3 * 48 * 192)
        ImageOps.writeNormalizedChw(resized, tensor, 192, 48)
        val out = session.run(tensor, intArrayOf(1, 3, 48, 192))
        val classes = out.dims[out.dims.size - 1]
        var best = 0
        for (c in 1 until classes) if (out.data[c] > out.data[best]) best = c
        val prob = softmaxAt(out.data, classes, best)
        return if (best == 1 && prob > threshold) ImageOps.rotate180(crop) else crop
    }

    private fun softmaxAt(data: FloatArray, classes: Int, index: Int): Float {
        var max = data[0]
        for (i in 1 until classes) if (data[i] > max) max = data[i]
        var sum = 0.0
        for (i in 0 until classes) sum += kotlin.math.exp((data[i] - max).toDouble())
        return (kotlin.math.exp((data[index] - max).toDouble()) / sum).toFloat()
    }

    override fun close() = session.close()
}
