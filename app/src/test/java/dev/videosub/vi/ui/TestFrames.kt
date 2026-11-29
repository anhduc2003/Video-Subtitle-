package dev.videosub.vi.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Frames for the screenshot tests.
 *
 * The app puts a real decoded frame in these slots on a phone ([dev.videosub.vi.pipeline.VideoFrameSource]);
 * a JVM test has no video to decode, so this draws a plausible still with the same lower-third
 * subtitle placement the renderer uses. It exists only in the test source set — the screens take an
 * ImageBitmap and cannot tell where it came from.
 */
object TestFrames {

    fun still(
        sourceLine: String? = null,
        translatedLine: String? = null,
        width: Int = 1280,
        height: Int = 720,
        masked: Boolean = translatedLine != null,
    ): ImageBitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                intArrayOf(0xFF31414F.toInt(), 0xFF1D2731.toInt(), 0xFF0B0D10.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), base)

        val warm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.72f,
                height * 0.18f,
                width * 0.5f,
                intArrayOf(0x66FFB84D, 0x1AFF6B4A, 0x00000000),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), warm)

        // A few out-of-focus lights: enough texture that the card reads as a photograph, not a swatch.
        val bokeh = Paint(Paint.ANTI_ALIAS_FLAG)
        val lights = listOf(
            Triple(0.16f, 0.34f, 0.075f),
            Triple(0.30f, 0.24f, 0.045f),
            Triple(0.86f, 0.46f, 0.09f),
            Triple(0.62f, 0.66f, 0.05f),
        )
        lights.forEach { (x, y, r) ->
            bokeh.shader = RadialGradient(
                width * x,
                height * y,
                width * r,
                intArrayOf(0x38FFFFFF, 0x00000000),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(width * x, height * y, width * r, bokeh)
        }

        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                height * 0.55f,
                0f,
                height.toFloat(),
                intArrayOf(0x00000000, 0x99000000.toInt()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)

        val line = translatedLine ?: sourceLine
        if (line != null) {
            val textSize = height * 0.058f
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFFFFFFF.toInt()
                this.textSize = textSize
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                if (!masked) {
                    setShadowLayer(textSize * 0.10f, 0f, textSize * 0.05f, 0xE6000000.toInt())
                }
            }
            val maxWidth = width * 0.82f
            val words = line.split(" ")
            val lines = mutableListOf<String>()
            var current = ""
            words.forEach { word ->
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (text.measureText(candidate) > maxWidth && current.isNotEmpty()) {
                    lines += current
                    current = word
                } else {
                    current = candidate
                }
            }
            if (current.isNotEmpty()) lines += current
            val baselineStart = height * 0.885f - (lines.size - 1) * textSize * 1.12f
            if (masked) {
                val metrics = text.fontMetrics
                val boxHeight = (metrics.descent - metrics.ascent) + textSize * 0.42f
                val box = RectF(
                    width * 0.08f,
                    baselineStart + metrics.ascent - textSize * 0.21f,
                    width * 0.92f,
                    height * 0.885f + metrics.descent + textSize * 0.21f,
                )
                val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() }
                canvas.drawRoundRect(box, boxHeight * 0.28f, boxHeight * 0.28f, maskPaint)
            }
            lines.forEachIndexed { index, textLine ->
                canvas.drawText(textLine, width / 2f, baselineStart + index * textSize * 1.12f, text)
            }
        }

        return bitmap.asImageBitmap()
    }

    /** The thumbnail shape the home screen's recents row shows: a frame, not a second subtitle. */
    fun thumb(seed: Int): ImageBitmap {
        val bitmap = Bitmap.createBitmap(528, 296, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val palettes = listOf(
            intArrayOf(0xFF2C3B48.toInt(), 0xFF141A20.toInt()),
            intArrayOf(0xFF3A2F3F.toInt(), 0xFF16111A.toInt()),
            intArrayOf(0xFF243A34.toInt(), 0xFF10181A.toInt()),
        )
        val palette = palettes[seed % palettes.size]
        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, 296f,
                palette, floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, 528f, 296f, base)
        val warm = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                528f * (0.25f + 0.2f * (seed % 3)),
                296f * 0.3f,
                528f * 0.55f,
                intArrayOf(0x4DFFB84D, 0x00000000),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, 528f, 296f, warm)
        return bitmap.asImageBitmap()
    }
}
