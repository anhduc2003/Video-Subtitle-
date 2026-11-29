package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextRecognizerTest {

    private val dict = OcrDictionary.synthetic(listOf("a", "b", "中"))

    /** One step per row, `classes` columns; every unknown column is 0. */
    private fun tensor(steps: Array<FloatArray>): Tensor {
        val classes = steps[0].size
        val data = FloatArray(steps.size * classes)
        steps.forEachIndexed { t, row -> row.copyInto(data, t * classes) }
        return Tensor(data, intArrayOf(1, steps.size, classes))
    }

    @Test
    fun `characters are blank at zero and space at the end`() {
        assertEquals(5, dict.classCount)
        assertEquals("", dict.charAt(0))
        assertEquals("a", dict.charAt(1))
        assertEquals("中", dict.charAt(3))
        assertEquals(" ", dict.charAt(4))
    }

    @Test
    fun `repeat collapse and blanks`() {
        // classes: blank, a, b, 中, space
        val out = tensor(
            arrayOf(
                floatArrayOf(0.1f, 0.9f, 0f, 0f, 0f),   // a
                floatArrayOf(0.1f, 0.9f, 0f, 0f, 0f),   // a again -> collapsed
                floatArrayOf(0.8f, 0.2f, 0f, 0f, 0f),   // blank -> dropped
                floatArrayOf(0f, 0f, 0.7f, 0f, 0.3f),   // b
                floatArrayOf(0f, 0f, 0f, 0.6f, 0.4f),   // 中
            ),
        )
        val line = TextRecognizer(FakeSession(out), dict).decode(out)
        assertEquals("ab中", line.text)
        // confidence averages the kept steps only: 0.9, 0.7, 0.6
        assertEquals((0.9f + 0.7f + 0.6f) / 3f, line.confidence, 0.0001f)
    }

    @Test
    fun `a repeated character separated by a blank is kept twice`() {
        val out = tensor(
            arrayOf(
                floatArrayOf(0f, 0.9f, 0f, 0f, 0f),     // a
                floatArrayOf(0.9f, 0f, 0f, 0f, 0f),     // blank
                floatArrayOf(0f, 0.9f, 0f, 0f, 0f),     // a
            ),
        )
        assertEquals("aa", TextRecognizer(FakeSession(out), dict).decode(out).text)
    }

    @Test
    fun `all blank decodes to nothing with zero confidence`() {
        val out = tensor(arrayOf(floatArrayOf(1f, 0f, 0f, 0f, 0f), floatArrayOf(1f, 0f, 0f, 0f, 0f)))
        val line = TextRecognizer(FakeSession(out), dict).decode(out)
        assertEquals("", line.text)
        assertEquals(0f, line.confidence)
    }

    @Test
    fun `space is emitted when it wins a step`() {
        val out = tensor(arrayOf(floatArrayOf(0f, 0.9f, 0f, 0f, 0f), floatArrayOf(0f, 0f, 0f, 0f, 0.8f)))
        assertEquals("a ", TextRecognizer(FakeSession(out), dict).decode(out).text)
    }

    @Test
    fun `input width follows the aspect ratio with a floor and a cap`() {
        val session = CapturingSession(intArrayOf(1, 4, 5))
        val rec = TextRecognizer(session, dict)
        // 480x48 -> ratio 10 -> width 480
        rec.recognize(RgbImage(480, 48, IntArray(480 * 48)))
        assertEquals(480, session.lastDims!![3])
        // 48x48 -> ratio 1, below the 320/48 floor -> width 320
        rec.recognize(RgbImage(48, 48, IntArray(48 * 48)))
        assertEquals(320, session.lastDims!![3])
        // a very wide crop is capped by maxRatio (default 24 -> 1152)
        rec.recognize(RgbImage(4000, 40, IntArray(4000 * 40)))
        assertEquals(1152, session.lastDims!![3])
    }

    private class FakeSession(private val out: Tensor) : Inference {
        override fun run(input: FloatArray, dims: IntArray): Tensor = out
    }

    private class CapturingSession(private val dims: IntArray) : Inference {
        var lastDims: IntArray? = null
        override fun run(input: FloatArray, dims: IntArray): Tensor {
            lastDims = dims
            return Tensor(FloatArray(this.dims.fold(1) { a, b -> a * b }), this.dims)
        }
    }
}
