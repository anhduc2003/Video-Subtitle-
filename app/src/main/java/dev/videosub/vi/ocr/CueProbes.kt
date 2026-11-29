package dev.videosub.vi.ocr

/**
 * Which frames to read for one detector cue.
 *
 * The middle frame is the first look. A cue that lasts a while gets two more chances at a quarter and
 * three quarters of the way through: subtitles fade in, and a mid-cue frame that lands on a transition
 * returns nothing. A short cue gets its middle frame only — probing a 400 ms cue three times costs
 * recognitions and cannot find a better frame.
 */
object CueProbes {

    const val RETRY_MIN_DURATION_MS = 700L

    fun timesFor(startMs: Long, endMs: Long): List<Long> {
        val duration = (endMs - startMs).coerceAtLeast(0)
        val middle = startMs + duration / 2
        if (duration < RETRY_MIN_DURATION_MS) return listOf(middle)
        return listOf(middle, startMs + duration / 4, startMs + (duration * 3) / 4)
    }
}
