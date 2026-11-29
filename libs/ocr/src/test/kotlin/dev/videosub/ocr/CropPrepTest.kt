package dev.videosub.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CropPrepTest {

    @Test
    fun `a narrow crop is not resized`() {
        val crop = TestFrames.image(320, 60, 0xFF202020.toInt())
        assertSame(crop, CropPrep.capWidth(crop, 960))
    }

    @Test
    fun `a wide crop is capped keeping the aspect ratio`() {
        val crop = TestFrames.image(1920, 240, 0xFF202020.toInt())
        val capped = CropPrep.capWidth(crop, 960)
        assertEquals(960, capped.width)
        assertEquals(120, capped.height)
    }

    @Test
    fun `dimming leaves the glyphs alone and pushes the scenery down`() {
        val frame = TestFrames.caption(TestFrames.calm(160, 80, 3), listOf(20, 32, 44))
        val dimmed = CropPrep.dimBackground(frame, 0.2f)
        val mask = TextFingerprint.maskOf(frame)
        assertTrue(mask.activePixels > 0)
        for (i in frame.pixels.indices) {
            if (mask.bits[i]) assertEquals(frame.pixels[i], dimmed.pixels[i], "glyph pixel changed")
        }
        val scenery = mask.bits.indexOfFirst { !it }
        assertTrue(scenery >= 0)
        val before = (frame.pixels[scenery] shr 16) and 0xFF
        val after = (dimmed.pixels[scenery] shr 16) and 0xFF
        assertTrue(after < before / 2, "scenery $before became $after")
    }

    @Test
    fun `a crop with no text is left untouched`() {
        val crop = TestFrames.calm(160, 80, 4)
        assertSame(crop, CropPrep.dimBackground(crop))
    }

    @Test
    fun `a crop that is nearly all text is left untouched`() {
        // A bright wall passes the mask almost everywhere; dimming it would black out the frame.
        val wall = TestFrames.image(160, 80, 0xFFF0F0F0.toInt())
        assertSame(wall, CropPrep.dimBackground(wall))
    }

    @Test
    fun `prepare caps first, then dims`() {
        val frame = TestFrames.caption(TestFrames.calm(1920, 240, 5), listOf(100, 112, 124, 136))
        val prepared = CropPrep.prepareForOcr(frame, maxWidth = 960)
        assertEquals(960, prepared.width)
        assertEquals(120, prepared.height)
        val mask = TextFingerprint.maskOf(prepared)
        assertTrue(mask.activePixels > 0, "the caption survived the resize")
    }
}
