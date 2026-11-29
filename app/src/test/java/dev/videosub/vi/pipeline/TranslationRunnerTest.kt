package dev.videosub.vi.pipeline

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationRunnerTest {

    private class FakeProvider(
        private val behaviour: suspend (List<String>) -> List<String>,
    ) : TranslationProvider {
        override val id: String = "fake"
        override val displayName: String = "Fake"
        val calls = mutableListOf<List<String>>()

        override suspend fun isAvailable(): Boolean = true

        override suspend fun prepare(targetLanguage: String, onProgress: (Float) -> Unit) = Unit

        override suspend fun translate(lines: List<String>, targetLanguage: String): List<String> {
            calls += lines
            return behaviour(lines)
        }
    }

    @Test
    fun `results keep the caller's order and count`() = runTest {
        val provider = FakeProvider { lines -> lines.map { "vi:$it" } }
        val runner = TranslationRunner(provider)

        val result = runner.translate(listOf("one", "two", "three"), "vi")

        assertEquals(listOf("vi:one", "vi:two", "vi:three"), result)
    }

    @Test
    fun `repeated lines are translated once`() = runTest {
        val provider = FakeProvider { lines -> lines.map { "vi:$it" } }
        val runner = TranslationRunner(provider)

        val result = runner.translate(listOf("same", "same", "other", "same"), "vi")

        assertEquals(listOf("vi:same", "vi:same", "vi:other", "vi:same"), result)
        assertEquals(1, provider.calls.size)
        assertEquals(listOf("same", "other"), provider.calls.first())
    }

    @Test
    fun `a failing batch falls back to per line requests`() = runTest {
        val provider = FakeProvider { lines ->
            if (lines.size > 1) error("gateway exploded") else lines.map { "vi:$it" }
        }
        val runner = TranslationRunner(provider)

        val result = runner.translate(listOf("a", "b"), "vi")

        assertEquals(listOf("vi:a", "vi:b"), result)
    }

    @Test
    fun `a provider that always fails leaves the original text in place`() = runTest {
        val provider = FakeProvider { throw IllegalStateException("no network") }
        val runner = TranslationRunner(provider)

        val result = runner.translate(listOf("original one", "original two"), "vi")

        assertEquals(listOf("original one", "original two"), result)
    }

    @Test
    fun `a short response is treated as a failure, never as a silent shift`() = runTest {
        val provider = FakeProvider { lines ->
            if (lines.size > 1) listOf("only-one") else lines
        }
        val runner = TranslationRunner(provider)

        val result = runner.translate(listOf("first", "second"), "vi")

        assertEquals(listOf("first", "second"), result)
    }

    @Test
    fun `blank lines survive a round trip`() = runTest {
        val provider = FakeProvider { lines -> lines.map { if (it.isBlank()) it else "vi:$it" } }
        val result = TranslationRunner(provider).translate(listOf("hi", ""), "vi")
        assertEquals(listOf("vi:hi", ""), result)
    }

    @Test
    fun `progress is reported monotonically to completion`() = runTest {
        val provider = FakeProvider { lines -> lines.map { "vi:$it" } }
        val reports = mutableListOf<Float>()
        TranslationRunner(provider).translate((1..45).map { "line $it" }, "vi") { reports += it }

        assertTrue(reports.isNotEmpty())
        assertEquals(reports.sorted(), reports)
        assertEquals(1f, reports.last(), 0.0001f)
    }
}
