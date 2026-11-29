package dev.videosub.vi.ui.components

import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "—"
    val megabytes = bytes / (1024.0 * 1024.0)
    return if (megabytes >= 1024) {
        String.format(Locale.US, "%.1f GB", megabytes / 1024)
    } else {
        String.format(Locale.US, "%.0f MB", megabytes.coerceAtLeast(1.0))
    }
}

fun formatFrameRate(fps: Float): String =
    if (fps <= 0f) "—" else String.format(Locale.US, "%.0f", fps)

/** 11:07 — the same shape the pipeline's VideoInfo uses, for values that arrive as plain millis. */
fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "—"
    val totalSeconds = durationMs / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes >= 60) {
        "%d:%02d:%02d".format(minutes / 60, minutes % 60, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** 0:47 — elapsed time on the processing screen. */
fun formatElapsed(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

/** 2.1s, 41.2s, 2m 05s — one stage's wall clock, short enough to sit in a pill. */
fun formatStageTime(elapsedMs: Long): String {
    val millis = elapsedMs.coerceAtLeast(0)
    // A zero clock is a stage that was instant, not a stage that reported nothing.
    if (millis == 0L) return "<0.1s"
    return if (millis < 60_000) {
        String.format(Locale.US, "%.1fs", millis / 1000.0)
    } else {
        "%dm %02ds".format(millis / 60_000, (millis % 60_000) / 1000)
    }
}
