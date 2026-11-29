package dev.videosub.vi.translate

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleProviderTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun provider(apiKey: String = "secret-key"): OpenAiCompatibleProvider {
        val config = CloudProviderConfig(
            baseUrl = server.url("/v1").toString(),
            model = "test-model",
            apiKey = apiKey,
        )
        return OpenAiCompatibleProvider({ config }, OkHttpTransport())
    }

    /** Builds a real chat-completions envelope so the content string is escaped correctly. */
    private fun chatResponse(content: String): MockResponse {
        val body = buildJsonObject {
            put(
                "choices",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "message",
                                buildJsonObject {
                                    put("role", "assistant")
                                    put("content", content)
                                },
                            )
                        },
                    )
                },
            )
        }
        return MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(body.toString())
    }

    @Test
    fun `posts to chat completions with the key in the header only`() = runTest {
        server.enqueue(chatResponse("""["Xin chào"]"""))

        val result = provider().translate(listOf("Hello"), "vi")

        assertEquals(listOf("Xin chào"), result)
        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer secret-key", recorded.getHeader("Authorization"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"model\":\"test-model\""))
        assertTrue(body.contains("Vietnamese"))
        assertTrue(body.contains("Hello"))
        assertFalse("the key must never travel in the payload", body.contains("secret-key"))
    }

    @Test
    fun `accepts a plain numbered list when the model ignores the json instruction`() = runTest {
        server.enqueue(chatResponse("1. Xin chào\n2. Tạm biệt"))
        val result = provider().translate(listOf("Hello", "Goodbye"), "vi")
        assertEquals(listOf("Xin chào", "Tạm biệt"), result)
    }

    @Test
    fun `accepts a translations object and code fences`() = runTest {
        server.enqueue(chatResponse("```json\n{\"translations\": [\"Một\"]}\n```"))
        assertEquals(listOf("Một"), provider().translate(listOf("One"), "vi"))
    }

    @Test
    fun `batches long input into separate requests in order`() = runTest {
        val lines = (1..25).map { "line $it" }
        val first = (1..20).joinToString(",") { "\"vi $it\"" }
        val second = (21..25).joinToString(",") { "\"vi $it\"" }
        server.enqueue(chatResponse("[" + first + "]"))
        server.enqueue(chatResponse("[" + second + "]"))

        val result = provider().translate(lines, "vi")

        assertEquals(lines.indices.map { "vi ${it + 1}" }, result)
        assertEquals(2, server.requestCount)
        val firstBody = server.takeRequest().body.readUtf8()
        assertTrue(firstBody.contains("line 20"))
        assertFalse(firstBody.contains("line 21"))
    }

    @Test
    fun `http errors become translation exceptions without leaking the key`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":\"bad key\"}"))
        val error = runCatching { provider().translate(listOf("Hello"), "vi") }.exceptionOrNull()
        assertTrue(error is TranslationRequestException)
        assertFalse(error!!.message.orEmpty().contains("secret-key"))
    }

    @Test
    fun `a count mismatch is rejected so the caller can fall back`() = runTest {
        server.enqueue(chatResponse("""["only one of two"]"""))
        val error = runCatching { provider().translate(listOf("One", "Two"), "vi") }.exceptionOrNull()
        assertTrue(error is TranslationRequestException)
    }

    @Test
    fun `a keyless local gateway is supported and simply sends no Authorization header`() = runTest {
        assertTrue(provider(apiKey = "").isAvailable())
        server.enqueue(chatResponse("""["Xin chào"]"""))
        assertEquals(listOf("Xin chào"), provider(apiKey = "").translate(listOf("Hello"), "vi"))
        val recorded = server.takeRequest()
        assertEquals(null, recorded.getHeader("Authorization"))
    }
}
