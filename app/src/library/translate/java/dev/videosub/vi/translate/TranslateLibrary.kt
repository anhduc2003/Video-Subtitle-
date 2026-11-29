package dev.videosub.vi.translate

import dev.videosub.translate.BatchingTranslator
import dev.videosub.translate.ModelIdentifiedProvider
import dev.videosub.translate.ProviderHttpException
import dev.videosub.translate.ResponseParseException
import dev.videosub.translate.SUBTITLE_SYSTEM_PROMPT
import dev.videosub.translate.SubtitleLine
import dev.videosub.translate.TranslationResponseParser
import dev.videosub.translate.buildSubtitleUserPrompt
import dev.videosub.translate.subtitleMaxTokens
import dev.videosub.translate.TranslationRequest as LibraryRequest
import dev.videosub.translate.TranslationResult as LibraryResult
import dev.videosub.translate.TranslationProvider as LibraryProvider
import dev.videosub.vi.pipeline.TranslationBatcher
import dev.videosub.vi.pipeline.TranslationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The cloud translation backend as `libs/translate` implements it: its prompts, response parser,
 * batching, retries and translation cache, with the app's [HttpTransport] (OkHttp) as the HTTP
 * boundary — the library's own provider uses `java.net.http`, which Android does not ship.
 *
 * The app-facing interface stays [TranslationProvider], so `pipeline`, `ui` and the provider registry
 * see the same backend as before; only the quality of the prompt and the parser changes.
 */
object TranslateLibrary {

    /** Non-null when `libs/translate` is part of this build; the stub source set answers null. */
    fun providerOrNull(
        config: CloudProviderConfig,
        transport: HttpTransport,
        id: String = OpenAiCompatibleProvider.ID,
    ): TranslationProvider? = LibraryCloudProvider(config, transport, id)
}

/**
 * [TranslationProvider] over the library's [BatchingTranslator]. The caller (`TranslationRunner`)
 * batches too, and that is fine: the inner batcher is a no-op at those sizes and its cache makes a
 * repeated line free on the next run.
 */
private class LibraryCloudProvider(
    private val config: CloudProviderConfig,
    transport: HttpTransport,
    override val id: String,
) : TranslationProvider {

    override val displayName: String = "OpenAI-compatible"

    private val translator = BatchingTranslator(
        provider = ChatCompletionsProvider(config, transport),
        maxLinesPerBatch = TranslationBatcher.MAX_LINES,
        maxCharsPerBatch = TranslationBatcher.MAX_CHARS,
        maxConcurrency = 2,
    )

    override suspend fun isAvailable(): Boolean = config.baseUrl.isNotBlank()

    override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) {
        onProgress(1f)
    }

    override suspend fun translate(lines: List<String>, targetLanguage: String): List<String> {
        if (lines.isEmpty()) return emptyList()
        val request = LibraryRequest(
            lines = lines.mapIndexed { index, text -> SubtitleLine(index, text) },
            sourceLanguage = "auto",
            targetLanguage = targetLanguage,
        )
        val result = translator.translateAll(request)
        require(result.translations.size == lines.size) {
            "libs/translate returned ${result.translations.size} lines for ${lines.size}"
        }
        return result.translations
    }
}

/**
 * One chat-completions round trip per batch, in the library's protocol: the system prompt and user
 * prompt come from the library, the answer goes through the library's parser and its per-line
 * sanity checks, and a batch that comes back misnumbered gets one stricter second attempt.
 */
private class ChatCompletionsProvider(
    private val config: CloudProviderConfig,
    private val transport: HttpTransport,
) : LibraryProvider, ModelIdentifiedProvider {

    override val id: String = OpenAiCompatibleProvider.ID

    override val modelId: String get() = config.model

    override suspend fun translate(request: LibraryRequest): LibraryResult {
        val first = TranslationResponseParser.parseAndValidate(complete(request, strict = false), request)
        val slots = if (first.any { it == null }) {
            val retried = TranslationResponseParser.parseAndValidate(complete(request, strict = true), request)
            if (retried.count { it != null } > first.count { it != null }) retried else first
        } else {
            first
        }

        val failed = sortedSetOf<Int>()
        val translations = request.lines.mapIndexed { position, line ->
            val text = slots.getOrNull(position)
            if (text == null) {
                failed += line.index
                line.text
            } else {
                text
            }
        }
        return LibraryResult(translations = translations, provider = id, failedIndexes = failed)
    }

    private suspend fun complete(request: LibraryRequest, strict: Boolean): String {
        val payload = buildJsonObject {
            put("model", config.model)
            put("temperature", 0.2)
            put("max_tokens", subtitleMaxTokens(request))
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", SUBTITLE_SYSTEM_PROMPT)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", buildSubtitleUserPrompt(request, strict))
                        },
                    )
                },
            )
        }.toString()

        // A keyless local gateway (Kiro through kRouter) must receive no Authorization header at all.
        val headers = if (config.apiKey.isBlank()) {
            emptyMap()
        } else {
            mapOf("Authorization" to "Bearer ${config.apiKey}")
        }
        val response = transport.post(
            HttpRequest(
                url = config.baseUrl.trimEnd('/') + "/chat/completions",
                headers = headers,
                body = payload,
            ),
        )
        if (response.code !in 200..299) {
            throw ProviderHttpException(response.code, describe(response))
        }
        return extractContent(response.body)
    }

    private fun describe(response: HttpResponse): String {
        val detail = redact(response.body).replace(Regex("\\s+"), " ").trim().take(MAX_ERROR_BODY)
        val reason = "translation endpoint answered HTTP ${response.code}"
        return if (detail.isEmpty()) reason else "$reason: $detail"
    }

    private fun extractContent(raw: String): String {
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: throw ResponseParseException("translation endpoint answered 2xx but not with JSON")
        val choices = root["choices"] as? JsonArray
        val choice = choices?.firstOrNull()?.jsonObject
        val content = (choice?.get("message") as? JsonObject)?.get("content") ?: choice?.get("text")
        return when (content) {
            is JsonPrimitive -> content.contentOrNull
            is JsonArray -> content.mapNotNull { part ->
                (part as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                    ?: (part as? JsonPrimitive)?.contentOrNull
            }.joinToString("\n")
            else -> null
        }?.takeIf { it.isNotBlank() }
            ?: throw ResponseParseException("translation endpoint answered 2xx with no message content")
    }

    /** A gateway that echoes the request must not put the key into a log line or an error message. */
    private fun redact(text: String): String {
        val key = config.apiKey.takeIf { it.isNotBlank() } ?: return text
        return text.replace(key, "***")
    }

    private companion object {
        const val MAX_ERROR_BODY = 400
    }
}
