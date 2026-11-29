package dev.videosub.vi.render

import android.graphics.Canvas
import androidx.media3.effect.CanvasOverlay

/**
 * Bridges the painter into Media3's GL pipeline. `useInputFrameSize = true` gives the canvas the
 * exact pixel size of the decoded frame, so band fractions map straight onto the export resolution.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubtitleCanvasOverlay(
    private val painter: SubtitlePainter,
) : CanvasOverlay(true) {

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        painter.draw(canvas, presentationTimeUs / 1000)
    }
}
