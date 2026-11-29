package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JsonTest {

    @Test
    fun `parses the shape a chat completion arrives in`() {
        val body = """
            {"id":"chatcmpl-1","choices":[{"index":0,"message":{"role":"assistant","content":"1. Xin chào\n2. Tạm biệt"}}]}
        """.trimIndent()

        val root = Json.parse(body) as Map<*, *>
        val choices = root["choices"] as List<*>
        val message = (choices[0] as Map<*, *>)["message"] as Map<*, *>

        assertEquals("1. Xin chào\n2. Tạm biệt", message["content"])
    }

    @Test
    fun `handles escapes and unicode escapes`() {
        val parsed = Json.parse("""{"s":"a\"b\\c\/d\n\t\u4F60\u597D"}""") as Map<*, *>

        assertEquals("a\"b\\c/d\n\t你好", parsed["s"])
    }

    @Test
    fun `handles nested arrays, numbers, booleans and nulls`() {
        val parsed = Json.parse("""{"a":[1,2.5,-3e2],"b":true,"c":false,"d":null,"e":{"f":[{"g":"h"}]}}""") as Map<*, *>

        assertEquals(3, (parsed["a"] as List<*>).size)
        assertEquals(2.5, (parsed["a"] as List<*>)[1])
        assertEquals(true, parsed["b"])
        assertEquals(false, parsed["c"])
        assertEquals(null, parsed["d"])
        val nested = ((parsed["e"] as Map<*, *>)["f"] as List<*>)[0] as Map<*, *>
        assertEquals("h", nested["g"])
    }

    @Test
    fun `malformed json is a parse failure, not a crash`() {
        assertThrows<ResponseParseException> { Json.parse("{\"a\": ") }
        assertThrows<ResponseParseException> { Json.parse("{\"a\" 1}") }
        assertThrows<ResponseParseException> { Json.parse("") }
        assertThrows<ResponseParseException> { Json.parse("{\"a\":1} trailing") }
    }

    @Test
    fun `writes an object with a nested message list`() {
        val written = Json.obj(
            "model" to "m",
            "temperature" to 0.2,
            "stream" to false,
            "messages" to listOf(mapOf("role" to "user", "content" to "你好 \"quoted\"\nnext")),
        )

        assertTrue(written.contains("\"temperature\":0.2"), written)
        assertTrue(written.contains("\"stream\":false"), written)
        assertTrue(written.contains("\\\"quoted\\\""), written)
        assertTrue(written.contains("\\n"), written)

        val roundTripped = Json.parse(written) as Map<*, *>
        assertEquals("m", roundTripped["model"])
        val message = (roundTripped["messages"] as List<*>)[0] as Map<*, *>
        assertEquals("你好 \"quoted\"\nnext", message["content"])
    }

    @Test
    fun `control characters are escaped`() {
        val written = Json.quote("a\u0001b")

        assertEquals("\"a\\u0001b\"", written)
        assertEquals("a\u0001b", Json.parse(written))
    }

    @Test
    fun `deeply nested json is refused instead of blowing the stack`() {
        val deep = "[".repeat(200) + "]".repeat(200)

        assertThrows<ResponseParseException> { Json.parse(deep) }
    }
}
