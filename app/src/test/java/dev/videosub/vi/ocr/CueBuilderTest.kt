package dev.videosub.vi.ocr

import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.SubtitleBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CueBuilderTest {

    @Test
    fun `repeated text across samples becomes one cue, not one cue per frame`() {
        val samples = (0 until 8).map { index ->
            OcrSample(index * 250L, "Hello there, how are you")
        }
        val cues = CueBuilder.build(samples, intervalMs = 250)

        assertEquals(1, cues.size)
        // Half an interval of padding on both ends recovers the real cue timing.
        assertEquals(0L, cues[0].startMs)
        assertEquals(7 * 250L + 125L, cues[0].endMs)
    }

    @Test
    fun `a text change starts a new cue`() {
        val samples = listOf(
            OcrSample(0, "Where are you going"),
            OcrSample(250, "Where are you going"),
            OcrSample(500, "Where are you going"),
            OcrSample(750, "I am leaving now"),
            OcrSample(1000, "I am leaving now"),
            OcrSample(1250, "I am leaving now"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)

        assertEquals(2, cues.size)
        assertEquals("Where are you going", cues[0].sourceText)
        assertEquals("I am leaving now", cues[1].sourceText)
        assertTrue(cues[1].startMs > cues[0].endMs - 200)
    }

    @Test
    fun `small OCR differences inside one cue are tolerated`() {
        val samples = listOf(
            OcrSample(0, "The quick brown fox jumps"),
            OcrSample(250, "The quick brown foxjum ps"),
            OcrSample(500, "The qulck brown fox jumps"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(1, cues.size)
    }

    @Test
    fun `blank samples close the current cue`() {
        val samples = listOf(
            OcrSample(0, "First line"),
            OcrSample(250, "First line"),
            OcrSample(500, ""),
            OcrSample(750, ""),
            OcrSample(2000, "Second line"),
            OcrSample(2250, "Second line"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(2, cues.size)
        assertEquals("First line", cues[0].sourceText)
        assertEquals("Second line", cues[1].sourceText)
    }

    @Test
    fun `cues separated by a short flicker merge`() {
        val samples = listOf(
            OcrSample(0, "So this is the plan"),
            OcrSample(100, "So this is the plan"),
            OcrSample(200, ""),
            OcrSample(300, "So this is the plan for today"),
            OcrSample(400, "So this is the plan for today"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 100)
        assertEquals(1, cues.size)
        assertEquals("So this is the plan for today", cues[0].sourceText)
    }

    @Test
    fun `one dropped frame does not split a cue`() {
        val samples = listOf(
            OcrSample(0, "We are leaving now"),
            OcrSample(250, "We are leaving now"),
            OcrSample(500, ""),
            OcrSample(750, "We are leaving now"),
            OcrSample(1000, "We are leaving now"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(1, cues.size)
        assertEquals(0L, cues[0].startMs)
        assertEquals(1125L, cues[0].endMs)
    }

    @Test
    fun `a long gap still ends the cue`() {
        val samples = listOf(
            OcrSample(0, "We are leaving now"),
            OcrSample(250, "We are leaving now"),
            OcrSample(500, ""),
            OcrSample(1500, ""),
            OcrSample(2000, "We are leaving now"),
            OcrSample(2250, "We are leaving now"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(2, cues.size)
    }

    @Test
    fun `a caption seen in a single sample is a cue, not noise`() {
        // "Không!" said once, at 4 fps: a 250 ms interjection is one sample, and it is dialogue.
        val samples = listOf(OcrSample(1000, "Không!"))
        val cue = CueBuilder.build(samples, intervalMs = 250).single()

        assertEquals(875L, cue.startMs)
        assertEquals(1125L, cue.endMs)
        assertEquals(250L, cue.durationMs)
    }

    @Test
    fun `two captions 300ms apart merge, because the rule is real time`() {
        // 10 fps: half an interval of padding at each end makes the cue gap 200 ms for a 300 ms
        // real gap, which the old cue-space constant of 200 ms read as "keep apart".
        val samples = listOf(
            OcrSample(0, "Hello"),
            OcrSample(100, "Hello"),
            OcrSample(200, ""),
            OcrSample(300, ""),
            OcrSample(400, "Hello there"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 100)

        assertEquals(1, cues.size)
        assertEquals("Hello there", cues[0].sourceText)
    }

    @Test
    fun `normalisation runs before grouping`() {
        val samples = listOf(
            OcrSample(0, "  | I am here  "),
            OcrSample(250, "I am here"),
        )
        val cues = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(1, cues.size)
        assertEquals("I am here", cues[0].sourceText)
    }

    @Test
    fun `cue keeps the boxes its samples were found in`() {
        val first = SubtitleBox(0.05f, 0.70f, 0.95f, 0.80f)
        val second = SubtitleBox(0.05f, 0.84f, 0.95f, 0.94f)
        val samples = listOf(
            OcrSample(0, "Hello", first),
            OcrSample(250, "Hello", first),
            OcrSample(500, "Hello", second),
            OcrSample(750, "Hello", second),
        )
        val cue = CueBuilder.build(samples, intervalMs = 250).single()
        assertEquals(4, cue.boxes.size)
        assertEquals(first, cue.boxAt(100))
        assertEquals(second, cue.boxAt(600))
    }

    @Test
    fun `merging cues keeps every box`() {
        val first = SubtitleBox(0.05f, 0.70f, 0.95f, 0.80f)
        val second = SubtitleBox(0.05f, 0.72f, 0.95f, 0.82f)
        val samples = listOf(
            OcrSample(0, "So this is the plan", first),
            OcrSample(100, "So this is the plan", first),
            OcrSample(200, "", null),
            OcrSample(300, "So this is the plan for today", second),
            OcrSample(400, "So this is the plan for today", second),
        )
        val cue = CueBuilder.build(samples, intervalMs = 100).single()
        assertEquals(4, cue.boxes.size)
        assertEquals(first, cue.boxAt(0))
        assertEquals(second, cue.boxAt(400))
    }

    @Test
    fun `cues are ordered and never negative`() {
        val samples = listOf(
            OcrSample(0, "Early"),
            OcrSample(250, "Early"),
            OcrSample(1000, "Later"),
            OcrSample(1250, "Later"),
        )
        val cues: List<Cue> = CueBuilder.build(samples, intervalMs = 250)
        assertEquals(cues.sortedBy { it.startMs }, cues)
        assertTrue(cues.all { it.startMs >= 0 && it.endMs > it.startMs })
    }
    @Test
    fun `detector cues with the same line across a short gap become one cue`() {
        val first = Cue(1_000, 2_000, "你好吗")
        val second = Cue(2_100, 3_000, "你好吗")
        val third = Cue(3_100, 4_000, "我很好")

        val merged = CueBuilder.mergeSameText(listOf(first, second, third))

        assertEquals(2, merged.size)
        assertEquals(1_000, merged[0].startMs)
        assertEquals(3_000, merged[0].endMs)
        assertEquals("我很好", merged[1].sourceText)
    }

    @Test
    fun `a long gap keeps two cues apart even when the text repeats`() {
        val merged = CueBuilder.mergeSameText(
            listOf(Cue(1_000, 2_000, "你好吗"), Cue(2_500, 3_500, "你好吗")),
        )

        assertEquals(2, merged.size)
    }

    @Test
    fun `detector cues 300ms apart with the same line are one cue`() {
        // The detector splits a line when a glyph changes for one window; 300 ms of real gap is
        // inside the half-second rule, so the line stays whole.
        val merged = CueBuilder.mergeSameText(
            listOf(Cue(1_000, 2_000, "你好吗"), Cue(2_300, 3_300, "你好吗")),
        )

        assertEquals(1, merged.size)
        assertEquals(1_000L, merged[0].startMs)
        assertEquals(3_300L, merged[0].endMs)
    }
}
