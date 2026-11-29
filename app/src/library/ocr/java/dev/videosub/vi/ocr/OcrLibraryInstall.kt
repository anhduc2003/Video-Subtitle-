package dev.videosub.vi.ocr

import android.content.Context
import android.graphics.Bitmap
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.ocr.OcrAbRunner
import dev.videosub.ocr.OcrEngine as LibraryEngine
import dev.videosub.ocr.OcrLine
import dev.videosub.ocr.OcrResult as LibraryResult
import dev.videosub.ocr.Script
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The install: PP-OCR as the engine that reads, ML Kit behind it for anything PP-OCR cannot do, and a
 * probe that measures both on the same crops during one real run.
 */
object OcrLibrary {

    fun install(
        context: Context,
        mlKit: MlKitOcrEngine,
        onNote: (String) -> Unit,
    ): OcrInstallation {
        val pp = PpOcrTextEngine(context, onNote)
        return OcrInstallation(
            engine = FallbackTextEngine(pp, mlKit, onNote),
            ab = PpOcrAbProbe(pp, mlKit, onNote),
            models = LibraryOcrModelManager(context, pp, onNote),
        )
    }
}

/**
 * Runs both engines on a bounded sample of the crops the pipeline was about to read anyway, and logs
 * one summary line per engine at the end of the run. That is the only measurement that can decide
 * which engine should be the default: ML Kit has no desktop build, so the phone's own video is the
 * benchmark.
 */
class PpOcrAbProbe(
    private val pp: PpOcrTextEngine,
    private val mlKit: MlKitOcrEngine,
    private val onNote: (String) -> Unit,
    private val maxCrops: Int = MAX_CROPS,
) : OcrAbProbe {

    private val count = AtomicInteger(0)
    private val mutex = Mutex()
    private val runner = OcrAbRunner(
        engines = listOf(Bridge("mlkit", mlKit), Bridge("pp-ocr", pp)),
        // The first crop pays for session creation and JIT on both engines; it is returned but not counted.
        warmupCrops = 1,
    )

    override val isActive: Boolean
        get() = count.get() < maxCrops

    override suspend fun observe(crop: Bitmap, script: OcrScript) {
        if (!isActive) return
        val position = count.incrementAndGet()
        if (position > maxCrops) return
        val mapped = script.toLibrary() ?: Script.CHINESE
        mutex.withLock {
            val samples = runner.run(crop, mapped)
            if (position == 1) {
                onNote(
                    "ab first crop: " + samples.joinToString(", ") { sample ->
                        "${sample.engineId} ${sample.elapsedMs}ms ok=${sample.ok} " +
                            "'${sample.text.replace('\n', ' ').take(24)}'"
                    },
                )
            }
        }
    }

    override fun finish() {
        val summaries = runner.summaries()
        if (summaries.isEmpty()) return
        summaries.forEach { summary -> onNote("ab ${summary.line()}") }
        onNote("ab crops=${count.get().coerceAtMost(maxCrops)} engines=${summaries.map { it.engineId }}")
    }

    private companion object {
        /** Bounded so the comparison costs seconds, not a second pass over the video. */
        const val MAX_CROPS = 24
    }
}

/** The app's engine behind the library's interface, so the A/B runner can call it. */
private class Bridge(
    private val engineId: String,
    private val engine: OcrEngine,
) : LibraryEngine {

    override val id: String get() = engineId

    override suspend fun recognize(crop: Bitmap, script: Script): LibraryResult {
        val text = engine.read(crop, script.toEditor(), slot = 0)
        return LibraryResult(lines = listOf(OcrLine(text, 1f)), elapsedMs = 0)
    }

    override fun close() = Unit
}
