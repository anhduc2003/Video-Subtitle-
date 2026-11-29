package dev.videosub.vi.ocr

import android.content.Context
import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.OcrResult
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleOcr
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Reads the subtitle band at roughly 4 fps with ML Kit Text Recognition v2 and groups the results
 * into cues.
 *
 * Latin and Chinese recognisers are bundled. With [OcrScript.AUTO] two frames are read once per
 * bundled recogniser and the script that produces the most characters of its own writing system
 * wins, so the app does not need the language up front. The crop is upscaled to at least 640 px wide
 * before recognition: ML Kit loses condensed broadcast subtitles at native resolution. Long videos
 * lower the sampling rate instead of sampling for an hour, so `fps x duration` never exceeds
 * [MAX_SAMPLES].
 */
class MlKitSubtitleOcr(private val context: Context) : SubtitleOcr {

    private val recognizers: Map<OcrScript, TextRecognizer> = buildMap {
        put(OcrScript.LATIN, TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS))
        put(OcrScript.CHINESE, TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()))
        // To add Japanese, Korean or Devanagari: add the text-recognition-<script> dependency, add the
        // value to OcrScript, and add one entry here. Nothing else changes.
    }

    override val supportedScripts: List<OcrScript> = recognizers.keys.sortedBy { it.ordinal }

    override suspend fun readCues(
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        script: OcrScript,
        onProgress: (Float) -> Unit,
    ): OcrResult = withContext(Dispatchers.Default) {
        if (info.durationMs <= 0L) return@withContext OcrResult(emptyList(), 0, 0, script)

        val durationSeconds = info.durationMs / 1000.0
        val fps = min(TARGET_FPS, MAX_SAMPLES / durationSeconds).coerceAtLeast(MIN_FPS)
        val intervalMs = (1000.0 / fps).roundToLong().coerceAtLeast(1L)
        val sampleCount = min(MAX_SAMPLES, (durationSeconds * fps).toInt() + 1).coerceAtLeast(1)

        val samples = ArrayList<OcrSample>(sampleCount)
        var framesRead = 0
        var framesWithText = 0
        var resolvedScript = script

        VideoFrameSource(context, info).use { source ->
            if (script == OcrScript.AUTO) {
                resolvedScript = guessScript(source, info, timeline, boxFinder)
            }
            val recognizer = recognizers[resolvedScript] ?: recognizers.getValue(OcrScript.LATIN)

            for (index in 0 until sampleCount) {
                ensureActive()
                val timeMs = min(info.durationMs, intervalMs / 2 + index * intervalMs)
                val frame = source.frameAt(timeMs, targetWidth = DECODE_WIDTH)
                if (frame != null) {
                    framesRead++
                    // The crop follows the caption on this very frame, not a band fixed per video.
                    val box = captionBoxAt(frame, boxFinder)
                        ?: timeline.boxAt(timeMs)
                        ?: timeline.fallbackBand?.let(SubtitleBox::fromBand)
                    val text = if (box != null) {
                        readBox(source, frame, box, recognizer, resolvedScript)
                    } else {
                        ""
                    }
                    frame.recycle()
                    if (text.isNotBlank()) framesWithText++
                    samples += OcrSample(timeMs, text, box)
                }
                onProgress((index + 1).toFloat() / sampleCount)
            }
        }

        OcrResult(
            cues = CueBuilder.build(samples, intervalMs),
            sampledFrames = framesRead,
            framesWithText = framesWithText,
            script = resolvedScript,
        )
    }

/** Finds the caption box on a decoded frame, using a cheap downscaled copy for the search. */
    private fun captionBoxAt(frame: Bitmap, boxFinder: TextBoxFinder): SubtitleBox? {
        val analysisWidth = min(frame.width, BOX_SEARCH_WIDTH)
        val analysisHeight = (frame.height.toFloat() * analysisWidth / frame.width).toInt().coerceAtLeast(16)
        val scaled = Bitmap.createScaledBitmap(frame, analysisWidth, analysisHeight, false)
        return try {
            val pixels = IntArray(analysisWidth * analysisHeight)
            scaled.getPixels(pixels, 0, analysisWidth, 0, 0, analysisWidth, analysisHeight)
            boxFinder.findBox(pixels, analysisWidth, analysisHeight)
        } finally {
            scaled.recycle()
        }
    }

    /** Reads two frames with every bundled recogniser and keeps the script that reads most. */
    private suspend fun guessScript(
        source: VideoFrameSource,
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
    ): OcrScript {
        val probeTimes = listOf(info.durationMs * 3 / 10, info.durationMs * 6 / 10)
        var best = supportedScripts.firstOrNull() ?: OcrScript.LATIN
        var bestScore = -1
        for (candidate in supportedScripts) {
            val recognizer = recognizers[candidate] ?: continue
            var score = 0
            for (timeMs in probeTimes) {
                val frame = source.frameAt(timeMs, targetWidth = DECODE_WIDTH) ?: continue
                val box = captionBoxAt(frame, boxFinder)
                    ?: timeline.boxAt(timeMs)
                    ?: timeline.fallbackBand?.let(SubtitleBox::fromBand)
                val text = if (box != null) readBox(source, frame, box, recognizer, candidate) else ""
                frame.recycle()
                score += scriptCharacterCount(candidate, text)
            }
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    private fun scriptCharacterCount(script: OcrScript, text: String): Int {
        val normalized = TextNormalizer.normalize(text)
        if (!TextNormalizer.isPlausible(normalized)) return 0
        return normalized.count { character ->
            when (script) {
                OcrScript.CHINESE -> character.code in 0x3400..0x4DBF || character.code in 0x4E00..0x9FFF
                OcrScript.JAPANESE -> character.code in 0x3040..0x30FF || character.code in 0x4E00..0x9FFF
                OcrScript.KOREAN -> character.code in 0xAC00..0xD7AF
                OcrScript.DEVANAGARI -> character.code in 0x0900..0x097F
                else -> character.code in 0x0041..0x024F || character.code in 0x1E00..0x1EFF
            }
        }
    }

    private suspend fun readBox(
        source: VideoFrameSource,
        frame: Bitmap,
        box: SubtitleBox,
        recognizer: TextRecognizer,
        script: OcrScript,
    ): String {
        val crop = source.crop(frame, box)
        val prepared = upscale(crop)
        val image = InputImage.fromBitmap(prepared, 0)
        val text = try {
            val result = recognizer.process(image).awaitResult()
            val separator = if (isCjk(script)) "" else " "
            result.textBlocks
                .flatMap { block -> block.lines.map { it.text } }
                .joinToString(separator)
        } catch (e: Exception) {
            ""
        } finally {
            if (prepared !== crop) prepared.recycle()
            crop.recycle()
        }
        return text
    }

    private fun isCjk(script: OcrScript): Boolean = when (script) {
        OcrScript.CHINESE, OcrScript.JAPANESE, OcrScript.KOREAN -> true
        else -> false
    }

    private fun upscale(crop: Bitmap): Bitmap {
        if (crop.width >= MIN_RECOGNITION_WIDTH) return crop
        val scale = MIN_RECOGNITION_WIDTH.toFloat() / crop.width
        return Bitmap.createScaledBitmap(
            crop,
            MIN_RECOGNITION_WIDTH,
            (crop.height * scale).roundToInt().coerceAtLeast(16),
            true,
        )
    }

    private companion object {
        const val TARGET_FPS = 4.0
        const val MIN_FPS = 0.5
        const val MAX_SAMPLES = 6000
        const val DECODE_WIDTH = 960
        const val MIN_RECOGNITION_WIDTH = 640
        const val BOX_SEARCH_WIDTH = 360
    }
}
