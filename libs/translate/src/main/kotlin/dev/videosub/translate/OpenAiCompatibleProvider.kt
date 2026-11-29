package dev.videosub.translate

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.logging.Level
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.await

/**
 * Talks to any endpoint that speaks the OpenAI chat-completions dialect: DeepSeek, OpenAI, Grok, a local
 * llama.cpp or Ollama gateway, or a router in front of several of them.
 *
 * One instance translates one batch per call. It never batches, retries or caches by itself: that is
 * [BatchingTranslator]'s job, so this class stays a thin, testable HTTP boundary.
 *
 * @property baseUrl root of the API, for example `"https://api.deepseek.com/v1"`. `/chat/completions` is
 *   appended.
 * @property apiKey bearer token. `null` (or blank) sends no `Authorization` header at all, which is what a
 *   keyless local gateway needs. The value is never logged and never appears in an error message.
 * @property http client to use. Inject one to control proxies, executors and connection pooling.
 * @property requestTimeout per-request timeout, which bounds a hung gateway. The client's own timeouts
 *   still apply.
 */
class OpenAiCompatibleProvider(
    val baseUrl: String,
    val model: String,
    val apiKey: String?,
    val http: HttpClient = HttpClient.newHttpClient(),
    val requestTimeout: Duration = Duration.ofSeconds(90),
) : TranslationProvider, ModelIdentifiedProvider, TextCompletion {

    override val id: String get() = "openai-compatible"

    override val modelId: String get() = model

    private val endpoint: String = baseUrl.trimEnd('/') + "/chat/completions"

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        if (request.lines.isEmpty()) return TranslationResult(emptyList(), id)
        val expected = request.lines.size

        val first = TranslationResponseParser.parseAnswer(complete(request, strict = false), expected)
        val firstValid = TranslationResponseParser.validate(first.slots, request)
        val answer = if (firstValid.none { it == null }) {
            firstValid
        } else {
            val second = TranslationResponseParser.parseAnswer(complete(request, strict = true), expected)
            val secondValid = TranslationResponseParser.validate(second.slots, request)
            when {
                // Both answers line up, so a bad line from the first can be replaced by the same line from
                // the second without touching its neighbours.
                first.alignable && second.alignable -> firstValid.zip(secondValid) { a, b -> a ?: b }
                first.alignable -> firstValid
                second.alignable -> secondValid
                // Neither answer can be lined up with the request. Guessing would put one cue's translation
                // under another cue, so the whole batch falls back and the caller sees why.
                else -> List(expected) { null }
            }
        }

        val translations = ArrayList<String>(expected)
        val failed = sortedSetOf<Int>()
        request.lines.forEachIndexed { position, line ->
            val text = answer.getOrNull(position)
            if (text != null) {
                translations += LineBudget.enforce(text, line.maxChars)
            } else {
                translations += line.text
                failed += line.index
            }
        }
        if (failed.isNotEmpty()) {
            LOG.warning("$expected line(s) sent, ${failed.size} fell back to source text")
        }
        return TranslationResult(translations, id, failed)
    }

    /**
     * One free-form completion, for the context pass in front of a translation run.
     *
     * It is here rather than in a second class because the endpoint, the key, the timeout and the error
     * mapping are the same request; only the two messages and the token budget differ. Temperature stays
     * low: the casting sheet is read by another model, not by a person, and a creative answer there costs
     * quality on every later batch.
     */
    override suspend fun complete(systemPrompt: String, userMessage: String, maxTokens: Int): String =
        post(systemPrompt, userMessage, maxTokens)

    /** One HTTP round trip. Returns the raw assistant message content. */
    private suspend fun complete(request: TranslationRequest, strict: Boolean): String =
        post(SUBTITLE_SYSTEM_PROMPT, buildSubtitleUserPrompt(request, strict), subtitleMaxTokens(request))

    private suspend fun post(systemPrompt: String, userMessage: String, maxTokens: Int): String {
        val payload = Json.obj(
            "model" to model,
            "messages" to listOf(
                mapOf("role" to "system", "content" to systemPrompt),
                mapOf("role" to "user", "content" to userMessage),
            ),
            "temperature" to TEMPERATURE,
            "max_tokens" to maxTokens,
            "stream" to false,
        )
        val builder = HttpRequest.newBuilder(URI.create(endpoint))
            .timeout(requestTimeout)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
        apiKey?.takeIf { it.isNotBlank() }?.let { builder.header("Authorization", "Bearer $it") }

        if (LOG.isLoggable(Level.FINE)) {
            LOG.fine("POST $endpoint model=$model maxTokens=$maxTokens")
            LOG.fine("request body: $payload")
        }

        val response = send(builder.build())
        if (response.statusCode() !in 200..299) {
            throw ProviderHttpException(response.statusCode(), describeResponse(response))
        }
        val body = response.body().orEmpty()
        if (LOG.isLoggable(Level.FINE)) LOG.fine("response body: ${redact(truncate(body))}")
        return extractContent(body)
    }

    private suspend fun send(request: HttpRequest): HttpResponse<String> {
        val future = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        return try {
            future.await()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (timeout: HttpTimeoutException) {
            throw ProviderTimeoutException(
                "request to $endpoint timed out after ${requestTimeout.toMillis()} ms",
                timeout,
            )
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ProviderNetworkException("request to $endpoint was interrupted", interrupted)
        } catch (io: java.io.IOException) {
            throw ProviderNetworkException("could not reach $endpoint: ${io.message ?: io.javaClass.simpleName}", io)
        }
    }

    private fun extractContent(body: String): String {
        val parsed = try {
            Json.parse(body)
        } catch (parse: ResponseParseException) {
            throw ResponseParseException("gateway answered 2xx but not with JSON: ${redact(truncate(body))}", parse)
        }
        val root = parsed as? Map<*, *>
            ?: throw ResponseParseException("gateway answered 2xx but not with a JSON object: ${redact(truncate(body))}")
        val choices = root["choices"] as? List<*>
            ?: throw ResponseParseException("gateway response has no choices array: ${redact(truncate(body))}")
        val choice = choices.firstOrNull() as? Map<*, *>
            ?: throw ResponseParseException("gateway returned an empty choices array: ${redact(truncate(body))}")
        val message = choice["message"] as? Map<*, *>
        val content = message?.get("content") ?: choice["text"]
        return when (content) {
            is String -> content
            is List<*> -> content.mapNotNull { part ->
                (part as? Map<*, *>)?.get("text") as? String ?: part as? String
            }.joinToString("\n")
            else -> throw ResponseParseException(
                "gateway response has no message content: ${redact(truncate(body))}",
            )
        }
    }

    private fun describeResponse(response: HttpResponse<String>): String {
        val detail = redact(truncate(response.body().orEmpty().replace(Regex("\\s+"), " ").trim()))
        val reason = buildString {
            append("openai-compatible provider at ").append(endpoint)
            append(" answered HTTP ").append(response.statusCode())
            if (detail.isNotEmpty()) append(": ").append(detail)
        }
        return reason
    }

    private fun truncate(text: String): String =
        if (text.length <= MAX_ERROR_BODY) text else text.take(MAX_ERROR_BODY) + "..."

    /** Belt and braces: a gateway that echoes the request must not put the key in our logs or errors. */
    private fun redact(text: String): String {
        val key = apiKey?.takeIf { it.isNotBlank() } ?: return text
        return text.replace(key, "***")
    }

    private companion object {
        const val TEMPERATURE = 0.2
        const val MAX_ERROR_BODY = 400
        val LOG: Logger = Logger.getLogger("dev.videosub.translate")
    }
}
