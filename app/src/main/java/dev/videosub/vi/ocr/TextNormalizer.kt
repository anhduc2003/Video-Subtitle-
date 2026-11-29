package dev.videosub.vi.ocr

/**
 * Cleanup for raw OCR output before it becomes a cue.
 *
 * Broadcaster subtitles survive OCR with predictable damage: split whitespace, stray separator
 * glyphs (`|`, `_`, `~`), and digit/letter confusions from condensed fonts. Normalising here means
 * cue grouping compares real words rather than OCR noise, and the translator receives clean text.
 */
object TextNormalizer {

    private val whitespace = Regex("[\\s\\u00A0]+")
    private val controlChars = Regex("[\\u0000-\\u001F\\u007F]")
    private val leadingSeparators = Regex("^[|_~•·»=*.\\s]+")
    private val trailingSeparators = Regex("[|_~•·«\\-–—=*\\s]+$")
    private val repeatedPunctuation = Regex("([!?.,])\\1{2,}")
    private val zeroBetweenLetters = Regex("(?<=[A-Za-z])0(?=[A-Za-z])")
    private val oneBetweenLetters = Regex("(?<=[A-Za-z])1(?=[A-Za-z])")
    private val multipleSpacesAroundDash = Regex("\\s*-\\s*")

    fun normalize(raw: String): String {
        var text = raw.replace(controlChars, " ")
        text = text.replace('\u2018', '\'').replace('\u2019', '\'').replace('\u201C', '"').replace('\u201D', '"')
        text = whitespace.replace(text, " ").trim()
        // Separator glyphs frame the line; only what is left inside it can be a misread letter.
        text = leadingSeparators.replace(text, "")
        text = trailingSeparators.replace(text, "")
        text = text.replace('|', 'I')
        text = zeroBetweenLetters.replace(text, "O")
        text = oneBetweenLetters.replace(text, "I")
        text = repeatedPunctuation.replace(text) { match -> match.groupValues[1].repeat(2) }
        text = multipleSpacesAroundDash.replace(text, " - ")
        return text.trim()
    }

    /** Rejects lines that cannot be dialogue: symbols only, a lone glyph, a music note. */
    fun isPlausible(text: String): Boolean {
        if (text.length < 2) return false
        val letters = text.count { it.isLetter() }
        val digits = text.count { it.isDigit() }
        if (letters + digits < 2) return false
        if (letters == 0 && digits < 2) return false
        val meaningful = letters + digits
        return meaningful.toFloat() / text.length >= 0.45f
    }

    /** 0 = identical, 1 = nothing in common. Based on Levenshtein distance over the longer text. */
    fun differenceRatio(a: String, b: String): Float {
        if (a == b) return 0f
        val longer = maxOf(a.length, b.length)
        if (longer == 0) return 0f
        return levenshtein(a, b).toFloat() / longer
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
