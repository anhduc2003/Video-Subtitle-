package dev.videosub.translate

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

internal class RecordedRequest(
    val method: String,
    val path: String,
    val headers: Map<String, List<String>>,
    val body: String,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    /** The user message of a chat-completions request, which is the part tests assert on. */
    fun userMessage(): String {
        val parsed = Json.parse(body) as Map<*, *>
        val messages = parsed["messages"] as List<*>
        return (messages.last() as Map<*, *>)["content"] as String
    }
}

/**
 * An OpenAI-compatible endpoint that answers from a script. It records every request, so tests can assert
 * on headers and prompt content as well as on what the provider made of the answer.
 */
internal class FakeGateway : AutoCloseable {

    data class Reply(val status: Int, val body: String, val delayMillis: Long = 0)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val pool = Executors.newCachedThreadPool()
    private val scripted = ConcurrentLinkedQueue<Reply>()

    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** Overrides the script entirely. Return [Reply] for each request. */
    @Volatile
    var responder: ((RecordedRequest) -> Reply)? = null

    init {
        server.executor = pool
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            val recorded = RecordedRequest(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                headers = exchange.requestHeaders.mapValues { entry -> entry.value.toList() },
                body = body,
            )
            requests += recorded
            val reply = responder?.invoke(recorded)
                ?: scripted.poll()
                ?: Reply(500, """{"error":{"message":"no reply scripted"}}""")
            if (reply.delayMillis > 0) Thread.sleep(reply.delayMillis)
            val bytes = reply.body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(reply.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}/v1"

    fun enqueue(vararg replies: Reply) {
        scripted.addAll(replies.toList())
    }

    fun reset() {
        requests.clear()
        scripted.clear()
        responder = null
    }

    override fun close() {
        server.stop(0)
        pool.shutdownNow()
    }

    companion object {
        /** A 200 answer carrying [content] as the assistant message. */
        fun completion(content: String, delayMillis: Long = 0): Reply =
            Reply(200, completionBody(content), delayMillis)

        /** A 200 answer whose message content is split into parts, the way multimodal gateways send it. */
        fun contentParts(vararg parts: String): Reply = Reply(
            200,
            Json.obj(
                "id" to "chatcmpl-test",
                "choices" to listOf(
                    mapOf(
                        "index" to 0,
                        "message" to mapOf(
                            "role" to "assistant",
                            "content" to parts.map { mapOf("type" to "text", "text" to it) },
                        ),
                    ),
                ),
            ),
        )

        private fun completionBody(content: String): String = Json.obj(
            "id" to "chatcmpl-test",
            "object" to "chat.completion",
            "choices" to listOf(
                mapOf(
                    "index" to 0,
                    "message" to mapOf("role" to "assistant", "content" to content),
                    "finish_reason" to "stop",
                ),
            ),
            "usage" to mapOf("prompt_tokens" to 100, "completion_tokens" to 50),
        )
    }
}

/** A provider driven by a lambda, for the batching tests where HTTP is noise. */
internal class ScriptedProvider(
    override val id: String = "scripted",
    override val modelId: String = "scripted-1",
    private val behavior: suspend (request: TranslationRequest, call: Int) -> TranslationResult,
) : TranslationProvider, ModelIdentifiedProvider {

    val calls = CopyOnWriteArrayList<TranslationRequest>()
    val cancellationCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val counter = java.util.concurrent.atomic.AtomicInteger(0)
    private val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
    val peakInFlight = java.util.concurrent.atomic.AtomicInteger(0)

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val call = counter.incrementAndGet()
        calls += request
        val running = inFlight.incrementAndGet()
        peakInFlight.updateAndGet { current -> maxOf(current, running) }
        try {
            return behavior(request, call)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            cancellationCount.incrementAndGet()
            throw cancellation
        } finally {
            inFlight.decrementAndGet()
        }
    }

    companion object {
        /** Answers each line with a marker that keeps its position visible in the result. */
        suspend fun echo(request: TranslationRequest, call: Int): TranslationResult = TranslationResult(
            translations = request.lines.map { "vi-${it.text}" },
            provider = "scripted",
        )
    }
}
