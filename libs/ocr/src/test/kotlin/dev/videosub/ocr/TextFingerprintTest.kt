package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextFingerprintTest {

    private val width = 240
    private val height = 64
    private val line = listOf(20, 32, 44, 56, 68, 80)

    private fun frame(seed: Int, columns: List<Int>) =
        TestFrames.caption(TestFrames.calm(width, height, seed), columns)

    @Test
    fun `the same frame is identical`() {
        val mask = TextFingerprint.maskOf(frame(1, line))
        assertEquals(0f, TextFingerprint.distance(mask, mask))
        assertEquals(0f, TextFingerprint.distance(TextFingerprint.maskOf(frame(1, line)), mask))
    }

    @Test
    fun `a new caption is far apart`() {
        val first = TextFingerprint.maskOf(frame(1, line))
        val second = TextFingerprint.maskOf(frame(1, listOf(100, 112, 124, 136)))
        assertTrue(TextFingerprint.distance(first, second) > 0.5f, "distance was ${TextFingerprint.distance(first, second)}")
    }

    @Test
    fun `background motion under a static caption is ignored`() {
        // The scenery is repainted completely every frame; the glyphs never move.
        val first = TextFingerprint.maskOf(frame(1, line))
        val second = TextFingerprint.maskOf(frame(2, line))
        assertEquals(0f, TextFingerprint.distance(first, second))
        assertTrue(TextFingerprint.unchanged(second, first))
    }

    @Test
    fun `a bright moving background stays under the skip threshold`() {
        // An overexposed wall behind the caption does land in the mask, and it moves. The union
        // normalisation is what keeps that motion from looking like a caption change.
        val first = TextFingerprint.maskOf(
            TestFrames.caption(TestFrames.bright(width, height, 11), line),
        )
        val second = TextFingerprint.maskOf(
            TestFrames.caption(TestFrames.bright(width, height, 12), line),
        )
        val distance = TextFingerprint.distance(first, second)
        assertTrue(distance < TextFingerprint.DEFAULT_THRESHOLD, "distance was $distance")
    }

    @Test
    fun `a caption that gains one glyph counts as changed`() {
        val first = TextFingerprint.maskOf(frame(1, line))
        val second = TextFingerprint.maskOf(frame(1, line + listOf(92)))
        val distance = TextFingerprint.distance(first, second)
        assertTrue(distance >= TextFingerprint.DEFAULT_THRESHOLD, "distance was $distance")
        assertTrue(!TextFingerprint.unchanged(second, first))
    }

    @Test
    fun `two blanks are the same and a blank against text is completely different`() {
        val blank = TextFingerprint.maskOf(TestFrames.image(width, height, 0xFF101010.toInt()))
        val otherBlank = TextFingerprint.maskOf(TestFrames.image(width, height, 0xFF1A1A1A.toInt()))
        val text = TextFingerprint.maskOf(frame(1, line))
        assertEquals(0, blank.activePixels)
        assertEquals(0f, TextFingerprint.distance(blank, otherBlank))
        assertEquals(1f, TextFingerprint.distance(blank, text))
        assertEquals(1f, TextFingerprint.distance(text, blank))
    }

    @Test
    fun `masks of different sizes are never equal`() {
        val small = TextFingerprint.maskOf(TestFrames.caption(TestFrames.calm(120, 32, 1), listOf(10, 22)))
        val large = TextFingerprint.maskOf(TestFrames.caption(TestFrames.calm(240, 64, 1), listOf(20, 32)))
        assertEquals(1f, TextFingerprint.distance(small, large))
    }

    @Test
    fun `white and amber are caption pixels, scenery is not`() {
        val white = TextFingerprint.maskOf(TestFrames.image(4, 4, 0xFFFFFFFF.toInt()))
        assertEquals(16, white.activePixels)
        val amber = TextFingerprint.maskOf(TestFrames.image(4, 4, 0xFFFFC800.toInt()))
        assertEquals(16, amber.activePixels, "amber must pass the yellow window")
        val cyan = TextFingerprint.maskOf(TestFrames.image(4, 4, 0xFF00FFFF.toInt()))
        assertEquals(0, cyan.activePixels)
        val blue = TextFingerprint.maskOf(TestFrames.image(4, 4, 0xFF0033FF.toInt()))
        assertEquals(0, blue.activePixels)
        val midGrey = TextFingerprint.maskOf(TestFrames.image(4, 4, 0xFF808080.toInt()))
        assertEquals(0, midGrey.activePixels, "128 is below the white value floor")
    }

    @Test
    fun `a one-pixel shift is a change without slack and no change with it`() {
        // This is why the gate carries a tolerance: a box measured per frame never lands on the same
        // coordinates twice, and at zero slack the whole outline moves.
        val original = TextFingerprint.maskOf(frame(1, line))
        val shifted = TextFingerprint.maskOf(TestFrames.shift(frame(1, line), 1, 1))
        val exact = TextFingerprint.distance(original, shifted)
        val slacked = TextFingerprint.distance(original, shifted, tolerance = 1)
        assertTrue(exact > TextFingerprint.DEFAULT_THRESHOLD, "exact distance was $exact")
        assertTrue(slacked < TextFingerprint.DEFAULT_THRESHOLD, "tolerant distance was $slacked")
    }

    @Test
    fun `slack does not hide a different caption`() {
        val first = TextFingerprint.maskOf(frame(1, line))
        val second = TextFingerprint.maskOf(TestFrames.shift(frame(1, listOf(110, 122, 134)), 1, 1))
        assertTrue(TextFingerprint.distance(first, second, tolerance = 1) >= 0.5f)
    }

    @Test
    fun `slack keeps the blank edge cases`() {
        val blank = TextFingerprint.maskOf(TestFrames.image(width, height, 0xFF101010.toInt()))
        val text = TextFingerprint.maskOf(frame(1, line))
        assertEquals(0f, TextFingerprint.distance(blank, blank, tolerance = 1))
        assertEquals(1f, TextFingerprint.distance(blank, text, tolerance = 1))
    }

    @Test
    fun `the gate tolerates a re-measured box`() {
        val gate = FrameGate()
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(1, line)))
        assertEquals(FrameGate.Decision.SameAsPrevious, gate.classify(TestFrames.shift(frame(1, line), 1, 0)))
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(2, listOf(110, 122, 134))))
    }

    @Test
    fun `gate skips the same caption and asks for recognition on a new one`() {
        val gate = FrameGate()
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(1, line)))
        assertEquals(FrameGate.Decision.SameAsPrevious, gate.classify(frame(2, line)))
        assertEquals(FrameGate.Decision.SameAsPrevious, gate.classify(frame(3, line)))
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(4, listOf(100, 112, 124))))
    }

    @Test
    fun `gate reports the caption leaving the screen`() {
        val gate = FrameGate()
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(1, line)))
        val empty = TestFrames.image(width, height, 0xFF101010.toInt())
        assertEquals(FrameGate.Decision.ChangedWithNoText, gate.classify(empty))
        assertEquals(FrameGate.Decision.Blank, gate.classify(empty))
        assertEquals(FrameGate.Decision.Changed, gate.classify(frame(2, line)))
    }

    @Test
    fun `gate swallows a single free reading mistake`() {
        // A caption darkens for one sampled frame: no glyphs pass the mask. The gate says the text
        // left, and the cue builder's tolerance is what decides whether that ends the cue. The gate
        // itself must not claim "same as previous" here.
        val gate = FrameGate()
        gate.classify(frame(1, line))
        val dimmed = TestFrames.caption(
            TestFrames.calm(width, height, 9),
            line,
            colour = 0xFF3A3A3A.toInt(),
        )
        assertEquals(FrameGate.Decision.ChangedWithNoText, gate.classify(dimmed))
    }
}
