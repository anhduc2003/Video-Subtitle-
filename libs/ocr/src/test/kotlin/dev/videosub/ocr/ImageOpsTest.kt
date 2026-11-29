package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageOpsTest {

    private fun solid(w: Int, h: Int, argb: Int) = RgbImage(w, h, IntArray(w * h) { argb })

    @Test
    fun `resize keeps the requested size`() {
        val src = solid(40, 20, 0xFF336699.toInt())
        val out = ImageOps.resizeBilinear(src, 80, 10)
        assertEquals(80, out.width)
        assertEquals(10, out.height)
    }

    @Test
    fun `resize of a solid colour is that colour everywhere`() {
        val out = ImageOps.resizeBilinear(solid(20, 20, 0xFFAABBCC.toInt()), 7, 13)
        assertTrue(out.pixels.all { it == 0xFFAABBCC.toInt() })
    }

    @Test
    fun `same size resize returns the source untouched`() {
        val src = solid(11, 9, 0xFF010203.toInt())
        assertTrue(ImageOps.resizeBilinear(src, 11, 9) === src)
    }

    @Test
    fun `resize samples at pixel centres, not at the corners`() {
        // A 3-wide grey ramp upscaled to 6 wide. OpenCV's mapping srcX = (dstX + 0.5) * 3/6 - 0.5
        // gives 0, 0.25, 0.75, 1.25, 1.75, 2, i.e. 0, 25, 75, 125, 175, 200. A corner-to-corner
        // mapping srcX = dstX * 2/5 would give 0, 0.4, 0.8, ... and 60 at index 1 instead of 25.
        val pixels = intArrayOf(0xFF000000.toInt(), 0xFF646464.toInt(), 0xFFC8C8C8.toInt())
        val out = ImageOps.resizeBilinear(RgbImage(3, 1, pixels), 6, 1)
        val reds = out.pixels.map { (it shr 16) and 0xFF }
        assertEquals(listOf(0, 25, 75, 125, 175, 200), reds)
    }

    @Test
    fun `rotate180 twice is the identity`() {
        val pixels = IntArray(12) { it or 0xFF000000.toInt() }
        val src = RgbImage(4, 3, pixels)
        val twice = ImageOps.rotate180(ImageOps.rotate180(src))
        assertTrue(twice.pixels.contentEquals(pixels))
        assertEquals(0xFF00000B.toInt(), ImageOps.rotate180(src).pixels[0])
    }

    @Test
    fun `rotate90Ccw swaps the dimensions and moves the top right corner to the top left`() {
        val w = 4
        val h = 3
        val pixels = IntArray(w * h) { it or 0xFF000000.toInt() }
        val out = ImageOps.rotate90Ccw(RgbImage(w, h, pixels))
        assertEquals(h, out.width)
        assertEquals(w, out.height)
        // source top-right (3, 0) is index 3 and must land at destination (0, 0)
        assertEquals(0xFF000003.toInt(), out.pixels[0])
    }

    @Test
    fun `perspective crop of an upright box reproduces the pixels`() {
        val w = 20
        val h = 10
        val pixels = IntArray(w * h) { i -> (0xFF000000.toInt() or ((i * 7) and 0xFFFFFF)) }
        val src = RgbImage(w, h, pixels)
        val crop = ImageOps.perspectiveCrop(
            src,
            arrayOf(Pt(0f, 0f), Pt(w.toFloat(), 0f), Pt(w.toFloat(), h.toFloat()), Pt(0f, h.toFloat())),
        )!!
        assertEquals(w, crop.width, "a full-frame box crops to the frame width")
        // the rectification maps destination pixels onto the source quad, so the corners must match
        assertEquals(src.pixels[0], crop.pixels[0])
        assertEquals(src.pixels[w - 1], crop.pixels[w - 1])
        assertEquals(src.pixels[(h - 1) * w], crop.pixels[(h - 1) * w])
    }

    @Test
    fun `normalised tensor is minus one for black and plus one for white`() {
        val img = RgbImage(2, 1, intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()))
        val tensor = FloatArray(6)
        ImageOps.writeNormalizedChw(img, tensor, 2, 1)
        assertEquals(-1f, tensor[0], 0.001f)
        assertEquals(1f, tensor[1], 0.001f)
        // channel planes are separate: red plane first, then green, then blue
        assertEquals(-1f, tensor[2], 0.001f)
        assertEquals(1f, tensor[3], 0.001f)
    }

    @Test
    fun `padding columns stay at the neutral value`() {
        val img = RgbImage(1, 1, intArrayOf(0xFFFFFFFF.toInt()))
        val tensor = FloatArray(3 * 1 * 4)
        ImageOps.writeNormalizedChw(img, tensor, 4, 1)
        assertEquals(1f, tensor[0], 0.001f)
        assertEquals(0f, tensor[1], 0.001f, "unwritten columns must stay 0, which is mid-grey")
        assertEquals(0f, tensor[3], 0.001f)
    }
}
