package dev.videosub.detect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitleTrackerTest {

    private val w = 320
    private val h = 240

    private class Step(val t: Long, val paint: (IntArray) -> Unit)

    private fun run(
        config: TrackerConfig = TrackerConfig(),
        steps: List<Step>,
    ): Pair<List<CueTrack>, SubtitleTracker> {
        val tracker = SubtitleTracker(config)
        val cues = ArrayList<CueTrack>()
        for (s in steps) {
            val frame = Synth.frame(w, h)
            s.paint(frame)
            cues += tracker.accept(frame, w, h, s.t)
        }
        cues += tracker.finish()
        return cues to tracker
    }

    @Test
    fun `single caption becomes one cue`() {
        val steps = (0 until 8).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 3) }
        }
        val (cues, tracker) = run(steps = steps)
        assertEquals(1, cues.size, "one caption must stay one cue")
        val c = cues[0]
        assertEquals(0L, c.startMs)
        assertEquals(1875L, c.endMs)
        assertEquals(8, c.boxes.size)
        assertTrue(c.stableBox.left <= 62 && c.stableBox.right >= 60 + 8 * 18 - 2, "stable box covers the line")
        assertTrue(c.stableBox.top <= 182 && c.stableBox.bottom >= 200)
        assertTrue(tracker.session().textFrameRatio > 0.9f)
    }

    @Test
    fun `caption moving across frames stays one cue with moving boxes`() {
        val steps = (0 until 8).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60 + i * 5, 180, 8, seed = 4) }
        }
        val (cues, _) = run(steps = steps)
        assertEquals(1, cues.size)
        val c = cues[0]
        assertEquals(8, c.boxes.size)
        assertTrue(c.boxes[0].box.left < c.boxes[7].box.left, "boxes record the movement")
        assertTrue(c.stableBox.left <= 62)
        assertTrue(c.stableBox.right >= 60 + 35 + 8 * 18 - 2, "stable box spans the whole move")
    }

    @Test
    fun `caption switching position with different text becomes two cues`() {
        val bottom = (0 until 6).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 5) }
        }
        val top = (6 until 12).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60, 40, 8, seed = 9) }
        }
        val (cues, _) = run(steps = bottom + top)
        assertEquals(2, cues.size)
        assertTrue(cues[0].stableBox.top > 150, "first cue is the bottom caption")
        assertTrue(cues[1].stableBox.bottom < 100, "second cue is the top caption")
        assertTrue(cues[0].endMs <= cues[1].startMs)
    }

    @Test
    fun `two line caption is one cue covering both lines`() {
        val steps = (0 until 8).map { i ->
            Step(i * 250L) { f ->
                Synth.text(f, w, h, 60, 150, 6, seed = 2)
                Synth.text(f, w, h, 70, 150 + 24 + 16, 6, seed = 6)
            }
        }
        val (cues, _) = run(steps = steps)
        assertEquals(1, cues.size, "a two-line caption must not be split")
        val box = cues[0].stableBox
        assertTrue(box.top <= 152, "box reaches the first line")
        assertTrue(box.bottom >= 150 + 40 + 24, "box reaches the second line")
    }

    @Test
    fun `static logo is suppressed and does not become a cue`() {
        val config = TrackerConfig(staticMinFrames = 8, staticSuppressMs = 3000)
        val steps = (0 until 12).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 20, 20, 3, seed = 1) }
        } + (0 until 20).map { i ->
            Step(3000L + i * 250L) { f ->
                Synth.text(f, w, h, 20, 20, 3, seed = 1)
                Synth.text(f, w, h, 60, 180, 8, seed = 2 + i / 4)
            }
        }
        val (cues, _) = run(config, steps)
        val logo = cues.filter { it.stableBox.top < 100 }
        val subtitles = cues.filter { it.stableBox.top > 100 }
        assertEquals(5, subtitles.size, "one cue per subtitle line")
        for (c in logo) {
            assertTrue(c.endMs <= 3200, "logo cue ends once the region is known static: $c")
        }
    }

    @Test
    fun `empty and odd frames produce nothing`() {
        val steps = (0 until 20).map { i -> Step(i * 250L) { _ -> } }
        val (cues, tracker) = run(steps = steps)
        assertTrue(cues.isEmpty())
        assertEquals(0f, tracker.session().textFrameRatio)
        assertFalse(tracker.lastFrameStats().subtitleLike)

        val grey = (0 until 8).map { i ->
            Step(i * 250L) { f -> java.util.Arrays.fill(f, -0x808080) }
        }
        val (greyCues, _) = run(steps = grey)
        assertTrue(greyCues.isEmpty())
    }

    @Test
    fun `cue resumes across a gap below maxGap`() {
        val config = TrackerConfig(sampleFps = 10, minCueMs = 100, maxGapMs = 350)
        val times = listOf(0L, 100L, 200L, 300L, 700L, 800L, 900L)
        val steps = times.map { t ->
            Step(t) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 7) }
        }
        val (cues, _) = run(config, steps)
        assertEquals(1, cues.size, "an identical caption after a short gap is one cue")
        assertEquals(7, cues[0].boxes.size)
        assertTrue(cues[0].startMs <= 50)
        assertTrue(cues[0].endMs >= 900)
    }

    @Test
    fun `odd input never throws`() {
        val tracker = SubtitleTracker()
        assertTrue(tracker.accept(IntArray(0), 0, 0, 0).isEmpty())
        assertTrue(tracker.accept(IntArray(10), 100, 100, 100).isEmpty())
        assertTrue(tracker.accept(IntArray(100), -4, -4, 200).isEmpty())
        assertTrue(tracker.accept(IntArray(w * h), w, h, -5000).isEmpty())
        val f = Synth.frame(w, h)
        Synth.text(f, w, h, 60, 180, 8, seed = 2)
        tracker.accept(f, w, h, 5000)
        val tail = tracker.finish()
        assertTrue(tail.size <= 1)
        assertTrue(tracker.finish().isEmpty(), "finish() drains the tracker")
        tracker.reset()
        assertTrue(tracker.accept(f, w, h, 9000).isEmpty())
        assertTrue(tracker.accept(f, w, h, 9250).isEmpty())
        assertEquals(1, tracker.finish().size, "a full reset starts a fresh track")
    }

    @Test
    fun `text changing in place splits the cue`() {
        val first = (0 until 5).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 11) }
        }
        val second = (5 until 10).map { i ->
            Step(i * 250L) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 12) }
        }
        val (cues, _) = run(steps = first + second)
        assertEquals(2, cues.size, "a new line in the same place is a new cue")
        assertTrue(cues[0].endMs <= cues[1].startMs + 1)
    }

    @Test
    fun `sparse caption still splits when its text changes`() {
        val first = (0 until 5).map { i ->
            Step(i * 250L) { f -> Synth.sparseText(f, w, h, 10, 170, 10, seed = 3) }
        }
        val second = (5 until 10).map { i ->
            Step(i * 250L) { f -> Synth.sparseText(f, w, h, 10, 170, 10, seed = 4) }
        }
        val (cues, _) = run(steps = first + second)
        assertEquals(2, cues.size, "thin captions must not be merged just because they carry little ink")
    }

    @Test
    fun `one dropped detection sample does not split a cue`() {
        val times = listOf(0L, 250L, 500L, 750L, 1250L, 1500L, 1750L, 2000L)
        val steps = times.map { t ->
            Step(t) { f -> Synth.text(f, w, h, 60, 180, 8, seed = 21) }
        }
        val (cues, _) = run(steps = steps)
        assertEquals(1, cues.size, "a sample the detector missed must not end the caption")
        assertEquals(8, cues[0].boxes.size)
    }

    @Test
    fun `cue box lookup follows the samples`() {
        val boxes = listOf(
            TimedBox(1000, Box(10, 20, 110, 60)),
            TimedBox(1250, Box(20, 20, 120, 60)),
        )
        val cue = CueTrack(900, 1400, boxes, Box(10, 20, 120, 60))
        assertEquals(10, cue.boxAt(950).left)
        assertEquals(10, cue.boxAt(1000).left)
        assertEquals(20, cue.boxAt(1300).left)
        assertEquals(20, cue.boxAt(9999).left)
        assertEquals(500L, cue.durationMs)
    }
}
