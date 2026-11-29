package dev.videosub.vi.ocr

import android.content.Context
import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.CueBox
import dev.videosub.vi.pipeline.InputLimits
import dev.videosub.vi.pipeline.OcrEngineUnavailableException
import dev.videosub.vi.pipeline.OcrResult
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.SubtitleBox
import dev.videosub.vi.pipeline.SubtitleOcr
import dev.videosub.vi.pipeline.SubtitleTimeline
import dev.videosub.vi.pipeline.SubtitleTrack
import dev.videosub.vi.pipeline.TextBoxFinder
import dev.videosub.vi.pipeline.VideoFrameSource
import dev.videosub.vi.pipeline.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Reads the burned-in text with ML Kit Text Recognition v2.
 *
 * Two ways in, and the timeline decides which one:
 *
 * - **Per cue** ([SubtitleTimeline.cueTracks]): the detector already knows each caption's window, so
 *   one frame from the middle of every cue is recognised — plus one retry from a quarter or three
 *   quarters of the way through when that first read comes back empty or too short. On an 11-minute
 *   video this is a few hundred recognitions instead of thousands, and every one of them lands on a
 *   frame the detector says has a caption.
 * - **Per frame** (a sparse band scan): the old behaviour, sampling at [InputLimits.samplePlan]'s
 *   rate and grouping the reads into cues with [CueBuilder]. Slower, but it needs nothing from the
 *   detector beyond a band.
 *
 * Latin and Chinese recognisers are bundled. With [OcrScript.AUTO] a few frames are read with each
 * bundled recogniser and the script that produces the most characters of its own writing system
 * wins, so the app does not need the language up front. Crops are upscaled to at least 640 px wide:
 * ML Kit loses condensed broadcast subtitles at native resolution.
 *
 * Reading cues is parallel on devices with memory to spare (two workers, one on a low-RAM device).
 * Each worker has its own `VideoFrameSource` — a `MediaMetadataRetriever` belongs to one thread — and
 * its own recogniser client.
 */
class MlKitSubtitleOcr(
    private val context: Context,
    private val lowRamDevice: () -> Boolean = { false },
    private val onNote: (String) -> Unit = {},
) : SubtitleOcr {

    /**
     * Created lazily and defensively: a device without Play Services, or with a broken ML Kit
     * installation, must produce a clear failure instead of taking the process down.
     */
    private val recognizers: Map<OcrScript, TextRecognizer> by lazy {
        buildMap {
            runCatching { put(OcrScript.LATIN, TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)) }
            runCatching {
                put(OcrScript.CHINESE, TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()))
            }
            // To add Japanese, Korean or Devanagari: add the text-recognition-<script> dependency, add
            // the value to OcrScript, and add one entry here. Nothing else changes.
        }
    }

    /** Extra clients for the second worker, created only when a run actually uses two. */
    private val extraRecognizers = HashMap<OcrScript, TextRecognizer>()

    override val supportedScripts: List<OcrScript> = BUNDLED_SCRIPTS

    override suspend fun readCues(
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        script: OcrScript,
        onProgress: (Float) -> Unit,
    ): OcrResult = withContext(Dispatchers.Default) {
        if (info.durationMs <= 0L) return@withContext OcrResult(emptyList(), 0, 0, script)
        onNote("recognisers available: ${recognizers.keys.map { it.name }}")
        if (recognizers.isEmpty()) throw OcrEngineUnavailableException()

        val plan = InputLimits.samplePlan(info.durationMs, lowRamDevice())
        val cues = timeline.tracks.filter { it.boxes.isNotEmpty() && it.endMs > it.startMs }
        if (timeline.cueTracks && cues.size >= MIN_CUES_FOR_PER_CUE_READ) {
            readPerCue(info, cues, timeline, boxFinder, script, plan.decodeWidth, onProgress)
        } else {
            readBySampling(info, timeline, boxFinder, script, plan, onProgress)
        }
    }

    // ---- per-cue reading ---------------------------------------------------------------------

    private suspend fun readPerCue(
        info: VideoInfo,
        tracks: List<SubtitleTrack>,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        script: OcrScript,
        decodeWidth: Int,
        onProgress: (Float) -> Unit,
    ): OcrResult {
        val workers = if (lowRamDevice()) 1 else 2
        val probeTimes = tracks.take(SCRIPT_PROBES).map { (it.startMs + it.endMs) / 2 }
        val resolvedScript = if (script == OcrScript.AUTO) {
            VideoFrameSource(context, info).use { source ->
                resolveScript(source, info, timeline, boxFinder, decodeWidth, probeTimes)
            }
        } else {
            script
        }
        val pool = recognizerPool(resolvedScript, workers)

        onNote(
            "reading ${tracks.size} cues with $workers worker(s), decode width $decodeWidth, " +
                "script $resolvedScript",
        )

        val completed = AtomicInteger(0)
        val sources = List(workers) { VideoFrameSource(context, info) }
        try {
            val found = coroutineScope {
                val permits = Semaphore(workers)
                tracks.mapIndexed { index, track ->
                    async(Dispatchers.Default) {
                        permits.withPermit {
                            val source = sources[index % workers]
                            val recognizer = pool[index % workers]
                            val cue = readTrack(info, source, track, timeline, recognizer, resolvedScript)
                            onProgress(completed.incrementAndGet().toFloat() / tracks.size)
                            cue
                        }
                    }
                }.awaitAll()
            }
            val cues = CueBuilder.mergeSameText(found.filterNotNull()).sortedBy { it.startMs }
            val framesRead = sources.sumOf { it.decodedFrames }
            onNote("read ${cues.size} cues from ${tracks.size} windows in $framesRead decoded frames")
            return OcrResult(
                cues = cues,
                sampledFrames = framesRead,
                framesWithText = cues.size,
                script = resolvedScript,
            )
        } finally {
            sources.forEach { runCatching { it.close() } }
        }
    }

    /** Reads one detector cue, with at most one extra look when the middle frame comes back empty. */
    private suspend fun readTrack(
        info: VideoInfo,
        source: VideoFrameSource,
        track: SubtitleTrack,
        timeline: SubtitleTimeline,
        recognizer: TextRecognizer,
        script: OcrScript,
    ): Cue? {
        val duration = track.endMs - track.startMs
        val probes = ArrayList<Long>(3)
        probes += (track.startMs + track.endMs) / 2
        if (duration >= RETRY_MIN_DURATION_MS) {
            probes += track.startMs + duration / 4
            probes += track.startMs + (duration * 3) / 4
        }

        var best = ""
        var bestBox: SubtitleBox? = null
        for (timeMs in probes) {
            currentCoroutineContext().ensureActive()
            val frame = source.frameAt(min(timeMs, info.durationMs), targetWidth = DECODE_WIDTH)
                ?: continue
            try {
                val box = track.boxAt(timeMs)
                    ?: timeline.boxAt(timeMs)
                    ?: timeline.fallbackBand?.let(SubtitleBox::fromBand)
                    ?: continue
                val text = TextNormalizer.normalize(readBox(source, frame, box, recognizer, script))
                if (!TextNormalizer.isPlausible(text)) continue
                if (text.length > best.length) {
                    best = text
                    bestBox = box
                }
                if (best.length >= GOOD_READ_CHARS) break
            } finally {
                frame.recycle()
            }
        }
        if (best.isBlank()) return null

        val boxes = track.boxes
            .ifEmpty { listOfNotNull(bestBox?.let { CueBox(track.startMs, it) }) }
        return Cue(
            startMs = track.startMs,
            endMs = track.endMs,
            sourceText = best,
            boxes = boxes,
        )
    }

    // ---- band-scan reading (no cue tracks) ---------------------------------------------------

    private suspend fun readBySampling(
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        script: OcrScript,
        plan: InputLimits.SamplePlan,
        onProgress: (Float) -> Unit,
    ): OcrResult {
        val durationSeconds = info.durationMs / 1000.0
        val fps = plan.fps
        val intervalMs = (1000.0 / fps).roundToLong().coerceAtLeast(1L)
        val sampleCount = min(plan.maxSamples, (durationSeconds * fps).toInt() + 1).coerceAtLeast(1)
        val decodeWidth = plan.decodeWidth

        val samples = ArrayList<OcrSample>(sampleCount)
        var framesRead = 0
        var framesWithText = 0
        var resolvedScript = script

        VideoFrameSource(context, info).use { source ->
            if (script == OcrScript.AUTO) {
                val probeTimes = listOf(info.durationMs * 3 / 10, info.durationMs * 6 / 10)
                resolvedScript = resolveScript(source, info, timeline, boxFinder, decodeWidth, probeTimes)
            }
            val recognizer = recognizers[resolvedScript] ?: recognizers.getValue(OcrScript.LATIN)

            onNote("scanning $sampleCount samples at ${"%.2f".format(fps)} fps, decode width $decodeWidth, script $resolvedScript")
            for (index in 0 until sampleCount) {
                currentCoroutineContext().ensureActive()
                if (index == 0) onNote("decoding first OCR frame")
                val timeMs = min(info.durationMs, intervalMs / 2 + index * intervalMs)
                val frame = source.frameAt(timeMs, targetWidth = decodeWidth)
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

        return OcrResult(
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

    /** Reads a few frames with every bundled recogniser and keeps the script that reads most. */
    private suspend fun resolveScript(
        source: VideoFrameSource,
        info: VideoInfo,
        timeline: SubtitleTimeline,
        boxFinder: TextBoxFinder,
        decodeWidth: Int,
        probeTimes: List<Long>,
    ): OcrScript {
        var best = supportedScripts.firstOrNull() ?: OcrScript.LATIN
        var bestScore = -1
        for (candidate in supportedScripts) {
            val recognizer = recognizers[candidate] ?: continue
            var score = 0
            for (timeMs in probeTimes.ifEmpty { listOf(info.durationMs * 3 / 10, info.durationMs * 6 / 10) }) {
                val frame = source.frameAt(timeMs, targetWidth = decodeWidth) ?: continue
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

    /**
     * One recogniser per worker. ML Kit clients are expensive to create and hold a model each, so the
     * second one exists only while a two-worker run is actually using it.
     */
    private fun recognizerPool(script: OcrScript, workers: Int): List<TextRecognizer> {
        val base = recognizers[script] ?: recognizers.getValue(OcrScript.LATIN)
        if (workers <= 1) return listOf(base)
        val extra = synchronized(extraRecognizers) {
            extraRecognizers[script] ?: createRecognizer(script)?.also { extraRecognizers[script] = it }
        }
        return listOfNotNull(base, extra)
    }

    private fun createRecognizer(script: OcrScript): TextRecognizer? = runCatching {
        when (script) {
            OcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
    }.getOrNull()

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
        const val MIN_RECOGNITION_WIDTH = 640
        const val BOX_SEARCH_WIDTH = 360

        /** Cue frames are decoded a little below the recogniser's crop width, and no larger. */
        const val DECODE_WIDTH = 720

        /** Below this many detector cues the old frame scan is not the expensive way, so keep it. */
        const val MIN_CUES_FOR_PER_CUE_READ = 8

        /** Two probes are enough to tell a script; more only costs decodes. */
        const val SCRIPT_PROBES = 3

        /** A cue shorter than this gets its middle frame only; longer cues may get one retry. */
        const val RETRY_MIN_DURATION_MS = 700L

        /** Stop probing a cue once the read is this long and plausible. */
        const val GOOD_READ_CHARS = 6

        val BUNDLED_SCRIPTS = listOf(OcrScript.LATIN, OcrScript.CHINESE)
    }
}
