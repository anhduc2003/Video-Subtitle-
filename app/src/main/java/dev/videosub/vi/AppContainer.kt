package dev.videosub.vi

import android.app.ActivityManager
import android.content.Context
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.data.BandStore
import dev.videosub.vi.data.CloudEndpoint
import dev.videosub.vi.data.ContentResolverVideoProbe
import dev.videosub.vi.data.CrashRecorder
import dev.videosub.vi.data.JobJournal
import dev.videosub.vi.data.MediaStorePublisher
import dev.videosub.vi.data.SessionLog
import dev.videosub.vi.data.SettingsRepository
import dev.videosub.vi.detect.DetectLibrary
import dev.videosub.vi.detect.FallbackSubtitleDetector
import dev.videosub.vi.detect.RegionScanSubtitleDetector
import dev.videosub.vi.ocr.MlKitOcrEngine
import dev.videosub.vi.ocr.MlKitSubtitleOcr
import dev.videosub.vi.ocr.OcrLibrary
import dev.videosub.vi.ocr.OcrModelManager
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.ProviderOption
import dev.videosub.vi.pipeline.SubtitleDetector
import dev.videosub.vi.pipeline.TranslationPipeline
import dev.videosub.vi.pipeline.TranslationProvider
import dev.videosub.vi.render.Media3VideoRenderer
import dev.videosub.vi.translate.CloudProviderConfig
import dev.videosub.vi.translate.MlKitOnDeviceProvider
import dev.videosub.vi.translate.ProviderRegistry
import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.File

/**
 * The one place that knows every concrete implementation. Stages are wired here and nowhere else,
 * which is what keeps the packages independent: swapping the OCR engine is a single line in this
 * container.
 *
 * Diagnostics are wired here too: the session log names each sub-step before it runs, failed stages
 * are written as crash reports, and a run in flight leaves a journal entry that the next launch
 * clears instead of resuming into a half-built export.
 */
class AppContainer(context: Context) {

    val context: Context = context.applicationContext
    private val appContext = context

    val crashRecorder = CrashRecorder(appContext)
    val sessionLog = SessionLog(appContext)
    val journal = JobJournal(appContext)

    private val lowRam: Boolean = runCatching {
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
    }.getOrDefault(false)

    /** For any coroutine scope the UI creates; uncaught coroutine failures then leave a report. */
    val crashHandler: CoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        sessionLog.note("coroutine", "${throwable.javaClass.simpleName}: ${throwable.message}")
        crashRecorder.record(throwable, kind = "coroutine")
    }

    val registry = ProviderRegistry(appContext)
    val publisher = MediaStorePublisher(appContext)

    val settings = SettingsRepository(
        context = appContext,
        providerDefaults = registry.definitions.associate { definition ->
            definition.id to CloudEndpoint(definition.defaultBaseUrl, definition.defaultModel)
        },
        defaultProviderId = MlKitOnDeviceProvider.ID,
    )
    val bands = BandStore(appContext)

    private val mlKitOcrEngine = MlKitOcrEngine { message -> sessionLog.note("ocr", message) }

    /** PP-OCR reads by default; ML Kit is the automatic fallback, and the probe measures both. */
    private val ocrInstallation = OcrLibrary.install(
        context = appContext,
        mlKit = mlKitOcrEngine,
        onNote = { message -> sessionLog.note("ocr", message) },
    )

    /** The accurate-model installer as the first-run prompt sees it; no installer in a stub build. */
    val ocrModels: OcrModelManager = ocrInstallation.models

    private val ocr = MlKitSubtitleOcr(
        context = appContext,
        lowRamDevice = { lowRam },
        onNote = { message -> sessionLog.note("ocr", message) },
        engine = ocrInstallation.engine,
        abProbe = ocrInstallation.ab,
    )

    /** Scripts offered in the review screen: auto-guess plus every bundled recogniser. */
    val scripts: List<OcrScript> = listOf(OcrScript.AUTO) + ocr.supportedScripts

    /**
     * `libs/detect` when that branch is in the build, with the built-in row scan as the safety net
     * for a library that throws or finds nothing; the row scan alone otherwise.
     */
    private val detector: SubtitleDetector = run {
        val note: (String) -> Unit = { message -> sessionLog.note("detect", message) }
        val fallback = RegionScanSubtitleDetector(appContext, note)
        val library = DetectLibrary.detector(appContext, { lowRam }, note)
        if (library == null) fallback else FallbackSubtitleDetector(library, fallback, note)
    }

    val pipeline = TranslationPipeline(
        probe = ContentResolverVideoProbe(appContext),
        detector = detector,
        ocr = ocr,
        renderer = Media3VideoRenderer(appContext) { message ->
            sessionLog.note("render", message)
        },
        publisher = publisher,
        workDirectory = { File(appContext.cacheDir, "exports").apply { mkdirs() } },
        lowRamDevice = { lowRam },
        onStageEntered = { stage ->
            sessionLog.note("pipeline", "stage ${stage.name}")
            journal.stage(stage)
        },
        onFailure = { stage, error, info ->
            sessionLog.note("pipeline", "stage ${stage.name} failed: ${error.javaClass.simpleName}: ${error.message}")
            crashRecorder.recordPipelineFailure(stage, error, info)
        },
        onJobStarted = { info ->
            journal.begin(info.uri)
            sessionLog.note("pipeline", "job started for ${info.width}x${info.height} ${info.durationMs} ms")
        },
        onJobFinished = { journal.finish() },
        onTimings = { timings ->
            sessionLog.note(
                "timings",
                timings.joinToString(", ") { timing ->
                    val frames = if (timing.frames > 0) " (${timing.frames} frames)" else ""
                    "${timing.label} ${timing.elapsedMs} ms$frames"
                },
            )
        },
    )

    fun createProvider(current: AppSettings): TranslationProvider = registry.create(
        id = current.providerId,
        config = CloudProviderConfig(
            baseUrl = current.baseUrl,
            model = current.model,
            apiKey = settings.apiKey(),
        ),
    )

    val providerOptions: List<ProviderOption> = registry.definitions.map { definition ->
        ProviderOption(
            id = definition.id,
            labelKey = definition.labelKey,
            requiresApiKey = definition.requiresApiKey,
            requiresBaseUrl = definition.requiresBaseUrl,
            supportsModel = definition.supportsModelName,
            isOffline = definition.isOffline,
            defaultBaseUrl = definition.defaultBaseUrl,
            defaultModel = definition.defaultModel,
            hintKey = definition.hintKey,
        )
    }
}
