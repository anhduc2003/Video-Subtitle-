package dev.videosub.vi.pipeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.Closeable

/**
 * Decodes upright frames from a video for the frame-sampling stages (`detect`, `ocr`).
 *
 * Frames are keyed by the source timestamps of the *display* frame: the rotation recorded in the
 * metadata is applied here, so every band rectangle the pipeline carries is in the same upright
 * coordinate space the Transformer exports in.
 */
class VideoFrameSource(
    private val context: Context,
    private val info: VideoInfo,
) : Closeable {

    private var retriever: MediaMetadataRetriever? = null

    private fun retriever(): MediaMetadataRetriever {
        retriever?.let { return it }
        val created = MediaMetadataRetriever()
        created.setDataSource(context, Uri.parse(info.uri))
        retriever = created
        return created
    }

    /** Closes and forgets the retriever so the next call rebuilds it, e.g. after a decoder died. */
    private fun reset() {
        runCatching { retriever?.release() }
        retriever = null
    }

    fun sampleTimes(count: Int, fromFraction: Float = 0.02f, toFraction: Float = 0.98f): List<Long> {
        if (count <= 0 || info.durationMs <= 0L) return emptyList()
        if (count == 1) return listOf((info.durationMs * ((fromFraction + toFraction) / 2f)).toLong())
        val start = (info.durationMs * fromFraction).toLong()
        val end = (info.durationMs * toFraction).toLong()
        val span = (end - start).coerceAtLeast(1L)
        return (0 until count).map { index ->
            start + (span * index) / (count - 1)
        }
    }

    /** Returns the frame at [timeMs], scaled to at most [targetWidth] px wide before rotation. */
    fun frameAt(timeMs: Long, targetWidth: Int? = null): Bitmap? = try {
        frameAtOrThrow(timeMs, targetWidth)?.takeIf { it.width > 0 && it.height > 0 }
    } catch (e: Exception) {
        // A damaged file, an unsupported codec or a decoder that died: report "no frame" and let the
        // caller skip this sample rather than taking the whole run down.
        reset()
        null
    } catch (e: OutOfMemoryError) {
        // Decoding at a smaller width is the caller's next attempt; here, free what we can.
        reset()
        null
    }

    private fun frameAtOrThrow(timeMs: Long, targetWidth: Int?): Bitmap? {
        val source = retriever()
        val raw = try {
            if (targetWidth != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val scaledWidth = targetWidth.coerceAtLeast(16)
                // targetWidth is measured on the upright frame, so it maps onto the coded height of a
                // quarter-turned stream.
                val ratio = if (info.width > 0) scaledWidth.toFloat() / info.width else 1f
                val requestedWidth = (info.codedWidth * ratio).toInt().coerceAtLeast(16)
                val scaledHeight = (info.codedHeight * ratio).toInt().coerceAtLeast(16)
                source.getScaledFrameAtTime(
                    timeMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    requestedWidth,
                    scaledHeight,
                )
            } else {
                source.getFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
            }
        } catch (e: IllegalArgumentException) {
            source.getFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: return null
        return upright(raw)
    }

    private fun upright(bitmap: Bitmap): Bitmap {
        // Some devices hand back HARDWARE bitmaps, where getPixels() throws. Copy once to a readable
        // config so every caller can inspect pixels safely.
        if (bitmap.config == Bitmap.Config.HARDWARE) {
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            if (copy != null) {
                bitmap.recycle()
                return upright(copy)
            }
        }
        val rotation = info.rotationDegrees % 360
        if (rotation == 0) return bitmap
        // Some devices already hand back display-oriented frames; rotating those again would be wrong.
        if (bitmap.width == info.width && bitmap.height == info.height &&
            info.width != info.codedWidth
        ) {
            return bitmap
        }
        return try {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (e: OutOfMemoryError) {
            bitmap.recycle()
            throw IllegalStateException("Out of memory rotating a ${bitmap.width} x ${bitmap.height} frame", e)
        }
    }

    /** Crops [band] (fractions of the upright frame) out of [frame]. */
    fun crop(frame: Bitmap, band: SubtitleBand): Bitmap =
        crop(frame, SubtitleBox(band.left, band.top, band.right, band.bottom))

    /**
     * Crops [box] (fractions of the upright frame) out of [frame].
     *
     * The result is always an independent bitmap — when the box covers the whole frame Android would
     * otherwise hand back the input itself, and recycling the crop would recycle the source frame.
     */
    fun crop(frame: Bitmap, box: SubtitleBox): Bitmap {
        val w = frame.width
        val h = frame.height
        val left = (box.left * w).toInt().coerceIn(0, w - 1)
        val right = (box.right * w).toInt().coerceIn(left + 1, w)
        val top = (box.top * h).toInt().coerceIn(0, h - 1)
        val bottom = (box.bottom * h).toInt().coerceIn(top + 1, h)
        if (left == 0 && top == 0 && right == w && bottom == h) {
            return frame.copy(Bitmap.Config.ARGB_8888, false)
        }
        return Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
    }

    override fun close() {
        reset()
    }
}
