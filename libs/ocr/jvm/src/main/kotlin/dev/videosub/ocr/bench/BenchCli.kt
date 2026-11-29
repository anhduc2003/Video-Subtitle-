package dev.videosub.ocr.bench

import dev.videosub.ocr.DetConfig
import dev.videosub.ocr.DirectoryModelSource
import dev.videosub.ocr.EngineModels
import dev.videosub.ocr.ModelSource
import dev.videosub.ocr.OcrConfig
import dev.videosub.ocr.ClasspathModelSource
import dev.videosub.ocr.PpOcr
import dev.videosub.ocr.RecConfig
import dev.videosub.ocr.RgbImage
import dev.videosub.ocr.Script
import dev.videosub.ocr.ort.OrtInference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.system.exitProcess

/**
 * Runs the engine over a corpus of subtitle crops and writes per-crop timings and text as JSON.
 *
 * This is the only place a latency number in the report comes from: desktop JVM, one crop at a
 * time, the same `PpOcr.recognize` the Android adapter calls. Nothing here is a device measurement.
 */
fun main(args: Array<String>) {
    val opts = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (!a.startsWith("--")) {
            System.err.println("unexpected argument $a")
            exitProcess(2)
        }
        val key = a.removePrefix("--")
        val value = if (i + 1 < args.size && !args[i + 1].startsWith("--")) args[++i] else "true"
        opts[key] = value
        i++
    }
    if (opts.containsKey("help") || !opts.containsKey("manifest")) {
        printUsage()
        return
    }

    val manifestFile = File(opts.getValue("manifest"))
    val cropsDir = File(opts["crops"] ?: manifestFile.parentFile.path)
    val manifest = Json.parseToJsonElement(manifestFile.readText()).jsonObject
    val limit = opts["limit"]?.toInt() ?: 0
    val entries = manifest.getValue("crops").jsonArray.map { it.jsonObject }.let { if (limit > 0) it.take(limit) else it }
    val engine = opts["engine"] ?: "tiny"
    val models = when (engine) {
        "small" -> EngineModels.v6Small
        "hybrid" -> EngineModels.v6Hybrid
        else -> EngineModels.v6Tiny
    }
    val modelDir = opts["models"]
    val source: ModelSource = if (modelDir != null) DirectoryModelSource(File(modelDir)) else ClasspathModelSource()
    val requiredFiles = models.tiers
        .flatMap { tier -> listOf(tier.detFile) + tier.rec.values.flatMap { listOfNotNull(it.modelFile, it.dictFile) } }
        .distinct()
    for (file in requiredFiles) {
        require(source.exists(file)) { "missing $file in ${modelDir ?: "classpath"}" }
    }

    val scale = opts["scale"]?.toFloat() ?: 1f
    val script = when (opts["script"] ?: "ch") {
        "latin" -> Script.LATIN
        "japan" -> Script.JAPANESE
        "korean" -> Script.KOREAN
        else -> Script.CHINESE
    }
    val config = OcrConfig(
        useDet = !opts.containsKey("no-det"),
        useCls = opts.containsKey("cls"),
        minLineConfidence = opts["min-conf"]?.toFloat() ?: 0f,
    )
    val detConfig = DetConfig(
        limitSideLen = opts["det-limit"]?.toInt() ?: 960,
        limitType = if (opts["det-limit-type"] == "min") dev.videosub.ocr.LimitType.MIN else dev.videosub.ocr.LimitType.MAX,
    )
    val recConfig = RecConfig(
        maxRatio = opts["rec-max-ratio"]?.toFloat() ?: 24f,
    )
    val threads = opts["threads"]?.toInt() ?: 0

    val warmup = opts["warmup"]?.toInt() ?: 5
    val repeats = opts["repeat"]?.toInt() ?: 3
    val outFile = opts["out"]?.let { File(it) }

    val loadStart = System.nanoTime()
    val pp = PpOcr(source, models, OrtInference.factory(threads), config, detConfig, recConfig)
    pp.preload(script)
    val loadMs = (System.nanoTime() - loadStart) / 1_000_000
    println("engine=$engine script=$script scale=$scale det=$config.useDet loadMs=$loadMs threads=${if (threads == 0) "default" else threads}")

    val images = entries.mapNotNull { e ->
        val id = e.getValue("id").jsonPrimitive.content
        val file = File(cropsDir, e.getValue("file").jsonPrimitive.content)
        if (!file.isFile) {
            System.err.println("missing crop $file")
            return@mapNotNull null
        }
        val img = ImageIO.read(file) ?: return@mapNotNull null
        var rgbImage = rgbOf(img)
        if (scale != 1f) {
            rgbImage = dev.videosub.ocr.ImageOps.resizeBilinear(
                rgbImage,
                max(1, (rgbImage.width * scale).toInt()),
                max(1, (rgbImage.height * scale).toInt()),
            )
        }
        Triple(id, rgbImage, e)
    }
    println("corpus=${images.size} crops from $cropsDir")

    // warm up the JIT and the session on a spread of the corpus, not on the first crops twice
    if (warmup > 0) {
        for (k in 0 until warmup) {
            val (_, img, _) = images[k % images.size]
            pp.run(img, script)
        }
    }

    val results = buildJsonArray {
        for ((id, img, entry) in images) {
            val totals = LongArray(repeats)
            val dets = LongArray(repeats)
            val recs = LongArray(repeats)
            var text = ""
            var conf = 0f
            var crops = 0
            for (r in 0 until repeats) {
                val run = pp.run(img, script)
                totals[r] = run.totalMs
                dets[r] = run.detMs
                recs[r] = run.recMs
                crops = run.cropCount
                if (r == repeats - 1) {
                    text = run.lines.joinToString(" ") { it.text }
                    conf = if (run.lines.isEmpty()) 0f else run.lines.sumOf { it.confidence.toDouble() }.toFloat() / run.lines.size
                }
            }
            // the median of the repeats is the sample that a scheduler hiccup cannot drag up
            add(buildJsonObject {
                put("id", id)
                put("width", img.width)
                put("height", img.height)
                put("timeMs", entry["timeMs"]?.jsonPrimitive?.content ?: "")
                put("text", text)
                put("confidence", conf)
                put("cropCount", crops)
                put("totalMs", median(totals))
                put("detMs", median(dets))
                put("recMs", median(recs))
            })
        }
    }

    val totals = results.map { it.jsonObject.getValue("totalMs").jsonPrimitive.content.toLong() }.sorted()
    val dets = results.map { it.jsonObject.getValue("detMs").jsonPrimitive.content.toLong() }.sorted()
    val recs = results.map { it.jsonObject.getValue("recMs").jsonPrimitive.content.toLong() }.sorted()
    println("per-crop total  mean=${"%.2f".format(mean(totals))}ms p50=${pct(totals, 50)}ms p95=${pct(totals, 95)}ms max=${totals.last()}ms")
    println("per-crop det    mean=${"%.2f".format(mean(dets))}ms p50=${pct(dets, 50)}ms p95=${pct(dets, 95)}ms")
    println("per-crop rec    mean=${"%.2f".format(mean(recs))}ms p50=${pct(recs, 50)}ms p95=${pct(recs, 95)}ms")
    val empty = results.count { it.jsonObject.getValue("text").jsonPrimitive.content.isBlank() }
    println("crops with no text: $empty / ${results.size}")
    val show = opts["print-sample"]?.toInt() ?: 0
    for (k in 0 until minOf(show, results.size)) {
        val o = results[k].jsonObject
        println("  " + o.getValue("id").jsonPrimitive.content + " [" + o.getValue("width").jsonPrimitive.content + "x" + o.getValue("height").jsonPrimitive.content + "] conf=" +
            "%.2f".format(o.getValue("confidence").jsonPrimitive.content.toFloat()) + " " + o.getValue("totalMs").jsonPrimitive.content + "ms  " + o.getValue("text").jsonPrimitive.content)
    }

    val doc = buildJsonObject {
        put("engine", engine)
        put("script", script.id)
        put("scale", scale)
        put("useDet", config.useDet)
        put("useCls", config.useCls)
        put("detLimitSideLen", detConfig.limitSideLen)
        put("detLimitType", detConfig.limitType.name.lowercase())
        put("recMaxRatio", recConfig.maxRatio)
        put("threads", threads)
        put("loadMs", loadMs)
        put("cpu", System.getenv("HOSTTYPE") ?: System.getProperty("os.arch"))
        put("javaVersion", System.getProperty("java.version"))
        put("processors", Runtime.getRuntime().availableProcessors())
        put("warmup", warmup)
        put("repeats", repeats)
        put("crops", results)
    }
    if (outFile != null) {
        outFile.parentFile?.mkdirs()
        outFile.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), doc))
        println("wrote ${outFile.path}")
    }
    pp.close()
}

private fun rgbOf(img: java.awt.image.BufferedImage): RgbImage {
    val w = img.width
    val h = img.height
    val pixels = IntArray(w * h)
    img.getRGB(0, 0, w, h, pixels, 0, w)
    return RgbImage(w, h, pixels)
}

private fun median(values: LongArray): Long {
    val sorted = values.sorted()
    return sorted[sorted.size / 2]
}

private fun mean(sorted: List<Long>): Double = sorted.sum().toDouble() / sorted.size

private fun pct(sorted: List<Long>, p: Int): Long {
    if (sorted.isEmpty()) return 0
    val idx = ((sorted.size - 1) * p / 100.0).toInt().coerceIn(0, sorted.size - 1)
    return sorted[idx]
}

private fun printUsage() {
    println(
        """
        Runs PP-OCR over a crop corpus on this JVM.

          --manifest <file.json>   corpus manifest (required)
          --crops <dir>            crop directory (default: the manifest's directory)
          --engine tiny|hybrid|small  model set (default tiny)
          --models <dir>           model directory; default is the classpath
          --script ch|latin|japan|korean
          --scale <float>          upscale crops before recognition (default 1.0)
          --no-det                 skip the detector: treat each crop as one line
          --cls                    enable the 0/180 classifier
          --det-limit <px>         detector long-side cap (default 960)
          --det-limit-type max|min
          --rec-max-ratio <f>      recogniser width cap (default 24)
          --min-conf <float>       drop lines below this confidence
          --threads <n>            ONNX Runtime intra-op threads (default: its own)
          --warmup <n> --repeat <n>
          --limit <n>              only the first n crops
          --print-sample <n>       print the first n recognised texts
          --out <file.json>
        """.trimIndent(),
    )
}
