package dev.videosub.ocr.bench

import dev.videosub.ocr.DetConfig
import dev.videosub.ocr.DirectoryModelSource
import dev.videosub.ocr.EngineModels
import dev.videosub.ocr.ImageOps
import dev.videosub.ocr.LimitType
import dev.videosub.ocr.ClasspathModelSource
import dev.videosub.ocr.ModelSource
import dev.videosub.ocr.RgbImage
import dev.videosub.ocr.TextDetector
import dev.videosub.ocr.ort.OrtInference
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Dumps one crop through the detector stage by stage, for lining this port up against the Python
 * reference on identical pixels. Writes the network input and output as raw little-endian floats so
 * the two implementations can be compared numerically rather than by eyeballing boxes.
 */
fun main(args: Array<String>) {
    val opts = HashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val key = args[i].removePrefix("--")
        opts[key] = if (i + 1 < args.size && !args[i + 1].startsWith("--")) args[++i] else "true"
        i++
    }
    val imagePath = opts["image"]
    if (imagePath == null || opts.containsKey("help")) {
        println(
            """
            Dumps one crop through the detector stage by stage, for comparing this port against
            tools/det_probe.py on identical pixels.

              --image <file.png>       crop to inspect (required)
              --engine tiny|small      model set (default tiny)
              --models <dir>           model directory; default is the classpath
              --det-limit <px>         detector long-side cap (default 960)
              --det-limit-type max|min
              --dump-input <file.f32>  write the network input as raw floats
              --dump-prob <file.f32>   write the probability map as raw floats
            """.trimIndent(),
        )
        return
    }
    val image = ImageIO.read(File(imagePath))
    val pixels = IntArray(image.width * image.height)
    image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
    val rgb = RgbImage(image.width, image.height, pixels)
    val modelsDir = opts["models"]
    val source: ModelSource = if (modelsDir != null) DirectoryModelSource(File(modelsDir)) else ClasspathModelSource()
    val models = if (opts["engine"] == "small") EngineModels.v6Small else EngineModels.v6Tiny
    val detConfig = DetConfig(
        limitSideLen = opts["det-limit"]?.toInt() ?: 960,
        limitType = if (opts["det-limit-type"] == "min") LimitType.MIN else LimitType.MAX,
        thresh = opts["thresh"]?.toFloat() ?: 0.3f,
        boxThresh = opts["box-thresh"]?.toFloat() ?: 0.5f,
    )

    // same resize rule as TextDetector, duplicated here on purpose so the tool can dump the tensors
    val ratio = when (detConfig.limitType) {
        LimitType.MAX -> {
            val long = max(rgb.height, rgb.width)
            if (long > detConfig.limitSideLen) detConfig.limitSideLen.toFloat() / long else 1f
        }
        LimitType.MIN -> {
            val short = min(rgb.height, rgb.width)
            if (short < detConfig.limitSideLen) detConfig.limitSideLen.toFloat() / short else 1f
        }
    }
    val detH = max(32, (round(rgb.height * ratio / 32.0) * 32.0).toInt())
    val detW = max(32, (round(rgb.width * ratio / 32.0) * 32.0).toInt())
    val resized = ImageOps.resizeBilinear(rgb, detW, detH)
    val input = FloatArray(3 * detH * detW)
    ImageOps.writeNormalizedChw(resized, input, detW, detH)
    println("image=${rgb.width}x${rgb.height} detInput=${detW}x$detH")

    val session = OrtInference.factory(0).create(source.open(models.bundled.detFile))
    val out = session.run(input, intArrayOf(1, 3, detH, detW))
    val mapH = out.dims[out.dims.size - 2]
    val mapW = out.dims[out.dims.size - 1]
    val prob = out.data
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    var sum = 0.0
    for (v in prob) {
        if (v < lo) lo = v
        if (v > hi) hi = v
        sum += v
    }
    println("probMap=${mapW}x$mapH min=${"%.4f".format(lo)} max=${"%.4f".format(hi)} mean=${"%.4f".format(sum / prob.size)}")
    println("aboveThresh=${prob.count { it > detConfig.thresh }}")
    opts["dump-input"]?.let { writeFloats(File(it), input) }
    opts["dump-prob"]?.let { writeFloats(File(it), prob) }

    val det = TextDetector(session, detConfig)
    val quads = det.detect(rgb)
    println("boxes=${quads.size}")
    for ((n, q) in quads.withIndex()) {
        println("  box$n score=${"%.3f".format(q.score)} " +
            q.corners.joinToString(" ") { "(${"%.1f".format(it.x)},${"%.1f".format(it.y)})" })
    }
    det.close()
}

private fun writeFloats(file: File, values: FloatArray) {
    DataOutputStream(FileOutputStream(file).buffered()).use { out ->
        for (v in values) out.writeFloat(v)
    }
    println("wrote ${file.path} (${values.size} floats)")
}
