package dev.videosub.vi.pipeline

/**
 * What this app is willing to attempt on a phone.
 *
 * An 11-minute 576×1024 file is already 205 MB; a 4K two-hour film is beyond what a mid-range device
 * can decode, OCR and re-encode without being killed. Refusing politely, before any work starts, is
 * better than letting the system kill the app mid-export.
 */
object InputLimits {

    const val MAX_DURATION_MS: Long = 3L * 60 * 60 * 1000
    const val MAX_PIXELS: Int = 3840 * 2160
    const val LOW_RAM_MAX_PIXELS: Int = 2560 * 1440

    enum class Problem { TOO_LONG, TOO_LARGE }

    data class SamplePlan(
        val fps: Double,
        val maxSamples: Int,
        val decodeWidth: Int,
    )

    fun problem(info: VideoInfo, lowRamDevice: Boolean): Problem? = when {
        info.durationMs <= 0L -> Problem.TOO_LONG
        info.durationMs > MAX_DURATION_MS -> Problem.TOO_LONG
        info.width.toLong() * info.height > MAX_PIXELS -> Problem.TOO_LARGE
        lowRamDevice && info.width.toLong() * info.height > LOW_RAM_MAX_PIXELS -> Problem.TOO_LARGE
        else -> null
    }

    /**
     * The width the detector analyses. Measured on the 576x1024 sample: 480 px keeps the same cue
     * count as native 576 (526 vs 523 cues, median 1000 ms) at 72% of the analysis time, while 384 px
     * starts losing cues (507). OCR then reads its cue frames at [SamplePlan.decodeWidth], so the
     * recogniser still gets a 720 px frame to crop from.
     */
    fun detectionWidth(lowRamDevice: Boolean): Int = if (lowRamDevice) 360 else 480

    /**
     * How many frames the detector will analyse. The rate is capped at 4 fps and only falls below it
     * when the sample budget cannot cover the duration.
     *
     * Lowering the rate to save time is not free: measured on the sample, 4 fps produced 523 cues,
     * 3 fps produced 899 and 2 fps 689 — the tracker's cross-frame matching is tuned for a 250 ms
     * step, and a longer one splits single captions into fragments. So the rate stays at 4 fps for
     * everything the budget can cover, and the duration-aware part is the budget, not the rate.
     */
    fun detectionSampleCount(durationMs: Long, lowRamDevice: Boolean): Int {
        val plan = samplePlan(durationMs, lowRamDevice)
        val seconds = (durationMs / 1000.0).coerceAtLeast(1.0)
        return minOf(plan.maxSamples, (seconds * plan.fps).toInt() + 1).coerceAtLeast(1)
    }

    /**
     * Frame budget for OCR. Low-RAM devices sample less often and decode smaller frames, which keeps
     * peak memory to a few bitmaps rather than dozens.
     */
    fun samplePlan(durationMs: Long, lowRamDevice: Boolean): SamplePlan {
        val maxSamples = if (lowRamDevice) 2400 else 6000
        val targetFps = if (lowRamDevice) 3.0 else 4.0
        val durationSeconds = (durationMs / 1000.0).coerceAtLeast(1.0)
        val fps = minOf(targetFps, maxSamples / durationSeconds).coerceAtLeast(0.5)
        return SamplePlan(
            fps = fps,
            maxSamples = maxSamples,
            // 720 px is enough for the detector and for a recogniser crop that is upscaled anyway;
            // a 4K frame decoded only to be shrunk is the most expensive thing this app can do.
            decodeWidth = if (lowRamDevice) 540 else 720,
        )
    }
}
