package dev.videosub.vi.ocr

import android.graphics.Bitmap
import dev.videosub.vi.pipeline.OcrScript

/**
 * What the OCR stage needs from an installed recogniser: the engine to read with, an optional
 * paired-measurement probe that sees the exact crop the stage is about to read, and the manager that
 * can add the accurate model to a build that shipped with the bundled one.
 */
data class OcrInstallation(
    val engine: OcrEngine,
    val ab: OcrAbProbe? = null,
    val models: OcrModelManager = NoOcrModels,
)

/** The manager for a build with no installer: nothing to offer, nothing to cancel. */
object NoOcrModels : OcrModelManager {
    override val state: kotlinx.coroutines.flow.StateFlow<OcrModelState> =
        kotlinx.coroutines.flow.MutableStateFlow(OcrModelState.Unsupported)
    override val deferred: kotlinx.coroutines.flow.StateFlow<Boolean> =
        kotlinx.coroutines.flow.MutableStateFlow(false)
    override val policy: OcrModelPolicy get() = OcrModelPolicy.AUTO
    override val requiredBytes: Long get() = 0L
    override val remainingBytes: Long get() = 0L
    override fun startInstall() = Unit
    override fun cancel() = Unit
    override fun defer() = Unit
    override fun discardPartial() = Unit
    override fun uninstall() = Unit
    override fun setPolicy(policy: OcrModelPolicy) = Unit
}

/**
 * A paired measurement hook. The OCR stage hands it the crop it was going to read anyway, so two
 * engines can be compared on byte-identical input in one real run.
 */
interface OcrAbProbe {

    /** True while the probe still wants crops, so the stage can skip the memory copy once it is full. */
    val isActive: Boolean

    suspend fun observe(crop: Bitmap, script: OcrScript)

    /** Called once when reading ends: the implementation logs whatever it collected. */
    fun finish()
}

/**
 * Runs [primary] and keeps [fallback] for everything the primary cannot do: an engine whose native
 * library will not load, a script it has no model for, a call that throws, and a caption it reads as
 * empty. The first failure is logged once; after that the fallback is simply the engine.
 *
 * The fallback is not a silent downgrade: the log names it, and the A/B probe measures both engines
 * on the same crops so the choice can be made from numbers.
 */
class FallbackTextEngine(
    private val primary: OcrEngine,
    private val fallback: OcrEngine,
    private val onNote: (String) -> Unit = {},
) : OcrEngine {

    @Volatile
    private var primaryFailed = false

    /** The engine that will actually read: the primary until it fails, the fallback afterwards. */
    override val id: String
        get() = if (primaryFailed || !primary.isAvailable) fallback.id else primary.id

    override val scripts: List<OcrScript>
        get() = (primary.scripts + fallback.scripts).distinct()

    override val isAvailable: Boolean
        get() = primary.isAvailable || fallback.isAvailable

    override suspend fun warmup() {
        if (primaryFailed || !primary.isAvailable) return
        runCatching { primary.warmup() }
    }

    override suspend fun read(image: Bitmap, script: OcrScript, slot: Int): String {
        if (!primaryFailed && primary.isAvailable) {
            try {
                val text = primary.read(image, script, slot)
                if (text.isNotBlank()) return text
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                primaryFailed = true
                onNote(
                    "primary recogniser failed (${failure.javaClass.simpleName}: ${failure.message}); " +
                        "using the fallback for this run",
                )
            }
        }
        return runCatching { fallback.read(image, script, slot) }.getOrDefault("")
    }
}
