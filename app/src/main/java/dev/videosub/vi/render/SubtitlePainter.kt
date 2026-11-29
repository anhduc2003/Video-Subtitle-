package dev.videosub.vi.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.videosub.vi.pipeline.Cue
import dev.videosub.vi.pipeline.MaskStyle
import dev.videosub.vi.pipeline.SubtitleBox

/**
 * Draws one frame of the replacement subtitle: a mask over the original burned-in text plus the
 * translated line, wrapped and shrunk to fit that cue's box.
 *
 * The box is looked up for the frame being drawn, so a caption that moves between cues — or drifts
 * during one — is masked where it actually is on that frame, and the Vietnamese line follows it.
 * [fallbackBox] covers cues with no observation of their own.
 *
 * Everything is expressed as fractions of the frame, so the same painter works at any export
 * resolution and aspect ratio. A one-entry layout cache keeps the cost near zero: consecutive frames
 * almost always show the same cue at the same box.
 */
class SubtitlePainter(
    private val fallbackBox: SubtitleBox,
    private val cues: List<Cue>,
    private val maskStyle: MaskStyle,
    private val maskColor: Int = 0xFF000000.toInt(),
    private val textColor: Int = 0xFFFFFFFF.toInt(),
) {

    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val frostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x33FFFFFF
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        color = textColor
    }
    private val rect = RectF()

    private var cachedText: String? = null
    private var cachedWidth: Int = 0
    private var cachedSize: Float = 0f
    private var cachedLayout: StaticLayout? = null

    fun draw(canvas: Canvas, presentationTimeMs: Long) {
        val cue = activeCue(presentationTimeMs) ?: return
        val text = cue.displayText()
        if (text.isBlank()) return

        val frameWidth = canvas.width.toFloat()
        val frameHeight = canvas.height.toFloat()
        if (frameWidth <= 0f || frameHeight <= 0f) return

        val box = cue.boxAt(presentationTimeMs) ?: fallbackBox
        val left = box.left * frameWidth
        val right = box.right * frameWidth
        val top = box.top * frameHeight
        val bottom = box.bottom * frameHeight
        val boxHeight = (bottom - top).coerceAtLeast(1f)
        val boxWidth = (right - left).coerceAtLeast(1f)

        val alpha = fadeAlpha(cue, presentationTimeMs)
        if (alpha <= 0) return

        // Burned-in captions carry an outline that reaches past the glyph rows, so the mask is
        // padded a little beyond the detected box, scaled to the frame width.
        val padding = (frameWidth * MASK_PADDING_FRACTION).coerceAtLeast(1f)
        rect.set(
            (left - padding).coerceAtLeast(0f),
            (top - padding).coerceAtLeast(0f),
            (right + padding).coerceAtMost(frameWidth),
            (bottom + padding).coerceAtMost(frameHeight),
        )
        val radius = (boxHeight * 0.16f).coerceAtMost(boxWidth * 0.06f)
        drawMask(canvas, radius, alpha)
        drawText(canvas, text, radius, alpha)
    }

    private fun drawMask(canvas: Canvas, radius: Float, alpha: Int) {
        val red = (maskColor shr 16) and 0xFF
        val green = (maskColor shr 8) and 0xFF
        val blue = maskColor and 0xFF
        when (maskStyle) {
            MaskStyle.SOLID -> {
                maskPaint.color = argb(alpha, red, green, blue)
                canvas.drawRoundRect(rect, radius, radius, maskPaint)
                // A slightly lighter inner plate stops the mask reading as a hole punched in the frame.
                maskPaint.color = argb((alpha * 0.16f).toInt(), 255, 255, 255)
                val inset = radius * 0.35f
                canvas.drawRoundRect(inset(inset), radius * 0.8f, radius * 0.8f, maskPaint)
            }
            MaskStyle.BLUR -> {
                frostPaint.color = argb((alpha * 0.80f).toInt(), red, green, blue)
                canvas.drawRoundRect(rect, radius, radius, frostPaint)
                frostPaint.color = argb((alpha * 0.10f).toInt(), 255, 255, 255)
                canvas.drawRoundRect(inset(1f), radius, radius, frostPaint)
                edgePaint.alpha = (alpha * 0.24f).toInt()
                edgePaint.strokeWidth = (rect.height() * 0.012f).coerceAtLeast(1f)
                canvas.drawRoundRect(rect, radius, radius, edgePaint)
            }
        }
    }

    private fun drawText(canvas: Canvas, text: String, radius: Float, alpha: Int) {
        val width = (rect.width() * 0.94f).toInt().coerceAtLeast(32)
        val maxHeight = rect.height() * 0.88f
        var size = (rect.height() * 0.52f).coerceAtLeast(16f)
        val minSize = (rect.height() * 0.26f).coerceAtLeast(12f)

        var layout = layoutFor(text, width, size)
        while (layout.height > maxHeight && size > minSize) {
            size = (size * 0.9f).coerceAtLeast(minSize)
            layout = layoutFor(text, width, size)
        }

        textPaint.alpha = alpha
        textPaint.style = Paint.Style.STROKE
        textPaint.strokeWidth = (size * 0.11f).coerceAtLeast(1.5f)
        textPaint.strokeJoin = Paint.Join.ROUND
        textPaint.color = 0xCC000000.toInt()
        canvas.save()
        // Clip to the masked box: a long Vietnamese line is wrapped and shrunk, never spilled onto
        // the footage.
        canvas.clipRect(rect)
        canvas.translate(rect.centerX() - width / 2f, rect.centerY() - layout.height / 2f)
        layout.draw(canvas)
        textPaint.style = Paint.Style.FILL
        textPaint.color = textColor
        textPaint.alpha = alpha
        layout.draw(canvas)
        canvas.restore()
    }

    private fun layoutFor(text: String, width: Int, size: Float): StaticLayout {
        cachedLayout?.let { layout ->
            if (cachedText == text && cachedWidth == width && cachedSize == size) return layout
        }
        textPaint.textSize = size
        textPaint.alpha = 255
        textPaint.style = Paint.Style.FILL
        textPaint.color = textColor
        textPaint.setShadowLayer(size * 0.14f, 0f, size * 0.05f, 0xC0000000.toInt())
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.02f)
            .setMaxLines(3)
            .build()
        cachedText = text
        cachedWidth = width
        cachedSize = size
        cachedLayout = layout
        return layout
    }

    private fun activeCue(timeMs: Long): Cue? {
        if (cues.isEmpty()) return null
        var low = 0
        var high = cues.size - 1
        var candidate: Cue? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cue = cues[mid]
            if (cue.startMs <= timeMs) {
                candidate = cue
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return candidate?.takeIf { timeMs < it.endMs }
    }

    private fun fadeAlpha(cue: Cue, timeMs: Long): Int {
        val duration = cue.durationMs
        if (duration <= FADE_MS * 2) return 255
        val fromStart = timeMs - cue.startMs
        val toEnd = cue.endMs - timeMs
        val ramp = minOf(fromStart, toEnd, FADE_MS.toLong()).toFloat() / FADE_MS
        return (255 * ramp.coerceIn(0f, 1f)).toInt()
    }

    private fun inset(padding: Float): RectF {
        val copy = RectF(rect)
        copy.inset(padding, padding)
        return copy
    }

    private fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (red shl 16) or (green shl 8) or blue

    private companion object {
        const val FADE_MS = 120f
        /** ~8 px at 576 px wide, which is what the source captions need. */
        const val MASK_PADDING_FRACTION = 0.014f
    }
}
