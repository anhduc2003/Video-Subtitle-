package dev.videosub.vi.detect

import android.content.Context
import dev.videosub.vi.pipeline.SubtitleDetector

/**
 * `libs/detect` is not part of this build, so there is no library detector: `AppContainer` wires the
 * built-in [RegionScanSubtitleDetector]. The library's branch replaces this file's sibling
 * (`app/src/library/detect`) as soon as the directory exists — that is the whole swap.
 */
object DetectLibrary {

    fun detector(
        context: Context,
        lowRamDevice: () -> Boolean,
        onNote: (String) -> Unit,
    ): SubtitleDetector? = null
}
