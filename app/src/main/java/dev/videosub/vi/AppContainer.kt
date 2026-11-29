package dev.videosub.vi

import android.content.Context
import dev.videosub.vi.data.AppSettings
import dev.videosub.vi.data.BandStore
import dev.videosub.vi.data.ContentResolverVideoProbe
import dev.videosub.vi.data.MediaStorePublisher
import dev.videosub.vi.data.CloudEndpoint
import dev.videosub.vi.data.SettingsRepository
import dev.videosub.vi.detect.RegionScanSubtitleDetector
import dev.videosub.vi.ocr.MlKitSubtitleOcr
import dev.videosub.vi.pipeline.OcrScript
import dev.videosub.vi.pipeline.ProviderOption
import dev.videosub.vi.pipeline.TranslationPipeline
import dev.videosub.vi.pipeline.TranslationProvider
import dev.videosub.vi.render.Media3VideoRenderer
import dev.videosub.vi.translate.CloudProviderConfig
import dev.videosub.vi.translate.MlKitOnDeviceProvider
import dev.videosub.vi.translate.ProviderRegistry
import java.io.File

/**
 * The one place that knows every concrete implementation. Stages are wired here and nowhere else,
 * which is what keeps the packages independent: swapping the OCR engine is a single line in this
 * container.
 */
class AppContainer(context: Context) {

    val context: Context = context.applicationContext
    private val appContext = context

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

    private val ocr = MlKitSubtitleOcr(appContext)

    /** Scripts offered in the review screen: auto-guess plus every bundled recogniser. */
    val scripts: List<OcrScript> = listOf(OcrScript.AUTO) + ocr.supportedScripts

    val pipeline = TranslationPipeline(
        probe = ContentResolverVideoProbe(appContext),
        detector = RegionScanSubtitleDetector(appContext),
        ocr = ocr,
        renderer = Media3VideoRenderer(appContext),
        publisher = publisher,
        workDirectory = { File(appContext.cacheDir, "exports").apply { mkdirs() } },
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
