package dev.videosub.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel plumbing: bilinear resampling with OpenCV's half-pixel convention, CHW normalisation,
 * perspective cropping and rotation.
 *
 * The resampling convention matters more than it looks. The reference implementation (RapidOCR,
 * which this engine is ported from) resizes with `cv2.resize`, whose sample point for destination
 * pixel `d` is `(d + 0.5) * src / dst - 0.5`, not `d * (src - 1) / (dst - 1)`. Using the other
 * convention shifts the whole image by a fraction of a pixel, which is invisible but changes
 * character confidences enough to break a like-for-like accuracy comparison.
 */
object ImageOps {

    private const val NORM = 1.0f / 127.5f // (x/255 - 0.5) / 0.5

    /** A destination pixel mapped back to its source coordinate, OpenCV order, clamped. */
    private fun srcCoord(dst: Int, dstSize: Int, srcSize: Int): Float =
        (dst + 0.5f) * (srcSize.toFloat() / dstSize) - 0.5f

    fun resizeBilinear(src: RgbImage, dstW: Int, dstH: Int): RgbImage {
        require(dstW > 0 && dstH > 0) { "bad target size ${dstW}x$dstH" }
        if (dstW == src.width && dstH == src.height) return src
        val out = IntArray(dstW * dstH)
        val x0 = IntArray(dstW)
        val x1 = IntArray(dstW)
        val fx = FloatArray(dstW)
        for (dx in 0 until dstW) {
            val sx = srcCoord(dx, dstW, src.width).coerceIn(0f, (src.width - 1).toFloat())
            val i = floor(sx).toInt().coerceIn(0, src.width - 1)
            val j = min(i + 1, src.width - 1)
            x0[dx] = i
            x1[dx] = j
            fx[dx] = sx - i
        }
        for (dy in 0 until dstH) {
            val sy = srcCoord(dy, dstH, src.height).coerceIn(0f, (src.height - 1).toFloat())
            val i = floor(sy).toInt().coerceIn(0, src.height - 1)
            val j = min(i + 1, src.height - 1)
            val fy = sy - i
            val rowA = i * src.width
            val rowB = j * src.width
            val outRow = dy * dstW
            for (dx in 0 until dstW) {
                val a = src.pixels[rowA + x0[dx]]
                val b = src.pixels[rowA + x1[dx]]
                val c = src.pixels[rowB + x0[dx]]
                val d = src.pixels[rowB + x1[dx]]
                val w0 = (1 - fx[dx]) * (1 - fy)
                val w1 = fx[dx] * (1 - fy)
                val w2 = (1 - fx[dx]) * fy
                val w3 = fx[dx] * fy
                val r = (((a shr 16) and 0xFF) * w0 + ((b shr 16) and 0xFF) * w1 +
                        ((c shr 16) and 0xFF) * w2 + ((d shr 16) and 0xFF) * w3).roundToInt()
                val g = (((a shr 8) and 0xFF) * w0 + ((b shr 8) and 0xFF) * w1 +
                        ((c shr 8) and 0xFF) * w2 + ((d shr 8) and 0xFF) * w3).roundToInt()
                val bl = ((a and 0xFF) * w0 + (b and 0xFF) * w1 +
                        (c and 0xFF) * w2 + (d and 0xFF) * w3).roundToInt()
                out[outRow + dx] = (0xFF shl 24) or
                    (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or bl.coerceIn(0, 255)
            }
        }
        return RgbImage(dstW, dstH, out)
    }

    /**
     * Write [img] into a CHW float tensor of [dstW] x [dstH], normalised to [-1, 1] the way the
     * PP-OCR models expect. Columns past the image width stay 0, which is the padding value:
     * 0 in normalised space is mid-grey, and that is what PaddleOCR pads with.
     */
    fun writeNormalizedChw(img: RgbImage, dst: FloatArray, dstW: Int, dstH: Int) {
        val plane = dstW * dstH
        require(dst.size >= plane * 3) { "tensor too small" }
        val w = min(img.width, dstW)
        val h = min(img.height, dstH)
        for (y in 0 until h) {
            val srcRow = y * img.width
            val dstRow = y * dstW
            for (x in 0 until w) {
                val p = img.pixels[srcRow + x]
                dst[dstRow + x] = (((p shr 16) and 0xFF) * NORM) - 1f
                dst[plane + dstRow + x] = (((p shr 8) and 0xFF) * NORM) - 1f
                dst[2 * plane + dstRow + x] = ((p and 0xFF) * NORM) - 1f
            }
        }
    }

    fun rotate180(img: RgbImage): RgbImage {
        val n = img.width * img.height
        val out = IntArray(n)
        for (i in 0 until n) out[n - 1 - i] = img.pixels[i]
        return RgbImage(img.width, img.height, out)
    }

    /** 90 degrees counter-clockwise, which is `np.rot90`'s default. */
    fun rotate90Ccw(img: RgbImage): RgbImage {
        val w = img.width
        val h = img.height
        val out = IntArray(w * h)
        val dstW = h
        for (y in 0 until h) {
            for (x in 0 until w) {
                // source (x, y) -> destination (y, w - 1 - x)
                out[(w - 1 - x) * dstW + y] = img.pixels[y * w + x]
            }
        }
        return RgbImage(h, w, out)
    }

    /**
     * Crop the quadrilateral [quad] out of [src] and rectify it to an upright rectangle, the way
     * PP-OCR turns a detector box into a recogniser line image.
     *
     * The four points must be ordered top-left, top-right, bottom-right, bottom-left.
     */
    fun perspectiveCrop(src: RgbImage, quad: Array<Pt>): RgbImage? {
        require(quad.size == 4) { "need 4 corners" }
        val cropW = max(
            dist(quad[0], quad[1]).toInt(),
            dist(quad[2], quad[3]).toInt(),
        )
        val cropH = max(
            dist(quad[0], quad[3]).toInt(),
            dist(quad[1], quad[2]).toInt(),
        )
        if (cropW <= 0 || cropH <= 0) return null
        // destination -> source homography, solved directly from 4 correspondences
        val h2s = Homography.fromQuadToRect(quad, cropW, cropH) ?: return null
        val out = IntArray(cropW * cropH)
        for (dy in 0 until cropH) {
            for (dx in 0 until cropW) {
                val (sx, sy) = h2s.map(dx + 0.0, dy + 0.0)
                out[dy * cropW + dx] = sampleReplicate(src, sx, sy)
            }
        }
        return RgbImage(cropW, cropH, out)
    }

    private fun dist(a: Pt, b: Pt): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun sampleReplicate(img: RgbImage, x: Double, y: Double): Int {
        val fx = x.coerceIn(0.0, (img.width - 1).toDouble())
        val fy = y.coerceIn(0.0, (img.height - 1).toDouble())
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val x1 = min(x0 + 1, img.width - 1)
        val y1 = min(y0 + 1, img.height - 1)
        val ax = (fx - x0).toFloat()
        val ay = (fy - y0).toFloat()
        val p00 = img.pixels[y0 * img.width + x0]
        val p10 = img.pixels[y0 * img.width + x1]
        val p01 = img.pixels[y1 * img.width + x0]
        val p11 = img.pixels[y1 * img.width + x1]
        val w00 = (1 - ax) * (1 - ay)
        val w10 = ax * (1 - ay)
        val w01 = (1 - ax) * ay
        val w11 = ax * ay
        val r = (((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 +
                ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11).roundToInt()
        val g = (((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 +
                ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11).roundToInt()
        val b = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 +
                (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11).roundToInt()
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    /** Small 3x3 homography, solved by Gaussian elimination on the 8x8 linear system. */
    class Homography(private val m: DoubleArray) {
        fun map(x: Double, y: Double): Pair<Double, Double> {
            val w = m[6] * x + m[7] * y + 1.0
            val sx = (m[0] * x + m[1] * y + m[2]) / w
            val sy = (m[3] * x + m[4] * y + m[5]) / w
            return sx to sy
        }

        companion object {
            private val RECT_X = doubleArrayOf(0.0, 1.0, 1.0, 0.0)
            private val RECT_Y = doubleArrayOf(0.0, 0.0, 1.0, 1.0)

            /** Maps rectangle pixel coordinates back to the quad's source coordinates. */
            fun fromQuadToRect(quad: Array<Pt>, w: Int, h: Int): Homography? {
                // solve src = H * dst: 8 unknowns, 2 equations per corner
                val a = Array(8) { DoubleArray(9) }
                for (i in 0 until 4) {
                    val dx = RECT_X[i] * w
                    val dy = RECT_Y[i] * h
                    val sx = quad[i].x.toDouble()
                    val sy = quad[i].y.toDouble()
                    a[2 * i] = doubleArrayOf(dx, dy, 1.0, 0.0, 0.0, 0.0, -sx * dx, -sx * dy, sx)
                    a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, dx, dy, 1.0, -sy * dx, -sy * dy, sy)
                }
                for (col in 0 until 8) {
                    var pivot = col
                    for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
                    if (abs(a[pivot][col]) < 1e-12) return null
                    val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
                    val p = a[col][col]
                    for (c in col..8) a[col][c] /= p
                    for (r in 0 until 8) {
                        if (r == col) continue
                        val f = a[r][col]
                        if (f == 0.0) continue
                        for (c in col..8) a[r][c] -= f * a[col][c]
                    }
                }
                val m = DoubleArray(8) { a[it][8] }
                return Homography(m)
            }
        }
    }
}

/** A point in crop pixel space. */
data class Pt(val x: Float, val y: Float)
