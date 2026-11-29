package dev.videosub.vi.pipeline

/**
 * Runs translation with the guarantees the app needs regardless of which provider is plugged in:
 * batching inside [TranslationBatcher] limits, unique text de-duplicated so repeated lines cost
 * one request, and a per-line fallback to the original text when a backend fails.
 */
class TranslationRunner(private val provider: TranslationProvider) {

    suspend fun translate(
        lines: List<String>,
        targetLanguage: String,
        onProgress: (Float) -> Unit = {},
    ): List<String> {
        if (lines.isEmpty()) return emptyList()

        val unique = LinkedHashMap<String, Int>()
        lines.forEach { line -> unique.getOrPut(line) { unique.size } }
        val uniqueLines = unique.keys.toList()
        val batches = TranslationBatcher.batch(uniqueLines)

        val translated = arrayOfNulls<String>(uniqueLines.size)
        var completed = 0
        batches.forEach { batch ->
            val results = attempt(batch, targetLanguage)
            batch.forEachIndexed { index, line ->
                val offset = completed + index
                translated[offset] = results?.getOrNull(index)?.takeIf { it.isNotBlank() } ?: line
            }
            completed += batch.size
            onProgress(completed.toFloat() / uniqueLines.size.coerceAtLeast(1))
        }

        // Re-expand de-duplicated results in the caller's order.
        return lines.mapIndexed { index, line ->
            val slot = unique[line] ?: index
            translated.getOrNull(slot) ?: line
        }
    }

    /** One batch attempt, then one-by-one so a single bad line cannot sink its neighbours. */
    private suspend fun attempt(batch: List<String>, targetLanguage: String): List<String>? {
        runCatching { provider.translate(batch, targetLanguage) }
            .getOrNull()
            ?.takeIf { it.size == batch.size }
            ?.let { return it }

        val individual = batch.map { line ->
            runCatching { provider.translate(listOf(line), targetLanguage) }
                .getOrNull()
                ?.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: line
        }
        return individual
    }
}
