package dev.videosub.ocr

/**
 * Script of the text the recogniser should expect.
 *
 * [CHINESE] is the multilingual PP-OCR model that carries simplified and traditional Chinese,
 * Latin, and Japanese in one dictionary, so it is the right default for a subtitle track of
 * unknown origin. [JAPANESE] and [LATIN] bias the recogniser towards their script when the caller
 * knows it. [KOREAN] needs its own recogniser: Hangul is not in the multilingual dictionary.
 */
enum class Script(val id: String) {
    CHINESE("ch"),
    LATIN("latin"),
    JAPANESE("japan"),
    KOREAN("korean"),
}

/** One recognised text line, in reading order, with the recogniser's mean character confidence. */
data class OcrLine(val text: String, val confidence: Float)

/**
 * All lines found in one crop, plus how long the whole call took and which model answered.
 *
 * [modelId] names the detector and recogniser that actually ran, e.g.
 * `v6-accurate:PP-OCRv6_rec_small.onnx` — a value the session log can carry and the UI can show.
 * A pipeline that silently switches engines is a bug that looks like success, so every answer says
 * which model produced it.
 */
data class OcrResult(val lines: List<OcrLine>, val elapsedMs: Long, val modelId: String = "") {
    /** The lines joined by a space: what a translator or a subtitle cue wants. */
    val text: String get() = lines.joinToString(" ") { it.text }
    val meanConfidence: Float get() = if (lines.isEmpty()) 0f else lines.sumOf { it.confidence.toDouble() }.toFloat() / lines.size
}

/**
 * A crop to recognise, as packed ARGB_8888 pixels in row-major order — exactly what
 * `android.graphics.Bitmap.getPixels` produces, so the Android adapter is a copy and nothing else.
 */
class RgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "empty image" }
        require(pixels.size >= width * height) { "pixel array is ${pixels.size}, need ${width * height}" }
    }

    companion object {
        fun fromArgb(pixels: IntArray, width: Int, height: Int) = RgbImage(width, height, pixels)
    }
}
