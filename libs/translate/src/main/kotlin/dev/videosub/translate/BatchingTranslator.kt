package dev.videosub.translate

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Splits a video's subtitle lines into batches that fit the model's prompt, translates them with bounded
 * concurrency, and puts the answers back in the original order.
 *
 * Three jobs, in this order:
 * 1. **Cache first.** Every line is looked up in [cache] before any network call, so a re-run of the same
 *    video with the same model and glossary costs nothing.
 * 2. **Batch by lines and characters.** A batch holds at most [maxLinesPerBatch] lines and roughly
 *    [maxCharsPerBatch] characters of source text; one over-long line still goes out alone rather than
 *    being split, because a split line would be a different translation problem.
 * 3. **Retry, then fall back.** A batch that fails with throttling, a 5xx, a dropped connection or a
 *    timeout is retried [maxBatchAttempts] times in total with exponential backoff. After that its lines
 *    fall back to the source text and are reported in [TranslationResult.failedIndexes], so a broken
 *    provider still produces a playable video and a caller can tell how much of it is translated.
 *
 * Cancellation is cooperative: cancel the calling scope and in-flight requests are dropped, queued batches
 * never start, and no partial result is returned.
 *
 * @property maxCharsPerBatch budget of source characters per batch, not counting the prompt boilerplate.
 * @property maxConcurrency how many batches may be in flight at once. Two is a good default against a
 *   hosted API's rate limits; raise it for a local gateway.
 * @property cache translation memory. There is a process-wide default so caching works even when a caller
 *   forgets; pass your own to control its size, to persist it, or to isolate runs.
 * @property maxBatchAttempts total attempts per batch, including the first one.
 * @property initialBackoff first retry delay, doubled per attempt and capped by [maxBackoff].
 * @property sequentialContext translate batches one at a time, and tell each batch what the previous one
 *   decided about pronouns. Sequential is slower — the wall clock becomes the sum of the batches instead of
 *   the longest few — and it is the only mode in which an [AddressLedger] can carry anything forward,
 *   because a batch cannot learn from an answer that has not arrived. Off by default: a caller that has not
 *   opted into the cost should not silently pay it.
 * @property contextBrief the casting sheet to give every batch when the request does not carry one.
 */
class BatchingTranslator(
    val provider: TranslationProvider,
    val maxLinesPerBatch: Int = 20,
    val maxCharsPerBatch: Int = 2000,
    val maxConcurrency: Int = 2,
    val cache: TranslationCache = LruTranslationCache.shared,
    val maxBatchAttempts: Int = 3,
    val initialBackoff: Duration = Duration.ofMillis(250),
    val maxBackoff: Duration = Duration.ofSeconds(8),
    val sequentialContext: Boolean = false,
    val contextBrief: ContextBrief? = null,
) {

    init {
        require(maxLinesPerBatch > 0) { "maxLinesPerBatch must be positive, was $maxLinesPerBatch" }
        require(maxCharsPerBatch > 0) { "maxCharsPerBatch must be positive, was $maxCharsPerBatch" }
        require(maxConcurrency > 0) { "maxConcurrency must be positive, was $maxConcurrency" }
        require(maxBatchAttempts > 0) { "maxBatchAttempts must be positive, was $maxBatchAttempts" }
    }

    /**
     * Translates every line in [request] and returns them in the same order.
     *
     * @param onProgress called with the number of lines finished so far and the total. It fires for cache
     *   hits and after each batch, from whichever thread finished that batch, so an Android caller must
     *   hop to the main thread itself: `onProgress = { done, total -> handler.post { ... } }`.
     */
    suspend fun translateAll(
        request: TranslationRequest,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): TranslationResult {
        val lines = request.lines
        val total = lines.size
        if (total == 0) return TranslationResult(emptyList(), provider.id)

        val providerName = provider.id
        val model = (provider as? ModelIdentifiedProvider)?.modelId.orEmpty()
        val keyOf: (SubtitleLine) -> CacheKey = { line ->
            CacheKey(providerName, model, line.text, request.targetLanguage, request.glossary)
        }

        val results = arrayOfNulls<String>(total)
        val pending = ArrayList<Int>()
        val done = AtomicInteger(0)
        for (position in 0 until total) {
            val line = lines[position]
            val cached = cache.get(keyOf(line))
            if (cached != null) {
                results[position] = LineBudget.enforce(cached, line.maxChars)
                done.incrementAndGet()
            } else {
                pending += position
            }
        }
        if (done.get() > 0) onProgress(done.get(), total)

        val failed: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        if (pending.isNotEmpty()) {
            val brief = request.contextBrief ?: contextBrief
            val ledger = AddressLedger(brief, request.targetLanguage)
            val batches = planBatches(lines, pending, request)
            if (sequentialContext) {
                for (batch in batches) {
                    val translated = runBatch(
                        batch = batch,
                        request = request,
                        results = results,
                        failed = failed,
                        keyOf = keyOf,
                        done = done,
                        total = total,
                        onProgress = onProgress,
                        continuity = ledger.continuityBlock(),
                    )
                    ledger.record(batch.positions.map { lines[it].text }, translated)
                }
            } else {
                // A parallel run has no earlier answer to learn from, so every batch gets the same block:
                // the casting sheet, once, with no running memory behind it.
                val continuity = ledger.continuityBlock()
                val permits = Semaphore(maxConcurrency)
                coroutineScope {
                    batches
                        .map { batch ->
                            async {
                                permits.withPermit {
                                    runBatch(
                                        batch = batch,
                                        request = request,
                                        results = results,
                                        failed = failed,
                                        keyOf = keyOf,
                                        done = done,
                                        total = total,
                                        onProgress = onProgress,
                                        continuity = continuity,
                                    )
                                }
                            }
                        }
                        .awaitAll()
                }
            }
        }

        val translations = ArrayList<String>(total)
        for (position in 0 until total) {
            val text = results[position]
            if (text != null) {
                translations += text
            } else {
                translations += lines[position].text
                failed += lines[position].index
            }
        }
        return TranslationResult(translations, providerName, failed.toSet())
    }

    /**
     * Translates one batch and writes its lines into [results]. Returns the batch's translations in order,
     * with a line that fell back to its source text reported as that source text, so the caller can feed
     * the ledger without re-reading [results].
     */
    private suspend fun runBatch(
        batch: Batch,
        request: TranslationRequest,
        results: Array<String?>,
        failed: MutableSet<Int>,
        keyOf: (SubtitleLine) -> CacheKey,
        done: AtomicInteger,
        total: Int,
        onProgress: (Int, Int) -> Unit,
        continuity: String,
    ): List<String> {
        val batchLines = batch.positions.map { request.lines[it] }
        val batchRequest = TranslationRequest(
            lines = batchLines,
            sourceLanguage = request.sourceLanguage,
            targetLanguage = request.targetLanguage,
            contextLines = batch.context,
            glossary = request.glossary,
            contextBrief = request.contextBrief ?: contextBrief,
            continuity = continuity,
        )
        val outcome = translateBatchWithRetry(batchRequest, batch.number)
        val failedPositions = batchLines
            .withIndex()
            .filter { (_, line) -> line.index in outcome.failedIndexes }
            .map { (offset, _) -> offset }
            .toSet()
        // A provider that breaks its contract by returning a different number of lines is not trusted at all.
        val sizeMatches = outcome.translations.size == batchLines.size

        val translations = ArrayList<String>(batchLines.size)
        batchLines.forEachIndexed { offset, line ->
            val position = batch.positions[offset]
            val translation = if (sizeMatches) outcome.translations.getOrNull(offset) else null
            if (translation != null && offset !in failedPositions) {
                val enforced = LineBudget.enforce(translation, line.maxChars)
                translations += enforced
                results[position] = enforced
                cache.put(keyOf(line), translation)
            } else {
                translations += line.text
                results[position] = line.text
                failed += line.index
            }
        }
        onProgress(done.addAndGet(batchLines.size), total)
        return translations
    }

    private suspend fun translateBatchWithRetry(
        request: TranslationRequest,
        batchNumber: Int,
    ): TranslationResult {
        var attempt = 1
        while (true) {
            try {
                return provider.translate(request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (!error.isRetryable() || attempt >= maxBatchAttempts) {
                    LOG.warning(
                        "batch $batchNumber (${request.lines.size} lines) failed after $attempt attempt(s): " +
                            "${error.javaClass.simpleName}: ${error.message}",
                    )
                    return fallback(request)
                }
                val pause = backoffFor(attempt)
                LOG.warning(
                    "batch $batchNumber attempt $attempt failed (${error.message}); retrying in ${pause.toMillis()} ms",
                )
                delay(pause.toMillis())
                attempt++
            }
        }
    }

    private fun fallback(request: TranslationRequest): TranslationResult = TranslationResult(
        translations = request.lines.map { it.text },
        provider = provider.id,
        failedIndexes = request.lines.map { it.index }.toSet(),
    )

    private fun backoffFor(attempt: Int): Duration {
        val multiplier = 1L shl (attempt - 1).coerceAtMost(6)
        return Duration.ofMillis((initialBackoff.toMillis() * multiplier).coerceAtMost(maxBackoff.toMillis()))
    }

    private fun planBatches(
        lines: List<SubtitleLine>,
        pending: List<Int>,
        request: TranslationRequest,
    ): List<Batch> {
        val batches = ArrayList<Batch>()
        var start = 0
        while (start < pending.size) {
            var end = start
            var chars = 0
            while (end < pending.size) {
                val length = lines[pending[end]].text.length
                val full = end - start >= maxLinesPerBatch || chars + length > maxCharsPerBatch
                if (end > start && full) break
                chars += length
                end++
            }
            val positions = pending.subList(start, end).toList()
            batches += Batch(
                positions = positions,
                context = contextFor(lines, positions.first(), request, firstBatch = batches.isEmpty()),
                number = batches.size + 1,
            )
            start = end
        }
        return batches
    }

    private fun contextFor(
        lines: List<SubtitleLine>,
        firstPosition: Int,
        request: TranslationRequest,
        firstBatch: Boolean,
    ): List<String> {
        val preceding = lines
            .subList((firstPosition - CONTEXT_LINES).coerceAtLeast(0), firstPosition)
            .map { it.text }
        val fromCaller = if (firstBatch) request.contextLines else emptyList()
        return (fromCaller + preceding).takeLast(CONTEXT_LINES)
    }

    private data class Batch(val positions: List<Int>, val context: List<String>, val number: Int)

    private companion object {
        /** How many preceding source lines a batch carries as context for pronouns and tone. */
        const val CONTEXT_LINES = 4

        val LOG: Logger = Logger.getLogger("dev.videosub.translate")
    }
}
