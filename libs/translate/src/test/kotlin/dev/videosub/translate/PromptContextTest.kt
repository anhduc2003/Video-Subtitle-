package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test


class PromptContextTest {

    private fun request(
        lines: List<String>,
        brief: ContextBrief? = null,
        continuity: String = "",
        contextLines: List<String> = emptyList(),
    ) = TranslationRequest(
        lines = lines.mapIndexed { index, text -> SubtitleLine(index, text) },
        sourceLanguage = "zh",
        targetLanguage = "vi",
        contextLines = contextLines,
        contextBrief = brief,
        continuity = continuity,
    )

    @Test
    fun `a request with no context carries no extra block`() {
        val prompt = buildSubtitleUserPrompt(request(listOf("别走")))
        assertFalse(prompt.contains("Who is speaking to whom"))
        assertFalse(prompt.contains("Already settled"))
        assertTrue(prompt.endsWith("1. 别走"))
    }

    @Test
    fun `the casting sheet goes into the user message, indented, before the lines`() {
        val brief = ContextBrief("### Nhân vật\nCố tổng: sếp của Lâm Thiển")
        val prompt = buildSubtitleUserPrompt(request(listOf("别走", "听我说完"), brief))
        val briefAt = prompt.indexOf("Who is speaking to whom")
        val linesAt = prompt.indexOf("1. 别走")
        assertTrue(briefAt in 0 until linesAt, prompt)
        assertTrue(prompt.contains("  ### Nhân vật"), prompt)
        assertTrue(prompt.contains("  Cố tổng: sếp của Lâm Thiển"), prompt)
    }

    @Test
    fun `the running memory replaces bare source context instead of joining it`() {
        val contextLines = listOf("上一句", "上一句二")
        val continuity = "### The lines just before this batch\n  \"上\" -> \"Trước\""
        val prompt = buildSubtitleUserPrompt(request(listOf("别走"), continuity = continuity, contextLines = contextLines))
        assertTrue(prompt.contains("The lines just before this batch"), prompt)
        assertFalse(prompt.contains("Previous lines, for tone"), prompt)
        assertFalse(prompt.contains("上一句"), "source-only context must not double up with the ledger")
    }

    @Test
    fun `source context is still rendered when there is no ledger`() {
        val prompt = buildSubtitleUserPrompt(request(listOf("别走"), contextLines = listOf("上一句")))
        assertTrue(prompt.contains("Previous lines, for tone"), prompt)
        assertTrue(prompt.contains("上一句"), prompt)
    }

    @Test
    fun `a blank continuity block falls back to source context`() {
        val prompt = buildSubtitleUserPrompt(
            request(listOf("别走"), continuity = "   ", contextLines = listOf("上一句")),
        )
        assertTrue(prompt.contains("Previous lines, for tone"), prompt)
    }

    @Test
    fun `the numbered lines stay last and stay one per line`() {
        val brief = ContextBrief("### Nhân vật\nA - B")
        val prompt = buildSubtitleUserPrompt(request(listOf("一", "二", "三"), brief))
        val body = prompt.substringAfterLast("---\n")
        assertEquals(listOf("1. 一", "2. 二", "3. 三"), body.lines())
    }

    @Test
    fun `the system prompt carries the address-form rules`() {
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("WHO SPEAKS TO WHOM"), "the anti-flip section is missing")
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("mày - tao"))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("Never anh - em, never em"))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("Flipping mid-scene"))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("PRIORITY ORDER"))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("Read every line you were given before you translate"))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("OCR"))
    }

    @Test
    fun `the system prompt keeps the output contract the parser depends on`() {
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("Output only lines of the form \"1. <Vietnamese>\""))
        assertTrue(SUBTITLE_SYSTEM_PROMPT.contains("The count must match exactly"))
    }
}
