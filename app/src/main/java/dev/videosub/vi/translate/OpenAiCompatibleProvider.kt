package dev.videosub.vi.translate

import dev.videosub.vi.pipeline.TranslationBatcher
import dev.videosub.vi.pipeline.TranslationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Connection settings for any OpenAI-compatible chat-completions endpoint. */
data class CloudProviderConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL,
    val apiKey: String = "",
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_MODEL = "gpt-4o-mini"
    }
}

class TranslationRequestException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * One adapter for every OpenAI-compatible chat-completions backend: OpenAI, DeepSeek, Grok and any
 * gateway that speaks the same shape. Only the base URL, model and key differ.
 *
 * The key is read through [config] on demand and only ever placed in the Authorization header; it is
 * never logged, echoed in an error, or included in an exception message.
 */
class OpenAiCompatibleProvider(
    private val config: () -> CloudProviderConfig,
    private val transport: HttpTransport,
    override val id: String = ID,
) : TranslationProvider {

    override val displayName: String = "OpenAI-compatible"

    override suspend fun isAvailable(): Boolean {
        val settings = config()
        return settings.apiKey.isNotBlank() && settings.baseUrl.isNotBlank()
    }

    override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) {
        onProgress(1f)
    }

    override suspend fun translate(lines: List<String>, targetLanguage: String): List<String> {
        if (lines.isEmpty()) return emptyList()
        val settings = config()
        if (settings.apiKey.isBlank()) {
            throw TranslationRequestException("No API key configured for the cloud provider")
        }
        return TranslationBatcher.batch(lines).flatMap { batch ->
            translateBatch(batch, settings, targetLanguage)
        }
    }

    private suspend fun translateBatch(
        batch: List<String>,
        settings: CloudProviderConfig,
        targetLanguage: String,
    ): List<String> {
        val url = settings.baseUrl.trimEnd('/') + "/chat/completions"
        val payload = requestBody(batch, settings.model, targetLanguage)
        val response = transport.post(
            HttpRequest(
                url = url,
                headers = mapOf("Authorization" to "Bearer ${settings.apiKey}"),
                body = payload,
            ),
        )
        if (response.code !in 200..299) {
            throw TranslationRequestException("Translation endpoint returned HTTP ${response.code}")
        }
        return parseTranslations(extractContent(response.body), batch.size)
    }

    private fun requestBody(lines: List<String>, model: String, targetLanguage: String): String {
        val languageName = languageName(targetLanguage)
        val userContent = buildJsonArray { lines.forEach { add(it) } }.toString()
        return buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", SYSTEM_PROMPT.replace("{language}", languageName))
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userContent)
                        },
                    )
                },
            )
        }.toString()
    }

    private fun extractContent(raw: String): String {
        val root = runCatching { Json.parseToJsonElement(raw).jsonObject }
            .getOrElse { throw TranslationRequestException("Translation response was not JSON") }
        val choices = root["choices"] as? JsonArray
        val message = choices?.firstOrNull()?.jsonObject?.get("message") as? JsonObject
        return message?.get("content")?.jsonPrimitive?.contentOrNull
            ?: throw TranslationRequestException("Translation response had no message content")
    }

    /** Accepts a JSON array, a `{"translations": [...]}` object, or one translation per line. */
    fun parseTranslations(content: String, expectedCount: Int): List<String> {
        val cleaned = stripFences(content).trim()
        if (cleaned.isEmpty()) throw TranslationRequestException("Translation response was empty")

        jsonArrayOrNull(cleaned)?.let { array ->
            if (array.size == expectedCount) {
                return array.map { it.jsonPrimitive.contentOrNull ?: "" }
            }
        }
        runCatching {
            val objectValue = Json.parseToJsonElement(cleaned).jsonObject
            val nested = objectValue["translations"] as? JsonArray
            if (nested != null && nested.size == expectedCount) {
                return nested.map { it.jsonPrimitive.contentOrNull ?: "" }
            }
        }

        val lines = cleaned.lines()
            .map { it.trim().removePrefix("- ").trim() }
            .map { NUMBERING.replace(it, "") }
            .map { it.removeSurrounding("\"") }
            .filter { it.isNotEmpty() }
        if (lines.size == expectedCount) return lines
        throw TranslationRequestException(
            "Expected $expectedCount translations, received ${lines.size}",
        )
    }

    private fun jsonArrayOrNull(text: String): JsonArray? = runCatching {
        Json.parseToJsonElement(text) as? JsonArray
    }.getOrNull()

    private fun stripFences(content: String): String {
        val trimmed = content.trim()
        if (!trimmed.startsWith("```")) return trimmed
        return trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .let { if (it.trimEnd().endsWith("```")) it.trimEnd().dropLast(3) else it }
    }

    private fun languageName(tag: String): String = when (tag.lowercase()) {
        "vi" -> "Vietnamese"
        "en" -> "English"
        else -> tag
    }

    companion object {
        const val ID = "openai-compatible"

        private const val SYSTEM_PROMPT =
            "You translate subtitle lines for a video translation app. Translate every line into " +
                "{language}. Return a JSON array of strings with exactly one translation per input " +
                "line, in the same order and the same count. Keep it short enough to read on screen. " +
                "Never merge, split, reorder, number, explain or omit lines. Return only the JSON array."

        private val NUMBERING = Regex("^\\s*\\d+\\s*[.):]\\s+")
    }
}
