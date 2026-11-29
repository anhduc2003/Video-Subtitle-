package dev.videosub.translate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ResponseParserTest {

    @Test
    fun `the fenced block wins over the chatter around it`() {
        val content = """
            Sure, here is the translation:
            ```
            1. Dòng một
            2. Dòng hai
            ```
            Let me know if you want it shorter.
        """.trimIndent()

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `an unterminated fence still parses`() {
        val content = "```\n1. Dòng một\n2. Dòng hai"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `plain lines are used when the model ignores the numbering`() {
        val content = "Dòng một\nDòng hai\nDòng ba"

        assertEquals(listOf("Dòng một", "Dòng hai", "Dòng ba"), TranslationResponseParser.parse(content, 3))
    }

    @Test
    fun `a plain answer with the wrong count yields no usable slots`() {
        val content = "Dòng một\nDòng hai"

        assertEquals(listOf(null, null, null), TranslationResponseParser.parse(content, 3))
    }

    @Test
    fun `partial numbering leaves only the missing slots empty`() {
        val content = "1. Dòng một\n3. Dòng ba"

        assertEquals(listOf("Dòng một", null, "Dòng ba"), TranslationResponseParser.parse(content, 3))
    }

    @Test
    fun `numbering from zero is realigned`() {
        val content = "0. Dòng một\n1. Dòng hai"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `lines given out of order are placed by their number`() {
        val content = "2. Dòng hai\n1. Dòng một"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `numbers from another range become plain lines`() {
        val content = "21. Dòng một\n22. Dòng hai"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `bold and bracketed numbering is accepted`() {
        val content = "**1.** Dòng một\n[2] Dòng hai\n3) Dòng ba\n4、Dòng bốn"

        assertEquals(
            listOf("Dòng một", "Dòng hai", "Dòng ba", "Dòng bốn"),
            TranslationResponseParser.parse(content, 4),
        )
    }

    @Test
    fun `quotes around a line are removed`() {
        val content = "1. \"Dòng một\"\n2. “Dòng hai”\n3. 'Dòng ba'"

        assertEquals(
            listOf("Dòng một", "Dòng hai", "Dòng ba"),
            TranslationResponseParser.parse(content, 3),
        )
    }

    @Test
    fun `a thousand separator is not mistaken for a line number`() {
        assertEquals(
            listOf("3.000 người đàn ông"),
            TranslationResponseParser.parse("3.000 người đàn ông", 1),
        )
    }

    @Test
    fun `a batch crammed onto one line is split back apart`() {
        val content = "1. Dòng một 2. Dòng hai 3. Dòng ba"

        assertEquals(
            listOf("Dòng một", "Dòng hai", "Dòng ba"),
            TranslationResponseParser.parse(content, 3),
        )
    }

    @Test
    fun `blank lines and separators are ignored`() {
        val content = "1. Dòng một\n\n---\n\n2. Dòng hai\n"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `a lead in ending in a colon does not consume a slot`() {
        val content = "Here is the translation:\n1. Dòng một\n2. Dòng hai"

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `usable rejects echoes, punctuation and chinese in a vietnamese answer`() {
        assertTrue(TranslationResponseParser.isUsable("Rốt cuộc anh muốn gì?", "你到底想怎样？", "vi"))
        assertFalse(TranslationResponseParser.isUsable("", "你好", "vi"))
        assertFalse(TranslationResponseParser.isUsable("  ?!  ", "你好", "vi"))
        assertFalse(TranslationResponseParser.isUsable("你好", "你好", "vi"))
        assertFalse(TranslationResponseParser.isUsable("你好  nǐ hǎo", "你好", "vi"))
        assertTrue(TranslationResponseParser.containsChinese("你好"))
        assertFalse(TranslationResponseParser.containsChinese("Xin chào"))
    }

    @Test
    fun `parse and validate keeps the good lines and nulls the bad ones`() {
        val request = TranslationRequest(
            lines = listOf(SubtitleLine(1, "你好"), SubtitleLine(2, "再见")),
            sourceLanguage = "zh",
            targetLanguage = "vi",
        )

        val parsed = TranslationResponseParser.parseAndValidate("1. Xin chào\n2. 再见", request)

        assertEquals(listOf("Xin chào", null), parsed)
    }

    @Test
    fun `an empty batch asks for nothing`() {
        assertTrue(TranslationResponseParser.parse("anything", 0).isEmpty())
    }

    @Test
    fun `a translation that legitimately ends in a colon survives`() {
        val content = "1. Anh biết gì không:\n2. Dòng hai"

        assertEquals(listOf("Anh biết gì không:", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `a note after the answer is dropped`() {
        val content = "1. Dòng một\n2. Dòng hai\nNote: line 2 was tricky."

        assertEquals(listOf("Dòng một", "Dòng hai"), TranslationResponseParser.parse(content, 2))
    }

    @Test
    fun `every slot is null rather than a wrong guess when nothing lines up`() {
        val content = "Whatever the model felt like saying today."

        assertEquals(listOf(null, null), TranslationResponseParser.parse(content, 2))
        assertNull(TranslationResponseParser.parse(content, 2).first())
    }

    @Test
    fun `a mostly complete numbered answer stays alignable`() {
        val parsed = TranslationResponseParser.parseAnswer("1. Dòng một\n2. Dòng hai\n4. Dòng bốn", 4)

        assertEquals(listOf("Dòng một", "Dòng hai", null, "Dòng bốn"), parsed.slots)
        assertTrue(parsed.explicitlyNumbered)
        assertEquals(3, parsed.numberedCount)
        assertTrue(parsed.alignable)
    }

    @Test
    fun `a collapsed answer is not alignable`() {
        val parsed = TranslationResponseParser.parseAnswer("1. Tất cả trong một dòng", 12)

        assertTrue(parsed.explicitlyNumbered)
        assertEquals(1, parsed.numberedCount)
        assertFalse(parsed.alignable, "one line for twelve cues must not be trusted for cue one")
    }

    @Test
    fun `an unnumbered short answer is not alignable`() {
        val parsed = TranslationResponseParser.parseAnswer("Dòng một\nDòng hai", 5)

        assertFalse(parsed.explicitlyNumbered)
        assertFalse(parsed.alignable)
    }
}
