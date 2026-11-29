package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.time.Duration
import kotlinx.coroutines.runBlocking

/**
 * End to end over the real provider, batcher and HTTP path: does the second batch actually see what the
 * first one decided?
 *
 * The answers are scripted rather than generated — there is no API key in this build — so this proves the
 * carrier, not the translation. What it pins is that the block reaches the request body, in the right
 * batch order, and that a parallel run does not pretend to have a memory it cannot have.
 */
class SequentialContextTest {

    private fun sources(count: Int) = (0 until count).map { "line $it" }

    /** Answers one batch by prefixing each source line, so each batch's output is traceable. */
    private fun responder(prefix: String = "vi-"): (RecordedRequest) -> FakeGateway.Reply = { recorded ->
        val user = recorded.userMessage()
        val body = user.substringAfterLast("---\n", "")
        val numbered = body.lines().filter { NUMBERED.containsMatchIn(it) }
        val answer = numbered.mapIndexed { index, text ->
            "${index + 1}. $prefix${text.substringAfter(". ")}"
        }.joinToString("\n")
        FakeGateway.completion(answer)
    }

    private fun translator(gateway: FakeGateway, sequential: Boolean, brief: ContextBrief? = null) =
        BatchingTranslator(
            provider = OpenAiCompatibleProvider(gateway.baseUrl, "test-model", null),
            maxLinesPerBatch = 2,
            maxConcurrency = 1,
            cache = LruTranslationCache(),
            sequentialContext = sequential,
            contextBrief = brief,
            initialBackoff = Duration.ofMillis(5),
            maxBackoff = Duration.ofMillis(20),
        )

    @Test
    fun `sequential batches carry the previous batch's answer forward`() = runBlocking {
        FakeGateway().use { gateway ->
            gateway.responder = responder()
            val lines = sources(6).mapIndexed { index, text -> SubtitleLine(index, text) }
            val result = translator(gateway, sequential = true).translateAll(
                TranslationRequest(lines, "en", "vi"),
            )

            assertEquals(listOf("vi-line 0", "vi-line 1", "vi-line 2", "vi-line 3", "vi-line 4", "vi-line 5"), result.translations)
            assertEquals(3, gateway.requests.size, "three batches of two lines")

            val first = gateway.requests[0].userMessage()
            assertFalse(first.contains("just before this batch"), "the first batch has nothing behind it")

            val second = gateway.requests[1].userMessage()
            assertTrue(second.contains("\"line 0\" -> \"vi-line 0\""), second)
            assertTrue(second.contains("\"line 1\" -> \"vi-line 1\""), second)

            val third = gateway.requests[2].userMessage()
            assertTrue(third.contains("\"line 2\" -> \"vi-line 2\""), third)
            assertEquals(4, PAIR.findAll(third).count(), "the window is the last four lines, not all six")
        }
    }

    @Test
    fun `a parallel run gets the brief but no running memory`() = runBlocking {
        FakeGateway().use { gateway ->
            gateway.responder = responder()
            val lines = sources(4).mapIndexed { index, text -> SubtitleLine(index, text) }
            val brief = ContextBrief("### Nhân vật\nCố tổng - sếp")
            val result = translator(gateway, sequential = false, brief = brief).translateAll(
                TranslationRequest(lines, "en", "vi"),
            )

            assertEquals(4, result.translations.size)
            for (recorded in gateway.requests) {
                val user = recorded.userMessage()
                assertTrue(user.contains("Who is speaking to whom"), "the brief is per video, not per batch")
                assertFalse(user.contains("just before this batch"), "a parallel batch has no earlier answer")
            }
        }
    }

    @Test
    fun `the request's own brief wins over the translator's default`() = runBlocking {
        FakeGateway().use { gateway ->
            gateway.responder = responder()
            val perRequest = ContextBrief("### Nhân vật\nBRIEF-FROM-REQUEST")
            val perTranslator = ContextBrief("### Nhân vật\nBRIEF-FROM-TRANSLATOR")
            val lines = listOf(SubtitleLine(0, "line 0"), SubtitleLine(1, "line 1"))
            translator(gateway, sequential = true, brief = perTranslator).translateAll(
                TranslationRequest(lines, "en", "vi", contextBrief = perRequest),
            )
            val user = gateway.requests.single().userMessage()
            assertTrue(user.contains("BRIEF-FROM-REQUEST"), user)
            assertFalse(user.contains("BRIEF-FROM-TRANSLATOR"), user)
        }
    }

    @Test
    fun `a failed batch does not teach the ledger`() = runBlocking {
        FakeGateway().use { gateway ->
            // The first batch fails every attempt with a retryable status; the second answers normally.
            gateway.responder = { recorded ->
                val user = recorded.userMessage()
                if (user.contains("1. line 0")) {
                    FakeGateway.Reply(500, """{"error":{"message":"upstream broken"}}""")
                } else {
                    responder()(recorded)
                }
            }
            val lines = sources(4).mapIndexed { index, text -> SubtitleLine(index, text) }
            val result = translator(gateway, sequential = true).translateAll(
                TranslationRequest(lines, "en", "vi"),
            )

            assertEquals("line 0", result.translations[0], "the failed batch falls back to the source")
            assertTrue(result.failedIndexes.containsAll(setOf(0, 1)))
            val secondBatch = gateway.requests.last().userMessage()
            assertFalse(secondBatch.contains("Already settled"), "nothing was settled, so no memory block")
            assertFalse(secondBatch.contains("\"line 0\" ->"), "a batch that fell back is not a decision to carry")
            assertEquals("vi-line 2", result.translations[2], "the second batch translated normally")
        }
    }

    @Test
    fun `a cache hit needs no batch and leaves the ledger alone`() = runBlocking {
        FakeGateway().use { gateway ->
            gateway.responder = responder()
            val cache = LruTranslationCache()
            val translator = BatchingTranslator(
                provider = OpenAiCompatibleProvider(gateway.baseUrl, "test-model", null),
                maxLinesPerBatch = 2,
                cache = cache,
                sequentialContext = true,
            )
            val lines = sources(4).mapIndexed { index, text -> SubtitleLine(index, text) }
            translator.translateAll(TranslationRequest(lines, "en", "vi"))
            assertEquals(2, gateway.requests.size)

            val second = BatchingTranslator(
                provider = OpenAiCompatibleProvider(gateway.baseUrl, "test-model", null),
                maxLinesPerBatch = 2,
                cache = cache,
                sequentialContext = true,
            ).translateAll(TranslationRequest(lines, "en", "vi"))
            assertEquals(2, gateway.requests.size, "everything was cached")
            assertEquals(lines.map { "vi-" + it.text }, second.translations)
        }
    }

    private companion object {
        val NUMBERED = Regex("^\\d+\\. ")
        val PAIR = Regex("\"[^\"]+\" -> \"[^\"]+\"")
    }
}
