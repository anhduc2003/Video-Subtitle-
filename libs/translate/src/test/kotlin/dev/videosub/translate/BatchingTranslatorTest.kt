package dev.videosub.translate

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BatchingTranslatorTest {

    private fun lines(
        count: Int,
        text: (Int) -> String = { "câu $it" },
        maxChars: Int? = null,
        firstIndex: Int = 1000,
    ): List<SubtitleLine> = (0 until count).map { SubtitleLine(firstIndex + it, text(it), maxChars) }

    private fun request(
        lines: List<SubtitleLine>,
        context: List<String> = emptyList(),
        glossary: Map<String, String> = emptyMap(),
        target: String = "vi",
    ) = TranslationRequest(lines, "zh", target, context, glossary)

    private fun echoing() = ScriptedProvider { batch, _ ->
        TranslationResult(batch.lines.map { "vi:${it.text}" }, "scripted")
    }

    private fun translator(
        provider: TranslationProvider,
        linesPerBatch: Int = 20,
        charsPerBatch: Int = 2000,
        concurrency: Int = 2,
        cache: TranslationCache = LruTranslationCache(500),
        attempts: Int = 3,
        backoff: Duration = Duration.ofMillis(20),
    ) = BatchingTranslator(
        provider = provider,
        maxLinesPerBatch = linesPerBatch,
        maxCharsPerBatch = charsPerBatch,
        maxConcurrency = concurrency,
        cache = cache,
        maxBatchAttempts = attempts,
        initialBackoff = backoff,
    )

    @Test
    fun `splits by line count and keeps the order`() = runBlocking {
        val provider = echoing()

        val result = translator(provider, linesPerBatch = 20).translateAll(request(lines(45)))

        assertEquals(listOf(20, 20, 5), provider.calls.map { it.lines.size })
        assertEquals((0 until 45).map { "vi:câu $it" }, result.translations)
        assertEquals(emptySet<Int>(), result.failedIndexes)
    }

    @Test
    fun `splits by character budget when lines are long`() = runBlocking {
        val provider = echoing()
        val long = lines(5, text = { "x".repeat(100) })

        translator(provider, linesPerBatch = 20, charsPerBatch = 250).translateAll(request(long))

        assertEquals(listOf(2, 2, 1), provider.calls.map { it.lines.size })
        assertTrue(
            provider.calls.all { batch -> batch.lines.sumOf { it.text.length } <= 250 },
            provider.calls.map { batch -> batch.lines.sumOf { it.text.length } }.toString(),
        )
    }

    @Test
    fun `a line longer than the whole budget still goes out alone`() = runBlocking {
        val provider = echoing()
        val long = listOf(SubtitleLine(1, "a".repeat(5000)), SubtitleLine(2, "ngắn"))

        val result = translator(provider, charsPerBatch = 100).translateAll(request(long))

        assertEquals(listOf(1, 1), provider.calls.map { it.lines.size })
        assertEquals(2, result.translations.size)
    }

    @Test
    fun `order survives batches finishing out of order`() = runBlocking {
        val completionOrder = CopyOnWriteArrayList<Int>()
        val provider = ScriptedProvider { batch, _ ->
            val first = batch.lines.first()
            delay(200L - (first.index - 1000) * 50L)
            completionOrder += first.index
            TranslationResult(batch.lines.map { "vi:${it.text}" }, "scripted")
        }

        val result = translator(provider, linesPerBatch = 1, concurrency = 4)
            .translateAll(request(lines(4)))

        assertEquals(listOf(1003, 1002, 1001, 1000), completionOrder.toList())
        assertEquals((0 until 4).map { "vi:câu $it" }, result.translations)
    }

    @Test
    fun `never runs more batches than maxConcurrency`() = runBlocking {
        val provider = ScriptedProvider { batch, _ ->
            delay(60)
            TranslationResult(batch.lines.map { "vi:${it.text}" }, "scripted")
        }

        translator(provider, linesPerBatch = 1, concurrency = 2).translateAll(request(lines(8)))

        assertTrue(provider.peakInFlight.get() <= 2, "peak was ${provider.peakInFlight.get()}")
        assertTrue(provider.peakInFlight.get() >= 2, "batches never overlapped")
    }

    @Test
    fun `a throttled batch is retried with exponential backoff and then succeeds`() = runBlocking {
        val provider = ScriptedProvider { batch, call ->
            if (call <= 2) throw ProviderHttpException(429, "rate limited")
            TranslationResult(batch.lines.map { "vi:${it.text}" }, "scripted")
        }
        val startedAt = System.nanoTime()

        val result = translator(provider, attempts = 3, backoff = Duration.ofMillis(40))
            .translateAll(request(lines(3)))

        val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000
        assertEquals(3, provider.calls.size)
        assertEquals(emptySet<Int>(), result.failedIndexes)
        assertEquals((0 until 3).map { "vi:câu $it" }, result.translations)
        assertTrue(elapsedMillis >= 120, "backoff was $elapsedMillis ms, expected at least 40 + 80")
    }

    @Test
    fun `a batch that never recovers falls back to source and is reported`() = runBlocking {
        val provider = ScriptedProvider { _, _ -> throw ProviderHttpException(503, "upstream down") }

        val result = translator(provider, attempts = 3, backoff = Duration.ofMillis(10))
            .translateAll(request(lines(3)))

        assertEquals(3, provider.calls.size)
        assertEquals(listOf("câu 0", "câu 1", "câu 2"), result.translations)
        assertEquals(setOf(1000, 1001, 1002), result.failedIndexes)
    }

    @Test
    fun `a non retryable failure is not retried`() = runBlocking {
        val provider = ScriptedProvider { _, _ -> throw ProviderHttpException(401, "bad key") }

        val result = translator(provider, attempts = 3).translateAll(request(lines(2)))

        assertEquals(1, provider.calls.size)
        assertEquals(setOf(1000, 1001), result.failedIndexes)
    }

    @Test
    fun `one bad batch does not poison the others`() = runBlocking {
        val provider = ScriptedProvider { batch, _ ->
            if (batch.lines.first().index == 1002) throw ProviderHttpException(401, "no")
            TranslationResult(batch.lines.map { "vi:${it.text}" }, "scripted")
        }

        val result = translator(provider, linesPerBatch = 1).translateAll(request(lines(4)))

        assertEquals(listOf("vi:câu 0", "vi:câu 1", "câu 2", "vi:câu 3"), result.translations)
        assertEquals(setOf(1002), result.failedIndexes)
    }

    @Test
    fun `cancelling the caller stops the run and reaches the provider`() = runBlocking {
        val provider = ScriptedProvider { _, _ ->
            delay(10_000)
            TranslationResult(emptyList(), "scripted")
        }
        val run = translator(provider, linesPerBatch = 2, concurrency = 2)
        val job = launch { run.translateAll(request(lines(6))) }
        delay(200)

        val cancelledAt = System.nanoTime()
        job.cancel()
        job.join()
        val tookMillis = (System.nanoTime() - cancelledAt) / 1_000_000

        assertTrue(job.isCancelled)
        assertTrue(provider.cancellationCount.get() >= 1, "provider never saw the cancellation")
        assertTrue(tookMillis < 2000, "cancellation took $tookMillis ms")
        assertTrue(provider.calls.size <= 2, "queued batches started after cancellation")
    }

    @Test
    fun `a second run is served from the cache`() = runBlocking {
        val provider = echoing()
        val cache = LruTranslationCache(100)
        val run = translator(provider, cache = cache)
        val batch = request(lines(5))

        val first = run.translateAll(batch)
        val callsAfterFirst = provider.calls.size
        val progress = CopyOnWriteArrayList<Pair<Int, Int>>()
        val second = run.translateAll(batch, onProgress = { done, total -> progress += done to total })

        assertEquals(1, callsAfterFirst)
        assertEquals(callsAfterFirst, provider.calls.size)
        assertEquals(first.translations, second.translations)
        assertEquals(5 to 5, progress.last())
        assertEquals(5, cache.size)
    }

    @Test
    fun `only the uncached lines are sent`() = runBlocking {
        val provider = echoing()
        val cache = LruTranslationCache(100)
        val all = lines(5)
        val key = CacheKey("scripted", "scripted-1", all[2].text, "vi", emptyMap())
        cache.put(key, "bản dịch có sẵn")

        val result = translator(provider, cache = cache).translateAll(request(all))

        assertEquals(4, provider.calls.single().lines.size)
        assertEquals("bản dịch có sẵn", result.translations[2])
        assertEquals(emptySet<Int>(), result.failedIndexes)
    }

    @Test
    fun `a different glossary or target does not reuse the cache`() = runBlocking {
        val provider = echoing()
        val cache = LruTranslationCache(100)
        val run = translator(provider, cache = cache)
        val base = lines(2)

        run.translateAll(request(base))
        run.translateAll(request(base, glossary = mapOf("师父" to "sư phụ")))
        run.translateAll(request(base, target = "en"))

        assertEquals(3, provider.calls.size)
    }

    @Test
    fun `progress ends at the total and always reports the total`() = runBlocking {
        val events = CopyOnWriteArrayList<Pair<Int, Int>>()

        translator(echoing(), linesPerBatch = 10, concurrency = 2)
            .translateAll(request(lines(25)), onProgress = { done, total -> events += done to total })

        assertEquals(25 to 25, events.last())
        assertTrue(events.all { it.second == 25 })
    }

    @Test
    fun `max chars travels to the provider and is enforced on the result`() = runBlocking {
        var seen: TranslationRequest? = null
        val provider = ScriptedProvider { batch, _ ->
            seen = batch
            TranslationResult(batch.lines.map { "Một câu tiếng Việt dài hơn hộp cho phép" }, "scripted")
        }

        val result = translator(provider).translateAll(request(lines(2, maxChars = 18)))

        assertEquals(18, seen!!.lines.first().maxChars)
        assertTrue(result.translations.all { it.length <= 18 }, result.translations.toString())
    }

    @Test
    fun `context carries the preceding source lines`() = runBlocking {
        val provider = echoing()
        val all = lines(6)

        translator(provider, linesPerBatch = 2)
            .translateAll(request(all, context = listOf("dòng trước video")))

        assertEquals(listOf("dòng trước video"), provider.calls[0].contextLines)
        assertEquals(listOf("câu 0", "câu 1"), provider.calls[1].contextLines)
    }

    @Test
    fun `a batch request keeps the language pair and the glossary`() = runBlocking {
        val provider = echoing()

        translator(provider).translateAll(
            request(lines(3), glossary = mapOf("师父" to "sư phụ"), target = "vi"),
        )

        val sent = provider.calls.single()
        assertEquals("zh", sent.sourceLanguage)
        assertEquals("vi", sent.targetLanguage)
        assertEquals(mapOf("师父" to "sư phụ"), sent.glossary)
    }

    @Test
    fun `a provider that returns the wrong number of lines is caught`() = runBlocking {
        val provider = ScriptedProvider { _, _ -> TranslationResult(listOf("chỉ một dòng"), "scripted") }

        val result = translator(provider).translateAll(request(lines(3)))

        assertEquals(listOf("câu 0", "câu 1", "câu 2"), result.translations)
        assertEquals(setOf(1000, 1001, 1002), result.failedIndexes)
    }

    @Test
    fun `an empty request is free`() = runBlocking {
        val provider = echoing()
        val events = CopyOnWriteArrayList<Pair<Int, Int>>()

        val result = translator(provider).translateAll(request(emptyList()), onProgress = { d, t -> events += d to t })

        assertTrue(result.translations.isEmpty())
        assertTrue(provider.calls.isEmpty())
        assertTrue(events.isEmpty())
    }

    @Test
    fun `the constructor refuses nonsense limits`() {
        val provider = echoing()
        assertThrows(IllegalArgumentException::class.java) { BatchingTranslator(provider, maxLinesPerBatch = 0) }
        assertThrows(IllegalArgumentException::class.java) { BatchingTranslator(provider, maxConcurrency = 0) }
        assertThrows(IllegalArgumentException::class.java) { BatchingTranslator(provider, maxBatchAttempts = 0) }
    }
}
