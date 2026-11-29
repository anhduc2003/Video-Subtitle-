package dev.videosub.translate

import java.net.http.HttpClient
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class OpenAiCompatibleProviderTest {

    private lateinit var gateway: FakeGateway
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    @BeforeEach
    fun start() {
        gateway = FakeGateway()
    }

    @AfterEach
    fun stop() {
        gateway.close()
    }

    private fun provider(
        apiKey: String? = "sk-test-key",
        timeout: Duration = Duration.ofSeconds(5),
    ) = OpenAiCompatibleProvider(
        baseUrl = gateway.baseUrl,
        model = "deepseek-chat",
        apiKey = apiKey,
        http = client,
        requestTimeout = timeout,
    )

    private fun request(vararg lines: String) = TranslationRequest(
        lines = lines.mapIndexed { position, text -> SubtitleLine(index = 100 + position, text = text) },
        sourceLanguage = "zh",
        targetLanguage = "vi",
    )

    @Test
    fun `happy path posts a numbered batch and returns one line per line`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Rốt cuộc anh muốn gì?\n2. Đừng đi, nghe em nói hết đã."))

        val result = provider().translate(request("你到底想怎样？", "别走，听我说完。"))

        assertEquals(listOf("Rốt cuộc anh muốn gì?", "Đừng đi, nghe em nói hết đã."), result.translations)
        assertEquals("openai-compatible", result.provider)
        assertEquals(emptySet<Int>(), result.failedIndexes)

        val sent = gateway.requests.single()
        assertEquals("POST", sent.method)
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("Bearer sk-test-key", sent.header("Authorization"))
        assertTrue(sent.body.contains("\"model\":\"deepseek-chat\""), sent.body)
        assertTrue(sent.body.contains("\"temperature\":0.2"), sent.body)
        assertTrue(sent.body.contains("\"max_tokens\":"), sent.body)
        assertFalse(sent.body.contains("\"stream\":true"), sent.body)

        val user = sent.userMessage()
        assertTrue(user.contains("1. 你到底想怎样？"), user)
        assertTrue(user.contains("2. 别走，听我说完。"), user)
        assertTrue(user.contains("Translate these 2 subtitle lines"), user)
    }

    @Test
    fun `keyless gateway is called without an authorization header`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Xin chào"))

        val result = provider(apiKey = null).translate(request("你好"))

        assertEquals(listOf("Xin chào"), result.translations)
        assertNull(gateway.requests.single().header("Authorization"))
    }

    @Test
    fun `blank key is treated as keyless`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Xin chào"))

        provider(apiKey = "   ").translate(request("你好"))

        assertNull(gateway.requests.single().header("Authorization"))
    }

    @Test
    fun `wrong line count retries once with the strict instruction`() = runBlocking {
        gateway.enqueue(
            FakeGateway.completion("1. Chỉ một dòng"),
            FakeGateway.completion("1. Dòng một\n2. Dòng hai\n3. Dòng ba"),
        )

        val result = provider().translate(request("一", "二", "三"))

        assertEquals(listOf("Dòng một", "Dòng hai", "Dòng ba"), result.translations)
        assertEquals(emptySet<Int>(), result.failedIndexes)
        assertEquals(2, gateway.requests.size)
        val retryPrompt = gateway.requests[1].userMessage()
        assertTrue(
            retryPrompt.contains("previous reply did not contain exactly one correctly numbered line"),
            retryPrompt,
        )
        assertTrue(retryPrompt.contains("3. 三"), retryPrompt)
    }

    @Test
    fun `second wrong count falls back per line and reports the source indexes`() = runBlocking {
        gateway.enqueue(
            FakeGateway.completion("1. Chỉ một dòng"),
            FakeGateway.completion("1. Vẫn chỉ một dòng"),
        )

        val result = provider().translate(request("一", "二", "三"))

        assertEquals(listOf("一", "二", "三"), result.translations)
        assertEquals(setOf(100, 101, 102), result.failedIndexes)
        assertEquals(2, gateway.requests.size)
    }

    @Test
    fun `fences and a preamble are stripped`() = runBlocking {
        val answer = """
            Here is the translation:
            ```
            1. "Xin chào"
            2. **Tạm biệt**
            ```
            Note: kept it short.
        """.trimIndent()
        gateway.enqueue(FakeGateway.completion(answer))

        val result = provider().translate(request("你好", "再见"))

        assertEquals(listOf("Xin chào", "Tạm biệt"), result.translations)
        assertEquals(emptySet<Int>(), result.failedIndexes)
    }

    @Test
    fun `zero based numbering is realigned`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("0. Dòng một\n1. Dòng hai"))

        val result = provider().translate(request("一", "二"))

        assertEquals(listOf("Dòng một", "Dòng hai"), result.translations)
    }

    @Test
    fun `a whole batch crammed onto one physical line is split back apart`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Dòng một 2. Dòng hai 3. Dòng ba"))

        val result = provider().translate(request("一", "二", "三"))

        assertEquals(listOf("Dòng một", "Dòng hai", "Dòng ba"), result.translations)
        assertEquals(emptySet<Int>(), result.failedIndexes)
    }

    @Test
    fun `a mostly complete answer keeps its lines and falls back only the missing one`() = runBlocking {
        gateway.enqueue(
            FakeGateway.completion("1. Dòng một\n2. Dòng hai\n4. Dòng bốn"),
            FakeGateway.completion("1. Dòng một\n2. Dòng hai\n4. Dòng bốn"),
        )

        val result = provider().translate(request("一", "二", "三", "四"))

        assertEquals(listOf("Dòng một", "Dòng hai", "三", "Dòng bốn"), result.translations)
        assertEquals(setOf(102), result.failedIndexes)
        assertEquals(2, gateway.requests.size)
    }

    @Test
    fun `a collapsed answer for a whole batch is not trusted for the first cue`() = runBlocking {
        gateway.enqueue(
            FakeGateway.completion("1. Tất cả trong một dòng"),
            FakeGateway.completion("1. Vẫn một dòng"),
        )

        val result = provider().translate(request(*Array(6) { "第${it}句" }))

        assertEquals(6, result.translations.size)
        assertEquals(6, result.failedIndexes.size)
        assertTrue(result.translations.all { it.startsWith("第") }, result.translations.toString())
    }

    @Test
    fun `an echoed source line falls back on its own without losing the rest`() = runBlocking {
        val echo = "1. Dòng một\n2. 别走，听我说完。\n3. Dòng ba"
        gateway.enqueue(FakeGateway.completion(echo), FakeGateway.completion(echo))

        val result = provider().translate(
            TranslationRequest(
                lines = listOf(
                    SubtitleLine(10, "一"),
                    SubtitleLine(11, "别走，听我说完。"),
                    SubtitleLine(12, "三"),
                ),
                sourceLanguage = "zh",
                targetLanguage = "vi",
            ),
        )

        assertEquals(listOf("Dòng một", "别走，听我说完。", "Dòng ba"), result.translations)
        assertEquals(setOf(11), result.failedIndexes)
    }

    @Test
    fun `answer with chinese characters in a vietnamese target is rejected`() = runBlocking {
        gateway.enqueue(
            FakeGateway.completion("1. nǐ hǎo 你好"),
            FakeGateway.completion("1. nǐ hǎo 你好"),
        )

        val result = provider().translate(request("你好"))

        assertEquals(listOf("你好"), result.translations)
        assertEquals(setOf(100), result.failedIndexes)
    }

    @Test
    fun `max chars is asked for in the prompt and enforced on the answer`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Đây là một câu rất dài cần phải cắt bớt cho vừa hộp phụ đề"))

        val request = TranslationRequest(
            lines = listOf(SubtitleLine(7, "这是一句很长的话", maxChars = 20)),
            sourceLanguage = "zh",
            targetLanguage = "vi",
        )
        val result = provider().translate(request)

        assertTrue(gateway.requests.single().userMessage().contains("line 1: at most 20 characters"))
        assertTrue(result.translations.single().length <= 20, result.translations.single())
        assertEquals(emptySet<Int>(), result.failedIndexes)
    }

    @Test
    fun `a non 2xx answer carries the status and a truncated body`() {
        val longBody = "quota exceeded: " + "x".repeat(2000)
        gateway.enqueue(FakeGateway.Reply(429, longBody))

        val thrown = assertThrows<ProviderHttpException> {
            runBlocking { provider().translate(request("你好")) }
        }

        assertEquals(429, thrown.statusCode)
        assertTrue(thrown.retryable)
        assertTrue(thrown.message!!.contains("HTTP 429"), thrown.message)
        assertTrue(thrown.message!!.contains("quota exceeded"), thrown.message)
        assertTrue(thrown.message!!.length < 600, "message was ${thrown.message!!.length} chars")
    }

    @Test
    fun `an auth failure is not retryable`() {
        gateway.enqueue(FakeGateway.Reply(401, """{"error":{"message":"invalid api key"}}"""))

        val thrown = assertThrows<ProviderHttpException> {
            runBlocking { provider().translate(request("你好")) }
        }

        assertEquals(401, thrown.statusCode)
        assertFalse(thrown.retryable)
    }

    @Test
    fun `the api key never shows up in an error message`() {
        gateway.enqueue(FakeGateway.Reply(500, "upstream saw Bearer sk-test-key and died"))

        val thrown = assertThrows<ProviderHttpException> {
            runBlocking { provider().translate(request("你好")) }
        }

        assertFalse(thrown.message!!.contains("sk-test-key"), thrown.message)
        assertTrue(thrown.message!!.contains("***"), thrown.message)
    }

    @Test
    fun `a slow gateway surfaces as a timeout`() {
        gateway.enqueue(FakeGateway.completion("1. Xin chào", delayMillis = 1500))

        assertThrows<ProviderTimeoutException> {
            runBlocking { provider(timeout = Duration.ofMillis(250)).translate(request("你好")) }
        }
    }

    @Test
    fun `a 2xx body that is not json is a parse failure`() {
        gateway.enqueue(FakeGateway.Reply(200, "<html>gateway login page</html>"))

        val thrown = assertThrows<ResponseParseException> {
            runBlocking { provider().translate(request("你好")) }
        }

        assertTrue(thrown.message!!.contains("not with JSON"), thrown.message)
    }

    @Test
    fun `a 2xx body without choices is a parse failure`() {
        gateway.enqueue(FakeGateway.Reply(200, """{"id":"chatcmpl-1","choices":[]}"""))

        assertThrows<ResponseParseException> {
            runBlocking { provider().translate(request("你好")) }
        }
    }

    @Test
    fun `content sent as parts is joined`() = runBlocking {
        gateway.enqueue(FakeGateway.contentParts("1. Dòng một", "\n2. Dòng hai"))

        val result = provider().translate(request("一", "二"))

        assertEquals(listOf("Dòng một", "Dòng hai"), result.translations)
    }

    @Test
    fun `an empty request makes no call`() = runBlocking {
        val result = provider().translate(
            TranslationRequest(emptyList(), sourceLanguage = "zh", targetLanguage = "vi"),
        )

        assertTrue(result.translations.isEmpty())
        assertTrue(gateway.requests.isEmpty())
    }

    @Test
    fun `the system prompt and the glossary reach the gateway`() = runBlocking {
        gateway.enqueue(FakeGateway.completion("1. Sư phụ"))

        val request = TranslationRequest(
            lines = listOf(SubtitleLine(1, "师父")),
            sourceLanguage = "zh",
            targetLanguage = "vi",
            contextLines = listOf("上一句"),
            glossary = mapOf("师父" to "sư phụ"),
        )
        provider().translate(request)

        val body = gateway.requests.single().body
        assertTrue(body.contains("STYLE: WRITE SPOKEN VIETNAMESE"), "system prompt missing")
        val user = gateway.requests.single().userMessage()
        assertTrue(user.contains("师父 -> sư phụ"), user)
        assertTrue(user.contains("上一句"), user)
    }
}
