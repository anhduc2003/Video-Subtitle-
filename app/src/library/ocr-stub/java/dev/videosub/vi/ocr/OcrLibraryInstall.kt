package dev.videosub.vi.ocr

import android.content.Context

/**
 * `libs/ocr` is not part of this build: ML Kit reads the crops, exactly as before. The library's
 * branch replaces this file's sibling (`app/src/library/ocr`) once the directory exists.
 */
object OcrLibrary {

    fun install(
        context: Context,
        mlKit: MlKitOcrEngine,
        onNote: (String) -> Unit,
    ): OcrInstallation = OcrInstallation(engine = mlKit, ab = null, models = NoOcrModels)
}
