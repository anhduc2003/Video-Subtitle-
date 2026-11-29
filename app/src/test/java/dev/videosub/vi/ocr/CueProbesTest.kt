package dev.videosub.vi.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class CueProbesTest {

    @Test
    fun `a short cue is read once, in the middle`() {
        assertEquals(listOf(1_700L), CueProbes.timesFor(1_400, 2_000))
        assertEquals(listOf(1_300L), CueProbes.timesFor(1_000, 1_600))
    }

    @Test
    fun `a long cue gets a middle look and two retries inside itself`() {
        val times = CueProbes.timesFor(1_000, 3_000)

        assertEquals(listOf(2_000L, 1_500L, 2_500L), times)
        assertEquals(times.size, times.distinct().size)
    }

    @Test
    fun `a degenerate cue still yields one probe`() {
        assertEquals(listOf(1_000L), CueProbes.timesFor(1_000, 1_000))
    }
}
