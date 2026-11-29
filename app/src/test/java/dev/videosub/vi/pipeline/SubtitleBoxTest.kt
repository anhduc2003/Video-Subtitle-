package dev.videosub.vi.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleBoxTest {

    private val topBox = SubtitleBox(0.05f, 0.70f, 0.95f, 0.80f)
    private val bottomBox = SubtitleBox(0.05f, 0.84f, 0.95f, 0.94f)

    @Test
    fun `vertical overlap compares against the shorter box`() {
        assertEquals(1f, topBox.verticalOverlap(topBox), 0.001f)
        assertEquals(0f, topBox.verticalOverlap(bottomBox), 0.001f)
        val shifted = SubtitleBox(0.05f, 0.75f, 0.95f, 0.85f)
        assertEquals(0.5f, topBox.verticalOverlap(shifted), 0.001f)
    }

    @Test
    fun `a degenerate box falls back to the default region`() {
        val collapsed = SubtitleBox(0.5f, 0.5f, 0.5001f, 0.5001f).clampToFrame()
        assertTrue(collapsed.width > 0.5f)
        assertTrue(collapsed.height > 0.1f)
    }

    @Test
    fun `cue box follows the caption across time`() {
        val cue = Cue(
            startMs = 1_000,
            endMs = 3_000,
            sourceText = "hello",
            boxes = listOf(
                CueBox(1_000, topBox),
                CueBox(2_000, bottomBox),
            ),
        )
        assertEquals(topBox, cue.boxAt(1_500))
        assertEquals(bottomBox, cue.boxAt(2_400))
        // Before the first observation the first one is held, never null.
        assertEquals(topBox, cue.boxAt(0))
    }

    @Test
    fun `a cue without observations has no box`() {
        assertNull(Cue(0, 500, "text").boxAt(100))
    }

    @Test
    fun `timeline returns the box of the covering track only`() {
        val timeline = SubtitleTimeline(
            tracks = listOf(
                SubtitleTrack(0, 1_000, listOf(CueBox(0, topBox))),
                SubtitleTrack(1_000, 2_000, listOf(CueBox(1_000, bottomBox))),
            ),
        )
        assertEquals(topBox, timeline.boxAt(500))
        assertEquals(bottomBox, timeline.boxAt(1_200))
        assertNull(timeline.boxAt(2_500))
    }

    @Test
    fun `boxesIn collects observations inside a cue window`() {
        val timeline = SubtitleTimeline(
            tracks = listOf(
                SubtitleTrack(0, 3_000, listOf(CueBox(200, topBox), CueBox(1_500, bottomBox))),
            ),
        )
        val inside = timeline.boxesIn(1_000, 2_000)
        assertEquals(1, inside.size)
        assertEquals(bottomBox, inside.first().box)
    }
}
