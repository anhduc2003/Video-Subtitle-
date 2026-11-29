package dev.videosub.vi.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DominantBandTest {

    private fun track(startMs: Long, endMs: Long, top: Float, bottom: Float) = SubtitleTrack(
        startMs = startMs,
        endMs = endMs,
        boxes = listOf(CueBox(startMs, SubtitleBox(0.05f, top, 0.95f, bottom))),
    )

    @Test
    fun `a sticker above the caption is dropped`() {
        val caption = (0 until 10).map { index ->
            track(index * 3_000L, index * 3_000L + 2_500L, top = 0.73f, bottom = 0.81f)
        }
        val sticker = listOf(track(2_000, 4_000, top = 0.14f, bottom = 0.22f))

        val kept = DominantBand.select(caption + sticker)

        assertEquals(caption.size, kept.size)
        assertTrue(kept.all { it.boxes.all { box -> box.box.top > 0.6f } })
    }

    @Test
    fun `the caption wins even when the sticker is on longer per track`() {
        // One long sticker track against many short caption tracks: screen time decides, not tracks.
        val caption = (0 until 8).map { index ->
            track(index * 2_000L, index * 2_000L + 1_500L, top = 0.74f, bottom = 0.82f)
        }
        val sticker = listOf(track(0, 14_000, top = 0.10f, bottom = 0.30f))

        val kept = DominantBand.select(caption + sticker)

        assertTrue("caption survived", kept.any { it.boxes.first().box.top > 0.6f })
        assertTrue("sticker dropped", kept.none { it.boxes.first().box.bottom < 0.5f })
    }

    @Test
    fun `a caption that drifts stays in one band`() {
        val drifting = listOf(
            track(0, 2_000, 0.70f, 0.78f),
            track(2_000, 4_000, 0.72f, 0.80f),
            track(4_000, 6_000, 0.74f, 0.82f),
        )

        val kept = DominantBand.select(drifting)

        assertEquals(3, kept.size)
    }

    @Test
    fun `the band follows the kept tracks, not every track`() {
        val caption = (0 until 4).map { index ->
            track(index * 2_000L, index * 2_000L + 1_500L, top = 0.70f, bottom = 0.78f)
        }
        val sticker = track(0, 1_000, top = 0.10f, bottom = 0.18f)

        val band = DominantBand.band(DominantBand.select(caption + sticker))

        assertNotNull(band)
        assertEquals(0.70f, band!!.top, 0.001f)
        assertEquals(0.78f, band.bottom, 0.001f)
    }

    @Test
    fun `one track is its own band`() {
        val only = listOf(track(0, 2_000, 0.73f, 0.81f))

        assertEquals(only, DominantBand.select(only))
        assertEquals(0.73f, DominantBand.band(only)!!.top, 0.001f)
    }
}
