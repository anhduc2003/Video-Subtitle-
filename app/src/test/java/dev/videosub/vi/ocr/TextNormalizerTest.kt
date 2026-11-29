package dev.videosub.vi.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {

    @Test
    fun `collapses whitespace and trims`() {
        assertEquals("hello world", TextNormalizer.normalize("  hello    world \n"))
    }

    @Test
    fun `strips separator glyphs and pipes`() {
        assertEquals("I will be back", TextNormalizer.normalize("| I will be back |"))
        assertEquals("the end", TextNormalizer.normalize("~ the end ~"))
    }

    @Test
    fun `fixes digit letter confusions inside words`() {
        assertEquals("HOTEL", TextNormalizer.normalize("H0TEL"))
        assertEquals("WIn", TextNormalizer.normalize("W1n"))
    }

    @Test
    fun `keeps dialogue dashes readable`() {
        assertEquals("- I am here", TextNormalizer.normalize("-I am here"))
    }

    @Test
    fun `rejects symbol soup and single glyphs`() {
        assertFalse(TextNormalizer.isPlausible("|"))
        assertFalse(TextNormalizer.isPlausible("♪ ♪ ♪"))
        assertFalse(TextNormalizer.isPlausible("...."))
    }

    @Test
    fun `accepts real dialogue including digits`() {
        assertTrue(TextNormalizer.isPlausible("Year 1984 was cold"))
        assertTrue(TextNormalizer.isPlausible("Đi thôi"))
        assertTrue(TextNormalizer.isPlausible("No."))
    }

    @Test
    fun `difference ratio is a normalised edit distance`() {
        assertEquals(0f, TextNormalizer.differenceRatio("same text", "same text"), 0.0001f)
        assertEquals(0.5f, TextNormalizer.differenceRatio("abcd", "abxx"), 0.0001f)
        assertTrue(TextNormalizer.differenceRatio("hello there", "hello there!") < 0.15f)
        assertTrue(TextNormalizer.differenceRatio("hello there", "goodbye friend") > 0.5f)
    }
}
