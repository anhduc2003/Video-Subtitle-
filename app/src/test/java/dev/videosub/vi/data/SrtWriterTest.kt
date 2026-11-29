package dev.videosub.vi.data

import dev.videosub.vi.pipeline.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtWriterTest {

    @Test
    fun `writes numbered cues with srt timestamps`() {
        val cues = listOf(
            Cue(0, 1500, "Hello", "Xin chào"),
            Cue(2_000, 3_750, "Bye", null),
        )
        val srt = SrtWriter.write(cues)
        assertEquals(
            """
            1
            00:00:00,000 --> 00:00:01,500
            Xin chào

            2
            00:00:02,000 --> 00:00:03,750
            Bye

            """.trimIndent() + "\n",
            srt,
        )
    }

    @Test
    fun `formats hours minutes seconds and milliseconds`() {
        assertEquals("00:00:00,000", SrtWriter.timestamp(0))
        assertEquals("00:00:01,005", SrtWriter.timestamp(1005))
        assertEquals("01:02:03,004", SrtWriter.timestamp(3_723_004))
    }

    @Test
    fun `sorts cues and handles an empty list`() {
        val srt = SrtWriter.write(listOf(Cue(5000, 6000, "Later"), Cue(1000, 2000, "Earlier")))
        val firstIndex = srt.indexOf("Earlier")
        val secondIndex = srt.indexOf("Later")
        assertTrue(firstIndex in 0 until secondIndex)
        assertEquals("", SrtWriter.write(emptyList()))
    }
}
