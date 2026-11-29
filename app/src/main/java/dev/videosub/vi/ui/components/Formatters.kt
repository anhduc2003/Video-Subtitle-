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
