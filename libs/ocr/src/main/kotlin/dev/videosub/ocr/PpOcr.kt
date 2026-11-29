package dev.videosub.ocr

import kotlin.math.max

/** Where model bytes and dictionaries come from: a directory on the JVM, an asset manager on Android. */
interface ModelSource {
    /** Returns the bytes of [name], or throws if the model is not present. */
    fun open(name: String): ByteArray

    /**
     * Whether [name] can be opened, without reading it. Implementations override this: asking
     * whether a 21 MB model is installed must not cost a 21 MB read.
     */
    fun exists(name: String): Boolean = try {
        open(name)
        true
    } catch (_: Exception) {
        false
    }
}

class DirectoryModelSource(private val dir: java.io.File) : ModelSource {
    override fun open(name: String): ByteArray = java.io.File(dir, name).readBytes()
    override fun exists(name: String): Boolean = java.io.File(dir, name).isFile
}

/** Models sit at the classpath root, which is how `sourceSets.resources` packages ../models. */
class ClasspathModelSource(private val prefix: String = "/") : ModelSource {
    override fun open(name: String): ByteArray {
        val stream = javaClass.getResourceAsStream("$prefix$name")
            ?: throw IllegalStateException("model $name is not on the classpath under $prefix")
        return stream.use { it.readBytes() }
    }

    override fun exists(name: String): Boolean = javaClass.getResource("$prefix$name") != null
}

/** Builds one inference session from model bytes. Supplied by the platform module. */
fun interface InferenceFactory {
    fun create(modelBytes: ByteArray): Inference
}

/**
 * Which recogniser a script needs, and where its dictionary lives.
 *
 * [dictFile] is null when the dictionary should come from the model's own metadata — the shape a
 * downloaded model arrives in, so an install is one file with one hash rather than two files that
 * can drift apart.
 */
data class ScriptModel(val modelFile: String, val dictFile: String? = null)

/**
 * One detector and one recogniser per script, at one accuracy tier.
 *
 * [id] is what the session log says when a crop was read by this tier, so it has to name the actual
 * recogniser: two tiers that share a detector are still different answers.
 */
data class ModelTier(
    val id: String,
    val detFile: String,
    val rec: Map<Script, ScriptModel>,
)

/**
 * The model set an engine was built from. [tiers] is ordered fallback-first: the first tier is the
 * one that must work on a fresh install with no network, and later tiers are upgrades that take
 * precedence when their files are present. [ModelPolicy.FAST] pins the first, [ModelPolicy.AUTO]
 * takes the best installed.
 *
 * PP-OCRv6's multilingual recogniser carries simplified and traditional Chinese, Japanese and Latin
 * in one dictionary, so three scripts share a recogniser file; Korean is a separate model because
 * Hangul is not in that dictionary.
 */
class EngineModels(
    val tiers: List<ModelTier>,
    val clsFile: String? = null,
) {
    init {
        require(tiers.isNotEmpty()) { "an engine needs at least one tier" }
    }

    val bundled: ModelTier get() = tiers.first()

    companion object {
        private fun shared(model: String, dict: String): Map<Script, ScriptModel> = mapOf(
            Script.CHINESE to ScriptModel(model, dict),
            Script.LATIN to ScriptModel(model, dict),
            Script.JAPANESE to ScriptModel(model, dict),
        )

        /** PP-OCRv6 det_tiny + rec_tiny: 6.35 MB, the smallest set that reads Chinese. */
        val v6Tiny = EngineModels(
            tiers = listOf(ModelTier("v6-tiny", "PP-OCRv6_det_tiny.onnx", shared("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"))),
        )

        /** det_small + rec_tiny: a better detector for the same recogniser, 13.8 MB. */
        val v6Hybrid = EngineModels(
            tiers = listOf(ModelTier("v6-hybrid", "PP-OCRv6_det_small.onnx", shared("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt"))),
        )

        /** PP-OCRv6 det_small + rec_small: 31.2 MB, the accurate set. */
        val v6Small = EngineModels(
            tiers = listOf(ModelTier("v6-small", "PP-OCRv6_det_small.onnx", shared("PP-OCRv6_rec_small.onnx", "pp-ocrv6_rec_small_dict.txt"))),
        )

        /** The accurate recogniser as it arrives from a download: one file, dictionary inside it. */
        val v6AccurateDownload = ModelTier(
            id = "v6-accurate",
            detFile = "PP-OCRv6_det_small.onnx",
            rec = mapOf(
                Script.CHINESE to ScriptModel("PP-OCRv6_rec_small.onnx", null),
                Script.LATIN to ScriptModel("PP-OCRv6_rec_small.onnx", null),
                Script.JAPANESE to ScriptModel("PP-OCRv6_rec_small.onnx", null),
            ),
        )

        /**
         * What the app ships: det_small + rec_tiny inside the APK, and rec_small as an optional
         * upgrade dropped into filesDir/ocr-models when the person asks for the accurate model.
         * A missing or half-copied upgrade silently leaves the bundled tier in charge.
         */
        val v6BundledWithAccurateUpgrade = EngineModels(
            tiers = listOf(
                ModelTier("v6-bundled", "PP-OCRv6_det_small.onnx", shared("PP-OCRv6_rec_tiny.onnx", "pp-ocrv6_rec_tiny_dict.txt")),
                v6AccurateDownload,
            ),
        )
    }
}

/**
 * Which tier answers. [FAST] pins the bundled tier — the engine the APK cannot fail to have — and
 * [AUTO] takes the best tier whose files are all present.
 */
enum class ModelPolicy { FAST, AUTO }

/** The concrete files a script resolved to, and a name for them that a log line can carry. */
data class ActiveModel(
    val tierId: String,
    val detFile: String,
    val recFile: String,
    val dictFile: String?,
) {
    val id: String get() = "$tierId:$recFile"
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
    val modelId: String,
)

/**
 * The whole engine: detector, optional orientation classifier, and one recogniser per script.
 *
 * Sessions are built lazily and once each, keyed by model file, so tiers that share a detector share
 * one session. Loading a model takes hundreds of milliseconds, so [preload] exists for the app to
 * warm the engine on a background dispatcher while the UI shows a "preparing OCR" state. [reload]
 * re-resolves against the current [ModelSource] after an install or an uninstall.
 */
class PpOcr(
    private val source: ModelSource,
    private val models: EngineModels,
    private val factory: InferenceFactory,
    private val config: OcrConfig = OcrConfig(),
    private val detConfig: DetConfig = DetConfig(),
    private val recConfig: RecConfig = RecConfig(),
    var policy: ModelPolicy = ModelPolicy.AUTO,
) : AutoCloseable {

    private val detSessions = HashMap<String, TextDetector>()
    private val recSessions = HashMap<String, TextRecognizer>()
    private val dicts = HashMap<String, OcrDictionary>()
    private val resolutions = HashMap<Script, ActiveModel>()
    private var clsSession: TextClassifier? = null

    /** The tier that would answer [script] right now, or null when no tier has the files. */
    @Synchronized
    fun resolve(script: Script): ActiveModel? = resolutions[script] ?: chooseTier(script)?.also { resolutions[script] = it }

    /** The name the session log should carry for [script]'s answer, or "none". */
    @Synchronized
    fun activeModelId(script: Script): String = resolve(script)?.id ?: "none"

    @Synchronized
    private fun chooseTier(script: Script): ActiveModel? {
        // tiers runs fallback-first (the bundled one first, upgrades after), so preference is reversed
        val candidates = when (policy) {
            ModelPolicy.FAST -> models.tiers.take(1)
            ModelPolicy.AUTO -> models.tiers.asReversed()
        }
        for (tier in candidates) {
            val rec = tier.rec[script] ?: continue
            if (!source.exists(tier.detFile)) continue
            if (!source.exists(rec.modelFile)) continue
            val dict = rec.dictFile
            if (dict != null && !source.exists(dict)) continue
            return ActiveModel(tier.id, tier.detFile, rec.modelFile, dict)
        }
        return null
    }

    /** Drop what was resolved and rebuild on next use — call it after installing a model. */
    @Synchronized
    fun reload(script: Script? = null) {
        if (script == null) resolutions.clear() else resolutions.remove(script)
    }

    private fun detectorFor(file: String): TextDetector? {
        if (!config.useDet) return null
        return detSessions.getOrPut(file) { TextDetector(factory.create(source.open(file)), detConfig) }
    }

    private fun recognizerFor(active: ActiveModel): TextRecognizer =
        recSessions.getOrPut(active.recFile) {
            val session = factory.create(source.open(active.recFile))
            val dict = try {
                dictionaryFor(active, session)
            } catch (e: Exception) {
                session.close()
                throw e
            }
            TextRecognizer(session, dict, recConfig)
        }

    /**
     * The dictionary for a recogniser: the bundled text file when the tier has one, otherwise the
     * one embedded in the model. A model with neither is refused here rather than producing
     * silently empty text, so a half-finished install cannot masquerade as a working engine.
     */
    private fun dictionaryFor(active: ActiveModel, session: Inference): OcrDictionary {
        val file = active.dictFile
        if (file != null && source.exists(file)) {
            return dicts.getOrPut(file) { OcrDictionary.fromText(String(source.open(file), Charsets.UTF_8)) }
        }
        val embedded = session.metadata("character")
            ?: throw IllegalStateException("no dictionary for " + active.recFile + ": neither a dictionary file nor model metadata")
        return dicts.getOrPut(active.recFile + "#meta") {
            OcrDictionary.fromText(embedded)
        }
    }

    private fun classifier(): TextClassifier? {
        if (!config.useCls) return null
        val file = models.clsFile ?: return null
        clsSession?.let { return it }
        val created = TextClassifier(factory.create(source.open(file)))
        clsSession = created
        return created
    }

    /** True when this script's sessions are already in memory. Cheap enough for a UI state check. */
    @Synchronized
    fun isLoaded(script: Script): Boolean {
        val active = resolutions[script] ?: return false
        return recSessions.containsKey(active.recFile)
    }

    /** Build the sessions for [script] now, on the calling thread. Call it off the main thread. */
    fun preload(script: Script) {
        val active = resolve(script) ?: throw missing(script)
        detectorFor(active.detFile)
        recognizerFor(active)
        classifier()
    }

    fun recognize(image: RgbImage, script: Script = Script.CHINESE): OcrResult {
        val run = run(image, script)
        return OcrResult(run.lines, run.totalMs, run.modelId)
    }

    fun run(image: RgbImage, script: Script = Script.CHINESE): OcrRun {
        val started = System.nanoTime()
        val active = resolve(script) ?: throw missing(script)
        val rec = recognizerFor(active)
        val det = detectorFor(active.detFile)
        val quads = det?.detect(image) ?: emptyList()
        val detMs = (System.nanoTime() - started) / 1_000_000

        val recStart = System.nanoTime()
        val lines = ArrayList<OcrLine>()
        var cropCount = 0
        if (det == null) {
            cropCount = 1
            readCrop(image, rec)?.let { lines.add(it) }
        } else {
            val classifier = classifier()
            for (quad in quads) {
                if (lines.size >= config.maxLines) break
                var crop = ImageOps.perspectiveCrop(image, quad.corners) ?: continue
                if (config.rotateTallCrops && crop.height.toFloat() / crop.width >= 1.5f) {
                    crop = ImageOps.rotate90Ccw(crop)
                }
                if (classifier != null) crop = classifier.upright(crop)
                cropCount++
                val line = readCrop(crop, rec) ?: continue
                if (line.text.isNotBlank() && line.confidence >= config.minLineConfidence) lines.add(line)
            }
        }
        val recMs = (System.nanoTime() - recStart) / 1_000_000
        return OcrRun(lines, detMs, recMs, cropCount, max(1, (System.nanoTime() - started) / 1_000_000), active.id)
    }

    private fun readCrop(crop: RgbImage, rec: TextRecognizer): OcrLine? {
        if (crop.width < 4 || crop.height < 4) return null
        return rec.recognize(crop)
    }

    private fun missing(script: Script): IllegalStateException {
        // Naming the absent file per tier is what separates "the user has not installed the upgrade
        // yet" from "this build bundled a model set whose weights it never packaged" — the second
        // one used to read as a plain missing model and cost a debugging session.
        val detail = models.tiers.joinToString("; ") { tier ->
            val rec = tier.rec[script]
            if (rec == null) {
                "${tier.id} does not serve $script"
            } else {
                val absent = listOfNotNull(tier.detFile, rec.modelFile, rec.dictFile).filterNot { source.exists(it) }
                if (absent.isEmpty()) "${tier.id} has every file" else "${tier.id} lacks ${absent.joinToString(", ")}"
            }
        }
        return IllegalStateException(
            "no $script model available; tiers tried: $detail. Weights are bundled in the APK or " +
                "dropped into filesDir/ocr-models",
        )
    }

    override fun close() {
        recSessions.values.forEach { it.close() }
        recSessions.clear()
        detSessions.values.forEach { it.close() }
        detSessions.clear()
        runCatching { clsSession?.close() }
        clsSession = null
        resolutions.clear()
    }
}

/**
 * The 0/180-degree text-line classifier. Subtitle crops are upright by construction, so the engine
 * ships with it off; it is here because the same pipeline reads full frames for other callers.
 */
class TextClassifier(private val session: Inference, private val threshold: Float = 0.9f) : AutoCloseable {

    fun upright(crop: RgbImage): RgbImage {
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
