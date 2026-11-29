package dev.videosub.vi.detect

import android.content.Context
import dev.videosub.vi.pipeline.SubtitleDetector

/**
 * The seam between the app and `libs/detect`. This file is compiled only when the library is part of
 * the build; the stub source set (`app/src/library/detect-stub`) answers null otherwise, so the same
 * `AppContainer` line works on both branches.
 */
object DetectLibrary {

    /** The `libs/detect` tracker; the stub source set, compiled when the library is absent, answers null. */
    fun detector(
        context: Context,
        lowRamDevice: () -> Boolean,
        onNote: (String) -> Unit,
    ): SubtitleDetector? = LibrarySubtitleDetector(context, lowRamDevice, onNote)
}
