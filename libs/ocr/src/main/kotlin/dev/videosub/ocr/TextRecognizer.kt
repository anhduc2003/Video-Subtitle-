package dev.videosub.ocr

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Recogniser settings. [height] and [baseWidth] are PP-OCR's own (a 48 px tall line, and a minimum
 * aspect ratio of 320/48), [maxRatio] bounds the input width so a pathological crop cannot ask for
 * a 10000 px tensor.
 */
data class RecConfig(
    val height: Int = 48,
    val baseWidth: Int = 320,
    val maxRatio: Float = 24f,
)

/**
 * The character set a recogniser emits, in model output order: index 0 is the CTC blank, then the
 * dictionary's own order, then a space — PP-OCR trains with `use_space_char`, so the space is the
 * last class and not one of the dictionary entries.
 */
class OcrDictionary private constructor(private val chars: List<String>) {

    val classCount: Int get() = chars.size

    fun charAt(index: Int): String = if (index < 0 || index >= chars.size) "" else chars[index]

    companion object {
        fun fromLines(lines: List<String>): OcrDictionary {
            val table = ArrayList<String>(lines.size + 2)
            table.add("") // CTC blank
            table.addAll(lines)
            table.add(" ")
            return OcrDictionary(table)
        }

        fun fromText(text: String): OcrDictionary =
            fromLines(text.split("\r\n", "\n", "\r").filter { it.isNotEmpty() })

        /** Two entries plus the space, for unit tests that only need the decoding shape. */
        fun synthetic(entries: List<String>): OcrDictionary {
            val table = ArrayList<String>(entries.size + 2)
            table.add("")
            table.addAll(entries)
            table.add(" ")
            return OcrDictionary(table)
        }
    }
}

/**
 * PP-OCR's CTC recogniser: resize the line to 48 px tall keeping its aspect ratio, pad the batch
 * width with the normalised 0 that means mid-grey, run, and greedily decode.
 */
class TextRecognizer(
    private val session: Inference,
    private val dictionary: OcrDictionary,
    private val config: RecConfig = RecConfig(),
) : AutoCloseable {

    override fun close() = session.close()

    fun recognize(line: RgbImage): OcrLine {
        val h = line.height
        val w = line.width
        val ratio = w.toFloat() / h
        val maxRatio = max(config.baseWidth.toFloat() / config.height, min(ratio, config.maxRatio))
        val inputW = (config.height * maxRatio).toInt().coerceAtLeast(1)
        val resizedW = min(ceil(config.height * ratio).toInt(), inputW).coerceAtLeast(1)
        val resized = ImageOps.resizeBilinear(line, resizedW, config.height)
        val tensor = FloatArray(3 * config.height * inputW)
        ImageOps.writeNormalizedChw(resized, tensor, inputW, config.height)
        val out = session.run(tensor, intArrayOf(1, 3, config.height, inputW))
        return decode(out)
    }

    /** Greedy CTC: argmax per step, collapse repeats, drop the blank, average the kept confidences. */
    fun decode(out: Tensor): OcrLine {
        val steps = out.dims[out.dims.size - 2]
        val classes = out.dims[out.dims.size - 1]
        val text = StringBuilder()
        var sum = 0f
        var count = 0
        var prev = -1
        for (t in 0 until steps) {
            val base = t * classes
            var best = 0
            var bestProb = out.data[base]
            for (c in 1 until classes) {
                val v = out.data[base + c]
                if (v > bestProb) {
                    bestProb = v
                    best = c
                }
            }
            if (best != 0 && best != prev) {
                text.append(dictionary.charAt(best))
                sum += bestProb
                count++
            }
            prev = best
        }
        return OcrLine(text.toString(), if (count == 0) 0f else sum / count)
    }
}
