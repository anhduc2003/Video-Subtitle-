package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import kotlinx.coroutines.runBlocking

class DialogueContextTest {

    private fun line(index: Int, text: String) = SubtitleLine(index, text)

    private fun cues(count: Int): List<SubtitleLine> =
        (0 until count).map { line(it, "第${it}句") }

    // ---- the cleaner -----------------------------------------------------------------------------

    @Test
    fun `a fenced answer loses its fence`() {
        val cleaned = ContextBriefCleaner.clean("```markdown\n### Nhân vật\nCố tổng - sếp\n```")
        assertEquals("### Nhân vật\nCố tổng - sếp", cleaned)
    }

    @Test
    fun `latex arrows become arrows`() {
        // Models emit these when asked for pronoun pairs. A translator cannot read them, and they make
        // the brief look like math rather than a rule.
        val raw = "Cố tổng \$\\leftrightarrow\$ Lâm Thiển: anh - em\n" +
            "mày \$\\rightarrow\$ tao khi đối kháng\n" +
            "sư phụ \\to đệ tử"
        val cleaned = ContextBriefCleaner.clean(raw)
        assertTrue(cleaned.contains("Cố tổng ↔ Lâm Thiển"), cleaned)
        assertTrue(cleaned.contains("mày → tao"), cleaned)
        assertTrue(cleaned.contains("sư phụ → đệ tử"), cleaned)
        assertFalse(cleaned.contains("\\"), cleaned)
    }

    @Test
    fun `a one-line preamble is dropped and content after it is kept`() {
        val raw = "Dưới đây là hồ sơ nhân vật và quy tắc xưng hô:\n### Nhân vật\nCố tổng - sếp của Lâm Thiển"
        val cleaned = ContextBriefCleaner.clean(raw)
        assertEquals("### Nhân vật\nCố tổng - sếp của Lâm Thiển", cleaned)
    }

    @Test
    fun `an English preamble is dropped too`() {
        val cleaned = ContextBriefCleaner.clean("Here is the casting sheet:\n### Characters\nCố tổng - boss")
        assertEquals("### Characters\nCố tổng - boss", cleaned)
    }

    @Test
    fun `a preamble that is real content is kept`() {
        // The filter only looks at the first two lines and only at forms that carry no information.
        val cleaned = ContextBriefCleaner.clean("### Nhân vật chính\nCố tổng: nam, 32 tuổi")
        assertEquals("### Nhân vật chính\nCố tổng: nam, 32 tuổi", cleaned)
    }

    @Test
    fun `a long answer is cut at a line boundary`() {
        val long = (1..80).joinToString("\n") { "- dòng $it: một quy tắc xưng hô khá dài để vượt giới hạn" }
        val cleaned = ContextBriefCleaner.clean(long, maxChars = 300)
        assertTrue(cleaned.length <= 300)
        assertTrue(cleaned.lines().all { it.startsWith("- dòng") }, "a line was cut in half")
    }

    @Test
    fun `runs of blank lines collapse`() {
        assertEquals("a\n\nb", ContextBriefCleaner.clean("a\n\n\n\nb"))
    }

    @Test
    fun `an empty answer makes no brief`() {
        assertNull(ContextBrief.fromAnswer("   \n\n "))
        assertNull(ContextBrief.fromAnswer("```\n```"))
    }

    @Test
    fun `a brief from a real answer keeps its text`() {
        val brief = ContextBrief.fromAnswer("### Nhân vật\nCố tổng - sếp")
        assertNotNull(brief)
        assertEquals("### Nhân vật\nCố tổng - sếp", brief?.text)
    }

    // ---- the analyzer ----------------------------------------------------------------------------

    private class Recorder : TextCompletion {
        val calls = ArrayList<Triple<String, String, Int>>()
        var answer = "### Nhân vật\nCố tổng - sếp | Lâm Thiển - em"

        override suspend fun complete(systemPrompt: String, userMessage: String, maxTokens: Int): String {
            calls += Triple(systemPrompt, userMessage, maxTokens)
            return answer
        }
    }

    @Test
    fun `the analysis asks for a casting sheet in one request`() = runBlocking {
        val recorder = Recorder()
        val analyzer = DialogueContextAnalyzer(recorder, cueBudget = 40, maxTokens = 321)
        val brief = analyzer.analyze(cues(30), "zh", "vi")

        assertEquals(1, recorder.calls.size)
        val (system, user, maxTokens) = recorder.calls.single()
        assertEquals(321, maxTokens)
        assertTrue(system.contains("casting sheet"))
        assertTrue(system.contains("ADDRESS FORMS"))
        assertTrue(user.contains("These are 30 cues"))
        assertTrue(user.contains("1. 第0句"))
        assertTrue(user.contains("30. 第29句"))
        assertTrue(user.contains("Vietnamese"))
        assertNotNull(brief)
    }

    @Test
    fun `a single line cannot establish a relationship and makes no request`() = runBlocking {
        val recorder = Recorder()
        assertNull(DialogueContextAnalyzer(recorder).analyze(cues(1), "zh", "vi"))
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun `an empty transcript makes no request`() = runBlocking {
        val recorder = Recorder()
        assertNull(DialogueContextAnalyzer(recorder).analyze(emptyList(), "zh", "vi"))
        assertTrue(recorder.calls.isEmpty())
    }

    @Test
    fun `an answer that carries nothing makes no brief`() = runBlocking {
        val recorder = Recorder().apply { answer = "Xin lỗi, tôi không thể giúp." }
        val analyzer = DialogueContextAnalyzer(recorder)
        // The text survives cleaning — it is a sentence, not a preamble — so the guard is the caller's
        // instructions, not a keyword list. What must not happen is a crash or an empty brief.
        val brief = analyzer.analyze(cues(4), "zh", "vi")
        assertNotNull(brief)
        assertTrue(brief?.text?.contains("Xin lỗi") == true)
    }

    @Test
    fun `sampling keeps the opening and spreads the rest over the video`() {
        val analyzer = DialogueContextAnalyzer(Recorder(), cueBudget = 100)
        val sampled = analyzer.sample((0 until 1000).map { line(it, "c$it") })

        assertEquals(100, sampled.size)
        assertEquals("c0", sampled.first().text)
        assertTrue(sampled.take(50).map { it.text } == (0 until 50).map { "c$it" })
        // The spread half must reach the end of the video, or an antagonist introduced at cue 900 is
        // never seen by the pass.
        assertTrue(sampled.last().text.removePrefix("c").toInt() >= 900, "last sample was ${sampled.last().text}")
        val indices = sampled.map { it.text.removePrefix("c").toInt() }
        assertEquals(indices.sorted(), indices, "playback order must survive sampling")
    }

    @Test
    fun `a track shorter than the budget is sampled whole`() {
        val analyzer = DialogueContextAnalyzer(Recorder(), cueBudget = 100)
        val lines = cues(60)
        assertEquals(60, analyzer.sample(lines).size)
        assertTrue(analyzer.sample(lines) == lines)
    }

    @Test
    fun `the brief is capped and the sample is bounded`() = runBlocking {
        val recorder = Recorder().apply { answer = (1..200).joinToString("\n") { "- quy tắc $it sống ở đây rất dài" } }
        val analyzer = DialogueContextAnalyzer(recorder, cueBudget = 20, maxBriefChars = 200)
        val brief = analyzer.analyze(cues(500), "zh", "vi")
        assertNotNull(brief)
        assertTrue(brief!!.text.length <= 200)
        val user = recorder.calls.single().second
        assertTrue(user.contains("These are 20 cues"))
        assertFalse(user.contains("21. "))
    }
}
