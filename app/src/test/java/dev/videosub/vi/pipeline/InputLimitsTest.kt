package dev.videosub.vi.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputLimitsTest {

    private fun info(width: Int, height: Int, durationMs: Long) = VideoInfo(
        uri = "content://video/1",
        displayName = "clip.mp4",
        durationMs = durationMs,
        width = width,
        height = height,
        frameRate = 30f,
        sizeBytes = 100_000_000,
        mimeType = "video/mp4",
    )

    @Test
    fun `a long phone video is accepted`() {
        assertNull(InputLimits.problem(info(576, 1024, 667_566), lowRamDevice = false))
        assertNull(InputLimits.problem(info(3840, 2160, 60_000), lowRamDevice = false))
    }

    @Test
    fun `absurd duration is refused before any work starts`() {
        assertEquals(
            InputLimits.Problem.TOO_LONG,
            InputLimits.problem(info(1920, 1080, 4L * 60 * 60 * 1000), lowRamDevice = false),
        )
        assertEquals(
            InputLimits.Problem.TOO_LONG,
            InputLimits.problem(info(1920, 1080, 0L), lowRamDevice = false),
        )
    }

    @Test
    fun `frames beyond what a phone can decode are refused`() {
        assertEquals(
            InputLimits.Problem.TOO_LARGE,
            InputLimits.problem(info(7680, 4320, 60_000), lowRamDevice = false),
        )
        assertEquals(
            InputLimits.Problem.TOO_LARGE,
            InputLimits.problem(info(3840, 2160, 60_000), lowRamDevice = true),
        )
        assertNull(InputLimits.problem(info(1920, 1080, 60_000), lowRamDevice = true))
    }

    @Test
    fun `ocr sampling stays inside the budget on both device classes`() {
        val full = InputLimits.samplePlan(667_566, lowRamDevice = false)
        assertEquals(4.0, full.fps, 0.0001)
        assertEquals(6000, full.maxSamples)
        assertEquals(720, full.decodeWidth)

        val low = InputLimits.samplePlan(667_566, lowRamDevice = true)
        assertEquals(3.0, low.fps, 0.0001)
        assertEquals(2400, low.maxSamples)
        assertEquals(540, low.decodeWidth)
    }

    @Test
    fun `detection analyses smaller frames than OCR reads`() {
        // Measured on the sample: 480 px holds the cue count, 384 px starts losing cues.
        assertEquals(480, InputLimits.detectionWidth(lowRamDevice = false))
        assertEquals(360, InputLimits.detectionWidth(lowRamDevice = true))
        assertTrue(InputLimits.detectionWidth(false) < InputLimits.samplePlan(667_566, false).decodeWidth)
    }

    @Test
    fun `the detector plan follows the duration and keeps 4 fps while the budget allows`() {
        // 11 minutes inside the 6000-sample budget: full rate, one sample per 250 ms.
        assertEquals(2_671, InputLimits.detectionSampleCount(667_566, lowRamDevice = false))
        // Low-RAM: fewer samples, still one per plan rate step.
        assertTrue(
            InputLimits.detectionSampleCount(667_566, lowRamDevice = true) <
                InputLimits.detectionSampleCount(667_566, lowRamDevice = false),
        )
        // Beyond the budget the count saturates instead of growing with the video.
        assertTrue(
            InputLimits.detectionSampleCount(3L * 60 * 60 * 1000, lowRamDevice = false) <= 6_001,
        )
    }

    @Test
    fun `a three hour film lowers the frame rate instead of sampling forever`() {
        val plan = InputLimits.samplePlan(3L * 60 * 60 * 1000, lowRamDevice = false)
        assertTrue(plan.fps < 1.0)
        assertTrue(plan.fps * 3 * 60 * 60 <= plan.maxSamples + 1)
    }
}
