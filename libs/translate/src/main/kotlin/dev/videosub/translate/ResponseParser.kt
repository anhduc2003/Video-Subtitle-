package dev.videosub.translate

/**
 * What a model's answer looked like after parsing.
 *
 * @property slots one entry per requested line, `null` where the answer had nothing for that line.
 * @property explicitlyNumbered every content line carried its own number, so a missing number is a missing
 *   line rather than a shifted layout.
 * @property numberedCount how many lines carried a number inside the batch's range.
 */
data class ParsedAnswer(
    val slots: List<String?>,
    val explicitlyNumbered: Boolean,
    val numberedCount: Int,
) {
    /**
     * True when the answer can be aligned with the request line by line: either it has exactly the expected
     * count, or the numbering covers most of the batch. A model that collapsed twelve lines into one
     * numbered line produces a short answer that is *not* alignable, and its single line is not trusted for
     * the first cue either, because it probably contains several cues' worth of text.
     */
    val alignable: Boolean
        get() = slots.none { it == null } || (explicitlyNumbered && numberedCount * 2 >= slots.size)
}

/**
 * Turns whatever the model answered into one slot per requested line.
 *
 * Models are unreliable about the one rule that matters here: the number of lines. They wrap the answer in
 * a fence, open with "Here is the translation:", renumber from 0, put every line on one physical line,
 * split a line in two, or drop the blank ones. This parser absorbs all of that. When it still cannot line
 * the answer up it returns `null` slots instead of guessing, and the caller retries or falls back to the
 * source text for exactly those slots.
 *
 * Public because the Android app's own HTTP provider reuses it: the parsing rules are the same whatever
 * carries the request.
 */
object TranslationResponseParser {

    private const val HAN_RANGE = "\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF"

    private val HAN = Regex("[$HAN_RANGE]")

    private val FENCED = Regex("```[a-zA-Z0-9_+-]*[ \t]*\r?\n?(.*?)```", RegexOption.DOT_MATCHES_ALL)

    private val FENCE_MARKER = Regex("^```[a-zA-Z0-9_+-]*$")

    private val NUMBERED = Regex("""^\s*(?:[-*•#>]+\s*)?(\d{1,3})\s*([.):：、．。]|[-–—])\s*(.*)$""")

    /** `[2] Dòng hai` uses the bracket itself as the separator. */
    private val BRACKETED = Regex("""^\s*(?:[-*•#>]+\s*)?\[(\d{1,3})\]\s*(.*)$""")

    private val BOLD = Regex("""[*_]{1,3}""")

    /**
     * A numbered marker that appears mid-line, which is how a model crams a whole batch onto one line.
     * `(?!\d)` keeps Vietnamese decimals such as "3.000 người" from being read as line 3.
     */
    private val INLINE_NUMBER_BREAK = Regex("""[ \t]+(?=\d{1,3}\s*(?:[.):：、．。]|[-–—](?=\s))(?!\d)\s*\S)""")

    private val PREAMBLE = Regex(
        """^(here (is|are)|sure|certainly|of course|okay|ok|translation|translated|output|result|below|以下是|这是|翻译如下|译文|好的)[\s,:：]""",
        RegexOption.IGNORE_CASE,
    )

    private val NOTE = Regex("""^(note|notes|nb|ps|p\.s\.|\(note|\[note|（注|注[:：])""", RegexOption.IGNORE_CASE)

    private val SEPARATOR = Regex("""^[-=_*~—]{3,}$""")

    private val VIETNAMESE_LETTER = Regex("[àáảãạăâđêôơưÀÁẢÃẠĂÂĐÊÔƠƯèéẻẽẹÈÉỶỸỴìíỉĩịòóỏõọùúủũụỳýỷỹỵ]")

    private val EDGE_PUNCTUATION = " \t\"'“”‘’«»`"

    private val QUOTE_PAIRS = listOf("\"" to "\"", "“" to "”", "‘" to "’", "'" to "'", "«" to "»", "「" to "」")

    /**
     * One slot per expected line: the translation when the model gave one this parser can line up, `null`
     * when it did not.
     */
    fun parse(content: String, expected: Int): List<String?> = parseAnswer(content, expected).slots

    /**
     * [parse] plus the information a caller needs to decide whether a short answer can still be trusted
     * line by line: whether every line carried its own number, and how many did.
     */
    fun parseAnswer(content: String, expected: Int): ParsedAnswer {
        if (expected <= 0) return ParsedAnswer(emptyList(), explicitlyNumbered = false, numberedCount = 0)
        val body = unwrapFences(content)
        val physicalLines = body.lineSequence().count { it.isNotBlank() }
        val normalized = if (physicalLines < expected) INLINE_NUMBER_BREAK.replace(body, "\n") else body

        val numbered = LinkedHashMap<Int, String>()
        val plain = ArrayList<String>()
        for (raw in normalized.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || SEPARATOR.matches(trimmed) || FENCE_MARKER.matches(trimmed)) continue
            if (isBoilerplate(trimmed)) continue
            val marker = readMarker(trimmed)
            if (marker != null) {
                val (number, text) = marker
                // 0 is kept because models that renumber from zero start there; resolution decides what it means.
                if (number in 0..expected && numbered[number] == null && text.isNotBlank()) {
                    numbered[number] = text
                } else if (text.isNotBlank()) {
                    plain += text
                }
                continue
            }
            val text = clean(trimmed)
            if (text.isNotBlank()) plain += text
        }

        val explicitlyNumbered = numbered.isNotEmpty() && plain.isEmpty()
        val slots = resolve(numbered, plain, expected)
        return ParsedAnswer(slots, explicitlyNumbered, numbered.size)
    }

    private fun resolve(
        numbered: Map<Int, String>,
        plain: List<String>,
        expected: Int,
    ): List<String?> {
        if (numbered.isEmpty()) {
            return if (plain.size == expected) plain else List(expected) { null }
        }
        if (numbered.keys == (1..expected).toSet()) {
            return (1..expected).map { numbered[it] }
        }
        if (numbered.keys == (0 until expected).toSet()) {
            return (0 until expected).map { numbered[it] }
        }

        val out = arrayOfNulls<String>(expected)
        numbered.forEach { (number, text) -> if (number in 1..expected) out[number - 1] = text }
        if (plain.size == expected) {
            for (position in 0 until expected) if (out[position] == null) out[position] = plain[position]
        }
        return out.toList()
    }

    /** Reads a leading line marker and returns the number with the text after it, or null when there is none. */
    private fun readMarker(line: String): Pair<Int, String>? {
        val bracketed = BRACKETED.find(line)
        if (bracketed != null) {
            val number = bracketed.groupValues[1].toIntOrNull() ?: return null
            val text = clean(bracketed.groupValues[2])
            if (text.isNotBlank()) return number to text
        }
        val match = NUMBERED.find(line) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        val separator = match.groupValues[2]
        val body = match.groupValues[3]
        if (separator == "." && body.isNotEmpty() && body[0].isDigit()) return null
        return number to clean(body)
    }

    /** [parse] plus the per-line sanity checks; a slot holds `null` when its text is not a usable translation. */
    fun parseAndValidate(content: String, request: TranslationRequest): List<String?> =
        validate(parse(content, request.lines.size), request)

    /** Applies the per-line sanity checks to slots that [parse] already lined up. */
    fun validate(parsed: List<String?>, request: TranslationRequest): List<String?> =
        parsed.mapIndexed { position, candidate ->
            val source = request.lines.getOrNull(position)?.text ?: return@mapIndexed null
            if (candidate != null && isUsable(candidate, source, request.targetLanguage)) candidate else null
        }

    /**
     * Rejects the answers that are technically lines but not translations: empty text, punctuation only, an
     * echo of the source, and Chinese characters left in a Vietnamese target (which is what a model does
     * when it gives up and copies the original, or answers with the source plus a pinyin gloss).
     */
    fun isUsable(candidate: String, source: String, targetLanguage: String): Boolean {
        val text = candidate.trim()
        if (text.isEmpty()) return false
        if (text.none { it.isLetterOrDigit() }) return false
        if (collapse(text) == collapse(source)) return false
        if (targetLanguage.lowercase().startsWith("vi") && HAN.containsMatchIn(text)) return false
        return true
    }

    fun containsChinese(text: String): Boolean = HAN.containsMatchIn(text)

    /** Prefers the fenced blocks when there are any, because models put the answer there and chatter outside. */
    private fun unwrapFences(content: String): String {
        val blocks = FENCED.findAll(content).map { it.groupValues[1] }.toList()
        if (blocks.isEmpty()) return content
        return blocks.joinToString("\n")
    }

    private fun isBoilerplate(line: String): Boolean {
        val stripped = stripLeadingNumber(line)
        if (PREAMBLE.containsMatchIn(stripped)) return true
        if (NOTE.containsMatchIn(stripped)) return true
        // "Here is the translation:" style lead-ins. Vietnamese output carries diacritics, which keeps a
        // real translation that happens to end in a colon from being dropped.
        return stripped.endsWith(":") &&
            stripped.split(' ').size <= 8 &&
            !HAN.containsMatchIn(stripped) &&
            !VIETNAMESE_LETTER.containsMatchIn(stripped) &&
            stripped.none { it.isDigit() }
    }

    private fun stripLeadingNumber(line: String): String = readMarker(line)?.second ?: line

    private fun clean(raw: String): String {
        var text = raw.trim()
        text = BOLD.replace(text, "")
        text = text.trim()
        text = text.trim(*EDGE_PUNCTUATION.toCharArray())
        for ((open, close) in QUOTE_PAIRS) {
            if (text.length > 1 && text.startsWith(open) && text.endsWith(close)) {
                text = text.removePrefix(open).removeSuffix(close).trim()
            }
        }
        return text.trim()
    }

    private fun collapse(text: String): String = text.lowercase().filter { it.isLetterOrDigit() }
}
