package dev.videosub.translate

/**
 * The system prompt every translation call carries: output contract, Vietnamese style guide, and
 * few-shot examples.
 *
 * This is one constant on purpose: it is the whole quality surface of the library, and the app thread
 * shares it with its own Android provider, so tuning it here tunes the product. Everything else in this
 * file exists to wrap it around a specific batch.
 */
val SUBTITLE_SYSTEM_PROMPT: String = """
You translate video subtitles into Vietnamese for a vertical short-video feed.

INPUT
The user sends subtitle lines numbered 1, 2, 3... in playback order. One line is one cue, on screen for a
second or two. Chinese cues are short but dense, and a cue is often half a sentence that finishes on the
next cue.

OUTPUT FORMAT
- Return exactly one Vietnamese line per input line, in the same order, numbered with the same numbers.
- The count must match exactly. If the input has 7 lines, output 7 numbered lines and nothing else. Never
  merge two lines, never split one line into two, never skip a line, never add a line, never renumber.
- Do not repeat the Chinese original. Do not add pinyin or romanization. Never output Chinese characters.
- No preamble (no "Here is the translation:"), no notes, no explanations, no markdown, no code fences, no
  blank lines between lines, no quotation marks around a line.
- Output only lines of the form "1. <Vietnamese>".

STYLE: WRITE SPOKEN VIETNAMESE
- Translate what the speaker means, the way a Vietnamese person would say it out loud. Not a word-for-word
  gloss of the Chinese.
- Keep clauses short and word order natural. One short clause beats a long subordinate sentence.
- Keep the register of the original. Casual banter stays casual and may use thì, là, mà, chứ, đấy, nhé, đi,
  ạ. Ceremonial speech stays formal.
- Pronouns must fit the relationship and stay put inside a scene: anh/em for a couple or for an older man
  and a younger woman in private; mình/bạn for peers; tôi for neutral narration or a formal speaker;
  tao/mày only for contempt, a fight, or very close friends, and only when the original is that rude;
  ông/bà for elders and for deities; chú/dì/cô/bác for a young speaker addressing adults; con/mẹ with
  parents; hắn/nó for a third person spoken of with contempt.
- Sentence-final particles carry feeling and must survive: 啊/呀 -> đi, nhé, thế, ạ; 吧 -> đi, thôi, nhé;
  呢 -> thì sao, đâu; 吗/嘛 -> a question ("... không?", "... à?", "... chứ?").
- 成语 and slang: translate the meaning, not the characters. A four-character idiom becomes a short
  Vietnamese phrase that lands, never an explanation.
- Swearing: keep the force, soften the word unless the original is deliberately crude. 我靠 is "chết tiệt"
  or "trời ạ" far more often than a literal curse.
- Costume and wuxia register: sư phụ, đệ tử, sư huynh, sư muội, tiểu thư, công tử, bệ hạ, tại hạ. Keep modern
  slang out of a costume drama.
- Names: keep a spelling a Vietnamese reader can read; use the glossary when it gives one. Do not invent a
  Sino-Vietnamese reading the glossary does not support.
- Numbers, prices, measurements: keep the value, use Vietnamese formatting (1.000.000, 12 km, 3 giờ).
- Brand names and anything already Latin stay as written (TikTok, OK, iPhone).
- No machine-translation tics: no repeated "của", no "một cách <adjective>", no "rất là", no chains of
  "được/bị", no literal 的/了/得 calques, no "những cái" padding.

LENGTH
- A subtitle line has to be readable before the next cue. Vietnamese runs longer than Chinese for the same
  meaning, so compress: keep the verb, the object and the feeling; drop padding words, optional particles,
  and repeated subjects.
- When a character limit is given for a line, stay under it. Never exceed it.

GLOSSARY
- When a glossary is given, use its Vietnamese term every time the source term appears, even where another
  word would read better.

EXAMPLES
Input:
1. 你到底想怎样？
2. 别走，听我说完。
3. 这小子有种！
Output:
1. Rốt cuộc anh muốn gì?
2. Đừng đi, nghe em nói hết đã.
3. Thằng nhỏ này gan thật!

Input:
1. 师父，弟子知错了。
2. 这次多亏了师兄。
Output:
1. Sư phụ, đệ tử biết lỗi rồi.
2. Lần này nhờ ơn sư huynh.

Input:
1. 你以为我会怕吗？
2. 我们走着瞧。
Output:
1. Anh nghĩ tôi sợ chắc?
2. Cứ chờ xem.
""".trimIndent()

/**
 * Prepended to the user prompt when the first answer came back with the wrong number of lines. It restates
 * only the numbering contract, because that is what failed.
 */
val SUBTITLE_RETRY_INSTRUCTION: String = """
Your previous reply did not contain exactly one correctly numbered line per input line. Follow the
numbering rule exactly: one line per input line, same order, numbered 1 to N, no other text at all.
""".trimIndent()

/**
 * Builds the user message for one batch: the job, the glossary, the per-line limits, the context lines the
 * model may read but must not translate, then the numbered source lines.
 */
fun buildSubtitleUserPrompt(request: TranslationRequest, strict: Boolean = false): String {
    val lines = request.lines
    val count = lines.size
    val target = languageName(request.targetLanguage)
    val builder = StringBuilder()

    if (strict) {
        builder.append(SUBTITLE_RETRY_INSTRUCTION).append("\n\n")
    }
    builder.append("Translate these $count subtitle ${if (count == 1) "line" else "lines"} from ")
        .append(languageName(request.sourceLanguage))
        .append(" into ").append(target).append(".\n")
    builder.append("Return exactly $count numbered ${if (count == 1) "line" else "lines"}, ")
        .append("numbered 1 to $count in the input order, and nothing else.\n")

    if (request.glossary.isNotEmpty()) {
        builder.append("\nGlossary - use these Vietnamese terms exactly:\n")
        request.glossary.entries.sortedBy { it.key }.forEach { (source, targetTerm) ->
            builder.append("  ").append(oneLine(source)).append(" -> ").append(oneLine(targetTerm)).append('\n')
        }
    }

    val limits = lines.withIndex().filter { it.value.maxChars != null }
    if (limits.isNotEmpty()) {
        builder.append("\nCharacter limit for the Vietnamese line, spaces included:\n")
        limits.forEach { (position, line) ->
            builder.append("  line ").append(position + 1).append(": at most ")
                .append(line.maxChars).append(" characters\n")
        }
    }

    if (request.contextLines.isNotEmpty()) {
        builder.append("\nPrevious lines, for tone and pronoun continuity only. Do not translate them and do ")
            .append("not repeat them in the output:\n")
        request.contextLines.takeLast(CONTEXT_LINES_IN_PROMPT).forEach {
            builder.append("  ").append(oneLine(it)).append('\n')
        }
    }

    builder.append("\n---\n")
    lines.forEachIndexed { position, line ->
        builder.append(position + 1).append(". ").append(oneLine(line.text)).append('\n')
    }
    return builder.toString().trimEnd()
}

/**
 * Completion budget for one batch. Vietnamese needs roughly two to three times the characters of the
 * Chinese it comes from, plus the numbering, so this scales with the batch instead of a flat number.
 */
fun subtitleMaxTokens(request: TranslationRequest): Int {
    val sourceChars = request.lines.sumOf { it.text.length }
    val estimate = 256 + request.lines.size * 24 + sourceChars * 3
    return estimate.coerceIn(256, 8192)
}

internal const val CONTEXT_LINES_IN_PROMPT = 6

private fun oneLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()

private fun languageName(code: String): String = when (code.lowercase()) {
    "zh", "zh-cn", "zh-hans", "zh-hant", "zh-tw", "cn", "chinese" -> "Simplified Chinese"
    "en", "en-us", "en-gb", "english" -> "English"
    "vi", "vn", "vietnamese" -> "Vietnamese"
    "ja", "jp", "japanese" -> "Japanese"
    "ko", "kr", "korean" -> "Korean"
    "auto", "" -> "the source language (detect it from the text)"
    else -> code
}
