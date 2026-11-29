package dev.videosub.vi.pipeline

/**
 * Splits input lines into request-sized batches. Cloud gateways reject oversized prompts, so the
 * limit is enforced in one place: at most [maxLines] lines or [maxChars] characters per batch.
 * A single line longer than [maxChars] still gets its own batch rather than being dropped.
 */
object TranslationBatcher {
    const val MAX_LINES = 20
    const val MAX_CHARS = 2000

    fun batch(
        lines: List<String>,
        maxLines: Int = MAX_LINES,
        maxChars: Int = MAX_CHARS,
    ): List<List<String>> {
        require(maxLines > 0) { "maxLines must be positive" }
        require(maxChars > 0) { "maxChars must be positive" }
        val batches = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var currentChars = 0
        for (line in lines) {
            val lineChars = line.length
            val overLines = current.size >= maxLines
            val overChars = currentChars + lineChars > maxChars && current.isNotEmpty()
            if (overLines || overChars) {
                batches += current
                current = mutableListOf()
                currentChars = 0
            }
            current += line
            currentChars += lineChars
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }
}
