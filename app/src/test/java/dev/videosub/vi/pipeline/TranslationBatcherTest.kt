package dev.videosub.vi.pipeline

import dev.videosub.vi.pipeline.TranslationBatcher.batch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationBatcherTest {

    @Test
    fun `empty input produces no batches`() {
        assertTrue(batch(emptyList()).isEmpty())
    }

    @Test
    fun `batches never exceed twenty lines`() {
        val lines = (1..45).map { "line $it" }
        val batches = batch(lines)
        assertEquals(3, batches.size)
        assertTrue(batches.all { it.size <= TranslationBatcher.MAX_LINES })
        assertEquals(lines, batches.flatten())
    }

    @Test
    fun `batches respect the character budget`() {
        val line = "x".repeat(900)
        val batches = batch(listOf(line, line, line, line))
        assertTrue(batches.all { batch -> batch.sumOf { it.length } <= TranslationBatcher.MAX_CHARS })
        assertEquals(4, batches.flatten().size)
    }

    @Test
    fun `a single oversized line still gets its own batch`() {
        val huge = "y".repeat(TranslationBatcher.MAX_CHARS + 500)
        val batches = batch(listOf(huge, "short"))
        assertEquals(2, batches.size)
        assertEquals(huge, batches[0].single())
    }

    @Test
    fun `order is preserved across batches`() {
        val lines = (0 until 25).map { "line-$it" }
        assertEquals(lines, batch(lines).flatten())
    }
}
