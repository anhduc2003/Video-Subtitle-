package dev.videosub.translate

/**
 * Keeps a translated line inside the subtitle box's width.
 *
 * The prompt already asks the model to stay under [SubtitleLine.maxChars], and this is the backstop for
 * when it does not: the line is cut at the last word boundary that fits, so the renderer never clips a
 * word in half. Cutting loses the tail of a line, which is bad; an overflowing line is worse, because the
 * renderer clips it at an arbitrary pixel and the viewer reads neither version.
 *
 * Public so the app can apply exactly the same rule when it renders.
 */
object LineBudget {

    /** Below this there is no word boundary worth respecting; take the flat prefix. */
    private const val MIN_WORD_WRAP = 8

    private val TRAILING_PUNCTUATION = charArrayOf(' ', ',', ';', ':', '-', '–', '—', '.')

    fun enforce(text: String, maxChars: Int?): String {
        val trimmed = text.trim()
        if (maxChars == null || maxChars <= 0 || trimmed.length <= maxChars) return trimmed
        if (maxChars < MIN_WORD_WRAP) return trimmed.take(maxChars).trim()

        val boundary = trimmed.lastIndexOf(' ', maxChars)
        val keep = if (boundary >= (maxChars * 3) / 5) boundary else maxChars
        return trimmed.substring(0, keep).trimEnd(*TRAILING_PUNCTUATION)
    }
}
