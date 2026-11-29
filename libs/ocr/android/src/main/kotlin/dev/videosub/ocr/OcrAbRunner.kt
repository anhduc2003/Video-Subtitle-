package dev.videosub.ocr

import android.graphics.Bitmap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/** One engine's answer for one crop, with the wall time it took to produce it. */
data class AbSample(
    val engineId: String,
    val elapsedMs: Long,
    val text: String,
    val confidence: Float,
    val ok: Boolean,
    val error: String? = null,
)

/** Per-engine totals over a run, in the shape a log line or a debug screen wants. */
data class AbSummary(
    val engineId: String,
    val crops: Int,
    val failures: Int,
    val meanMs: Double,
    val p50Ms: Long,
    val p95Ms: Long,
    val maxMs: Long,
    val meanChars: Double,
) {
    fun line(): String = String.format(
        Locale.US,
        "%-16s n=%d fail=%d mean=%.1fms p50=%dms p95=%dms max=%dms chars=%.1f",
        engineId, crops, failures, meanMs, p50Ms, p95Ms, maxMs, meanChars,
    )
}

/**
 * A/B harness for the two engines on real hardware.
 *
 * This exists because the desktop JVM cannot measure ML Kit at all — there is no ML Kit for a
 * laptop, and the only honest number is the one from the phone the app runs on. Wire the app's
 * existing ML Kit OCR behind [OcrEngine] (a dozen lines: `Bitmap` in, text out, with the elapsed
 * time measured around the call) and pass it here beside the PP-OCR engine:
 *
 * ```
 * val ab = OcrAbRunner(listOf(mlKitEngine, ppOcrEngine))
 * // once per cue, on the same crop the pipeline would hand to either engine:
 * ab.run(crop, Script.CHINESE)
 * // at the end of a video:
 * ab.summaries().forEach { Log.i("OcrAB", it.line()) }
 * ```
 *
 * Both engines see byte-identical crops, so the numbers are comparable in a way a separate run can
 * never be. Nothing here decides anything: it reports, and the person's own video decides.
 */
class OcrAbRunner(private val engines: List<OcrEngine>, private val warmupCrops: Int = 0) {

    private val samples = LinkedHashMap<String, MutableList<AbSample>>()
    private val lock = Mutex()
    private var warmups = 0

    /**
     * Run every engine on [crop]. A failure in one engine is recorded against that engine and does
     * not stop the others — an A/B run must not be able to break the pipeline it is measuring.
     */
    suspend fun run(crop: Bitmap, script: Script): List<AbSample> {
        // the first calls pay for model loading and JIT; they are returned but not counted
        val warming = lock.withLock { warmups++ < warmupCrops }
        val results = engines.map { engine ->
            val started = System.nanoTime()
            try {
                val result = engine.recognize(crop, script)
                AbSample(
                    engineId = engine.id,
                    elapsedMs = (System.nanoTime() - started) / 1_000_000,
                    text = result.text,
                    confidence = result.meanConfidence,
                    ok = true,
                )
            } catch (e: Throwable) {
                AbSample(
                    engineId = engine.id,
                    elapsedMs = (System.nanoTime() - started) / 1_000_000,
                    text = "",
                    confidence = 0f,
                    ok = false,
                    error = e.message ?: e.javaClass.simpleName,
                )
            }
        }
        if (!warming) {
            lock.withLock {
                results.forEach { sample -> samples.getOrPut(sample.engineId) { ArrayList() }.add(sample) }
            }
        }
        return results
    }

    fun reset() = samples.clear()

    /** Mean/p50/p95 per engine over everything recorded since [reset]. */
    fun summaries(): List<AbSummary> = samples.map { (id, list) ->
        val times = list.map { it.elapsedMs }.sorted()
        val failures = list.count { !it.ok }
        AbSummary(
            engineId = id,
            crops = list.size,
            failures = failures,
            meanMs = times.sum().toDouble() / times.size,
            p50Ms = times[(times.size - 1) * 50 / 100],
            p95Ms = times[(times.size - 1) * 95 / 100],
            maxMs = times.last(),
            meanChars = list.sumOf { it.text.replace(" ", "").length }.toDouble() / list.size,
        )
    }

    /** Raw samples, for exporting to the log or a file. */
    fun dump(): Map<String, List<AbSample>> = samples.mapValues { it.value.toList() }
}
