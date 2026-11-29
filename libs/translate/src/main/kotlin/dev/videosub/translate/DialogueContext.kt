package dev.videosub.translate

/**
 * The one input a context pass needs: send a system prompt and a user message, get the assistant's text
 * back. It exists so [DialogueContextAnalyzer] does not depend on HTTP or on [TranslationProvider]'s
 * numbered-line contract — a batch translation and a free-form analysis are different requests, and
 * squeezing the analysis into the translation shape would corrupt both.
 *
 * [OpenAiCompatibleProvider] implements it. An Android caller that already writes its own
 * `TranslationProvider` over OkHttp implements it in about ten lines: one chat request, `temperature`
 * 0.3, the given `maxTokens`.
 */
fun interface TextCompletion {
    suspend fun complete(systemPrompt: String, userMessage: String, maxTokens: Int): String
}

/**
 * What the context pass learned about the video before a single line was translated: who the characters
 * are, how they relate, and the Vietnamese pronoun pair each pair of them must use.
 *
 * It is deliberately unstructured text. The consumer is a prompt, the model that wrote it is better at
 * prose than at a schema, and forcing a schema would need a retry path for a pass whose whole value is
 * that it is cheap and optional.
 */
data class ContextBrief(val text: String) {

    init {
        require(text.isNotBlank()) { "a brief with no text carries no information" }
    }

    companion object {
        /**
         * Builds a brief from a model answer, or null when nothing usable is left after cleaning. A pass
         * that returns an apology, a preamble, or a restatement of the instructions is treated as no pass
         * at all: injecting it would cost tokens on every batch and teach the translator nothing.
         */
        fun fromAnswer(raw: String, maxChars: Int = MAX_CHARS): ContextBrief? {
            val cleaned = ContextBriefCleaner.clean(raw, maxChars)
            return if (cleaned.isBlank()) null else ContextBrief(cleaned)
        }

        const val MAX_CHARS = 1400
    }
}

/**
 * Makes a free-form analysis safe to paste into a prompt.
 *
 * Three things go wrong with model-written context, and all three are cheap to fix without another
 * round trip: it arrives inside a Markdown fence, it opens with a sentence about itself ("Dưới đây là hồ
 * sơ nhân vật..."), and it contains LaTeX arrows instead of arrows — `$\leftrightarrow$` is not a
 * pronoun pair a translator can read. A fourth, over-long output, is cut at a line boundary so the
 * prompt cost of every later batch stays bounded.
 */
object ContextBriefCleaner {

    private val FENCE = Regex("```[a-zA-Z]*\\s*")
    private val LATEX_ARROWS = listOf(
        Regex("""\$\s*\\(?:long)?leftrightarrow\s*\$""") to " ↔ ",
        Regex("""\\(?:long)?leftrightarrow""") to " ↔ ",
        Regex("""\$\s*\\(?:long)?rightarrow\s*\$""") to " → ",
        Regex("""\\(?:long)?rightarrow""") to " → ",
        Regex("""\$\s*\\to\s*\$""") to " → ",
        Regex("""\\to\b""") to " → ",
        Regex("""\$\s*\\(?:long)?leftarrow\s*\$""") to " ← ",
        Regex("""\\(?:long)?leftarrow""") to " ← ",
        Regex("""\$\s*\\Rightarrow\s*\$""") to " ⇒ ",
        Regex("""\\Rightarrow""") to " ⇒ ",
    )
    private val PREAMBLE = Regex(
        """^(?:here (?:is|are)|below is|sure|certainly|of course|dưới đây là|sau đây là|chắc chắn rồi|tất nhiên)[^\n]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("[ \t]{2,}")
    private val BLANK_LINES = Regex("\n{3,}")

    fun clean(raw: String, maxChars: Int = ContextBrief.MAX_CHARS): String {
        var text = raw.replace(FENCE, "")
        for ((pattern, replacement) in LATEX_ARROWS) text = pattern.replace(text, replacement)
        val kept = text.lines()
            .map { it.replace(SPACES, " ").trimEnd() }
            .filterIndexed { index, line -> !(index < 2 && PREAMBLE.matches(line.trim())) }
        text = kept.joinToString("\n").replace(BLANK_LINES, "\n\n").trim()
        if (text.length <= maxChars) return text
        val cut = text.take(maxChars)
        val lastBreak = cut.lastIndexOf('\n')
        return (if (lastBreak > maxChars / 2) cut.take(lastBreak) else cut).trim()
    }
}

/**
 * Reads the whole subtitle track once and writes the casting sheet the translator then obeys.
 *
 * This is the part of the upstream desktop pipeline that a phone cannot simply copy: CapCap analyses
 * every cue, up to 300 of them. A short-form video is translated on a phone over a metered connection,
 * so the pass has to stay one request with a bounded number of cues, and the cues have to be chosen
 * rather than truncated — characters are introduced at the start, but a rival, a boss or a reveal
 * usually arrives later, and a brief built from the first 160 cues only would name the wrong antagonist.
 * [sample] therefore takes half its budget from the opening and spreads the rest over the video.
 *
 * Two states make the pass free: no lines at all, and one cue (a relationship needs two speakers). Both
 * return null without a request.
 */
class DialogueContextAnalyzer(
    private val completion: TextCompletion,
    val cueBudget: Int = DEFAULT_CUE_BUDGET,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val maxBriefChars: Int = ContextBrief.MAX_CHARS,
) {

    init {
        require(cueBudget > 1) { "cueBudget must allow at least two cues, was $cueBudget" }
        require(maxTokens > 0) { "maxTokens must be positive, was $maxTokens" }
    }

    /** Runs the pass, or returns null when the model produced nothing usable. */
    suspend fun analyze(
        lines: List<SubtitleLine>,
        sourceLanguage: String,
        targetLanguage: String,
    ): ContextBrief? {
        if (lines.size < 2) return null
        val sampled = sample(lines)
        return ContextBrief.fromAnswer(
            completion.complete(
                DIALOGUE_CONTEXT_SYSTEM_PROMPT,
                buildDialogueContextPrompt(sampled, sourceLanguage, targetLanguage),
                maxTokens,
            ),
            maxBriefChars,
        )
    }

    /**
     * Half the budget from the first third of the track, the rest spread evenly over what follows. The
     * sample keeps playback order, because who speaks to whom is a question about order.
     */
    fun sample(lines: List<SubtitleLine>): List<SubtitleLine> {
        if (lines.size <= cueBudget) return lines
        val opening = cueBudget / 2
        val head = lines.subList(0, opening)
        val restCount = cueBudget - opening
        val rest = lines.subList(opening, lines.size)
        val step = rest.size.toDouble() / restCount
        val spread = (0 until restCount).map { rest[(it * step).toInt().coerceAtMost(rest.size - 1)] }
        return head + spread
    }

    companion object {
        const val DEFAULT_CUE_BUDGET = 160
        const val DEFAULT_MAX_TOKENS = 700
    }
}

/**
 * The system prompt of the context pass: a casting sheet, not a translation.
 *
 * It asks for the two things the translator cannot infer from a batch of twenty cues — who is in the
 * video, and which Vietnamese pronoun pair each relationship must keep — and it forbids the two things
 * that make such a sheet harmful: invented relationships, and a hostile pair described as affectionate.
 */
val DIALOGUE_CONTEXT_SYSTEM_PROMPT: String = """
You read a video's subtitles before they are translated, and you write the casting sheet a translator needs
to keep every character's pronouns consistent.

Read every numbered cue you are given, then write:

1. CHARACTERS. Each person who speaks or is spoken about: their name or title (written so a Vietnamese
   reader can read it), gender, and their role in the story — lover, ex, rival, boss, junior, parent,
   thug, teacher. When two cues address each other, say which one is speaking to which.

2. ADDRESS FORMS. For every pair that talks to each other, the exact Vietnamese pronouns, in both
   directions, one pair per line, in this shape:
   A -> B: A calls B <x>, calls himself <y> | B calls A <w>, calls herself <z>
   Name the pair as it actually is: anh - em for a couple or an older man and a younger woman, mày - tao
   or tôi - cô for hostility, sư phụ - đệ tử for a master and a student, sếp - em at work.

3. REGISTER. One line per relationship: affectionate, neutral, formal, servile, teasing, hostile — and say
   plainly where it changes, because a scene that turns hostile must stop using anh - em in the same cue.

Rules that matter more than completeness:
- Only what the cues support. If two people cannot be told apart, write that; do not invent a relationship.
- A hostile pair never uses affectionate pronouns, and a loving pair never uses mày - tao.
- These cues come from OCR: a line may be misread, fragmented, or missing its subject. Do not build a
  character out of one doubtful cue.
- Write in Vietnamese, under 200 words, no preamble, no headings beyond the numbered sections above, no
  markdown, no LaTeX, no commentary about your own work.
""".trimIndent()

/**
 * The user message of the context pass: the sampled cues, numbered from 1 in playback order, and the
 * reminder of what to return. Numbering restarts here on purpose — the analysis does not need the video's
 * own cue ids, and stable ids invite the model to reason about gaps it cannot see.
 */
fun buildDialogueContextPrompt(
    cues: List<SubtitleLine>,
    sourceLanguage: String,
    targetLanguage: String,
): String {
    val builder = StringBuilder()
    builder.append("Source language: ").append(languageName(sourceLanguage))
        .append(". Target language: ").append(languageName(targetLanguage)).append(".\n")
    builder.append("These are ").append(cues.size)
        .append(" cues sampled from one video, in playback order. Some cues are missing between them.\n")
    builder.append("Write the casting sheet now.\n\n---\n")
    cues.forEachIndexed { position, cue ->
        builder.append(position + 1).append(". ").append(cuePromptLine(cue.text)).append('\n')
    }
    return builder.toString().trimEnd()
}

private fun cuePromptLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()
