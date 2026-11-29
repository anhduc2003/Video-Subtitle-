package dev.videosub.translate

/**
 * The memory that stops a long video's pronouns from drifting.
 *
 * A batch of twenty cues is translated with no idea what the previous twenty decided, so the same
 * character can be `anh` in batch 3, `tôi` in batch 7 and `mày` in batch 12 — and a viewer hears three
 * different men. The brief from [DialogueContextAnalyzer] fixes the relationships up front, but it cannot
 * know what a *specific* translation chose. This class carries that forward: after every batch it reads
 * the answer and records what was settled, and the next batch is told to keep it.
 *
 * What it records, in order of how much it is worth:
 * 1. **The lines immediately before** the next batch, source and Vietnamese together. Not rules — the
 *    worked example of every choice the previous batch made, pronoun included. The window is the last
 *    [boundaryPairs] lines of the run, so a short batch inherits part of the one before it instead of
 *    starting the next batch with less context than it deserves.
 * 2. **The register of the scene** (hostile, familiar, formal), read off the Vietnamese itself. A batch
 *    that produced `mày - tao` is a hostile scene and the next batch must not slide back into `anh - em`.
 * 3. **Relationships the source proves** (a senior, a master, a boss), confirmed only when the translation
 *    already used the matching word. The ledger never imposes a term the translator did not choose; it
 *    only stops the translator from forgetting it.
 *
 * Every rule is deduplicated by text, so a repeated relationship costs one line of prompt, not one per
 * batch. Fed nothing, the block is empty and costs nothing.
 */
class AddressLedger(
    val brief: ContextBrief? = null,
    private val targetLanguage: String = "vi",
    val boundaryPairs: Int = DEFAULT_BOUNDARY_PAIRS,
) {

    init {
        require(boundaryPairs >= 0) { "boundaryPairs cannot be negative, was $boundaryPairs" }
    }

    private val rules = LinkedHashSet<String>()
    private val recent = ArrayDeque<Pair<String, String>>()

    val confirmedRules: List<String> get() = rules.toList()

    val boundary: List<Pair<String, String>> get() = recent.toList()

    /** True when nothing has been recorded yet and there is no brief: [continuityBlock] renders to "". */
    val isEmpty: Boolean get() = rules.isEmpty() && recent.isEmpty()

    /**
     * Reads one finished batch and records what it settled.
     *
     * A line that fell back to its source text is not a translation and is skipped: recording
     * `"别走" -> "别走"` would teach the next batch that leaving Chinese in place is acceptable.
     */
    fun record(sources: List<String>, translations: List<String>) {
        val pairs = sources.zip(translations)
            .map { (source, translation) -> source.trim() to translation.trim() }
            .filter { (source, translation) -> source.isNotEmpty() && translation.isNotEmpty() && source != translation }
        if (pairs.isEmpty()) return
        if (boundaryPairs > 0) {
            recent.addAll(pairs.takeLast(boundaryPairs))
            while (recent.size > boundaryPairs) recent.removeFirst()
        }
        if (!targetLanguage.equals("vi", ignoreCase = true) && !targetLanguage.startsWith("vi-", ignoreCase = true)) {
            return
        }
        registerRule(pairs)?.let { register(it) }
        for (relationship in RELATIONSHIPS) {
            if (pairs.any { (source, translation) -> relationship.matches(source, translation) }) {
                register(relationship.rule)
            }
        }
    }

    /** What the next batch is told. Empty when there is nothing to say, so a bare request gets no block. */
    fun continuityBlock(): String {
        if (isEmpty) return ""
        val builder = StringBuilder()
        if (rules.isNotEmpty()) {
            builder.append("### Already settled in this video - keep these exactly\n")
            rules.forEach { builder.append("- ").append(it).append('\n') }
        }
        if (recent.isNotEmpty()) {
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append("### The lines just before this batch, with the Vietnamese already chosen\n")
            recent.forEach { (source, translation) ->
                builder.append("  ").append(quote(source)).append(" -> ").append(quote(translation)).append('\n')
            }
            builder.append("These are context for pronouns and tone only. Do not translate them again and do not ")
                .append("repeat them in the output.\n")
        }
        return builder.toString().trimEnd()
    }

    /** The brief and the running memory as one block, for a caller building its own prompt. */
    fun guidanceBlock(): String {
        val parts = ArrayList<String>(2)
        brief?.let {
            parts += "### Who is speaking to whom in this video\n" + it.text
        }
        val continuity = continuityBlock()
        if (continuity.isNotEmpty()) parts += continuity
        return parts.joinToString("\n\n")
    }

    private fun register(rule: String) {
        rules += rule
    }

    /**
     * Reads the register off the Vietnamese the batch produced. Written as a count of whole words, not
     * substrings: `mày` inside `mãi` is not hostility, and `em` inside `niềm` is not a pronoun.
     */
    private fun registerRule(pairs: List<Pair<String, String>>): String? {
        val words = pairs.flatMap { (_, translation) -> wordsOf(translation) }
        fun count(vararg values: String): Int = words.count { it in values }
        val may = count("mày")
        val tao = count("tao")
        val anh = count("anh")
        val em = count("em")
        val toi = count("tôi")
        return when {
            may >= 2 -> HOSTILE
            may >= 1 && tao >= 1 -> HOSTILE
            anh >= 2 && em >= 2 -> FAMILIAR
            toi >= 3 && anh + em < 2 -> FORMAL
            else -> null
        }
    }

    private fun wordsOf(text: String): List<String> =
        text.lowercase().split(NOT_LETTER).filter { it.isNotEmpty() }

    private fun quote(text: String): String = '"' + text.replace(Regex("\\s+"), " ").trim() + '"'

    private data class Relationship(
        val terms: List<String>,
        val evidence: List<String>,
        val rule: String,
    ) {
        /**
         * The source has to prove the relationship and the translation has to have honoured it. Requiring
         * both is what keeps the ledger from inventing a term: a batch that translated 学长 as `ông kia`
         * records nothing, and the next batch is free to choose better.
         */
        fun matches(source: String, translation: String): Boolean {
            if (terms.none { source.contains(it) }) return false
            val lower = translation.lowercase()
            return evidence.any { containsPhrase(lower, it) }
        }

        /** Whole-word match, so `anh` does not fire on `nhanh` and `em` does not fire on `niềm`. */
        private fun containsPhrase(text: String, phrase: String): Boolean {
            var from = 0
            while (true) {
                val at = text.indexOf(phrase, from)
                if (at < 0) return false
                val beforeClear = at == 0 || !text[at - 1].isLetter()
                val end = at + phrase.length
                val afterClear = end >= text.length || !text[end].isLetter()
                if (beforeClear && afterClear) return true
                from = at + 1
            }
        }
    }

    companion object {
        const val DEFAULT_BOUNDARY_PAIRS = 4

        private val NOT_LETTER = Regex("[^\\p{L}]+")

        private val HOSTILE =
            "REGISTER: cảnh này là đối kháng hoặc thù địch - giữ 'mày - tao' hoặc 'tôi - cô/anh', " +
                "tuyệt đối không quay lại 'anh - em' hay 'em' với kẻ thù."

        private val FAMILIAR =
            "REGISTER: cảnh này thân mật hoặc yêu đương - giữ 'anh - em' (hoặc cặp đã chọn), " +
                "không đổi sang 'tôi - cậu' giữa chừng."

        private val FORMAL =
            "REGISTER: cảnh này trang trọng hoặc xa cách - giữ 'tôi - anh/cô', không tự nhiên thân mật."

        /**
         * The relationships a subtitle can prove from the source words alone, and the Vietnamese that
         * counts as having honoured them. Kept as data: the list is what a product owner would edit, not
         * logic to re-derive.
         */
        private val RELATIONSHIPS = listOf(
            Relationship(
                terms = listOf("学长"),
                evidence = listOf("anh", "học trưởng"),
                rule = "学长 (học trưởng) -> 'anh - em', người khóa dưới xưng 'em'.",
            ),
            Relationship(
                terms = listOf("学姐"),
                evidence = listOf("chị", "học tỷ"),
                rule = "学姐 (học tỷ) -> 'chị - em', người khóa dưới xưng 'em'.",
            ),
            Relationship(
                terms = listOf("学妹", "学弟"),
                evidence = listOf("em"),
                rule = "学妹 / 学弟 (khóa dưới) -> gọi 'em'.",
            ),
            Relationship(
                terms = listOf("老板", "总裁"),
                evidence = listOf("sếp", "giám đốc"),
                rule = "老板 / 总裁 / …总 -> 'sếp' hoặc 'giám đốc', nhân viên xưng 'em' hoặc 'tôi'.",
            ),
            Relationship(
                terms = listOf("师父", "师傅"),
                evidence = listOf("sư phụ", "thầy", "bác tài"),
                rule = "师父 / 师傅 -> 'sư phụ' hoặc 'thầy', đệ tử xưng 'đệ tử' hoặc 'con'.",
            ),
        )
    }
}
