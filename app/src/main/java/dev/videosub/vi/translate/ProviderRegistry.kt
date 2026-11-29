package dev.videosub.vi.translate

import android.content.Context
import dev.videosub.vi.pipeline.TranslationProvider

/**
 * How the app finds translation backends.
 *
 * Adding Gemini, Claude, Kiro's gateway or anything else that speaks chat-completions means one new
 * [TranslationProvider] file (if the protocol differs) plus one entry in [definitions]. Nothing in
 * `ui` or `pipeline` names a concrete provider, so no caller changes.
 */
data class ProviderDefinition(
    val id: String,
    /** Suffix of the `provider_<labelKey>` string resource; a new provider adds its own. */
    val labelKey: String,
    val requiresApiKey: Boolean,
    val requiresBaseUrl: Boolean,
    val supportsModelName: Boolean,
    val isOffline: Boolean,
    /** Prefilled until the person edits this provider's endpoint. */
    val defaultBaseUrl: String = "",
    val defaultModel: String = "",
    /** Optional `provider_hint_<hintKey>` string. */
    val hintKey: String = "",
    val create: (CloudProviderConfig) -> TranslationProvider,
)

class ProviderRegistry(
    private val context: Context,
    private val transport: HttpTransport = OkHttpTransport(),
) {

    val definitions: List<ProviderDefinition> = listOf(
        ProviderDefinition(
            id = MlKitOnDeviceProvider.ID,
            labelKey = "mlkit_on_device",
            requiresApiKey = false,
            requiresBaseUrl = false,
            supportsModelName = false,
            isOffline = true,
            create = { MlKitOnDeviceProvider(context) },
        ),
        ProviderDefinition(
            id = OpenAiCompatibleProvider.ID,
            labelKey = "openai_compatible",
            requiresApiKey = true,
            requiresBaseUrl = true,
            supportsModelName = true,
            isOffline = false,
            defaultBaseUrl = CloudProviderConfig.DEFAULT_BASE_URL,
            defaultModel = CloudProviderConfig.DEFAULT_MODEL,
            hintKey = "openai_compatible",
            create = { config ->
                // libs/translate (its prompts, parser, batching and cache) when that branch is in
                // the build; the app's own adapter otherwise.
                TranslateLibrary.providerOrNull(config, transport)
                    ?: OpenAiCompatibleProvider({ config }, transport)
            },
        ),
        // Kiro's free tier is reached through its gateway (for example kRouter) running on the
        // person's computer, which exposes an OpenAI-compatible endpoint. That is the whole
        // integration: same adapter, different preset. No OAuth, no Kiro-specific client.
        ProviderDefinition(
            id = KIRO_GATEWAY_ID,
            labelKey = "kiro_gateway",
            requiresApiKey = false,
            requiresBaseUrl = true,
            supportsModelName = true,
            isOffline = false,
            defaultBaseUrl = KIRO_GATEWAY_DEFAULT_URL,
            defaultModel = KIRO_GATEWAY_DEFAULT_MODEL,
            hintKey = "kiro_gateway",
            create = { config ->
                TranslateLibrary.providerOrNull(config, transport, id = KIRO_GATEWAY_ID)
                    ?: OpenAiCompatibleProvider({ config }, transport, id = KIRO_GATEWAY_ID)
            },
        ),
    )

    fun definition(id: String): ProviderDefinition =
        definitions.firstOrNull { it.id == id } ?: definitions.first()

    fun create(id: String, config: CloudProviderConfig): TranslationProvider =
        definition(id).create(config)

    companion object {
        const val KIRO_GATEWAY_ID = "kiro-gateway"
        const val KIRO_GATEWAY_DEFAULT_URL = "http://192.168.1.10:20128/v1"
        const val KIRO_GATEWAY_DEFAULT_MODEL = "claude-sonnet-4-5"
    }
}
